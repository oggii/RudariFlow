package com.rudariflow.voice.bench

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.TextView
import com.rudariflow.voice.R
import com.rudariflow.voice.ime.MicButton
import com.rudariflow.voice.ime.PanelState

/**
 * Debug only: shows the keyboard panel's layout at the bottom of the screen,
 * to check it renders without enabling the input method. Start over adb:
 *
 *   adb shell am start -n com.rudariflow.voice/.bench.PanelPreviewActivity --es state LISTENING --ef level 0.6
 */
class PanelPreviewActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val panel = layoutInflater.inflate(R.layout.ime_panel, null)
        val state = runCatching { PanelState.valueOf(intent.getStringExtra("state") ?: "IDLE") }
            .getOrDefault(PanelState.IDLE)
        panel.findViewById<MicButton>(R.id.mic).apply {
            this.state = state
            setLevel(intent.getFloatExtra("level", 0f))
        }
        panel.findViewById<TextView>(R.id.status).text = when (state) {
            PanelState.LISTENING -> getString(R.string.status_listening, "0:07")
            PanelState.TRANSCRIBING -> getString(R.string.status_transcribing)
            PanelState.ERROR -> getString(R.string.status_no_speech)
            PanelState.IDLE -> getString(R.string.status_idle)
        }
        panel.findViewById<TextView>(R.id.language).text = getString(R.string.language_auto)
        val root = FrameLayout(this).apply { setBackgroundColor(getColor(R.color.rf_bg)) }
        root.addView(panel, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM,
        ))
        root.fitsSystemWindows = true
        setContentView(root)
    }
}
