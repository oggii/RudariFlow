package com.rudariflow.voice.ime

import android.content.res.AssetManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.rudariflow.voice.audio.SpeechLevel
import com.rudariflow.voice.whisper.WhisperEngine
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Runs Whisper for the keyboard: loads the bundled model in the background,
 * transcribes one dictation at a time (trimmed encoder window first, the full
 * window when the result looks cut short) and frees the model on request.
 * Results arrive on the main thread.
 */
class Transcriber(private val assets: AssetManager) {
    sealed class Outcome {
        data class Text(
            val text: String,
            val language: String,
            /** Whisper time including a full-window retry, ms. */
            val millis: Long,
            val fallbackUsed: Boolean,
        ) : Outcome()

        /** Silence, noise, or only sound annotations: nothing to insert. */
        data object NoSpeech : Outcome()

        data class Failed(val modelMissing: Boolean, val detail: String) : Outcome()
    }

    enum class ModelState { NOT_LOADED, LOADING, LOADED, FAILED }

    private val engine = WhisperEngine()
    private val main = Handler(Looper.getMainLooper())

    /** Drives the blocking engine calls in order: load, transcribe, unload. */
    private val control: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "transcriber") }

    /** Bumped by [cancel]: a job of an older generation drops its result. */
    private val generation = AtomicInteger()

    @Volatile
    var modelState = ModelState.NOT_LOADED
        private set

    private var closed = false

    /** Loads the model in the background unless it is loaded or loading. */
    fun preload() {
        if (closed || modelState == ModelState.LOADED || modelState == ModelState.LOADING) return
        modelState = ModelState.LOADING
        control.execute { ensureLoaded() }
    }

    /**
     * Transcribes [pcm] (16 kHz mono) in [language] ("auto", "de", "en") with
     * the dictionary [prompt]. [onStarted] runs (main thread) when Whisper
     * starts, i.e. after a pending model load; [onDone] gets the outcome unless
     * [cancel] was called in between.
     */
    fun transcribe(
        pcm: FloatArray,
        language: String,
        prompt: String,
        onStarted: () -> Unit,
        onDone: (Outcome) -> Unit,
    ) {
        if (closed) return
        val gen = generation.get()
        control.execute {
            val outcome = run(pcm, language, prompt, gen) { post(gen, onStarted) }
            if (outcome != null) post(gen) { onDone(outcome) }
        }
    }

    /** Drops the running/queued dictation (its result is not delivered). */
    fun cancel() {
        generation.incrementAndGet()
        engine.abort()
    }

    /** Frees the model (in the background, after queued work). */
    fun unload() {
        if (closed) return
        control.execute {
            if (engine.isLoaded) {
                engine.unload()
                Log.i(TAG, "model freed")
            }
            modelState = ModelState.NOT_LOADED
        }
    }

    fun close() {
        if (closed) return
        closed = true
        cancel()
        control.execute { engine.close() }
        control.shutdown()
    }

    private fun ensureLoaded(): String? {
        if (engine.isLoaded) {
            modelState = ModelState.LOADED
            return null
        }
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
    private fun run(pcm: FloatArray, language: String, prompt: String, gen: Int, started: () -> Unit): Outcome? {
        if (generation.get() != gen) return null
        val loadError = ensureLoaded()
        if (loadError != null) return Outcome.Failed(modelMissing = true, detail = loadError)
        if (generation.get() != gen) return null
        started()

        val audioS = pcm.size.toFloat() / SpeechLevel.SAMPLE_RATE
        val speechS = SpeechLevel.speechSeconds(pcm)
        if (Plausibility.isSilence(speechS)) {
            Log.i(TAG, "DICTATION audio_s=%.2f speech_s=%.2f skipped=silence".format(audioS, speechS))
            return Outcome.NoSpeech
        }
        val start = SystemClock.elapsedRealtime()
        return try {
            val first = engine.transcribe(pcm, language, prompt, WhisperEngine.DEFAULT_THREADS, trimContext = true)
            if (generation.get() != gen) return null
            val trimmed = first.audioCtx < WhisperEngine.FULL_AUDIO_CTX
            var result = first
            var fallback = false
            var fullMs = 0L
            if (Plausibility.needsFullWindow(first.text, speechS, trimmed)) {
                val full = engine.transcribe(pcm, language, prompt, WhisperEngine.DEFAULT_THREADS, trimContext = false)
                if (generation.get() != gen) return null
                fullMs = full.millis
                fallback = true
                if (full.text.isNotBlank()) result = full
            }
            val total = SystemClock.elapsedRealtime() - start
            Log.i(
                TAG,
                ("DICTATION audio_s=%.2f speech_s=%.2f lang=%s detected=%s audio_ctx=%d trimmed_ms=%d " +
                    "fallback=%s full_ms=%d total_ms=%d words=%d/%d").format(
                    audioS, speechS, language, result.language, first.audioCtx, first.millis,
                    fallback, fullMs, total, Plausibility.wordCount(first.text), Plausibility.wordCount(result.text),
                ),
            )
            if (result.text.isBlank() || Plausibility.isNonSpeech(result.text)) Outcome.NoSpeech
            else Outcome.Text(result.text, result.language, total, fallback)
        } catch (e: Exception) {
            if (generation.get() != gen) return null
            Log.e(TAG, "transcription failed", e)
            Outcome.Failed(modelMissing = false, detail = e.message ?: e.toString())
        }
    }

    private fun post(gen: Int, block: () -> Unit) {
        main.post { if (generation.get() == gen && !closed) block() }
    }

    private companion object {
        const val TAG = "RFIme"
    }
}
