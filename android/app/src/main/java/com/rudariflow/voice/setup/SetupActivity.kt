package com.rudariflow.voice.setup

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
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
import com.rudariflow.voice.ime.Transcriber
import com.rudariflow.voice.ime.VoiceImeService
import com.rudariflow.voice.model.ModelCatalog
import com.rudariflow.voice.model.ModelDownloads
import com.rudariflow.voice.model.ModelStore
import com.rudariflow.voice.text.Prefs

/**
 * Minimal setup screen: microphone permission, the speech model download,
 * keyboard settings, a test field. The full setup and settings screen
 * replaces it later.
 */
class SetupActivity : Activity() {
    private lateinit var micButton: Button
    private lateinit var micStatus: TextView
    private lateinit var imeButton: Button
    private lateinit var imeStatus: TextView
    private lateinit var modelButton: Button
    private lateinit var modelStatus: TextView
    private lateinit var downloads: ModelDownloads
    private val onDownload: () -> Unit = { refreshModel() }
    private lateinit var memoryStatus: TextView
    private lateinit var unloadButton: Button
    private val main = Handler(Looper.getMainLooper())

    /** The memory line follows the model while the screen shows (it loads and unloads elsewhere). */
    private val memoryTick = object : Runnable {
        override fun run() {
            refreshMemory()
            main.postDelayed(this, MEMORY_TICK_MS)
        }
    }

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

        column.addView(text(getString(R.string.setup_model_step), 17f, R.color.rf_text, top = 28))
        modelStatus = text("", 15f, R.color.rf_text_secondary, top = 4)
        column.addView(modelStatus)
        modelButton = button(getString(R.string.setup_model_button)) {
            if (downloads.status.running) downloads.cancel() else downloads.start(ModelCatalog.SPEECH)
        }
        column.addView(modelButton)
        memoryStatus = text("", 15f, R.color.rf_text_secondary, top = 4)
        column.addView(memoryStatus)
        unloadButton = button(getString(R.string.setup_memory_unload)) {
            Transcriber.get(this).release("unload button")
            main.postDelayed({ refreshMemory() }, 300)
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

        // Off by default: the panel stays for the next dictation. (Placeholder until the settings screen.)
        val prefs = Prefs(this)
        column.addView(Switch(this).apply {
            text = getString(R.string.setup_switch_back)
            setTextColor(getColor(R.color.rf_text))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            isChecked = prefs.switchBack
            setOnCheckedChangeListener { _, on -> prefs.switchBack = on }
            minHeight = dp(48)
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(28)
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
        refresh()
        refreshModel()
        memoryTick.run()
    }

    override fun onPause() {
        downloads.removeListener(onDownload)
        main.removeCallbacks(memoryTick)
        super.onPause()
    }

    /** Whether the speech model is in memory right now, and the button that frees it. */
    private fun refreshMemory() {
        val t = Transcriber.get(this)
        val loaded = t.modelState == Transcriber.ModelState.LOADED
        memoryStatus.visibility = if (t.modelDownloaded) View.VISIBLE else View.GONE
        memoryStatus.text = getString(
            when {
                loaded && t.isBusy -> R.string.setup_memory_busy
                loaded -> R.string.setup_memory_loaded
                t.modelState == Transcriber.ModelState.LOADING -> R.string.setup_memory_loading
                else -> R.string.setup_memory_unloaded
            }
        )
        unloadButton.visibility = if (loaded && !t.isBusy) View.VISIBLE else View.GONE
    }

    private fun refreshModel() {
        val set = ModelCatalog.SPEECH
        val s = downloads.status
        val state = downloads.store.state(set)
        val mb = 1024 * 1024
        // The screen stays on while a download runs, so the phone does not doze in the middle of it.
        if (s.running) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        when {
            state == ModelStore.State.READY -> {
                modelStatus.text = "✓ " + getString(R.string.setup_model_done)
                modelButton.visibility = View.GONE
            }
            s.running -> {
                modelStatus.text = getString(R.string.setup_model_progress, (s.done / mb).toInt(), (s.total / mb).toInt())
                modelButton.text = getString(R.string.setup_model_cancel)
                modelButton.visibility = View.VISIBLE
            }
            else -> {
                modelStatus.text = when (s.error) {
                    ModelStore.Reason.NETWORK -> getString(R.string.setup_model_error_network)
                    ModelStore.Reason.CHECKSUM -> getString(R.string.setup_model_error_checksum)
                    ModelStore.Reason.STORAGE -> getString(R.string.setup_model_error_storage)
                    else -> if (state == ModelStore.State.PARTIAL) getString(
                        R.string.setup_model_progress,
                        (downloads.store.bytesPresent(set) / mb).toInt(), (set.bytes / mb).toInt(),
                    ) else ""
                }
                modelButton.text = getString(
                    if (state == ModelStore.State.PARTIAL) R.string.setup_model_resume else R.string.setup_model_button
                )
                modelButton.visibility = View.VISIBLE
            }
        }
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

    private fun dp(v: Int) = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics,
    ).toInt()

    private companion object {
        const val REQUEST_MIC = 1
        const val MEMORY_TICK_MS = 1000L
    }
}
