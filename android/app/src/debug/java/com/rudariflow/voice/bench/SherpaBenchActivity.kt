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
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import java.io.File
import java.util.Locale

/**
 * Debug-only speech benchmark: Parakeet through sherpa-onnx (ONNX Runtime,
 * the whole clip decoded in one piece) on the bundled clips. Start over adb:
 *
 *   adb shell am start -n com.rudariflow.voice/.bench.SherpaBenchActivity \
 *       --es threads 4,2,6 --ei runs 3
 *
 * Model files in files/models: sherpa-parakeet-{encoder,decoder,joiner}.int8.onnx
 * and sherpa-parakeet-tokens.txt. Logcat tag RFSherpa. Keep the screen on.
 */
class SherpaBenchActivity : Activity() {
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

        val threads = (intent.getStringExtra("threads") ?: "4")
            .split(',').mapNotNull { it.trim().toIntOrNull() }
        val runs = intent.getIntExtra("runs", 3).coerceAtLeast(1)
        worker = Thread({ run(threads, runs) }, "bench").also { it.start() }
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

    private fun transcribe(recognizer: OfflineRecognizer, pcm: FloatArray): String {
        val stream = recognizer.createStream()
        try {
            stream.acceptWaveform(pcm, 16_000)
            recognizer.decode(stream)
            return recognizer.getResult(stream).text.trim()
        } finally {
            stream.release()
        }
    }

    private fun run(threadCounts: List<Int>, runs: Int) {
        val power = getSystemService(PowerManager::class.java)
        val wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RudariFlow:bench")
        wakeLock.acquire(30 * 60 * 1000L)
        try {
            val dir = File(filesDir, "models")
            fun model(name: String) = File(dir, name).also { require(it.exists()) { "model missing: $it" } }.absolutePath
            val all = clips("clips") + clips("clips_short")
            out("START threads=$threadCounts runs=$runs ${memory()}")

            for (threads in threadCounts) {
                var t = SystemClock.elapsedRealtime()
                val recognizer = OfflineRecognizer(
                    assetManager = null,
                    config = OfflineRecognizerConfig(
                        modelConfig = OfflineModelConfig(
                            transducer = OfflineTransducerModelConfig(
                                encoder = model("sherpa-parakeet-encoder.int8.onnx"),
                                decoder = model("sherpa-parakeet-decoder.int8.onnx"),
                                joiner = model("sherpa-parakeet-joiner.int8.onnx"),
                            ),
                            tokens = model("sherpa-parakeet-tokens.txt"),
                            modelType = "nemo_transducer",
                            numThreads = threads,
                        ),
                    ),
                )
                try {
                    out("LOAD threads=$threads ms=${SystemClock.elapsedRealtime() - t} ${memory()}")

                    // Warm-up (first touch of the weights): not counted.
                    t = SystemClock.elapsedRealtime()
                    transcribe(recognizer, all.first().pcm)
                    out("WARMUP threads=$threads ms=${SystemClock.elapsedRealtime() - t} ${memory()}")

                    for (clip in all) {
                        for (r in 1..runs) {
                            if (Thread.currentThread().isInterrupted) return
                            t = SystemClock.elapsedRealtime()
                            val text = transcribe(recognizer, clip.pcm)
                            val ms = SystemClock.elapsedRealtime() - t
                            out(
                                String.format(
                                    Locale.ROOT,
                                    "RESULT threads=%d set=%s clip=%s audio_s=%.2f run=%d ms=%d rtf=%.3f wer=%.3f thermal=%d text=%s",
                                    threads, clip.set, clip.name, clip.seconds, r, ms, ms / 1000.0 / clip.seconds,
                                    Wer.rate(clip.reference, text), power.currentThermalStatus, text,
                                ),
                            )
                        }
                    }
                } finally {
                    recognizer.release()
                }
            }
            out("DONE ${memory()}")
        } catch (e: Throwable) {
            Log.e(TAG, "benchmark failed", e)
            out("FAILED $e")
        } finally {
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
        private const val TAG = "RFSherpa"
    }
}
