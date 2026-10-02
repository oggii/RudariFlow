package com.rudariflow.voice.bench

import android.app.Activity
import android.os.Bundle
import android.os.Debug
import android.os.PowerManager
import android.util.Log
import android.view.WindowManager
import android.widget.ScrollView
import android.widget.TextView
import com.rudariflow.voice.whisper.WhisperEngine
import java.io.File
import java.util.Locale

/**
 * Debug-only whisper benchmark on the bundled clips (src/debug/assets/clips:
 * NAME.wav, 16 kHz mono, with its reference text NAME.txt; the language is the
 * name's first two letters). Start over adb:
 *
 *   adb shell am start -n com.rudariflow.voice/.bench.BenchmarkActivity \
 *       --es model models/ggml-small-q5_1.bin --es threads 4,2,6,8 --ei runs 2 \
 *       --es modes fixed,auto,fixed-full
 *
 * Modes: "fixed" = the clip's language, "auto" = German/English detection;
 * "-full" = encode the full 30 s window instead of a trimmed audio context.
 *
 * Results go to logcat with the tag RFBench, one "RESULT" line per run, then
 * "DONE". The model stays loaded until the activity is destroyed, so the
 * memory can be read with dumpsys meminfo afterwards. Keep the phone's screen
 * on: in the background Android moves the app off the big cores.
 */
class BenchmarkActivity : Activity() {
    private lateinit var view: TextView
    private lateinit var scroll: ScrollView
    private val engine = WhisperEngine()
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
        val threads = (intent.getStringExtra("threads") ?: "4,2,6,8")
            .split(',').mapNotNull { it.trim().toIntOrNull() }
        val runs = intent.getIntExtra("runs", 2).coerceAtLeast(1)
        val modes = (intent.getStringExtra("modes") ?: "fixed,auto,fixed-full").split(',').map { it.trim() }

        worker = Thread({ run(model, threads, runs, modes) }, "bench").also { it.start() }
    }

    override fun onDestroy() {
        worker?.interrupt()
        Thread { engine.close() }.start()
        super.onDestroy()
    }

    private fun run(model: String, threads: List<Int>, runs: Int, modes: List<String>) {
        val power = getSystemService(PowerManager::class.java)
        val wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RudariFlow:bench")
        wakeLock.acquire(30 * 60 * 1000L)
        try {
            out("system_info ${WhisperEngine.systemInfo}")
            out("START model=$model threads=$threads runs=$runs modes=$modes ${memory()}")

            val clips = assets.list("clips").orEmpty().filter { it.endsWith(".wav") }.sorted().map { name ->
                val base = name.removeSuffix(".wav")
                val wav = WavReader.read(assets.open("clips/$name").use { it.readBytes() })
                require(wav.sampleRate == 16_000) { "$name: ${wav.sampleRate} Hz, need 16000" }
                val ref = assets.open("clips/$base.txt").use { it.readBytes().toString(Charsets.UTF_8) }.trim()
                Clip(base, base.take(2), wav.samples, wav.seconds, ref)
            }

            val loadMs = engine.load(assets, model)
            out("LOAD model=$model ms=$loadMs ${memory()}")

            // Warm-up (first touch of the weights, caches): not counted.
            clips.firstOrNull()?.let { c ->
                val t = engine.transcribe(c.pcm, c.lang, "", WhisperEngine.DEFAULT_THREADS)
                out("WARMUP clip=${c.name} ms=${t.millis} ${memory()}")
            }

            for (n in threads) for (clip in clips) for (mode in modes) {
                val lang = if (mode.startsWith("auto")) "auto" else clip.lang
                val trim = !mode.endsWith("-full")
                for (r in 1..runs) {
                    if (Thread.currentThread().isInterrupted) return
                    val t = engine.transcribe(clip.pcm, lang, "", n, trim)
                    if (r == 1) engine.logTimings()
                    val rtf = t.millis / 1000.0 / clip.seconds
                    val wer = Wer.rate(clip.reference, t.text)
                    out(
                        String.format(
                            Locale.ROOT,
                            "RESULT model=%s clip=%s audio_s=%.2f mode=%s audio_ctx=%d threads=%d run=%d ms=%d rtf=%.3f " +
                                "detected=%s wer=%.3f thermal=%d text=%s",
                            model.substringAfterLast('/'), clip.name, clip.seconds, mode, t.audioCtx, n, r, t.millis,
                            rtf, t.language, wer, power.currentThermalStatus, t.text,
                        ),
                    )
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

    private class Clip(val name: String, val lang: String, val pcm: FloatArray, val seconds: Double, val reference: String)

    /** Resident set now and at its peak (VmHWM), plus the native heap in use. */
    private fun memory(): String {
        val status = runCatching { File("/proc/self/status").readLines() }.getOrDefault(emptyList())
        fun kb(key: String) = status.firstOrNull { it.startsWith(key) }
            ?.substringAfter(':')?.trim()?.substringBefore(' ')?.toLongOrNull()?.div(1024) ?: -1
        return "rss_mb=${kb("VmRSS")} peak_rss_mb=${kb("VmHWM")} native_heap_mb=${Debug.getNativeHeapAllocatedSize() / (1024 * 1024)}"
    }

    private fun out(line: String) {
        Log.i(TAG, line)
        runOnUiThread {
            view.append(line + "\n\n")
            scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
        }
    }

    companion object {
        private const val TAG = "RFBench"
        private const val DEFAULT_MODEL = "models/ggml-small-q5_1.bin"
    }
}
