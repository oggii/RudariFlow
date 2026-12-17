package com.rudariflow.voice.cleanup

/**
 * A model that polishes dictated text. [load], [prepare], [polish] and
 * [unload] block and come from one thread (the polisher's); [cancel] may come
 * from any thread.
 */
interface CleanupEngine {
    val isLoaded: Boolean

    /** Loads the model unless it is loaded; returns the load time in ms. */
    fun load(): Long

    /** Reads the instructions for the next dictation ahead of it, so [polish] only reads the dictation. */
    fun prepare(dictionary: List<String>)

    /** The model's answer for [spoken]; [language] is "German", "English" or null. */
    fun polish(spoken: String, language: String?, dictionary: List<String>): String

    /** Stops a running [polish], which then throws or returns early. */
    fun cancel()

    fun unload()
}

class CleanupException(message: String, cause: Throwable? = null) : Exception(message, cause)
