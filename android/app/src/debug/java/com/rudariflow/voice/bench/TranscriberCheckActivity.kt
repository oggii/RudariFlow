package com.rudariflow.voice.bench

import android.app.Activity
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import com.rudariflow.voice.ime.Transcriber
import com.rudariflow.voice.text.TextInserter

/**
 * Debug only: runs the keyboard's Transcriber (model load, trimmed window,
 * full-window fallback, silence skip) on the bundled clips plus a silent
 * clip, without the microphone. Logs to RFIme (the transcriber's DICTATION
 * lines) and RFCheck (outcomes). Start over adb:
 *
 *   adb shell am start -n com.rudariflow.voice/.bench.TranscriberCheckActivity --es language auto
 */
class TranscriberCheckActivity : Activity() {
    private var transcriber: Transcriber? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val language = intent.getStringExtra("language") ?: "auto"
        val t = Transcriber(assets)
        transcriber = t
        val clips = assets.list("clips").orEmpty().filter { it.endsWith(".wav") }.sorted().map { name ->
            name to WavReader.read(assets.open("clips/$name").use { it.readBytes() }).samples
        } + listOf("silence-3s" to FloatArray(48_000))
        Log.i(TAG, "START language=$language clips=${clips.map { it.first }}")
        // Like the panel: transcription is requested right away, the model loads first.
        t.preload()
        fun next(i: Int) {
            if (i >= clips.size) {
                Log.i(TAG, "DONE")
                return
            }
            val (name, pcm) = clips[i]
            val queued = System.currentTimeMillis()
            t.transcribe(pcm, language, "", onStarted = {
                Log.i(TAG, "STARTED $name after ${System.currentTimeMillis() - queued} ms (model ${t.modelState})")
            }) { outcome ->
                val shown = if (outcome is Transcriber.Outcome.Text) TextInserter.prepare("", outcome.text) else ""
                Log.i(TAG, "OUTCOME $name $outcome inserted=\"$shown\"")
                next(i + 1)
            }
        }
        next(0)
    }

    override fun onDestroy() {
        transcriber?.close()
        super.onDestroy()
    }

    private companion object {
        const val TAG = "RFCheck"
    }
}
