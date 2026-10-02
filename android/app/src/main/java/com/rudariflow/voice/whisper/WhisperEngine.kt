package com.rudariflow.voice.whisper

import android.content.res.AssetManager
import android.os.SystemClock
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** Result of one transcription. */
data class Transcript(
    /** Whisper's text, trimmed. */
    val text: String,
    /** Language used: "de" or "en" (the detected one with "auto"). */
    val language: String,
    /** Wall time of the native call, ms. */
    val millis: Long,
    /** Encoder context used (1500 = the full 30 s window). */
    val audioCtx: Int,
)

class WhisperException(message: String) : Exception(message)

/**
 * The whisper.cpp model, loaded once and used from one worker thread: every
 * native call runs on that thread, so callers on any thread are serialised.
 * The blocking methods must not be called on the main thread.
 */
class WhisperEngine : AutoCloseable {
    private val worker: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "whisper").apply { priority = Thread.MAX_PRIORITY }
    }

    @Volatile
    private var handle = 0L

    @Volatile
    var modelPath: String? = null
        private set

    val isLoaded: Boolean get() = handle != 0L

    /** Loads [assetPath] (e.g. "models/ggml-small-q5_1.bin") unless it is loaded already; returns the load time in ms. */
    fun load(assets: AssetManager, assetPath: String): Long = onWorker {
        if (handle != 0L && modelPath == assetPath) return@onWorker 0L
        freeOnWorker()
        val start = SystemClock.elapsedRealtime()
        val h = WhisperNative.nativeLoad(assets, assetPath)
        if (h == 0L) throw WhisperException("Could not load $assetPath")
        handle = h
        modelPath = assetPath
        SystemClock.elapsedRealtime() - start
    }

    /**
     * Transcribes 16 kHz mono samples in [-1, 1]. [language]: "de", "en" or
     * "auto" (German or English only). [prompt]: whisper's initial prompt
     * (dictionary words), may be empty. [trimContext]: encode only as much of
     * the 30 s window as the audio needs (see [audioCtxFor]).
     */
    fun transcribe(
        pcm16k: FloatArray,
        language: String,
        prompt: String = "",
        threads: Int = DEFAULT_THREADS,
        trimContext: Boolean = true,
    ): Transcript = onWorker {
        val h = handle
        if (h == 0L) throw WhisperException("No model loaded")
        val audioCtx = if (trimContext) audioCtxFor(pcm16k.size) else FULL_AUDIO_CTX
        val start = SystemClock.elapsedRealtime()
        val text = WhisperNative.nativeTranscribe(h, pcm16k, language, prompt, threads, audioCtx)
            ?: throw WhisperException("Transcription failed")
        Transcript(
            text = text.trim(),
            language = WhisperNative.nativeLastLanguage(h),
            millis = SystemClock.elapsedRealtime() - start,
            audioCtx = audioCtx,
        )
    }

    /** Logs whisper's timing breakdown of the last transcription (tag RudariFlowWhisper). */
    fun logTimings() = onWorker { if (handle != 0L) WhisperNative.nativePrintTimings(handle) }

    /** Stops a running transcription early; it then fails with [WhisperException]. */
    fun abort() {
        val h = handle
        if (h != 0L) WhisperNative.nativeAbort(h)
    }

    /** Frees the model (the engine can load again afterwards). */
    fun unload() = onWorker { freeOnWorker() }

    override fun close() {
        try {
            unload()
        } finally {
            worker.shutdown()
        }
    }

    private fun freeOnWorker() {
        val h = handle
        handle = 0L
        modelPath = null
        if (h != 0L) WhisperNative.nativeFree(h)
    }

    private fun <T> onWorker(block: () -> T): T =
        try {
            worker.submit(Callable { block() }).get()
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }

    companion object {
        /** The two Cortex-X1 and two A76 cores of the Pixel 6 Pro's Tensor G1. */
        const val DEFAULT_THREADS = 4

        /** Encoder positions of the full 30 s window (50 per second). */
        const val FULL_AUDIO_CTX = 1500

        /** Extra encoder positions after the end of the audio (about 1.3 s). */
        const val AUDIO_CTX_PAD = 64

        /**
         * Encoder context for [samples] at 16 kHz: the audio plus [AUDIO_CTX_PAD],
         * rounded up to a multiple of 64; the full window from about 28 s on (the
         * decoder skips the rest of the window, so it must cover all the audio).
         */
        fun audioCtxFor(samples: Int): Int {
            val positions = (samples + 319) / 320 + AUDIO_CTX_PAD
            val rounded = (positions + 63) / 64 * 64
            return if (rounded >= FULL_AUDIO_CTX) FULL_AUDIO_CTX else rounded
        }

        val systemInfo: String get() = WhisperNative.nativeSystemInfo()
    }
}
