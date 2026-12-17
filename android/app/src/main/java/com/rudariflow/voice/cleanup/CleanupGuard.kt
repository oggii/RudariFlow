package com.rudariflow.voice.cleanup

import com.rudariflow.voice.text.LanguageGuess

/**
 * Checks the model's answer before it replaces the draft: the PC app's
 * `guard` (src-tauri/src/ai_cleanup.rs) without its replacement placeholders.
 */
object CleanupGuard {
    sealed class Result {
        data class Ok(val text: String) : Result()
        data class Rejected(val reason: String) : Result()
    }

    private val QUOTES = listOf('"' to '"', '“' to '”', '„' to '“', '«' to '»', '\'' to '\'')
    private val WS = Regex("\\s+")

    fun check(input: String, output: String): Result {
        var out = stripThink(output).trim()
        out = out.removePrefix("<dictation>").trim().removeSuffix("</dictation>").trim()
        val raw = input.trim()
        for ((open, close) in QUOTES) {
            if (out.length >= 2 && out.first() == open && out.last() == close && raw.firstOrNull() != open) {
                out = out.substring(1, out.length - 1).trim()
                break
            }
        }
        return when {
            out.isEmpty() -> Result.Rejected("empty answer")
            out.length > raw.length * 2.5f + 80f -> Result.Rejected("answer much longer than the dictation")
            raw.split(WS).count { it.isNotEmpty() } > 20 && out.length < raw.length * 0.3f ->
                Result.Rejected("answer much shorter than the dictation")
            LanguageGuess.changed(raw, out) -> Result.Rejected("the answer is in another language than the dictation")
            else -> Result.Ok(out)
        }
    }

    /** Removes `<think>…</think>` blocks; an unclosed block is dropped to the end. */
    private fun stripThink(s: String): String {
        var out = s
        while (true) {
            val start = out.indexOf("<think>")
            if (start < 0) return out
            val end = out.indexOf("</think>", start)
            out = if (end < 0) out.substring(0, start) else out.removeRange(start, end + "</think>".length)
        }
    }
}
