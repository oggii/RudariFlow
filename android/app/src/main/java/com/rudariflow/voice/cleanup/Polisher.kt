package com.rudariflow.voice.cleanup

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.rudariflow.voice.ime.PanelLogic
import com.rudariflow.voice.model.ModelCatalog
import com.rudariflow.voice.model.ModelStore
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Runs the correction model for the keyboard, one request at a time on one
 * thread, with a time limit and cancel. One instance per process ([get]).
 * To spare the battery it does nothing until the first [prepare] (a recording
 * started with the AI chip on) and frees the model [KEEP_MODEL_MS] after the
 * panel hides or at once under memory pressure. Results arrive on the main thread.
 */
class Polisher private constructor(
    private val engine: CleanupEngine,
    private val downloaded: () -> Boolean,
) {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "polisher") }
    private val uses = AtomicInteger()
    private val running = AtomicInteger()
    private val releaseIdle = Runnable { release("idle ${KEEP_MODEL_MS / 60_000} min") }

    @Volatile
    var isLoaded = false
        private set

    /** Called on the main thread when [isLoaded] changes. */
    var onStateChanged: (() -> Unit)? = null

    /** The correction model's files are on the phone. */
    val modelDownloaded: Boolean get() = downloaded()

    /** Loads the model if needed and reads the instructions for the next dictation. */
    fun prepare(dictionary: List<String>) {
        if (!downloaded()) return
        touch()
        running.incrementAndGet()
        worker.execute {
            try {
                ensureLoaded()
                val start = SystemClock.elapsedRealtime()
                val cpu = Process.getElapsedCpuTime()
                engine.prepare(dictionary)
                Log.i(TAG, "PREPARE ms=${SystemClock.elapsedRealtime() - start} cpu_ms=${Process.getElapsedCpuTime() - cpu}")
            } catch (e: Exception) {
                Log.e(TAG, "prepare failed", e)
            } finally {
                running.decrementAndGet()
            }
        }
    }

    /**
     * Polishes [spoken]; [onDone] gets the model's answer, or null when it
     * failed, took longer than [timeoutMs] or was cancelled by the returned function.
     */
    fun polish(
        spoken: String,
        language: String?,
        dictionary: List<String>,
        timeoutMs: Long,
        onDone: (String?) -> Unit,
    ): () -> Unit {
        touch()
        var open = true // main thread only
        fun finish(answer: String?, why: String) {
            if (!open) return
            open = false
            if (answer == null) Log.i(TAG, "POLISH no result: $why")
            onDone(answer)
        }
        val timeout = Runnable {
            engine.cancel()
            finish(null, "over $timeoutMs ms")
        }
        main.postDelayed(timeout, timeoutMs)
        running.incrementAndGet()
        worker.execute {
            val start = SystemClock.elapsedRealtime()
            val cpu = Process.getElapsedCpuTime()
            val answer = try {
                ensureLoaded()
                engine.polish(spoken, language, dictionary)
            } catch (e: Exception) {
                Log.w(TAG, "polish failed: ${e.message}")
                null
            } finally {
                running.decrementAndGet()
            }
            Log.i(
                TAG,
                "POLISH words=%d ms=%d cpu_ms=%d answer=%s".format(
                    spoken.split(' ').size, SystemClock.elapsedRealtime() - start,
                    Process.getElapsedCpuTime() - cpu, if (answer == null) "none" else "ok",
                ),
            )
            main.post {
                main.removeCallbacks(timeout)
                finish(answer, "failed")
            }
        }
        return {
            main.removeCallbacks(timeout)
            if (open) {
                engine.cancel()
                finish(null, "cancelled")
            }
        }
    }

    /** The keyboard panel is gone: free the model after [KEEP_MODEL_MS] unless it is used again. */
    fun onPanelHidden() {
        main.removeCallbacks(releaseIdle)
        if (isLoaded) main.postDelayed(releaseIdle, KEEP_MODEL_MS)
    }

    /** Frees the model (in the background) unless it is used again first or a request runs. */
    fun release(reason: String) {
        main.removeCallbacks(releaseIdle)
        val use = uses.get()
        worker.execute {
            if (running.get() > 0 || uses.get() != use || !engine.isLoaded) return@execute
            engine.unload()
            Log.i(TAG, "model freed: $reason")
            setLoaded(false)
        }
    }

    private fun touch() {
        main.removeCallbacks(releaseIdle)
        uses.incrementAndGet()
    }

    /** On the worker thread. */
    private fun ensureLoaded() {
        if (engine.isLoaded) return
        val ms = engine.load()
        Log.i(TAG, "model loaded in $ms ms")
        setLoaded(true)
    }

    private fun setLoaded(loaded: Boolean) {
        isLoaded = loaded
        main.post { onStateChanged?.invoke() }
    }

    private val memoryCallbacks = object : ComponentCallbacks2 {
        override fun onTrimMemory(level: Int) {
            if (PanelLogic.freeModelOnTrim(level)) release("onTrimMemory($level)")
        }

        override fun onConfigurationChanged(newConfig: Configuration) = Unit

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() = release("onLowMemory")
    }

    companion object {
        private const val TAG = "RFPolish"

        /** Shorter than the speech model's five minutes: this one is bigger and reloads quickly. */
        const val KEEP_MODEL_MS = 2 * 60 * 1000L

        @Volatile
        private var instance: Polisher? = null

        fun get(context: Context): Polisher =
            instance ?: synchronized(this) {
                instance ?: run {
                    val app = context.applicationContext
                    val store = ModelStore(File(app.filesDir, "models"))
                    Polisher(GemmaEngine(store, app.cacheDir)) { store.isReady(ModelCatalog.CLEANUP) }.also {
                        app.registerComponentCallbacks(it.memoryCallbacks)
                        instance = it
                    }
                }
            }
    }
}
