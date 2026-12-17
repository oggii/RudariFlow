package com.rudariflow.voice.bench

import android.app.Activity
import android.os.Bundle
import android.os.Debug
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import android.widget.ScrollView
import android.widget.TextView
import com.google.mediapipe.tasks.audio.audiotranscriber.AudioTranscriber
import com.google.mediapipe.tasks.audio.audiotranscriber.AudioTranscriber.AudioTranscriberOptions
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import java.io.File
import java.util.Locale

/**
 * Debug-only speech benchmark: Parakeet through MediaPipe's AudioTranscriber
 * on the bundled clips. Start over adb:
 *
 *   adb shell am start -n com.rudariflow.voice/.bench.SpeechBenchActivity \
 *       --es delegate cpu --ei runs 3
 *
 * delegate: cpu (default) or gpu. Logcat tag RFSpeech. Keep the screen on:
 * in the background Android moves the app off the big cores.
 */
class SpeechBenchActivity : Activity() {
    private lateinit var view: TextView
    private lateinit var scroll: ScrollView
    private var worker: Thread? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        view = TextView(this).apply {
            textSize = 12f
            setPadding(24, 48, 24, 24)
            setTextIsSelectable(true)
        }
        scroll = ScrollView(this).apply { addView(view) }
        setContentView(scroll)

        val model = intent.getStringExtra("model") ?: DEFAULT_MODEL
        val delegate = intent.getStringExtra("delegate") ?: "cpu"
        val runs = intent.getIntExtra("runs", 3).coerceAtLeast(1)
        worker = Thread({ run(model, delegate, runs) }, "bench").also { it.start() }
    }

    override fun onDestroy() {
        worker?.interrupt()
        super.onDestroy()
    }

    private class Clip(val set: String, val name: String, val pcm: FloatArray, val seconds: Double, val reference: String)

    private fun clips(set: String): List<Clip> =
        assets.list(set).orEmpty().filter { it.endsWith(".wav") }.sorted().map { file ->
            val base = file.removeSuffix(".wav")
            val wav = WavReader.read(assets.open("$set/$file").use { it.readBytes() })
            require(wav.sampleRate == 16_000) { "$file: ${wav.sampleRate} Hz, need 16000" }
            val ref = assets.open("$set/$base.txt").use { it.readBytes().toString(Charsets.UTF_8) }.trim()
            Clip(set, base, wav.samples, wav.seconds, ref)
        }

    private fun run(model: String, delegate: String, runs: Int) {
        val power = getSystemService(PowerManager::class.java)
        val wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RudariFlow:bench")
        wakeLock.acquire(30 * 60 * 1000L)
        var transcriber: AudioTranscriber? = null
        try {
            val path = File(filesDir, "models/$model")
            require(path.exists()) { "model missing: $path" }
            out("START model=$model delegate=$delegate runs=$runs ${memory()}")

            var t = SystemClock.elapsedRealtime()
            val options = AudioTranscriberOptions.builder()
                .setBaseOptions(
                    BaseOptions.builder()
                        .setModelAssetPath(path.absolutePath)
                        .setDelegate(if (delegate == "gpu") Delegate.GPU else Delegate.CPU)
                        .build(),
                )
                .setSampleRateHz(16_000)
                .setEnableInterimResults(false)
                .setCacheDir(cacheDir.absolutePath)
                .build()
            transcriber = AudioTranscriber.createFromOptions(this, options)
            out("LOAD ms=${SystemClock.elapsedRealtime() - t} ${memory()}")

            t = SystemClock.elapsedRealtime()
            transcriber.prewarm()
            out("PREWARM ms=${SystemClock.elapsedRealtime() - t} ${memory()}")

            for (clip in clips("clips") + clips("clips_short")) {
                for (r in 1..runs) {
                    if (Thread.currentThread().isInterrupted) return
                    t = SystemClock.elapsedRealtime()
                    val text = transcriber.transcribe(clip.pcm, true).text.trim()
                    val ms = SystemClock.elapsedRealtime() - t
                    out(
                        String.format(
                            Locale.ROOT,
                            "RESULT set=%s clip=%s audio_s=%.2f run=%d ms=%d rtf=%.3f wer=%.3f thermal=%d text=%s",
                            clip.set, clip.name, clip.seconds, r, ms, ms / 1000.0 / clip.seconds,
                            Wer.rate(clip.reference, text), power.currentThermalStatus, text,
                        ),
                    )
                }
            }
            out("DONE ${memory()}")
        } catch (e: Throwable) {
            Log.e(TAG, "benchmark failed", e)
            out("FAILED $e")
        } finally {
            runCatching { transcriber?.close() }
            if (wakeLock.isHeld) wakeLock.release()
        }
    }

    /** Resident set now and at its peak (VmHWM), plus the native heap in use. */
    private fun memory(): String {
        val status = runCatching { File("/proc/self/status").readLines() }.getOrDefault(emptyList())
        fun mb(key: String) = status.firstOrNull { it.startsWith(key) }
            ?.substringAfter(':')?.trim()?.substringBefore(' ')?.toLongOrNull()?.div(1024) ?: -1
        return "rss_mb=${mb("VmRSS")} peak_rss_mb=${mb("VmHWM")} native_heap_mb=${Debug.getNativeHeapAllocatedSize() / (1024 * 1024)}"
    }

    private fun out(line: String) {
        Log.i(TAG, line)
        runOnUiThread {
            view.append(line + "\n\n")
            scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
        }
    }

    companion object {
        private const val TAG = "RFSpeech"
        private const val DEFAULT_MODEL = "parakeet_tdt_0.6b_v3_5s_i8_stateful.litertlm"
    }
}
