package com.rudariflow.voice.speech

/**
 * A speech-to-text model. All calls block and come from one thread (the
 * transcriber's control thread), never from the main thread.
 */
interface SpeechEngine {
    val isLoaded: Boolean

    /** Loads the model unless it is loaded; returns the load time in ms. */
    fun load(): Long

    /** Text for 16 kHz mono samples in [-1, 1], trimmed; empty when nothing was recognised. */
    fun transcribe(pcm16k: FloatArray): String

    /** Frees the model; [load] works again afterwards. */
    fun unload()
}

class SpeechException(message: String, cause: Throwable? = null) : Exception(message, cause)
