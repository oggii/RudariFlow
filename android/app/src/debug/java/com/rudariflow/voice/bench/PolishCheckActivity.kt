package com.rudariflow.voice.bench

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import com.rudariflow.voice.cleanup.CleanupGuard
import com.rudariflow.voice.cleanup.CleanupPolicy
import com.rudariflow.voice.cleanup.Polisher

/**
 * Debug only: runs the keyboard's Polisher (prepare ahead, polish, cancel,
 * time limit) on fixed texts. Logs to RFCheck and RFPolish. Start over adb:
 *
 *   adb shell am start -n com.rudariflow.voice/.bench.PolishCheckActivity
 */
class PolishCheckActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())

    private class Case(val name: String, val language: String, val text: String, val mode: String = "normal")

    private val cases = listOf(
        Case("de_8", "German", "ähm ja ich komme heute etwas später danke dir"),
        Case(
            "de_40", "German",
            "hallo anna ähm ich komme heute etwas später nach hause weil das meeting länger dauert also kannst " +
                "du bitte die kinder um halb vier nein um halb fünf vom kindergarten abholen und ähm vergiss " +
                "nicht die jacke von mia die liegt noch im auto danke dir",
        ),
        Case(
            "en_40", "English",
            "hi mark um thanks for sending the report this morning the numbers look fine but uh could we move " +
                "our call to wednesday no thursday afternoon i have a dentist appointment and you know i would " +
                "rather not rush it let me know what works for you",
        ),
        Case("de_selfcorr", "German", "ähm wir treffen uns am mittwoch äh nein am donnerstag um zehn uhr im büro"),
        Case("cancel", "German", "ähm ja ich komme heute etwas später danke dir und bis morgen dann", "cancel"),
        Case("timeout", "German", "ähm ja ich komme heute etwas später danke dir und bis morgen dann", "timeout"),
        // The engine must still work after a cancel and a time-out.
        Case("after", "German", "ähm ja ich komme heute etwas später danke dir"),
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val polisher = Polisher.get(applicationContext)
        Log.i(TAG, "START downloaded=${polisher.modelDownloaded}")
        fun next(i: Int) {
            if (i >= cases.size) {
                Log.i(TAG, "DONE")
                return
            }
            val c = cases[i]
            polisher.prepare(emptyList())
            // As in the keyboard: the instructions are read while the user speaks.
            main.postDelayed({
                val words = c.text.split(' ').size
                val start = SystemClock.elapsedRealtime()
                val limit = if (c.mode == "timeout") 200L else CleanupPolicy.timeoutMs(words)
                val cancel = polisher.polish(c.text, c.language, emptyList(), limit) { answer ->
                    val ms = SystemClock.elapsedRealtime() - start
                    val checked = answer?.let { CleanupGuard.check(c.text, it) }
                    Log.i(TAG, "RESULT ${c.name} mode=${c.mode} words=$words ms=$ms answer=${answer != null} checked=$checked")
                    // Let a cancelled run wind down before the next one starts.
                    main.postDelayed({ next(i + 1) }, 1500)
                }
                if (c.mode == "cancel") main.postDelayed(cancel, 300)
            }, if (i == 0) 8000 else 2500)
        }
        next(0)
    }

    private companion object {
        const val TAG = "RFCheck"
    }
}
