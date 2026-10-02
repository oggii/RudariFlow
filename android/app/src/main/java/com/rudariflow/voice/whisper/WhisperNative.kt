package com.rudariflow.voice.whisper

import android.content.res.AssetManager

/** JNI functions of libwhisper_jni.so (src/main/cpp/whisper_jni.cpp). Use through [WhisperEngine]. */
internal object WhisperNative {
    init {
        System.loadLibrary("whisper_jni")
    }

    @JvmStatic external fun nativeSystemInfo(): String

    /** Loads a ggml model from an APK asset; 0 on failure. */
    @JvmStatic external fun nativeLoad(assets: AssetManager, assetPath: String): Long

    /**
     * Transcribes 16 kHz mono samples. [lang] is "de", "en" or "auto" (German or
     * English, whichever whisper finds more likely). [audioCtx]: encoder context
     * (0 = the full 30 s window). [maxTokens]: tokens per 30 s window (0 =
     * whisper's limit). [temperatureInc]: temperature fallback step (0 = one
     * greedy pass). [budgetMs]: stop after this long (0 = no limit). Null on
     * failure, abort or a used-up budget (see [nativeLastStats]).
     */
    @JvmStatic external fun nativeTranscribe(
        handle: Long,
        pcm16k: FloatArray,
        lang: String,
        prompt: String,
        threads: Int,
        audioCtx: Int,
        maxTokens: Int,
        temperatureInc: Float,
        budgetMs: Int,
    ): String?

    /** Of the last transcription: [decoder passes, tokens of all passes, tokens of the last pass, timed out 0/1]. */
    @JvmStatic external fun nativeLastStats(handle: Long): IntArray

    /** Language code the last transcription used ("de" or "en"). */
    @JvmStatic external fun nativeLastLanguage(handle: Long): String

    /** Logs whisper's timing breakdown of the last transcription to logcat. */
    @JvmStatic external fun nativePrintTimings(handle: Long)

    /** Makes a running [nativeTranscribe] stop early (callable from any thread). */
    @JvmStatic external fun nativeAbort(handle: Long)

    @JvmStatic external fun nativeFree(handle: Long)
}
