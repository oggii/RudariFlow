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
    /** Decoder passes: 1, plus one per temperature fallback. */
    val passes: Int = 1,
    /** Tokens sampled over all passes. */
    val tokens: Int = 0,
    /** Tokens of the pass that produced [text]. */
    val lastPassTokens: Int = 0,
)

/** How one transcription decodes. */
data class DecodeOptions(
    /** Encoder context (1500 = the full 30 s window). */
    val audioCtx: Int,
    /** Tokens per 30 s window; 0 = whisper's own limit (about 220). */
    val maxTokens: Int = 0,
    /** Whisper's temperature fallback step; 0 = a single greedy pass. */
    val temperatureInc: Float = WHISPER_TEMPERATURE_INC,
    /** Stop after this many ms with [WhisperBudgetException]; 0 = no limit. */
    val budgetMs: Int = 0,
) {
    companion object {
        /** whisper.cpp's default: rerun at 0.2, 0.4 … 1.0 when a pass fails its thresholds. */
        const val WHISPER_TEMPERATURE_INC = 0.2f
    }
}

open class WhisperException(message: String) : Exception(message)

/** The transcription ran past its [DecodeOptions.budgetMs] and was stopped. */
class WhisperBudgetException(val millis: Long, val tokens: Int) :
    WhisperException("Time budget used up after $millis ms ($tokens tokens)")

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
     * the 30 s window as the audio needs (see [DecodePolicy.audioCtxFor]).
     * Whisper's stock decoding otherwise (temperature fallback, no token cap).
     */
    fun transcribe(
        pcm16k: FloatArray,
        language: String,
        prompt: String = "",
        threads: Int = DEFAULT_THREADS,
        trimContext: Boolean = true,
    ): Transcript = transcribe(
        pcm16k, language, prompt,
        DecodeOptions(if (trimContext) DecodePolicy.audioCtxFor(pcm16k.size) else FULL_AUDIO_CTX),
        threads,
    )

    /** Like the above with explicit [options]; throws [WhisperBudgetException] when the budget runs out. */
    fun transcribe(
        pcm16k: FloatArray,
        language: String,
        prompt: String,
        options: DecodeOptions,
        threads: Int = DEFAULT_THREADS,
    ): Transcript = onWorker {
        val h = handle
        if (h == 0L) throw WhisperException("No model loaded")
        val start = SystemClock.elapsedRealtime()
        val text = WhisperNative.nativeTranscribe(
            h, pcm16k, language, prompt, threads,
            options.audioCtx, options.maxTokens, options.temperatureInc, options.budgetMs,
        )
        val millis = SystemClock.elapsedRealtime() - start
        val stats = WhisperNative.nativeLastStats(h)
        if (text == null) {
            if (stats[3] != 0) throw WhisperBudgetException(millis, stats[1])
            throw WhisperException("Transcription failed")
        }
        Transcript(
            text = text.trim(),
            language = WhisperNative.nativeLastLanguage(h),
            millis = millis,
            audioCtx = options.audioCtx,
            passes = stats[0],
            tokens = stats[1],
            lastPassTokens = stats[2],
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
        const val FULL_AUDIO_CTX = DecodePolicy.FULL_AUDIO_CTX

        val systemInfo: String get() = WhisperNative.nativeSystemInfo()
    }
}
