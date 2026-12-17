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

    @Test
    fun spellingWritesEntriesAsStored() {
        val terms = listOf("GitHub", "Tauri", "Rudarion", "Polars", "Heinrich")
        assertEquals("ich nutze GitHub und Tauri", Dictionary.applySpelling("ich nutze github und tauri", terms))
        assertEquals("Hallo GitHub!", Dictionary.applySpelling("Hallo git hub!", terms))
        // One letter off is allowed from 8 letters on.
        assertEquals("das Rudarion Projekt", Dictionary.applySpelling("das Rudarian Projekt", terms))
    }

    @Test
    fun spellingLeavesOtherWordsAlone() {
        val terms = listOf("Polars", "Heinrich")
        assertEquals("polar bears", Dictionary.applySpelling("polar bears", terms))
        assertEquals("Heinrichs Auto", Dictionary.applySpelling("Heinrichs Auto", terms))
        assertEquals("nichts davon", Dictionary.applySpelling("nichts davon", terms))
        assertEquals("", Dictionary.applySpelling("", terms))
    }
}
