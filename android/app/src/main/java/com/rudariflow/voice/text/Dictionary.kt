package com.rudariflow.voice.text

/**
 * The user's dictionary: names, brands and jargon. On the PC the dictionary is
 * the comma-separated `customPrompt` setting, parsed by `dictionary::terms`
 * and passed to Whisper as the initial prompt (`params.set_initial_prompt`,
 * trimmed, skipped when empty; screen-context terms are PC-only). There is no
 * length limit on the PC; whisper.cpp itself keeps the end of a prompt that is
 * too long. Same here.
 *
 * Not ported: apply_spelling (the PC's post-fix of the transcript), as the
 * task only asks for the prompt.
 */
object Dictionary {
    private val WS = Regex("\\s+")

    /**
     * Entries as the PC's `dictionary::terms` normalises them: commas or line
     * breaks separate, inner whitespace collapses, blanks and case-insensitive
     * duplicates are dropped, order is kept.
     */
    fun terms(words: List<String>): List<String> {
        val out = ArrayList<String>()
        for (word in words) {
            for (raw in word.split(',', '\n', '\r')) {
                val term = raw.split(WS).filter { it.isNotEmpty() }.joinToString(" ")
                if (term.isEmpty() || out.any { it.lowercase() == term.lowercase() }) continue
                out.add(term)
            }
        }
        return out
    }

    /** Whisper's initial prompt: the entries joined by ", "; empty when there are none. */
    fun prompt(words: List<String>): String = terms(words).joinToString(", ")
}
