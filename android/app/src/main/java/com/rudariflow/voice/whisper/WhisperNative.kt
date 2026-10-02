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
     * (0 = the full 30 s window). Null on failure or abort.
     */
    @JvmStatic external fun nativeTranscribe(
        handle: Long,
        pcm16k: FloatArray,
        lang: String,
        prompt: String,
        threads: Int,
        audioCtx: Int,
    ): String?

    /** Language code the last transcription used ("de" or "en"). */
    @JvmStatic external fun nativeLastLanguage(handle: Long): String

    /** Logs whisper's timing breakdown of the last transcription to logcat. */
    @JvmStatic external fun nativePrintTimings(handle: Long)

    /** Makes a running [nativeTranscribe] stop early (callable from any thread). */
    @JvmStatic external fun nativeAbort(handle: Long)

    @JvmStatic external fun nativeFree(handle: Long)
}
