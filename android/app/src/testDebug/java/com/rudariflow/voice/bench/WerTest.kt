package com.rudariflow.voice.bench

import org.junit.Assert.assertEquals
import org.junit.Test

class WerTest {
    @Test
    fun identicalTextIgnoringCaseAndPunctuation() {
        assertEquals(0.0, Wer.rate("Hallo Anna, wie geht's?", "hallo anna wie geht's"), 1e-9)
    }

    @Test
    fun countsSubstitutionsDeletionsAndInsertions() {
        // ref 5 words: one substituted, one deleted, one inserted -> 3/5
        assertEquals(0.6, Wer.rate("the cat sat on mats", "a cat sat mats today"), 1e-9)
    }

    @Test
    fun keepsUmlautsAsLetters() {
        assertEquals(listOf("später", "fünf"), Wer.words("Später – fünf!"))
    }

    @Test
    fun emptyReference() {
        assertEquals(0.0, Wer.rate("", " "), 1e-9)
        assertEquals(1.0, Wer.rate("", "noise"), 1e-9)
    }
}
