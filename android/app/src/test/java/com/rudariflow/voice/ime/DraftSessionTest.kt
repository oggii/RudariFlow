package com.rudariflow.voice.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DraftSessionTest {
    private val events = ArrayList<String>()
    private var deliver: ((String?) -> Unit)? = null

    private val field = object : DraftSession.Field {
        override fun setDraft(text: String) {
            events.add("draft:$text")
        }

        override fun commit(text: String) {
            events.add("commit:$text")
        }

        override fun keepDraft() {
            events.add("keep")
        }
    }
    private val runner = DraftSession.Runner { spoken, onDone ->
        events.add("polish:$spoken")
        deliver = onDone
        return@Runner { events.add("cancel") }
    }
    private val session = DraftSession(field, runner)
    private val format: (String) -> String = { " $it" }
    private val end: (String, Boolean) -> Unit = { text, polished -> events.add("end:$text:$polished") }

    @Test
    fun polishedTextReplacesTheDraft() {
        session.start("ähm ich komme später", format, end)
        assertTrue(session.isPending)
        deliver!!("Ich komme später.")
        assertEquals(
            listOf(
                "draft: ähm ich komme später", "polish:ähm ich komme später",
                "commit: Ich komme später.", "end: Ich komme später.:true",
            ),
            events,
        )
        assertFalse(session.isPending)
    }

    @Test
    fun aFailedPolishKeepsTheDraft() {
        session.start("ich komme später", format, end)
        deliver!!(null)
        assertEquals("keep", events[2])
        assertEquals("end: ich komme später:false", events[3])
    }

    @Test
    fun anImplausibleAnswerKeepsTheDraft() {
        session.start("ich komme später", format, end)
        deliver!!("")
        assertEquals("keep", events[2])
    }

    @Test
    fun abandoningKeepsTheDraftAndIgnoresALateAnswer() {
        session.start("ich komme später", format, end)
        session.abandon("typed")
        assertEquals(listOf("keep", "cancel", "end: ich komme später:false"), events.drop(2))
        deliver!!("Ich komme später.")
        assertEquals(5, events.size)
    }

    @Test
    fun aNewDictationAbandonsThePendingOne() {
        session.start("eins zwei drei vier", format, end)
        val first = deliver!!
        session.start("fünf sechs sieben acht", format, end)
        first("Eins, zwei, drei, vier.")
        assertEquals("keep", events[2])
        assertEquals("draft: fünf sechs sieben acht", events[5])
        assertTrue(session.isPending)
    }

    @Test
    fun abandoningWithNothingPendingDoesNothing() {
        session.abandon("typed")
        assertTrue(events.isEmpty())
    }
}
