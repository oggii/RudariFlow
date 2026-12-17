package com.rudariflow.voice.text

/**
 * German or English, from a transcript's most common words. The speech model
 * detects the language but does not report it; the app needs it for German or
 * English weekday names in replacements and, later, for the correction prompt.
 */
object LanguageGuess {
    private val GERMAN = setOf(
        "der", "die", "das", "und", "ich", "nicht", "ist", "ein", "eine", "zu", "mit", "auf", "für", "dass",
        "sie", "wir", "du", "es", "den", "dem", "im", "noch", "auch", "bitte", "danke", "heute", "morgen",
        "wie", "was", "kann", "kannst", "um", "von", "aber", "oder", "dir", "mir",
    )
    private val ENGLISH = setOf(
        "the", "and", "is", "to", "of", "you", "that", "it", "for", "with", "on", "this", "have", "are",
        "not", "be", "we", "can", "please", "thanks", "will", "what", "your", "me", "but", "or", "at", "let",
    )
    private val SPLIT = Regex("[^\\p{L}']+")

    /** True for German, and when nothing points either way (the user's main language). */
    fun isGerman(text: String): Boolean {
        var german = text.count { it in "äöüÄÖÜß" } * 2
        var english = 0
        for (word in text.lowercase().split(SPLIT)) {
            if (word in GERMAN) german++
            if (word in ENGLISH) english++
        }
        return german >= english
    }
}
