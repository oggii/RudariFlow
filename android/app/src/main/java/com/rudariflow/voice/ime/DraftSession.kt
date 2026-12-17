package com.rudariflow.voice.ime

import com.rudariflow.voice.cleanup.CleanupGuard

/**
 * One dictation between "raw text is in the field as a draft" and "final text
 * is committed". The draft stays as it is when the polish fails, times out,
 * gives an implausible answer, or the user goes on (types, moves the cursor,
 * dictates again): text is never lost and never changes under the user's hands.
 * All calls on the main thread.
 */
class DraftSession(
    private val field: Field,
    private val runner: Runner,
    private val log: (String) -> Unit = {},
) {
    /** The text field, reduced to what a draft needs. */
    interface Field {
        /** Shows [text] as composing (underlined) text at the cursor. */
        fun setDraft(text: String)

        /** Replaces the draft with [text] and ends composing. */
        fun commit(text: String)

        /** Ends composing; the draft stays as normal text. */
        fun keepDraft()
    }

    fun interface Runner {
        /** Starts polishing; [onDone] gets the model's answer or null. Returns a function that cancels. */
        fun polish(spoken: String, onDone: (String?) -> Unit): () -> Unit
    }

    private class Pending(val draft: String, val onEnd: (String, Boolean) -> Unit) {
        var cancel: () -> Unit = {}
    }

    private var pending: Pending? = null

    val isPending: Boolean get() = pending != null

    /**
     * Puts `format(spoken)` into the field as a draft and starts the polish.
     * [format] turns spoken or polished text into what is inserted
     * (replacements, spacing, capitals); [onEnd] gets the committed text.
     */
    fun start(spoken: String, format: (String) -> String, onEnd: (finalText: String, polished: Boolean) -> Unit) {
        abandon("new dictation")
        val mine = Pending(format(spoken), onEnd)
        pending = mine
        field.setDraft(mine.draft)
        mine.cancel = runner.polish(spoken) { answer ->
            if (pending !== mine) return@polish
            pending = null
            val checked = answer?.let { CleanupGuard.check(spoken, it) }
            if (checked is CleanupGuard.Result.Ok) {
                val out = format(checked.text)
                field.commit(out)
                mine.onEnd(out, true)
            } else {
                log("polish dropped: ${(checked as? CleanupGuard.Result.Rejected)?.reason ?: "no answer"}")
                field.keepDraft()
                mine.onEnd(mine.draft, false)
            }
        }
    }

    /** The user went on: the draft stays, the polish is cancelled. */
    fun abandon(reason: String) {
        val mine = pending ?: return
        pending = null
        log("polish abandoned: $reason")
        field.keepDraft()
        mine.cancel()
        mine.onEnd(mine.draft, false)
    }
}
