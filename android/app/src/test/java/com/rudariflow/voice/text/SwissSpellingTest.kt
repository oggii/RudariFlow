package com.rudariflow.voice.text

import org.junit.Assert.assertEquals
import org.junit.Test

class SwissSpellingTest {
    @Test
    fun replacesBothForms() {
        assertEquals("Freundliche Grüsse", SwissSpelling.apply("Freundliche Grüße"))
        assertEquals("STRASSE", SwissSpelling.apply("STRAẞE"))
    }

    @Test
    fun leavesOtherTextAlone() {
        assertEquals("Hi Mark, see you at 5.", SwissSpelling.apply("Hi Mark, see you at 5."))
    }
}
