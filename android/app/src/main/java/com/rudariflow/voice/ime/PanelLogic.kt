package com.rudariflow.voice.ime

import android.content.ComponentCallbacks2
import android.text.InputType
import android.view.inputmethod.EditorInfo

/** What the panel is doing. */
enum class PanelState { IDLE, LISTENING, TRANSCRIBING, ERROR }

/** Small decisions of the voice keyboard, kept free of Android objects (JVM-testable). */
object PanelLogic {
    /** Password and visible-password fields (text, web and number variations). */
    fun isPasswordField(inputType: Int): Boolean {
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        return when (inputType and InputType.TYPE_MASK_CLASS) {
            InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
    }

    /**
     * The editor action the enter key performs ([EditorInfo.IME_ACTION_SEND],
     * SEARCH, GO, ...), or null when it inserts a line break: no action, an
     * explicit "no enter action" flag, or a multi-line text field.
     */
    fun enterAction(imeOptions: Int, inputType: Int): Int? {
        if (imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0) return null
        val isText = inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT
        if (isText && inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0) return null
        return when (val action = imeOptions and EditorInfo.IME_MASK_ACTION) {
            EditorInfo.IME_ACTION_NONE, EditorInfo.IME_ACTION_UNSPECIFIED -> null
            else -> action
        }
    }

    /**
     * Whether an onTrimMemory [level] frees the model at once. UI_HIDDEN and
     * BACKGROUND are routine after the panel hides (the process just went to
     * the background; the 5-minute idle release covers that); real memory
     * pressure (RUNNING_LOW and up, or the process far down the cached list)
     * frees it now.
     */
    @Suppress("DEPRECATION")
    fun freeModelOnTrim(level: Int): Boolean = when (level) {
        ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN, ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> false
        else -> level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
    }

    /** Elapsed recording time as "0:07" / "1:05". */
    fun formatElapsed(millis: Long): String {
        val s = (millis / 1000).coerceAtLeast(0)
        return "%d:%02d".format(s / 60, s % 60)
    }
}
