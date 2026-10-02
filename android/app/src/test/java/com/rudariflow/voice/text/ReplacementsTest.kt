package com.rudariflow.voice.text

import org.junit.Assert.assertEquals
import org.junit.Test

/** Ports of the unit tests in src-tauri/src/replacements.rs (minus protect/restore). */
class ReplacementsTest {
    private fun r(from: String, to: String) = Replacement(from, to)
    private fun apply(text: String, vararg list: Replacement) = Replacements.apply(text, list.toList())

    @Test
    fun variablesAreFilledWithTheMoment() {
        val at = Moment(2026, 9, 4, 9, 5, 4)
        assertEquals(
            "Basel, 04.09.2026 09:05 (Donnerstag, 2026-09-04, 2026) {unknown}",
            Replacements.fillVariables("Basel, {date} {time} ({weekday}, {iso_date}, {year}) {unknown}", at, true),
        )
        assertEquals("Thursday", Replacements.fillVariables("{weekday}", at, false))
        assertEquals("no variables", Replacements.fillVariables("no variables", at, true))
        // A snippet that is the whole dictation still pastes alone.
        val snippet = r("today's date", Replacements.fillVariables("{date}", at, true))
        assertEquals("04.09.2026", apply("Today's date.", snippet))
    }

    @Test
    fun withVariablesFillsOnlyTheTextAndSundayIsZero() {
        val sunday = Moment(2026, 10, 4, 18, 30, 0)
        val list = listOf(r("tag", "{weekday}, {time}"), r("plain", "x"))
        assertEquals(
            listOf(r("tag", "Sonntag, 18:30"), r("plain", "x")),
            Replacements.withVariables(list, true, sunday),
        )
        assertEquals("Saturday", Replacements.fillVariables("{weekday}", sunday.copy(weekday = 6), false))
        assertEquals("Samstag", Replacements.fillVariables("{weekday}", sunday.copy(weekday = 6), true))
    }

    @Test
    fun momentNowHasAValidWeekday() {
        val m = Moment.now()
        assertEquals(true, m.weekday in 0..6)
    }

    @Test
    fun replacesInlineAndKeepsPunctuation() {
        val e = r("my email", "info@0ggi.ch")
        assertEquals("Write to info@0ggi.ch, please.", apply("Write to my email, please.", e))
        assertEquals("info@0ggi.ch is below.", apply("My email is below.", e))
    }

    @Test
    fun wholeDictationTriggerReturnsReplacementOnly() {
        val s = r("my signature", "Best regards\noggi")
        assertEquals("Best regards\noggi", apply("My signature.", s))
        assertEquals("Best regards\noggi", apply("  my   signature!  ", s))
    }

    @Test
    fun matchesWholeWordsOnly() {
        assertEquals("The dog sat on the category.", apply("The cat sat on the category.", r("cat", "dog")))
    }

    @Test
    fun toleratesExtraWhitespaceInSpeech() {
        assertEquals(
            "Here is the https://zoom.us/j/1.",
            apply("Here is the zoom  link.", r("zoom link", "https://zoom.us/j/1")),
        )
    }

    @Test
    fun replacementTextIsLiteral() {
        assertEquals("The \$1 and \$2 today.", apply("The price today.", r("price", "\$1 and \$2")))
    }

    @Test
    fun insertedTextIsNotReplacedAgain() {
        assertEquals("The cost and xyz.", apply("The price and cost.", r("price", "cost"), r("cost", "xyz")))
    }

    @Test
    fun longerTriggerWins() {
        assertEquals(
            "Use c@d.ch now.",
            apply("Use my email address now.", r("my email", "a@b.ch"), r("my email address", "c@d.ch")),
        )
    }

    @Test
    fun emptyTriggersAreIgnored() {
        assertEquals("Hello.", apply("Hello.", r("  ", "x"), r("", "y")))
    }

    @Test
    fun triggerWithSymbolsAndUmlauts() {
        val list = arrayOf(r("@home", "Zuhause"), r("grüße", "Liebe Grüße, oggi"))
        assertEquals("Bin Zuhause.", apply("Bin @home.", *list))
        assertEquals("Viele Liebe Grüße, oggi.", apply("Viele Grüße.", *list))
    }

    @Test
    fun umlautWordBoundariesAndCase() {
        // Unicode-aware boundaries: "Grüßen" must not match "grüße"; upper case does.
        assertEquals("Grüßen.", apply("Grüßen.", r("grüße", "X")))
        assertEquals("Ein X.", apply("Ein GRÜßE.", r("grüße", "X")))
    }
}
