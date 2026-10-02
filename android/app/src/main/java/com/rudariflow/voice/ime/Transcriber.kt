package com.rudariflow.voice.ime

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.AssetManager
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.rudariflow.voice.audio.SpeechLevel
import com.rudariflow.voice.whisper.DecodePolicy
import com.rudariflow.voice.whisper.Transcript
import com.rudariflow.voice.whisper.WhisperBudgetException
import com.rudariflow.voice.whisper.WhisperEngine
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Runs Whisper for the keyboard: loads the bundled model in the background,
 * transcribes one dictation at a time (a fast pass on a trimmed encoder
 * window, a wider window when that pass looks wrong or runs too long) and
 * frees the model after a while unused or under memory pressure.
 *
 * One instance per process ([get]): Android destroys the input method
 * service whenever another keyboard takes over, and the model must survive
 * that. Dictations are queued in order on one control thread; none is
 * dropped unless its owner cancels it. Results arrive on the main thread.
 */
class Transcriber private constructor(private val assets: AssetManager) {
    sealed class Outcome {
        data class Text(
            val text: String,
            val language: String,
            /** Whisper time including a retry, ms. */
            val millis: Long,
            val fallbackUsed: Boolean,
        ) : Outcome()

        /** Silence, noise, or only sound annotations: nothing to insert. */
        data object NoSpeech : Outcome()

        data class Failed(val modelMissing: Boolean, val detail: String) : Outcome()
    }

    enum class ModelState { NOT_LOADED, LOADING, LOADED, FAILED }

    /** One queued or running dictation; pass it to [cancel]. */
    class Job internal constructor(val id: Int) {
        @Volatile
        internal var cancelled = false
    }

    private val engine = WhisperEngine()
    private val main = Handler(Looper.getMainLooper())

    /** Drives the blocking engine calls in order: load, transcribe, unload. */
    private val control: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "transcriber") }

    private val jobIds = AtomicInteger()

    /** Dictations queued or running. */
    private val pending = AtomicInteger()

    @Volatile
    private var running: Job? = null

    @Volatile
    var modelState = ModelState.NOT_LOADED
        private set

    private val releaseIdle = Runnable { release("idle ${KEEP_MODEL_MS / 60_000} min") }

    /** Bumped by every use: a release requested before it is skipped. */
    private val uses = AtomicInteger()

    @Volatile
    private var panelShown = false

    /** True while a dictation is queued or being transcribed. */
    val isBusy: Boolean get() = pending.get() > 0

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
     * Queues [pcm] (16 kHz mono) in [language] ("auto", "de", "en") with the
     * dictionary [prompt]. [onStarted] runs (main thread) when Whisper starts,
     * i.e. after a pending model load or an earlier dictation; [onDone] gets
     * the outcome unless the job was cancelled.
     */
    fun transcribe(
        pcm: FloatArray,
        language: String,
        prompt: String,
        onStarted: () -> Unit,
        onDone: (Outcome) -> Unit,
    ): Job {
        main.removeCallbacks(releaseIdle)
        uses.incrementAndGet()
        val job = Job(jobIds.incrementAndGet())
        val ahead = pending.getAndIncrement()
        if (ahead > 0) Log.i(TAG, "DICTATION #${job.id} queued behind $ahead")
        control.execute {
            try {
                running = job
                val outcome = run(job, pcm, language, prompt) { post(job, onStarted) }
                if (outcome != null) post(job) { onDone(outcome) }
            } finally {
                running = null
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
        if (running === job) engine.abort()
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

    private fun ensureLoaded(): String? {
        if (engine.isLoaded) {
            modelState = ModelState.LOADED
            return null
        }
        modelState = ModelState.LOADING
        val name = PanelLogic.pickModel(assets.list("models")?.toList().orEmpty())
            ?: return "no model in the APK".also { modelState = ModelState.FAILED }
        return try {
            val ms = engine.load(assets, "models/$name")
            modelState = ModelState.LOADED
            Log.i(TAG, "model loaded: $name in $ms ms")
            null
        } catch (e: Exception) {
            modelState = ModelState.FAILED
            Log.e(TAG, "model load failed: $name", e)
            "could not load $name: ${e.message}"
        }
    }

    /** On the control thread; null when cancelled. */
    private fun run(job: Job, pcm: FloatArray, language: String, prompt: String, started: () -> Unit): Outcome? {
        if (job.cancelled) return null
        val loadError = ensureLoaded()
        if (loadError != null) return Outcome.Failed(modelMissing = true, detail = loadError)
        if (job.cancelled) return null
        started()

        val audioS = pcm.size.toFloat() / SpeechLevel.SAMPLE_RATE
        val speechS = SpeechLevel.speechSeconds(pcm)
        if (Plausibility.isSilence(speechS)) {
            Log.i(TAG, "DICTATION #%d audio_s=%.2f speech_s=%.2f skipped=silence".format(job.id, audioS, speechS))
            return Outcome.NoSpeech
        }
        val start = SystemClock.elapsedRealtime()
        val fast = DecodePolicy.fastPass(pcm.size)
        var first: Transcript? = null
        var firstMs: Long
        var why: String? = null
        try {
            first = engine.transcribe(pcm, language, prompt, fast)
            firstMs = first.millis
            when {
                DecodePolicy.hitTokenCap(first.lastPassTokens, fast.maxTokens) -> why = "token_cap"
                Plausibility.looksRepetitive(first.text) -> why = "repetition"
                Plausibility.needsFullWindow(first.text, speechS, fast.audioCtx < DecodePolicy.FULL_AUDIO_CTX) ->
                    why = "implausible"
            }
        } catch (e: WhisperBudgetException) {
            if (job.cancelled) return null
            firstMs = e.millis
            why = "budget"
        } catch (e: Exception) {
            if (job.cancelled) return null
            Log.e(TAG, "transcription failed", e)
            return Outcome.Failed(modelMissing = false, detail = e.message ?: e.toString())
        }
        if (job.cancelled) return null

        var result = first
        var retryMs = 0L
        // A fast pass on the full window (long recordings) has nothing wider to retry with.
        if (why != null && fast.audioCtx >= DecodePolicy.FULL_AUDIO_CTX && first != null) why = null
        if (why != null) {
            try {
                val retry = engine.transcribe(pcm, language, prompt, DecodePolicy.fallbackPass(pcm.size))
                retryMs = retry.millis
                if (retry.text.isNotBlank() || result == null) result = retry
            } catch (e: Exception) {
                if (job.cancelled) return null
                Log.e(TAG, "retry transcription failed", e)
                if (result == null) return Outcome.Failed(modelMissing = false, detail = e.message ?: e.toString())
            }
            if (job.cancelled) return null
        }
        result!!
        val total = SystemClock.elapsedRealtime() - start
        Log.i(
            TAG,
            ("DICTATION #%d audio_s=%.2f speech_s=%.2f lang=%s detected=%s audio_ctx=%d trimmed_ms=%d tokens=%d/%d " +
                "fallback=%s retry_ctx=%d retry_ms=%d total_ms=%d words=%d/%d").format(
                job.id, audioS, speechS, language, result.language, fast.audioCtx, firstMs,
                first?.lastPassTokens ?: -1, fast.maxTokens, why ?: "no",
                if (why != null) DecodePolicy.fallbackAudioCtx(pcm.size) else 0, retryMs, total,
                first?.let { Plausibility.wordCount(it.text) } ?: -1, Plausibility.wordCount(result.text),
            ),
        )
        return if (result.text.isBlank() || Plausibility.isNonSpeech(result.text)) Outcome.NoSpeech
        else Outcome.Text(result.text, result.language, total, why != null)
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
                instance ?: Transcriber(context.applicationContext.assets).also {
                    context.applicationContext.registerComponentCallbacks(it.memoryCallbacks)
                    instance = it
                }
            }
    }
}
