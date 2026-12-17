package com.rudariflow.voice.ime

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.text.InputType
import android.util.Log
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.ImageButton
import android.widget.TextView
import com.rudariflow.voice.R
import com.rudariflow.voice.audio.Recorder
import com.rudariflow.voice.cleanup.CleanupPolicy
import com.rudariflow.voice.cleanup.Polisher
import com.rudariflow.voice.setup.SetupActivity
import com.rudariflow.voice.text.Dictionary
import com.rudariflow.voice.text.LanguageGuess
import com.rudariflow.voice.text.LastDictation
import com.rudariflow.voice.text.Prefs
import com.rudariflow.voice.text.Replacements
import com.rudariflow.voice.text.SwissSpelling
import com.rudariflow.voice.text.TextInserter

/**
 * The voice keyboard. The AOSP keyboard's mic key switches here (see
 * res/xml/method.xml); the panel listens at once, the speech model transcribes on the
 * phone and the text goes into the field, first as a draft when the AI
 * correction runs on it. The panel then waits for the next
 * dictation (or, with the switchBack setting, the previous keyboard returns).
 *
 * Android destroys this service whenever another keyboard takes over, so the
 * model lives in the process-wide [Transcriber], not here.
 */
class VoiceImeService : InputMethodService(), Recorder.Listener {
    private lateinit var prefs: Prefs
    private lateinit var recorder: Recorder
    private lateinit var transcriber: Transcriber
    private lateinit var polisher: Polisher
    private val main = Handler(Looper.getMainLooper())
    private val lastDictation = LastDictation()

    private var mic: MicButton? = null
    private var status: TextView? = null
    private var permissionButton: Button? = null
    private var enterKey: ImageButton? = null
    private var aiChip: TextView? = null

    private var state = PanelState.IDLE
    private var windowVisible = false
    private var lastShownSecond = -1L
    private var stopReason: Recorder.StopReason? = null

    /** The dictation this panel is waiting for (state TRANSCRIBING). */
    private var job: Transcriber.Job? = null

    /** A dictation that is in the field as a draft while the correction runs. */
    private val draft = DraftSession(
        object : DraftSession.Field {
            override fun setDraft(text: String) {
                currentInputConnection?.setComposingText(text, 1)
            }

            override fun commit(text: String) {
                currentInputConnection?.commitText(text, 1)
            }

            override fun keepDraft() {
                currentInputConnection?.finishComposingText()
            }
        },
        DraftSession.Runner { spoken, onDone ->
            polisher.polish(
                spoken, if (LanguageGuess.isGerman(spoken)) "German" else "English",
                Dictionary.terms(prefs.dictionary), CleanupPolicy.timeoutMs(Plausibility.wordCount(spoken)), onDone,
            )
        },
        log = { Log.i(TAG, it) },
    )

    /** True while this service itself ends a draft (the user went on), so nothing else follows from it. */
    private var droppingDraft = false

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        recorder = Recorder(this)
        transcriber = Transcriber.get(this)
        polisher = Polisher.get(this)
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        stopAll("keyboard closed")
        recorder.cancel()
        transcriber.onPanelHidden()
        polisher.onPanelHidden()
        super.onDestroy()
    }

    @SuppressLint("InflateParams")
    override fun onCreateInputView(): View {
        val view = layoutInflater.inflate(R.layout.ime_panel, null)
        mic = view.findViewById<MicButton>(R.id.mic).apply { setOnClickListener { onMicTap() } }
        status = view.findViewById(R.id.status)
        permissionButton = view.findViewById<Button>(R.id.permission).apply {
            setOnClickListener { openSetup() }
        }
        aiChip = view.findViewById<TextView>(R.id.ai).apply {
            setOnClickListener {
                tap(it)
                prefs.aiCleanup = !prefs.aiCleanup
                // Off: the model leaves memory now, not after the idle time.
                if (!prefs.aiCleanup) polisher.release("AI chip off")
                updateAiChip()
            }
            setOnLongClickListener {
                openSetup()
                true
            }
        }
        view.findViewById<View>(R.id.space).setOnClickListener {
            tap(it)
            dropDraft("space key")
            currentInputConnection?.commitText(" ", 1)
        }
        enterKey = view.findViewById<ImageButton>(R.id.enter).apply {
            setOnClickListener {
                tap(it)
                onEnter()
            }
        }
        view.findViewById<ImageButton>(R.id.keyboard).apply {
            setOnClickListener {
                tap(it)
                if (!switchToPreviousInputMethod()) showPicker()
            }
            setOnLongClickListener {
                showPicker()
                true
            }
        }
        setUpBackspace(view.findViewById(R.id.backspace))
        mic?.state = state
        updateAiChip()
        // The system draws its keyboard-switcher icons over the bottom of the panel: keep the key row above them.
        val basePadding = view.paddingBottom
        view.setOnApplyWindowInsetsListener { v, insets ->
            val bar = insets.getInsets(
                WindowInsets.Type.navigationBars() or WindowInsets.Type.mandatorySystemGestures(),
            ).bottom
            Log.i(TAG, "panel bottom inset=$bar")
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, basePadding + bar)
            insets
        }
        return view
    }

    /** A voice panel never goes fullscreen (landscape) and shows with a hardware keyboard too. */
    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onEvaluateInputViewShown(): Boolean {
        super.onEvaluateInputViewShown()
        return true
    }

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        if (!restarting) lastDictation.clear()
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        transcriber.onPanelShown()
        updateEnterKey(info)
        updateAiChip()
        if (state == PanelState.LISTENING || state == PanelState.TRANSCRIBING) return
        showReady(info)
    }

    override fun onWindowShown() {
        super.onWindowShown()
        windowVisible = true
        transcriber.onPanelShown()
        val info = currentInputEditorInfo
        if (prefs.autoStart && state != PanelState.LISTENING && state != PanelState.TRANSCRIBING &&
            canRecord(info)
        ) startListening()
    }

    override fun onWindowHidden() {
        super.onWindowHidden()
        windowVisible = false
        stopAll("keyboard hidden")
        transcriber.onPanelHidden()
        polisher.onPanelHidden()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        // The field is gone or another one takes over: a running dictation belongs to the old one.
        stopAll("left the text field")
        if (!windowVisible) transcriber.onPanelHidden()
    }

    // ---- dictation --------------------------------------------------------------

    private fun onMicTap() {
        when (state) {
            PanelState.IDLE, PanelState.ERROR -> {
                if (canRecord(currentInputEditorInfo)) startListening() else showReady(currentInputEditorInfo)
            }
            PanelState.LISTENING -> recorder.stop(Recorder.StopReason.USER)
            // One dictation at a time: the button shows the spinner and takes no new recording.
            PanelState.TRANSCRIBING -> Log.i(TAG, "mic tap ignored: still transcribing")
        }
    }

    private fun startListening() {
        if (!hasMicPermission() || !transcriber.modelDownloaded) {
            showReady(currentInputEditorInfo)
            return
        }
        showMic(enabled = true)
        val started = try {
            recorder.start(prefs.autoStopSeconds)
        } catch (e: SecurityException) {
            Log.w(TAG, "no microphone permission", e)
            showReady(currentInputEditorInfo)
            return
        }
        // On failure onMicError follows.
        if (!started) return
        dropDraft("new dictation")
        // The correction reads its instructions while the user speaks.
        if (aiReady()) polisher.prepare(Dictionary.terms(prefs.dictionary))
        stopReason = null
        lastShownSecond = -1
        setState(PanelState.LISTENING)
        setStatus(getString(R.string.status_listening, PanelLogic.formatElapsed(0)))
    }

    override fun onLevel(level: Float, elapsedMs: Long) {
        if (state != PanelState.LISTENING) return
        mic?.setLevel(level)
        val second = elapsedMs / 1000
        if (second != lastShownSecond) {
            lastShownSecond = second
            setStatus(getString(R.string.status_listening, PanelLogic.formatElapsed(elapsedMs)))
        }
    }

    override fun onRecorded(pcm: FloatArray, reason: Recorder.StopReason) {
        if (state != PanelState.LISTENING) return
        stopReason = reason
        Log.i(TAG, "RECORDED audio_s=%.2f stop=%s".format(pcm.size / 16_000f, reason))
        setState(PanelState.TRANSCRIBING)
        val ready = transcriber.modelState == Transcriber.ModelState.LOADED
        setStatus(getString(if (ready) R.string.status_transcribing else R.string.status_loading_model))
        var mine: Transcriber.Job? = null
        mine = transcriber.transcribe(
            pcm,
            onStarted = { if (job === mine && state == PanelState.TRANSCRIBING) setStatus(getString(R.string.status_transcribing)) },
            onDone = { outcome -> onTranscribed(mine, outcome) },
        )
        job = mine
    }

    override fun onMicError(detail: String) {
        Log.w(TAG, "microphone unavailable: $detail")
        if (state == PanelState.TRANSCRIBING) return
        showError(R.string.status_mic_busy)
    }

    private fun onTranscribed(from: Transcriber.Job?, outcome: Transcriber.Outcome) {
        if (from !== job || state != PanelState.TRANSCRIBING) {
            // Not expected (a cancelled job delivers nothing), but never drop a result without a trace.
            Log.w(TAG, "DICTATION #${from?.id} result dropped: panel state $state, waiting for #${job?.id}")
            return
        }
        job = null
        when (outcome) {
            is Transcriber.Outcome.Text -> deliver(outcome.text)
            Transcriber.Outcome.NoSpeech -> showError(R.string.status_no_speech)
            is Transcriber.Outcome.Failed -> when {
                !outcome.modelMissing -> showError(R.string.status_failed)
                // Not downloaded: the panel offers the setup screen.
                !transcriber.modelDownloaded -> showReady(currentInputEditorInfo)
                else -> showError(R.string.status_model_failed)
            }
        }
    }

    /** Puts a transcript into the field: at once, or as a draft that the correction replaces. */
    private fun deliver(text: String) {
        val ic = currentInputConnection
        val fixed = Dictionary.applySpelling(text, Dictionary.terms(prefs.dictionary))
        val spoken = if (prefs.swissSpelling) SwissSpelling.apply(fixed) else fixed
        val before = ic?.getTextBeforeCursor(CONTEXT_CHARS, 0)?.toString().orEmpty()
        // Raw and polished text go through the same steps: Swiss spelling, replacements, spacing and capitals.
        val format: (String) -> String = { s ->
            val spelled = if (prefs.swissSpelling) SwissSpelling.apply(s) else s
            val replaced = Replacements.apply(
                spelled,
                Replacements.withVariables(prefs.replacements, german = LanguageGuess.isGerman(spelled)),
            )
            TextInserter.prepare(before, replaced)
        }
        val out = format(spoken)
        if (ic == null || out.isEmpty()) {
            if (ic == null) Log.w(TAG, "no input connection: result not inserted")
            showError(R.string.status_no_speech)
            return
        }
        val words = Plausibility.wordCount(spoken)
        val skip = CleanupPolicy.skip(prefs.aiCleanup, polisher.modelDownloaded, powerSave(), words)
        Log.i(TAG, "INSERT words=$words polish=${skip?.name ?: "yes"}")
        setState(PanelState.IDLE)
        if (skip != null) {
            ic.commitText(out, 1)
            onInserted(out, quiet = false)
        } else {
            setStatus(getString(R.string.status_polishing))
            draft.start(spoken, format) { finalText, _ -> onInserted(finalText, quiet = droppingDraft) }
        }
    }

    /** The final text of a dictation is in the field. [quiet]: the user already went on. */
    private fun onInserted(out: String, quiet: Boolean) {
        val after = currentInputConnection?.getTextBeforeCursor(out.length + CONTEXT_CHARS, 0)?.toString().orEmpty()
        lastDictation.record(out, after)
        if (state != PanelState.IDLE) return
        setStatus(
            getString(
                if (!quiet && stopReason == Recorder.StopReason.MAX_LENGTH) R.string.status_max_length
                else R.string.status_idle
            )
        )
        if (!quiet && prefs.switchBack) switchToPreviousInputMethod()
    }

    /** The user went on (typed, moved the cursor, dictates again, left): a pending draft stays as it is. */
    private fun dropDraft(reason: String) {
        if (!draft.isPending) return
        droppingDraft = true
        try {
            draft.abandon(reason)
        } finally {
            droppingDraft = false
        }
    }

    override fun onUpdateSelection(
        oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int, candidatesStart: Int, candidatesEnd: Int,
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        // Our own draft leaves the cursor at the end of the composing text; anything else is the user.
        if (draft.isPending && (candidatesStart < 0 || newSelStart != candidatesEnd || newSelEnd != candidatesEnd)) {
            dropDraft("cursor moved or text changed")
        }
    }

    /** Ends a recording or transcription without a result (logged with [reason]) and releases the microphone. */
    private fun stopAll(reason: String) {
        dropDraft(reason)
        if (state == PanelState.LISTENING) {
            Log.i(TAG, "recording cancelled: $reason")
            recorder.cancel()
        }
        job?.let { transcriber.cancel(it, reason) }
        job = null
        if (state == PanelState.LISTENING || state == PanelState.TRANSCRIBING) {
            setState(PanelState.IDLE)
            setStatus(getString(R.string.status_idle))
        }
    }

    // ---- keys ---------------------------------------------------------------------

    @SuppressLint("ClickableViewAccessibility") // performClick is called on release
    private fun setUpBackspace(key: View) {
        val repeat = object : Runnable {
            override fun run() {
                deleteOne()
                main.postDelayed(this, REPEAT_MS)
            }
        }
        var touched = false
        key.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    touched = true
                    v.isPressed = true
                    tap(v)
                    onBackspace()
                    main.postDelayed(repeat, REPEAT_DELAY_MS)
                }
                MotionEvent.ACTION_UP -> {
                    v.isPressed = false
                    main.removeCallbacks(repeat)
                    v.performClick()
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    main.removeCallbacks(repeat)
                }
            }
            true
        }
        // A touch already deleted on ACTION_DOWN; a click without one comes from a screen reader.
        key.setOnClickListener {
            if (touched) touched = false else onBackspace()
        }
    }

    /** First tap after a dictation deletes it as a whole; otherwise one character (or the selection). */
    private fun onBackspace() {
        dropDraft("backspace key")
        val ic = currentInputConnection ?: return
        if (!ic.getSelectedText(0).isNullOrEmpty()) {
            ic.commitText("", 1)
            lastDictation.clear()
            return
        }
        if (lastDictation.length > 0) {
            val before = ic.getTextBeforeCursor(lastDictation.length + 1, 0)?.toString().orEmpty()
            val count = lastDictation.deleteCount(before)
            lastDictation.clear()
            if (count != null) {
                ic.deleteSurroundingText(count, 0)
                return
            }
        }
        deleteOne()
    }

    private fun deleteOne() {
        // A key event, not deleteSurroundingText: handles emoji and selections, and apps that listen for keys.
        sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
    }

    private fun onEnter() {
        dropDraft("enter key")
        val info = currentInputEditorInfo
        val action = info?.let { PanelLogic.enterAction(it.imeOptions, it.inputType) }
        val ic = currentInputConnection ?: return
        when {
            action != null -> ic.performEditorAction(action)
            // Like the AOSP keyboard: raw fields (terminals) get the key, text fields a line break.
            info == null || info.inputType == InputType.TYPE_NULL -> sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
            else -> ic.commitText("\n", 1)
        }
    }

    private fun showPicker() {
        getSystemService(InputMethodManager::class.java)?.showInputMethodPicker()
    }

    private fun openSetup() {
        startActivity(Intent(this, SetupActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun tap(v: View) {
        v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
    }

    // ---- panel ----------------------------------------------------------------------

    private fun powerSave() = getSystemService(PowerManager::class.java)?.isPowerSaveMode == true

    /** The correction can run for a dictation that is long enough. */
    private fun aiReady() = prefs.aiCleanup && polisher.modelDownloaded && !powerSave()

    private fun updateAiChip() {
        val chip = aiChip ?: return
        chip.alpha = if (aiReady()) 1f else 0.4f
        chip.contentDescription = getString(
            when {
                !prefs.aiCleanup -> R.string.key_ai_off
                !polisher.modelDownloaded -> R.string.key_ai_missing
                powerSave() -> R.string.key_ai_paused
                else -> R.string.key_ai_on
            }
        )
    }

    private fun hasMicPermission() =
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun canRecord(info: EditorInfo?): Boolean =
        hasMicPermission() && transcriber.modelDownloaded && !(info != null && PanelLogic.isPasswordField(info.inputType))

    /** Idle panel, or why it can't record here (password field, no permission, no model). */
    private fun showReady(info: EditorInfo?) {
        setState(PanelState.IDLE)
        when {
            info != null && PanelLogic.isPasswordField(info.inputType) -> {
                showMic(enabled = false)
                setStatus(getString(R.string.status_password))
            }
            !hasMicPermission() -> showSetupButton(R.string.open_setup, R.string.status_no_permission)
            !transcriber.modelDownloaded -> showSetupButton(R.string.open_setup_model, R.string.status_model_missing)
            else -> {
                showMic(enabled = true)
                setStatus(getString(R.string.status_idle))
            }
        }
    }

    /** The mic gives way to a button that opens the setup screen. */
    private fun showSetupButton(label: Int, message: Int) {
        mic?.visibility = View.INVISIBLE
        permissionButton?.setText(label)
        permissionButton?.visibility = View.VISIBLE
        setStatus(getString(message))
    }

    private fun showMic(enabled: Boolean) {
        permissionButton?.visibility = View.GONE
        mic?.visibility = View.VISIBLE
        mic?.isEnabled = enabled
    }

    private fun showError(message: Int) {
        setState(PanelState.ERROR)
        setStatus(getString(message), error = true)
    }

    private fun setState(s: PanelState) {
        state = s
        mic?.state = s
        mic?.contentDescription = getString(
            if (s == PanelState.LISTENING) R.string.key_mic_stop else R.string.key_mic_start
        )
    }

    private fun setStatus(text: String, error: Boolean = false) {
        status?.text = text
        status?.setTextColor(getColor(if (error) R.color.rf_error_text else R.color.rf_text_secondary))
    }

    private fun updateEnterKey(info: EditorInfo?) {
        val key = enterKey ?: return
        val action = info?.let { PanelLogic.enterAction(it.imeOptions, it.inputType) }
        key.setImageResource(
            when (action) {
                EditorInfo.IME_ACTION_SEND -> R.drawable.ic_send
                EditorInfo.IME_ACTION_SEARCH -> R.drawable.ic_search
                EditorInfo.IME_ACTION_GO, EditorInfo.IME_ACTION_NEXT -> R.drawable.ic_next
                EditorInfo.IME_ACTION_DONE -> R.drawable.ic_done
                else -> R.drawable.ic_enter
            }
        )
    }

    private companion object {
        const val TAG = "RFIme"

        /** Text before the cursor read for spacing and capitals. */
        const val CONTEXT_CHARS = 200

        const val REPEAT_DELAY_MS = 450L
        const val REPEAT_MS = 60L
    }
}
