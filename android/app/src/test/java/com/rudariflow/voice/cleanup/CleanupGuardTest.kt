package com.rudariflow.voice.cleanup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CleanupGuardTest {
    private fun ok(input: String, output: String) = (CleanupGuard.check(input, output) as CleanupGuard.Result.Ok).text

    private fun rejected(input: String, output: String) = CleanupGuard.check(input, output) is CleanupGuard.Result.Rejected

    private val long = "also ich wollte dir nur kurz sagen dass ich heute etwas später komme weil das meeting länger " +
        "dauert und ich danach noch einkaufen muss bevor die läden schliessen"

    @Test
    fun keepsANormalAnswer() {
        assertEquals("Ich komme heute später.", ok("ähm ich komme heute später", "  Ich komme heute später.\n"))
    }

    @Test
    fun stripsWrappersTheModelAdds() {
        assertEquals("Ich komme später.", ok("ich komme später", "<dictation>\nIch komme später.\n</dictation>"))
        assertEquals("Ich komme später.", ok("ich komme später", "\"Ich komme später.\""))
        assertEquals("Ich komme später.", ok("ich komme später", "<think>hm</think>Ich komme später."))
        // Quotes the speaker dictated stay.
        assertEquals("\"Ja\", sagte er.", ok("\"ja\" sagte er", "\"Ja\", sagte er."))
    }

    @Test
    fun rejectsEmptyTooLongAndTooShort() {
        assertTrue(rejected("ich komme später", ""))
        assertTrue(rejected("ich komme später", "<think>nothing else"))
        assertTrue(rejected("ja", "x".repeat(2 * 2 + 81 + 5)))
        assertTrue(rejected(long, "Ich komme später."))
    }

    @Test
    fun rejectsATranslation() {
        assertTrue(
            rejected(
                "kannst du bitte die kinder abholen und mir danach schreiben",
                "Can you please pick up the children and write to me after that?",
            ),
        )
    }
}
