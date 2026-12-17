package com.rudariflow.voice.bench

import android.app.Activity
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import com.rudariflow.voice.ime.Transcriber
import com.rudariflow.voice.text.TextInserter

/**
 * Debug only: runs the keyboard's Transcriber (model load, silence skip) on
 * the bundled clips plus a silent clip, without the microphone. Logs to RFIme
 * (the transcriber's DICTATION lines) and RFCheck (outcomes). Start over adb:
 *
 *   adb shell am start -n com.rudariflow.voice/.bench.TranscriberCheckActivity
 */
class TranscriberCheckActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val t = Transcriber.get(applicationContext)
        val clips = (assets.list("clips").orEmpty().map { "clips/$it" } + assets.list("clips_short").orEmpty().map { "clips_short/$it" })
            .filter { it.endsWith(".wav") }.sorted().map { path ->
                path to WavReader.read(assets.open(path).use { it.readBytes() }).samples
            } + listOf("silence-3s" to FloatArray(48_000))
        Log.i(TAG, "START downloaded=${t.modelDownloaded} clips=${clips.map { it.first }}")
        // Like the panel: transcription is requested right away, the model loads first.
        t.preload()
        fun next(i: Int) {
            if (i >= clips.size) {
                Log.i(TAG, "DONE")
                return
            }
            val (name, pcm) = clips[i]
            val queued = System.currentTimeMillis()
            t.transcribe(pcm, onStarted = {
                Log.i(TAG, "STARTED $name after ${System.currentTimeMillis() - queued} ms (model ${t.modelState})")
            }) { outcome ->
                val shown = if (outcome is Transcriber.Outcome.Text) TextInserter.prepare("", outcome.text) else ""
                Log.i(TAG, "OUTCOME $name $outcome inserted=\"$shown\"")
                next(i + 1)
            }
        }
        next(0)
    }

    private companion object {
        const val TAG = "RFCheck"
    }
}
