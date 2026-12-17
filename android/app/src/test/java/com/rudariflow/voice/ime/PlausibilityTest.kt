package com.rudariflow.voice.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlausibilityTest {
    @Test
    fun countsWordsNotPunctuation() {
        assertEquals(3, Plausibility.wordCount("Hallo, wie geht's?"))
        assertEquals(2, Plausibility.wordCount("  Thank   you.  "))
        assertEquals(0, Plausibility.wordCount(" ... — "))
        assertEquals(0, Plausibility.wordCount(""))
        assertEquals(3, Plausibility.wordCount("Um 16:45 Uhr"))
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
}
