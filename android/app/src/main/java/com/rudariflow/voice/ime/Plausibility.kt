package com.rudariflow.voice.ime

/** Checks of a transcript against the recording: silence is not transcribed, sound annotations are not inserted. */
object Plausibility {
    /** Less detected speech than this: the recording is not transcribed at all. */
    const val MIN_SPEECH_S = 0.2f

    private val WS = Regex("\\s+")

    fun wordCount(text: String): Int = text.split(WS).count { w -> w.any { it.isLetterOrDigit() } }

    /** True when there is so little sound that there is nothing to transcribe. */
    fun isSilence(speechSeconds: Float): Boolean = speechSeconds < MIN_SPEECH_S

    /**
     * True for sound annotations instead of words: the whole text in
     * brackets or asterisks ("[Music]", "(Applaus)", "*Musik*"), or no letters
     * or digits at all ("...").
     */
    fun isNonSpeech(text: String): Boolean {
        val t = text.trim().trimEnd('.', '!', '?')
        if (t.none { it.isLetterOrDigit() }) return true
        val pairs = listOf('[' to ']', '(' to ')', '*' to '*', '♪' to '♪')
        // One group spanning the whole text: "(Applaus) Hallo (Lachen)" is speech.
        return pairs.any { (open, close) ->
            t.length >= 2 && t.first() == open && t.indexOf(close, 1) == t.length - 1
        }
    }
}
