package com.rudariflow.voice.text

/** Decides how a dictation is joined to the text already in the field. */
object TextInserter {
    private const val OPENING = "([{<„“‘‚«‹¿¡"
    private const val CLOSING_QUOTES = "”’»›\"'"
    private const val CLOSING_BRACKETS = ")]}>"
    private const val SENTENCE_END = ".!?…"

    // A dictation that starts with one of these attaches to the word before it.
    private const val ATTACHING = ".,;:!?…)]}”’»›"

    /**
     * [before] is the text before the cursor, [text] Whisper's output. Returns
     * the string to commit (empty when there is nothing to insert).
     */
    fun prepare(before: String, text: String): String {
        var t = text.trim()
        if (t.isEmpty()) return ""
        if (needsCapital(before)) t = capitalize(t)
        return if (needsSpace(before, t)) " $t" else t
    }

    private fun needsSpace(before: String, text: String): Boolean {
        if (before.isEmpty() || before.last().isWhitespace()) return false
        if (endsWithOpening(before)) return false
        return text.first() !in ATTACHING
    }

    private fun endsWithOpening(before: String): Boolean {
        val last = before.last()
        if (last in OPENING) return true
        if (last == '"' || last == '\'') {
            // Straight quotes: opening at the start or after whitespace / an opening bracket.
            if (before.length == 1) return true
            val prev = before[before.length - 2]
            return prev.isWhitespace() || prev in "([{<"
        }
        return false
    }

    private fun needsCapital(before: String): Boolean {
        val trimmed = before.trimEnd()
        if (trimmed.isEmpty()) return true
        // A line break starts anew, even after a sentence without punctuation.
        if (before.substring(trimmed.length).contains('\n')) return true
        var end = trimmed.length
        // Quotes and brackets (closing or opening) after a sentence end don't matter.
        while (end > 0 && (trimmed[end - 1] in CLOSING_QUOTES || trimmed[end - 1] in CLOSING_BRACKETS ||
                trimmed[end - 1] in OPENING ||
                trimmed[end - 1].isWhitespace())) end--
        // Nothing but quotes/brackets so far: start of the field.
        return end == 0 || trimmed[end - 1] in SENTENCE_END
    }

    private fun capitalize(text: String): String {
        var i = 0
        while (i < text.length && (text[i] in OPENING || text[i] == '"' || text[i] == '\'')) i++
        if (i >= text.length || !text[i].isLetter()) return text
        return text.substring(0, i) + text[i].uppercaseChar() + text.substring(i + 1)
    }
}

/**
 * Remembers the last committed dictation so the panel's backspace can delete
 * it as a whole while the cursor is still right behind it.
 */
class LastDictation {
    private var committed: String = ""
    private var beforeAfterCommit: String = ""

    /** Call right after committing: the exact string and the text before the cursor then. */
    fun record(committed: String, textBeforeCursorAfterCommit: String) {
        this.committed = committed
        this.beforeAfterCommit = textBeforeCursorAfterCommit
    }

    fun clear() {
        committed = ""
        beforeAfterCommit = ""
    }

    /** Length of the last dictation (0 when there is none): how much text [deleteCount] needs to see. */
    val length: Int get() = committed.length

    /** The text before the cursor right after the commit. */
    fun textBeforeAfterCommit(): String = beforeAfterCommit

    /**
     * How many UTF-16 units to delete before the cursor to remove the whole
     * last dictation, or null when there is none or the user has moved on
     * (the text before the cursor no longer ends with it).
     */
    fun deleteCount(currentBefore: String): Int? =
        if (committed.isNotEmpty() && currentBefore.endsWith(committed)) committed.length else null
}
