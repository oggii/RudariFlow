package com.rudariflow.voice.cleanup

import kotlin.math.min

/** Whether a dictation gets the AI correction, and how long that may take. */
object CleanupPolicy {
    enum class Skip { OFF, NO_MODEL, POWER_SAVE, SHORT }

    /** Dictations with fewer words go in as spoken: the speech model already punctuates and capitalises. */
    const val MIN_WORDS = 4

    /** Why this dictation is not polished, or null when it is. */
    fun skip(aiOn: Boolean, modelReady: Boolean, powerSave: Boolean, words: Int): Skip? = when {
        !aiOn -> Skip.OFF
        !modelReady -> Skip.NO_MODEL
        powerSave -> Skip.POWER_SAVE
        words < MIN_WORDS -> Skip.SHORT
        else -> null
    }

    /** The PC app's limit on the CPU: 5 s plus 150 ms per word, at most 20 s. */
    fun timeoutMs(words: Int): Long = min(5_000L + 150L * words, 20_000L)
}
