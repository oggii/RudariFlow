package com.rudariflow.voice.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TextInserterTest {
    private fun p(before: String, text: String) = TextInserter.prepare(before, text)

    @Test
    fun emptyFieldNoSpaceAndCapital() {
        assertEquals("Hallo Welt.", p("", " hallo Welt."))
        assertEquals("Hello world.", p("", " hello world."))
        assertEquals("Hallo", p("  \n ", "hallo"))
    }

    @Test
    fun trimsWhisperSpaces() {
        assertEquals("", p("abc", "   "))
        assertEquals(" und dann", p("Das ist gut", " und dann "))
    }

    @Test
    fun midSentenceKeepsWhispersCasingAndAddsSpace() {
        assertEquals(" Haus und Garten", p("Das ist ein", " Haus und Garten"))
        assertEquals(" and then we left", p("We arrived", " and then we left"))
        assertEquals(" Hund", p("Der", "Hund"))
    }

    @Test
    fun noSecondSpaceAfterWhitespace() {
        assertEquals("und dann", p("Das ist gut ", " und dann"))
        assertEquals("und dann", p("Das ist gut\t", "und dann"))
    }

    @Test
    fun capitalAfterSentenceEnd() {
        assertEquals(" Danke dir.", p("Hallo Anna.", "danke dir."))
        assertEquals("Danke dir.", p("Hallo Anna. ", "danke dir."))
        assertEquals(" Really?", p("Is it you?", "really?"))
        assertEquals("Wow!", p("Look!  ", "wow!"))
        assertEquals(" Then", p("He said \"go.\"", "then"))
        assertEquals(" Dann", p("(Das war's.)", "dann"))
        assertEquals("Und so", p("Fertig… ", "und so"))
    }

    @Test
    fun capitalAfterNewline() {
        assertEquals("Neue Zeile", p("Erste Zeile\n", "neue Zeile"))
        assertEquals("Neue Zeile", p("Erste Zeile,\n  ", "neue Zeile"))
    }

    @Test
    fun noCapitalAfterCommaOrWord() {
        assertEquals(" ja", p("Also,", "ja"))
        assertEquals(" ja", p("Also", "ja"))
    }

    @Test
    fun noSpaceAfterOpeningBracketOrQuote() {
        assertEquals("Haus)", p("Das (", "Haus)"))
        assertEquals("Haus", p("Er sagte „", "Haus"))
        assertEquals("go", p("He said \"", "go"))
        assertEquals("Go", p("\"", "go"))
        assertEquals("fine", p("it is “", "fine"))
        // A closing straight quote after a word is not an opening one.
        assertEquals(" ja", p("Er sagte \"nein\"", "ja"))
    }

    @Test
    fun capitalInsideOpeningQuote() {
        assertEquals("\"Hallo\" sagte er.", p("", "\"hallo\" sagte er."))
        assertEquals("Hallo", p("Fertig. „", "hallo"))
    }

    @Test
    fun punctuationAttachesToTheWordBefore() {
        assertEquals(", sagte er", p("Hallo", ", sagte er"))
        assertEquals(".", p("Hallo", "."))
    }

    @Test
    fun umlautAndEszettCapitals() {
        assertEquals("Über uns", p("", "über uns"))
        assertEquals("Öl", p("Fertig.\n", "öl"))
    }

    @Test
    fun digitsAreNotChanged() {
        assertEquals("3 Uhr", p("", "3 Uhr"))
    }

    @Test
    fun lastDictationDeletesWholeWhileCursorStillBehindIt() {
        val last = LastDictation()
        assertNull(last.deleteCount("abc"))
        val committed = p("Hallo Anna.", "danke dir")
        assertEquals(" Danke dir", committed)
        last.record(committed, "Hallo Anna. Danke dir")
        assertEquals(10, last.deleteCount("Hallo Anna. Danke dir"))
        // Only the visible tail of the field is known:
        assertEquals(10, last.deleteCount(" Danke dir"))
        // The user typed more or moved the cursor: no whole delete.
        assertNull(last.deleteCount("Hallo Anna. Danke dir!"))
        assertNull(last.deleteCount("Hallo Anna."))
        assertEquals("Hallo Anna. Danke dir", last.textBeforeAfterCommit())
        last.clear()
        assertNull(last.deleteCount("Hallo Anna. Danke dir"))
    }

    @Test
    fun lastDictationCountsUtf16Units() {
        val last = LastDictation()
        last.record(" ok 😀", "x ok 😀")
        assertEquals(6, last.deleteCount("x ok 😀"))
    }
}
