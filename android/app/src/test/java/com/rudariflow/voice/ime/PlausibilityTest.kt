package com.rudariflow.voice.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlausibilityTest {
    private val fullSentence = "Hi Mark, thanks for sending the report this morning. The numbers look fine, " +
        "but could we move our call to Thursday afternoon? Let me know what works for you."

    @Test
    fun countsWordsNotPunctuation() {
        assertEquals(3, Plausibility.wordCount("Hallo, wie geht's?"))
        assertEquals(2, Plausibility.wordCount("  Thank   you.  "))
        assertEquals(0, Plausibility.wordCount(" ... — "))
        assertEquals(0, Plausibility.wordCount(""))
        assertEquals(3, Plausibility.wordCount("Um 16:45 Uhr"))
    }

    @Test
    fun cutShortResultOfLongSpeechIsRetried() {
        // Task 1's base-q8_0 on noisy English: "Thank you." for about 10 s of speech.
        assertTrue(Plausibility.needsFullWindow("Thank you.", 10f, trimmed = true))
        assertTrue(Plausibility.needsFullWindow("Thank you so much.", 10f, trimmed = true))
    }

    @Test
    fun normalResultIsKept() {
        assertFalse(Plausibility.needsFullWindow(fullSentence, 10f, trimmed = true))
        // 0.8 words per second is the limit: 8 words in 10 s pass, 7 don't.
        assertFalse(Plausibility.needsFullWindow("one two three four five six seven eight", 10f, trimmed = true))
        assertTrue(Plausibility.needsFullWindow("one two three four five six seven", 10f, trimmed = true))
    }

    @Test
    fun shortSpeechIsNotJudgedByRate() {
        // One long German word for two seconds is fine.
        assertFalse(Plausibility.needsFullWindow("Donaudampfschifffahrtsgesellschaft.", 2f, trimmed = true))
        assertFalse(Plausibility.needsFullWindow("Ja.", 1f, trimmed = true))
    }

    @Test
    fun emptyResultWithSpeechIsRetried() {
        assertTrue(Plausibility.needsFullWindow("", 1.5f, trimmed = true))
        assertTrue(Plausibility.needsFullWindow("[Music]", 3f, trimmed = true))
        assertFalse(Plausibility.needsFullWindow("", 0.3f, trimmed = true))
    }

    @Test
    fun fullWindowResultIsNeverRetried() {
        assertFalse(Plausibility.needsFullWindow("Thank you.", 29f, trimmed = false))
        assertFalse(Plausibility.needsFullWindow("", 5f, trimmed = false))
    }

    @Test
    fun silenceIsNotTranscribed() {
        assertTrue(Plausibility.isSilence(0f))
        assertTrue(Plausibility.isSilence(0.1f))
        assertFalse(Plausibility.isSilence(0.5f))
    }

    @Test
    fun soundAnnotationsAreNotSpeech() {
        assertTrue(Plausibility.isNonSpeech("[Music]"))
        assertTrue(Plausibility.isNonSpeech("(Applaus)"))
        assertTrue(Plausibility.isNonSpeech("*Musik*"))
        assertTrue(Plausibility.isNonSpeech("[BLANK_AUDIO]."))
        assertTrue(Plausibility.isNonSpeech("..."))
        assertTrue(Plausibility.isNonSpeech(""))
        assertFalse(Plausibility.isNonSpeech("(Applaus) Danke euch allen (Lachen)"))
        assertFalse(Plausibility.isNonSpeech("Hallo zusammen."))
        assertFalse(Plausibility.isNonSpeech("(siehe oben) und weiter"))
    }

    @Test
    fun decoderLoopsLookRepetitive() {
        // Seen on the phone with a too-small trimmed window.
        assertTrue(Plausibility.looksRepetitive("Hallo Anna Hallo Anna Hallo Anna"))
        assertTrue(Plausibility.looksRepetitive("Hi Mark! Hi Mark!"))
        assertTrue(Plausibility.looksRepetitive("Hallo, Anna! Hallo, Anna!"))
        assertTrue(
            Plausibility.looksRepetitive(
                "Hallo Anna, ich komme heute etwa ... Hallo Anna, ich komme heute etwa ... Hallo Anna, ich komme heute etwa ...",
            ),
        )
        assertTrue(Plausibility.looksRepetitive("Lass mir was was was was für dich"))
        assertTrue(Plausibility.looksRepetitive("Okay. Ich gehe jetzt nach Hause, nach Hause."))
    }

    @Test
    fun ordinarySpeechIsNotRepetitive() {
        assertFalse(Plausibility.looksRepetitive("Hallo Anna, ich komme heute etwas später nach Hause."))
        assertFalse(Plausibility.looksRepetitive("Nein, nein, nein."))
        assertFalse(Plausibility.looksRepetitive("Bye bye!"))
        assertFalse(Plausibility.looksRepetitive("Danke dir!"))
        assertFalse(Plausibility.looksRepetitive("Hi Mark."))
        assertFalse(Plausibility.looksRepetitive(""))
        assertFalse(Plausibility.looksRepetitive("Das ist gut, und das ist auch gut."))
    }
}
