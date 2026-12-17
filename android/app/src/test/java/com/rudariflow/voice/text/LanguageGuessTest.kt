package com.rudariflow.voice.text

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LanguageGuessTest {
    @Test
    fun germanSentences() {
        assertTrue(LanguageGuess.isGerman("Hallo Anna, ich komme heute etwas später nach Hause."))
        assertTrue(LanguageGuess.isGerman("Kannst du bitte die Kinder abholen?"))
        assertTrue(LanguageGuess.isGerman("Danke dir!"))
    }

    @Test
    fun englishSentences() {
        assertFalse(LanguageGuess.isGerman("Hi Mark, thanks for sending the report this morning."))
        assertFalse(LanguageGuess.isGerman("Let me know what works for you."))
        assertFalse(LanguageGuess.isGerman("The numbers look fine."))
    }

    @Test
    fun umlautsCountAsGerman() {
        assertTrue(LanguageGuess.isGerman("Grüsse aus Zürich"))
    }

    @Test
    fun withoutAnyHintItIsGerman() {
        assertTrue(LanguageGuess.isGerman("Hi Mark."))
        assertTrue(LanguageGuess.isGerman(""))
    }

    @Test
    fun aTranslationCountsAsChanged() {
        val de = "Kannst du bitte die Kinder abholen und mir danach schreiben?"
        val en = "Can you please pick up the children and write to me after that?"
        assertTrue(LanguageGuess.changed(de, en))
        assertTrue(LanguageGuess.changed(en, de))
        assertFalse(LanguageGuess.changed(de, "Kannst du bitte die Kinder abholen? Schreib mir danach."))
        // Too little to tell: not a change.
        assertFalse(LanguageGuess.changed("Okay.", "OK."))
    }
}
