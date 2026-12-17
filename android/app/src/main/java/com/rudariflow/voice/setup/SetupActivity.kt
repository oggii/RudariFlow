package com.rudariflow.voice.setup

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import com.rudariflow.voice.R
import com.rudariflow.voice.cleanup.Polisher
import com.rudariflow.voice.ime.Transcriber
import com.rudariflow.voice.ime.VoiceImeService
import com.rudariflow.voice.model.ModelCatalog
import com.rudariflow.voice.model.ModelDownloads
import com.rudariflow.voice.model.ModelSet
import com.rudariflow.voice.model.ModelStore
import com.rudariflow.voice.text.Dictionary
import com.rudariflow.voice.text.Prefs

/**
 * Setup and settings on one screen: microphone permission, the model
 * downloads, what is in memory, keyboard settings, a test field, then the
 * switches and the dictionary.
 */
class SetupActivity : Activity() {
    private lateinit var micButton: Button
    private lateinit var micStatus: TextView
    private lateinit var imeButton: Button
    private lateinit var imeStatus: TextView
    private lateinit var downloads: ModelDownloads
    private lateinit var rows: List<ModelRow>
    private lateinit var memoryStatus: TextView
    private lateinit var unloadButton: Button
    private lateinit var aiSwitch: Switch
    private val onDownload: () -> Unit = { refreshModels() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        downloads = ModelDownloads.get(this)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(32), dp(20), dp(32))
        }
        column.addView(text(getString(R.string.setup_title), 24f, R.color.rf_text))

        column.addView(text(getString(R.string.setup_mic_step), 17f, R.color.rf_text, top = 28))
        micStatus = text("", 15f, R.color.rf_text_secondary, top = 4)
        column.addView(micStatus)
        micButton = button(getString(R.string.setup_mic_button)) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_MIC)
        }
        column.addView(micButton)

        rows = listOf(
            ModelRow(ModelCatalog.SPEECH, R.string.setup_model_step, R.string.setup_model_done, column),
            ModelRow(ModelCatalog.CLEANUP, R.string.setup_cleanup_step, R.string.setup_cleanup_done, column),
        )
        memoryStatus = text("", 15f, R.color.rf_text_secondary, top = 16)
        column.addView(memoryStatus)
        unloadButton = button(getString(R.string.setup_memory_unload)) {
            Transcriber.get(this).release("unload button")
            Polisher.get(this).release("unload button")
        }
        column.addView(unloadButton)

        column.addView(text(getString(R.string.setup_ime_step), 17f, R.color.rf_text, top = 28))
        imeStatus = text("", 15f, R.color.rf_text_secondary, top = 4)
        column.addView(imeStatus)
        imeButton = button(getString(R.string.setup_ime_button)) {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        }
        column.addView(imeButton)

        column.addView(text(getString(R.string.setup_test_step), 17f, R.color.rf_text, top = 28))
        column.addView(EditText(this).apply {
            hint = getString(R.string.setup_test_hint)
            setTextColor(getColor(R.color.rf_text))
            setHintTextColor(getColor(R.color.rf_text_secondary))
            minLines = 3
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(8)
        })

        val prefs = Prefs(this)
        column.addView(text(getString(R.string.setup_settings_title), 20f, R.color.rf_text, top = 36))
        aiSwitch = switch(R.string.setup_ai, prefs.aiCleanup) { on ->
            prefs.aiCleanup = on
            // Off: the model leaves memory now, not after the idle time.
            if (!on) Polisher.get(this).release("AI switched off")
        }
        column.addView(aiSwitch)
        column.addView(switch(R.string.setup_auto_start, prefs.autoStart) { prefs.autoStart = it })
        column.addView(switch(R.string.setup_swiss, prefs.swissSpelling) { prefs.swissSpelling = it })
        column.addView(switch(R.string.setup_switch_back, prefs.switchBack) { prefs.switchBack = it })

        column.addView(text(getString(R.string.setup_dictionary_title), 17f, R.color.rf_text, top = 28))
        column.addView(text(getString(R.string.setup_dictionary_note), 15f, R.color.rf_text_secondary, top = 4))
        column.addView(EditText(this).apply {
            hint = getString(R.string.setup_dictionary_hint)
            setTextColor(getColor(R.color.rf_text))
            setHintTextColor(getColor(R.color.rf_text_secondary))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            minLines = 4
            gravity = Gravity.TOP
            setText(Dictionary.terms(prefs.dictionary).joinToString("\n"))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit

                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit

                override fun afterTextChanged(s: Editable?) {
                    prefs.dictionary = Dictionary.terms(listOf(s?.toString().orEmpty()))
                }
            })
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(8)
        })

        setContentView(ScrollView(this).apply {
            setBackgroundColor(getColor(R.color.rf_bg))
            fitsSystemWindows = true
            addView(column)
        })
    }

    override fun onResume() {
        super.onResume()
        downloads.addListener(onDownload)
        // The models load and unload elsewhere; they report it, nothing is polled.
        Transcriber.get(this).onModelStateChanged = { refreshMemory() }
        Polisher.get(this).onStateChanged = { refreshMemory() }
        refresh()
        refreshModels()
        refreshMemory()
        // The chip in the panel may have changed it meanwhile.
        aiSwitch.isChecked = Prefs(this).aiCleanup
    }

    override fun onPause() {
        downloads.removeListener(onDownload)
        Transcriber.get(this).onModelStateChanged = null
        Polisher.get(this).onStateChanged = null
        super.onPause()
    }

    /** One model: its title, its state on the phone, and the button that downloads it. */
    private inner class ModelRow(val set: ModelSet, title: Int, val done: Int, column: LinearLayout) {
        val status = text("", 15f, R.color.rf_text_secondary, top = 4)
        val button = button(getString(R.string.setup_model_button)) {
            val s = downloads.status
            if (s.running && s.setId == set.id) downloads.cancel() else downloads.start(set)
        }

        init {
            column.addView(text(getString(title), 17f, R.color.rf_text, top = 28))
            column.addView(status)
            column.addView(button)
        }

        fun refresh() {
            val s = downloads.status
            val mine = s.setId == set.id
            val state = downloads.store.state(set)
            val mb = 1024 * 1024
            when {
                state == ModelStore.State.READY -> {
                    status.text = "✓ " + getString(done)
                    button.visibility = View.GONE
                }
                s.running && mine -> {
                    status.text = getString(R.string.setup_model_progress, (s.done / mb).toInt(), (s.total / mb).toInt())
                    button.text = getString(R.string.setup_model_cancel)
                    button.isEnabled = true
                    button.visibility = View.VISIBLE
                }
                else -> {
                    status.text = when (if (mine) s.error else null) {
                        ModelStore.Reason.NETWORK -> getString(R.string.setup_model_error_network)
                        ModelStore.Reason.CHECKSUM -> getString(R.string.setup_model_error_checksum)
                        ModelStore.Reason.STORAGE -> getString(R.string.setup_model_error_storage)
                        else -> if (state == ModelStore.State.PARTIAL) getString(
                            R.string.setup_model_progress,
                            (downloads.store.bytesPresent(set) / mb).toInt(), (set.bytes / mb).toInt(),
                        ) else ""
                    }
                    button.text = getString(
                        if (state == ModelStore.State.PARTIAL) R.string.setup_model_resume else R.string.setup_model_button
                    )
                    // One download at a time.
                    button.isEnabled = !s.running
                    button.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun refreshModels() {
        // The screen stays on while a download runs, so the phone does not doze in the middle of it.
        if (downloads.status.running) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        rows.forEach { it.refresh() }
    }

    /** Which models are in memory right now, and the button that frees them. */
    private fun refreshMemory() {
        val speech = Transcriber.get(this).modelState
        val parts = ArrayList<String>()
        if (speech == Transcriber.ModelState.LOADED) parts.add(getString(R.string.setup_memory_speech))
        if (Polisher.get(this).isLoaded) parts.add(getString(R.string.setup_memory_cleanup))
        memoryStatus.text = when {
            parts.isNotEmpty() -> getString(R.string.setup_memory_in, parts.joinToString(", "))
            speech == Transcriber.ModelState.LOADING -> getString(R.string.setup_memory_loading)
            else -> getString(R.string.setup_memory_unloaded)
        }
        unloadButton.visibility = if (parts.isNotEmpty()) View.VISIBLE else View.GONE
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refresh()
        if (requestCode == REQUEST_MIC && grantResults.firstOrNull() == PackageManager.PERMISSION_DENIED &&
            !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
        ) micStatus.text = getString(R.string.setup_mic_denied)
    }

    private fun refresh() {
        val micOk = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        micStatus.text = if (micOk) "✓ " + getString(R.string.setup_mic_done) else ""
        micButton.visibility = if (micOk) View.GONE else View.VISIBLE

        val imm = getSystemService(InputMethodManager::class.java)
        val imeOk = imm.enabledInputMethodList.any {
            it.packageName == packageName && it.serviceName == VoiceImeService::class.java.name
        }
        imeStatus.text = if (imeOk) "✓ " + getString(R.string.setup_ime_done) else ""

        // The AOSP keyboard's mic key goes to this IME (the same call LatinIME makes).
        val shortcut = imm.shortcutInputMethodsAndSubtypes.entries.joinToString { (imi, subtypes) ->
            "${imi.id} ${subtypes.map { it.mode }}"
        }
        Log.i("RFIme", "mic=$micOk enabled=$imeOk shortcutIme=[$shortcut]")
    }

    private fun text(s: String, sp: Float, color: Int, top: Int = 0) = TextView(this).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(getColor(color))
        setPadding(0, dp(top), 0, 0)
    }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setTextColor(getColor(R.color.rf_text))
        setBackgroundResource(R.drawable.button_bg)
        setPadding(dp(24), 0, dp(24), 0)
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, dp(48),
        ).apply { topMargin = dp(10) }
    }

    private fun switch(label: Int, checked: Boolean, onChange: (Boolean) -> Unit) = Switch(this).apply {
        text = getString(label)
        setTextColor(getColor(R.color.rf_text))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        isChecked = checked
        setOnCheckedChangeListener { _, on -> onChange(on) }
        minHeight = dp(48)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(8) }
    }

    private fun dp(v: Int) = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics,
    ).toInt()

    private companion object {
        const val REQUEST_MIC = 1
    }
}
