package com.rudariflow.voice.text

import org.junit.Assert.assertEquals
import org.junit.Test

class DictionaryTest {
    @Test
    fun promptJoinsWithCommaSpace() {
        assertEquals("GitHub, Tauri, Finn Brown", Dictionary.prompt(listOf("GitHub", "Tauri", "Finn Brown")))
    }

    @Test
    fun emptyDictionaryGivesEmptyPrompt() {
        assertEquals("", Dictionary.prompt(emptyList()))
        assertEquals("", Dictionary.prompt(listOf("  ", "", ",")))
    }

    @Test
    fun parsesCommasAndLinesAndDropsDuplicates() {
        // The PC test string, split into entries as typed on the phone.
        assertEquals(
            "Tauri, whisper.cpp, oggi, GitHub, Finn Brown",
            Dictionary.prompt(listOf("Tauri, whisper.cpp,\n  oggi \r\n,GitHub, tauri,  ,Finn   Brown")),
        )
        assertEquals(
            listOf("Tauri", "oggi", "Grüssen-Shop"),
            Dictionary.terms(listOf("Tauri", " oggi ", "TAURI", "Grüssen-Shop", "oggi")),
        )
    }
}
