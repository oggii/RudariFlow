package com.rudariflow.voice.text

/**
 * The user's dictionary: names, brands and jargon. On the PC the dictionary is
 * the comma-separated `customPrompt` setting, parsed by `dictionary::terms`
 * and passed to Whisper as the initial prompt (`params.set_initial_prompt`,
 * trimmed, skipped when empty; screen-context terms are PC-only). There is no
 * length limit on the PC; whisper.cpp itself keeps the end of a prompt that is
 * too long. Same here.
 *
 * [applySpelling] is the PC's `dictionary::apply_spelling`.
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

    private class Match(val start: Int, val end: Int, val tokens: Int, val exact: Boolean, val term: Int)

    /**
     * Writes dictionary entries the way they are stored wherever [text] has
     * them in another form: other case, spaces, hyphens or apostrophes, ß/ss,
     * or, for longer entries, a letter or two off. Word forms that only add or
     * drop an ending ("Heinrichs" for "Heinrich") are left alone.
     */
    fun applySpelling(text: String, terms: List<String>): String {
        // Words with their spans, punctuation around them excluded.
        val words = ArrayList<IntArray>()
        var pos = 0
        for (token in text.split(WS)) {
            if (token.isEmpty()) continue
            val start = text.indexOf(token, pos)
            pos = start + token.length
            val lead = token.indexOfFirst { it.isLetterOrDigit() }
            if (lead < 0) continue
            words.add(intArrayOf(start + lead, start + token.indexOfLast { it.isLetterOrDigit() } + 1))
        }
        val found = ArrayList<Match>()
        terms.forEachIndexed { index, term ->
            val folded = fold(term)
            if (folded.isEmpty()) return@forEachIndexed
            val termWords = term.split(WS).count { it.isNotEmpty() }.coerceAtLeast(1)
            val typos = allowedTypos(folded.length)
            for (len in (termWords - 1).coerceAtLeast(1)..termWords + 1) {
                for (first in 0..words.size - len) {
                    val start = words[first][0]
                    val end = words[first + len - 1][1]
                    val span = fold(text.substring(start, end))
                    val exact = span == folded
                    val near = !exact && typos > 0 && !span.startsWith(folded) && !folded.startsWith(span) &&
                        levenshtein(span, folded) <= typos
                    if (exact || near) found.add(Match(start, end, len, exact, index))
                }
            }
        }
        // Leftmost first; at the same place prefer exact, then longer matches.
        found.sortWith(compareBy<Match> { it.start }.thenByDescending { it.exact }.thenByDescending { it.tokens })
        val out = StringBuilder(text.length)
        var cursor = 0
        for (m in found) {
            if (m.start < cursor) continue
            out.append(text, cursor, m.start).append(terms[m.term])
            cursor = m.end
        }
        return out.append(text, cursor, text.length).toString()
    }

    /** Lower case, accents and ß folded, everything but letters and digits dropped. */
    private fun fold(s: String): String {
        val out = StringBuilder(s.length)
        for (c in s.lowercase()) {
            when (c) {
                'ß' -> out.append("ss")
                'ä', 'à', 'á', 'â', 'ã', 'å' -> out.append('a')
                'ö', 'ò', 'ó', 'ô', 'õ' -> out.append('o')
                'ü', 'ù', 'ú', 'û' -> out.append('u')
                'é', 'è', 'ê', 'ë' -> out.append('e')
                'í', 'ì', 'î', 'ï' -> out.append('i')
                'ç' -> out.append('c')
                'ñ' -> out.append('n')
                else -> if (c.isLetterOrDigit()) out.append(c)
            }
        }
        return out.toString()
    }

    /** Letters that may differ: none for short entries, one from 8 folded characters, two from 12. */
    private fun allowedTypos(foldedLength: Int): Int = when {
        foldedLength < 8 -> 0
        foldedLength < 12 -> 1
        else -> 2
    }

    private fun levenshtein(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        for (i in a.indices) {
            val cur = IntArray(b.length + 1)
            cur[0] = i + 1
            for (j in b.indices) {
                val cost = if (a[i] != b[j]) 1 else 0
                cur[j + 1] = minOf(prev[j] + cost, prev[j + 1] + 1, cur[j] + 1)
            }
            prev = cur
        }
        return prev[b.length]
    }
}
