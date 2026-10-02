package com.rudariflow.voice.ime

/**
 * Checks of a Whisper result against the recording. The trimmed encoder
 * window (WhisperEngine's trimContext) is fast but can make Whisper give up
 * on longer or noisy audio ("Thank you." for ten seconds of speech); such a
 * result is redone with the full 30 s window.
 */
object Plausibility {
    /** Normal speech is 2–3 words per second; well below this the result is cut short. */
    const val MIN_WORDS_PER_SECOND = 0.8f

    /** The words-per-second rule needs this much detected speech (short clips vary too much). */
    const val MIN_SPEECH_FOR_RATE_S = 2.5f

    /** An empty result is suspicious from this much detected speech on. */
    const val MIN_SPEECH_FOR_EMPTY_S = 0.5f

    /** Less detected speech than this: the recording is not transcribed at all. */
    const val MIN_SPEECH_S = 0.2f

    private val WS = Regex("\\s+")

    fun wordCount(text: String): Int = text.split(WS).count { w -> w.any { it.isLetterOrDigit() } }

    /** True when there is so little sound that Whisper would only hallucinate. */
    fun isSilence(speechSeconds: Float): Boolean = speechSeconds < MIN_SPEECH_S

    /**
     * True when a result from the trimmed window ([trimmed]; false = it was
     * the full window already, so a retry can't help) looks cut short for
     * [speechSeconds] of detected speech and should be redone with the full window.
     */
    fun needsFullWindow(text: String, speechSeconds: Float, trimmed: Boolean): Boolean {
        if (!trimmed) return false
        val words = if (isNonSpeech(text)) 0 else wordCount(text)
        if (words == 0) return speechSeconds >= MIN_SPEECH_FOR_EMPTY_S
        if (speechSeconds < MIN_SPEECH_FOR_RATE_S) return false
        return words < MIN_WORDS_PER_SECOND * speechSeconds
    }

    /**
     * True when the text repeats itself back to back the way Whisper's decoder
     * loops ("Hallo Anna Hallo Anna Hallo Anna", "Hi Mark! Hi Mark!"): a phrase
     * of 2+ words said twice in a row, or one word 4+ times. Punctuation and
     * case are ignored. "nein nein nein" or "bye bye" stay speech.
     */
    fun looksRepetitive(text: String): Boolean {
        val words = text.lowercase().split(WS)
            .map { w -> w.filter { it.isLetterOrDigit() } }
            .filter { it.isNotEmpty() }
        val n = words.size
        for (len in 1..n / 2) {
            val needed = if (len == 1) 4 else 2
            for (start in 0..n - len * needed) {
                var reps = 1
                while (start + (reps + 1) * len <= n &&
                    (0 until len).all { words[start + reps * len + it] == words[start + it] }
                ) reps++
                if (reps >= needed) return true
            }
        }
        return false
    }

    /**
     * True for Whisper's sound annotations instead of words: the whole text in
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
