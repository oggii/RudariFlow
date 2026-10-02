package com.rudariflow.voice.text

import java.time.LocalDateTime
import java.util.regex.Pattern

/** A spoken phrase ([from], matched case-insensitively as whole words) that expands to [to]. */
data class Replacement(val from: String, val to: String)

/**
 * The local date and time a replacement's variables are filled with.
 * [weekday]: 0 = Sunday.
 */
data class Moment(
    val year: Int,
    val month: Int,
    val day: Int,
    val hour: Int,
    val minute: Int,
    val weekday: Int,
) {
    companion object {
        fun now(): Moment {
            val t = LocalDateTime.now()
            return Moment(t.year, t.monthValue, t.dayOfMonth, t.hour, t.minute, t.dayOfWeek.value % 7)
        }
    }
}

/**
 * Port of src-tauri/src/replacements.rs. A short spoken phrase expands into
 * longer text, e.g. "my email" -> "info@example.com".
 *
 * Not ported: the AI-cleanup `protect` / `restore` / `Protected` parts (no AI
 * on Android in v1).
 */
object Replacements {
    private val EDGE_PUNCTUATION = setOf('.', ',', '!', '?', ';', ':', '…', '。')
    private val WEEKDAYS_EN = listOf("Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday")
    private val WEEKDAYS_DE = listOf("Sonntag", "Montag", "Dienstag", "Mittwoch", "Donnerstag", "Freitag", "Samstag")
    private val WS = Regex("\\s+")

    /**
     * Fill {date} (24.09.2026), {time} (16:45), {weekday}, {year} and
     * {iso_date} (2026-09-24); other braces stay as they are. [german] picks
     * the weekday names.
     */
    fun fillVariables(text: String, at: Moment, german: Boolean): String {
        if (!text.contains('{')) return text
        val weekdays = if (german) WEEKDAYS_DE else WEEKDAYS_EN
        return text
            .replace("{date}", "%02d.%02d.%d".format(at.day, at.month, at.year))
            .replace("{time}", "%02d:%02d".format(at.hour, at.minute))
            .replace("{weekday}", weekdays[at.weekday.mod(7)])
            .replace("{year}", at.year.toString())
            .replace("{iso_date}", "%d-%02d-%02d".format(at.year, at.month, at.day))
    }

    /** The replacements with their variables filled for [now]. */
    fun withVariables(
        replacements: List<Replacement>,
        german: Boolean,
        now: Moment = Moment.now(),
    ): List<Replacement> {
        if (replacements.none { it.to.contains('{') }) return replacements
        return replacements.map { Replacement(it.from, fillVariables(it.to, now, german)) }
    }

    /**
     * Replace every spoken trigger in [text]. When the whole dictation is just
     * a trigger ("My email."), the result is the replacement alone, without the
     * punctuation Whisper added around it.
     */
    fun apply(text: String, replacements: List<Replacement>): String {
        val active = replacements.filter { it.from.isNotBlank() }
        if (active.isEmpty()) return text
        wholeMatch(text, active)?.let { return it.to }
        return replaceEach(text, active)
    }

    private fun wholeMatch(text: String, active: List<Replacement>): Replacement? {
        val bare = text.trim().trim { it.isWhitespace() || it in EDGE_PUNCTUATION }
        val n = normalize(bare)
        return active.firstOrNull { n == normalize(it.from) }
    }

    /** One pass over the text, longest trigger first, so inserted text is never matched again. */
    private fun replaceEach(text: String, active: List<Replacement>): String {
        // Stable sort, like Rust's sort_by_key: ties keep list order.
        val sorted = active.sortedByDescending { normalize(it.from).let { s -> s.codePointCount(0, s.length) } }
        val parts = sorted.mapNotNull { r -> triggerPattern(r.from)?.let { it to r } }
        if (parts.isEmpty()) return text
        val alternation = parts.joinToString("|") { "(${it.first})" }
        val re = try {
            Pattern.compile(
                alternation,
                Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE or Pattern.UNICODE_CHARACTER_CLASS,
            )
        } catch (e: Exception) {
            return text
        }
        val m = re.matcher(text)
        val out = StringBuilder()
        var last = 0
        while (m.find()) {
            out.append(text, last, m.start())
            val idx = (1..m.groupCount()).firstOrNull { m.group(it) != null }
            if (idx != null) out.append(parts[idx - 1].second.to) // literal: no $1 expansion
            last = m.end()
        }
        out.append(text, last, text.length)
        return out.toString()
    }

    private fun normalize(s: String) = s.split(WS).filter { it.isNotEmpty() }.joinToString(" ").lowercase()

    /**
     * Whole-word pattern for a trigger. Word boundaries are only required on
     * sides where the trigger starts or ends with a letter or digit, so a
     * trigger like "@home" still matches.
     */
    private fun triggerPattern(trigger: String): String? {
        val words = trigger.split(WS).filter { it.isNotEmpty() }
        if (words.isEmpty()) return null
        val first = words.first().first()
        val last = words.last().last()
        val body = words.joinToString("\\s+") { Pattern.quote(it) }
        return (if (first.isLetterOrDigit()) "\\b" else "") + body + (if (last.isLetterOrDigit()) "\\b" else "")
    }
}
