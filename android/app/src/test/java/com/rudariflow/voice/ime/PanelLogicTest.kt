package com.rudariflow.voice.ime

import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PanelLogicTest {
    private val text = InputType.TYPE_CLASS_TEXT

    @Test
    fun passwordFields() {
        assertTrue(PanelLogic.isPasswordField(text or InputType.TYPE_TEXT_VARIATION_PASSWORD))
        assertTrue(PanelLogic.isPasswordField(text or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD))
        assertTrue(PanelLogic.isPasswordField(text or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD))
        assertTrue(PanelLogic.isPasswordField(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD))
        assertFalse(PanelLogic.isPasswordField(text))
        assertFalse(PanelLogic.isPasswordField(text or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS))
        assertFalse(PanelLogic.isPasswordField(text or InputType.TYPE_TEXT_FLAG_MULTI_LINE))
        assertFalse(PanelLogic.isPasswordField(InputType.TYPE_CLASS_NUMBER))
        assertFalse(PanelLogic.isPasswordField(InputType.TYPE_NULL))
    }

    @Test
    fun enterPerformsTheFieldsAction() {
        assertEquals(EditorInfo.IME_ACTION_SEND, PanelLogic.enterAction(EditorInfo.IME_ACTION_SEND, text))
        assertEquals(EditorInfo.IME_ACTION_SEARCH, PanelLogic.enterAction(EditorInfo.IME_ACTION_SEARCH, text))
        assertEquals(
            EditorInfo.IME_ACTION_DONE,
            PanelLogic.enterAction(EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI, text),
        )
    }

    @Test
    fun enterInsertsALineBreakOtherwise() {
        assertNull(PanelLogic.enterAction(EditorInfo.IME_ACTION_UNSPECIFIED, text))
        assertNull(PanelLogic.enterAction(EditorInfo.IME_ACTION_NONE, text))
        assertNull(
            PanelLogic.enterAction(EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_ENTER_ACTION, text),
        )
        assertNull(PanelLogic.enterAction(EditorInfo.IME_ACTION_DONE, text or InputType.TYPE_TEXT_FLAG_MULTI_LINE))
    }

    @Test
    fun elapsedTime() {
        assertEquals("0:00", PanelLogic.formatElapsed(0))
        assertEquals("0:07", PanelLogic.formatElapsed(7_900))
        assertEquals("1:05", PanelLogic.formatElapsed(65_000))
        assertEquals("2:00", PanelLogic.formatElapsed(120_000))
        assertEquals("0:00", PanelLogic.formatElapsed(-5))
    }

    @Test
    fun languageChipCycles() {
        assertEquals("de", PanelLogic.nextLanguage("auto"))
        assertEquals("en", PanelLogic.nextLanguage("de"))
        assertEquals("auto", PanelLogic.nextLanguage("en"))
        assertEquals("auto", PanelLogic.nextLanguage("xx"))
    }

    @Test
    fun modelChoice() {
        assertEquals(
            "ggml-small-q8_0.bin",
            PanelLogic.pickModel(listOf("ggml-base-q5_1.bin", "ggml-small-q8_0.bin", "notes.txt")),
        )
        assertEquals("ggml-base-q5_1.bin", PanelLogic.pickModel(listOf("ggml-small-q5_1.bin", "ggml-base-q5_1.bin")))
        assertNull(PanelLogic.pickModel(listOf("readme.txt")))
        assertNull(PanelLogic.pickModel(emptyList()))
    }

    @Test
    fun modelFreedOnRealMemoryPressureOnly() {
        // Levels of ComponentCallbacks2: RUNNING_MODERATE 5, RUNNING_LOW 10, RUNNING_CRITICAL 15,
        // UI_HIDDEN 20, BACKGROUND 40, MODERATE 60, COMPLETE 80.
        assertFalse(PanelLogic.freeModelOnTrim(5))
        assertTrue(PanelLogic.freeModelOnTrim(10))
        assertTrue(PanelLogic.freeModelOnTrim(15))
        assertFalse(PanelLogic.freeModelOnTrim(20)) // the panel just hid: the idle timer decides
        assertFalse(PanelLogic.freeModelOnTrim(40)) // the process went to the background
        assertTrue(PanelLogic.freeModelOnTrim(60))
        assertTrue(PanelLogic.freeModelOnTrim(80))
    }
}
