package com.rudariflow.voice.ime

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.rudariflow.voice.audio.SpeechLevel
import com.rudariflow.voice.model.ModelCatalog
import com.rudariflow.voice.model.ModelStore
import com.rudariflow.voice.speech.SherpaEngine
import com.rudariflow.voice.speech.SpeechEngine
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Runs the speech model for the keyboard: loads it in the background,
 * transcribes one dictation at a time and frees the model after a while
 * unused or under memory pressure.
 *
 * One instance per process ([get]): Android destroys the input method
 * service whenever another keyboard takes over, and the model must survive
 * that. Dictations are queued in order on one control thread, which is the
 * only thread that touches the engine; none is dropped unless its owner
 * cancels it. Results arrive on the main thread.
 */
class Transcriber private constructor(
    private val engine: SpeechEngine,
    private val downloaded: () -> Boolean,
) {
    sealed class Outcome {
        data class Text(
            val text: String,
            /** Speech model time, ms. */
            val millis: Long,
        ) : Outcome()

        /** Silence, noise, or only sound annotations: nothing to insert. */
        data object NoSpeech : Outcome()

        /** [modelMissing]: the model is not downloaded or could not be loaded; otherwise the transcription failed. */
        data class Failed(val modelMissing: Boolean, val detail: String) : Outcome()
    }

    enum class ModelState { NOT_LOADED, LOADING, LOADED, FAILED }

    /** One queued or running dictation; pass it to [cancel]. */
    class Job internal constructor(val id: Int) {
        @Volatile
        internal var cancelled = false
    }

    private val main = Handler(Looper.getMainLooper())

    /** Drives the blocking engine calls in order: load, transcribe, unload. */
    private val control: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "transcriber").apply { priority = Thread.MAX_PRIORITY }
    }

    private val jobIds = AtomicInteger()

    /** Dictations queued or running. */
    private val pending = AtomicInteger()

    /** Called on the main thread when [modelState] changes. */
    var onModelStateChanged: (() -> Unit)? = null

    @Volatile
    var modelState = ModelState.NOT_LOADED
        private set(value) {
            if (field == value) return
            field = value
            main.post { onModelStateChanged?.invoke() }
        }

    private val releaseIdle = Runnable { release("idle ${KEEP_MODEL_MS / 60_000} min") }

    /** Bumped by every use: a release requested before it is skipped. */
    private val uses = AtomicInteger()

    @Volatile
    private var panelShown = false

    /** True while a dictation is queued or being transcribed. */
    val isBusy: Boolean get() = pending.get() > 0

    /** The speech model's files are on the phone. */
    val modelDownloaded: Boolean get() = downloaded()

    /** The keyboard panel is showing: keep the model, load it if needed. */
    fun onPanelShown() {
        panelShown = true
        preload()
    }

    /** The keyboard panel is gone: free the model after [KEEP_MODEL_MS] unless it is shown again. */
    fun onPanelHidden() {
        panelShown = false
        releaseLater()
    }

    /** Loads the model in the background unless it is loaded or loading; stops a pending idle release. */
    fun preload() {
        main.removeCallbacks(releaseIdle)
        uses.incrementAndGet()
        if (modelState == ModelState.LOADED || modelState == ModelState.LOADING) return
        modelState = ModelState.LOADING
        control.execute { ensureLoaded() }
    }

    /**
     * Queues [pcm] (16 kHz mono). [onStarted] runs (main thread) when the
     * model starts on it, i.e. after a pending model load or an earlier
     * dictation; [onDone] gets the outcome unless the job was cancelled.
     */
    fun transcribe(pcm: FloatArray, onStarted: () -> Unit, onDone: (Outcome) -> Unit): Job {
        main.removeCallbacks(releaseIdle)
        uses.incrementAndGet()
        val job = Job(jobIds.incrementAndGet())
        val ahead = pending.getAndIncrement()
        if (ahead > 0) Log.i(TAG, "DICTATION #${job.id} queued behind $ahead")
        control.execute {
            try {
                val outcome = run(job, pcm) { post(job, onStarted) }
                if (outcome != null) post(job) { onDone(outcome) }
            } finally {
                pending.decrementAndGet()
            }
        }
        return job
    }

    /** Drops [job] (queued or running; its result is not delivered) and logs [reason]. */
    fun cancel(job: Job, reason: String) {
        if (job.cancelled) return
        job.cancelled = true
        Log.i(TAG, "DICTATION #${job.id} cancelled: $reason")
    }

    /** Frees the model after [KEEP_MODEL_MS] unless it is used again before. */
    fun releaseLater() {
        main.removeCallbacks(releaseIdle)
        main.postDelayed(releaseIdle, KEEP_MODEL_MS)
    }

    /** Frees the model (in the background) unless it is used again first or a dictation is pending. */
    fun release(reason: String) {
        main.removeCallbacks(releaseIdle)
        val use = uses.get()
        control.execute {
            if (pending.get() > 0 || uses.get() != use) return@execute
            if (engine.isLoaded) {
                engine.unload()
                Log.i(TAG, "model freed: $reason")
            }
            modelState = ModelState.NOT_LOADED
        }
    }

    /** On the control thread; null when the model is loaded. */
    private fun ensureLoaded(): Outcome.Failed? {
        if (engine.isLoaded) {
            modelState = ModelState.LOADED
            return null
        }
        if (!downloaded()) {
            modelState = ModelState.FAILED
            return Outcome.Failed(modelMissing = true, detail = "the speech model is not downloaded")
        }
        modelState = ModelState.LOADING
        return try {
            val ms = engine.load()
            modelState = ModelState.LOADED
            Log.i(TAG, "model loaded in $ms ms")
            null
        } catch (e: Exception) {
            modelState = ModelState.FAILED
            Log.e(TAG, "model load failed", e)
            Outcome.Failed(modelMissing = true, detail = e.message ?: e.toString())
        }
    }

    /** On the control thread; null when cancelled. */
    private fun run(job: Job, pcm: FloatArray, started: () -> Unit): Outcome? {
        if (job.cancelled) return null
        ensureLoaded()?.let { return it }
        if (job.cancelled) return null
        started()

        val audioS = pcm.size.toFloat() / SpeechLevel.SAMPLE_RATE
        val speechS = SpeechLevel.speechSeconds(pcm)
        if (Plausibility.isSilence(speechS)) {
            Log.i(TAG, "DICTATION #%d audio_s=%.2f speech_s=%.2f skipped=silence".format(job.id, audioS, speechS))
            return Outcome.NoSpeech
        }
        val start = SystemClock.elapsedRealtime()
        val cpu = Process.getElapsedCpuTime()
        val text = try {
            engine.transcribe(pcm)
        } catch (e: Exception) {
            if (job.cancelled) return null
            Log.e(TAG, "transcription failed", e)
            return Outcome.Failed(modelMissing = false, detail = e.message ?: e.toString())
        }
        if (job.cancelled) return null
        val total = SystemClock.elapsedRealtime() - start
        Log.i(
            TAG,
            "DICTATION #%d audio_s=%.2f speech_s=%.2f total_ms=%d cpu_ms=%d words=%d".format(
                job.id, audioS, speechS, total, Process.getElapsedCpuTime() - cpu, Plausibility.wordCount(text),
            ),
        )
        return if (text.isBlank() || Plausibility.isNonSpeech(text)) Outcome.NoSpeech else Outcome.Text(text, total)
    }

    private fun post(job: Job, block: () -> Unit) {
        main.post { if (!job.cancelled) block() }
    }

    /** Memory pressure frees the model at once (never while a dictation is pending). */
    private val memoryCallbacks = object : ComponentCallbacks2 {
        override fun onTrimMemory(level: Int) {
            Log.i(TAG, "onTrimMemory($level) shown=$panelShown busy=$isBusy model=$modelState")
            if (PanelLogic.freeModelOnTrim(level) && !panelShown && !isBusy) release("onTrimMemory($level)")
        }

        override fun onConfigurationChanged(newConfig: Configuration) = Unit

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() {
            if (!panelShown && !isBusy) release("onLowMemory")
        }
    }

    companion object {
        private const val TAG = "RFIme"

        /** The model stays loaded this long after the panel hides. */
        const val KEEP_MODEL_MS = 5 * 60 * 1000L

        @Volatile
        private var instance: Transcriber? = null

        /** The process-wide transcriber (created on first use). */
        fun get(context: Context): Transcriber =
            instance ?: synchronized(this) {
                instance ?: run {
                    val app = context.applicationContext
                    val store = ModelStore(File(app.filesDir, "models"))
                    Transcriber(SherpaEngine(store)) { store.isReady(ModelCatalog.SPEECH) }.also {
                        app.registerComponentCallbacks(it.memoryCallbacks)
                        instance = it
                    }
                }
            }
    }
}
