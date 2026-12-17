package com.rudariflow.voice.cleanup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CleanupPromptTest {
    @Test
    fun systemIsThePcPromptWithThePolishedStyle() {
        val system = CleanupPrompt.system(emptyList())
        assertTrue(system.startsWith("You are the editing step of a dictation app."))
        assertTrue(system.contains("- Keep the language of the dictation, including mixed languages. Never translate"))
        assertTrue(system.endsWith("Keep the meaning, tone, person (I, we, you) and every detail."))
        assertFalse(system.contains("{LANGUAGE_RULE}"))
        assertFalse(system.contains("{INSTRUCTIONS_LIMIT}"))
        assertFalse(system.contains("The user's dictionary"))
    }

    @Test
    fun dictionaryIsListedAndCappedAt150Terms() {
        val system = CleanupPrompt.system(listOf("Grüssen-Shop", "sarotool"))
        assertTrue(system.endsWith("write it exactly like this: Grüssen-Shop, sarotool"))

        val many = CleanupPrompt.system((1..200).map { "w$it" })
        assertTrue(many.endsWith(", w150"))
    }

    @Test
    fun userMessageNamesTheLanguageAndWrapsTheDictation() {
        assertEquals(
            "The dictation is in German. Write the result in German, whatever the instructions say.\n\n" +
                "<dictation>\nHallo Anna\n</dictation>",
            CleanupPrompt.user("  Hallo Anna \n", "German"),
        )
    }

    @Test
    fun userMessageWithoutALanguageIsOnlyTheDictation() {
        assertEquals("<dictation>\nHi Mark\n</dictation>", CleanupPrompt.user("Hi Mark", null))
    }

    @Test
    fun maxTokensGrowsWithTheTextAndIsCapped() {
        assertEquals(84, CleanupPrompt.maxTokens("a".repeat(35)))
        assertEquals(1024, CleanupPrompt.maxTokens("a".repeat(7000)))
    }
}
