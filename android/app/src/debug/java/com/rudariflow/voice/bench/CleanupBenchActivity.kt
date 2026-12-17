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
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.SamplerConfig
import com.rudariflow.voice.cleanup.CleanupPrompt
import java.io.File
import java.util.Locale

/**
 * Debug-only correction benchmark: Gemma through LiteRT-LM with the app's
 * cleanup prompt on fixed raw transcripts. Start over adb:
 *
 *   adb shell am start -n com.rudariflow.voice/.bench.CleanupBenchActivity \
 *       --es backend cpu --ei runs 3
 *
 * backend: cpu (default) or gpu. Logcat tag RFCleanup. Keep the screen on.
 */
@OptIn(ExperimentalApi::class)
class CleanupBenchActivity : Activity() {
    private lateinit var view: TextView
    private lateinit var scroll: ScrollView
    private var worker: Thread? = null
    private var preface = false
    private var speculative = false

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
        val backend = intent.getStringExtra("backend") ?: "cpu"
        val runs = intent.getIntExtra("runs", 3).coerceAtLeast(1)
        // preface=true: the system prompt is read when the conversation is
        // created (ahead of the dictation), so a dictation only reads its own text.
        preface = intent.getStringExtra("preface") == "true"
        // spec=true: speculative decoding (the model file's built-in drafter).
        speculative = intent.getStringExtra("spec") == "true"
        worker = Thread({ run(model, backend, runs) }, "bench").also { it.start() }
    }

    override fun onDestroy() {
        worker?.interrupt()
        super.onDestroy()
    }

    private class Input(val name: String, val language: String, val text: String)

    /** Raw transcripts as a speech model writes them: fillers, false starts, a self-correction. */
    private val inputs = listOf(
        Input("de_8", "German", "ähm ja ich komme heute etwas später danke dir"),
        Input("en_8", "English", "um yeah let me know what works for you"),
        Input(
            "de_40", "German",
            "hallo anna ähm ich komme heute etwas später nach hause weil das meeting länger dauert also kannst du " +
                "bitte die kinder um halb vier nein um halb fünf vom kindergarten abholen und sozusagen noch brot " +
                "kaufen danke dir",
        ),
        Input(
            "en_40", "English",
            "hi mark um thanks for sending the report this morning the numbers look fine but could we you know " +
                "move our call to wednesday no thursday afternoon and uh please bring the budget sheet let me " +
                "know what works for you",
        ),
        Input(
            "de_90", "German",
            "guten tag herr meier ähm ich melde mich wegen der offerte die wir letzte woche besprochen haben also " +
                "wir haben das intern nochmal angeschaut und halt gemerkt dass wir zwei punkte anpassen müssen " +
                "erstens die lieferfrist die wäre neu sechs wochen statt vier und zweitens ähm der preis für die " +
                "wartung der bleibt gleich aber wir würden gerne quartalsweise abrechnen können sie mir bis " +
                "freitag nein bis donnerstag sagen ob das für sie passt dann schicke ich ihnen die neue version " +
                "vielen dank und freundliche grüsse",
        ),
    )

    private fun run(model: String, backend: String, runs: Int) {
        val power = getSystemService(PowerManager::class.java)
        val wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RudariFlow:bench")
        wakeLock.acquire(30 * 60 * 1000L)
        var engine: Engine? = null
        try {
            val path = File(filesDir, "models/$model")
            require(path.exists()) { "model missing: $path" }
            out("START model=$model backend=$backend preface=$preface spec=$speculative runs=$runs ${memory()}")

            ExperimentalFlags.enableBenchmark = true
            @Suppress("DEPRECATION")
            if (speculative) ExperimentalFlags.enableSpeculativeDecoding = true
            var t = SystemClock.elapsedRealtime()
            engine = Engine(
                EngineConfig(
                    modelPath = path.absolutePath,
                    backend = if (backend == "gpu") Backend.GPU() else Backend.CPU(),
                    cacheDir = cacheDir.path,
                ),
            )
            engine.initialize()
            out("LOAD ms=${SystemClock.elapsedRealtime() - t} ${memory()}")

            val system = CleanupPrompt.system(emptyList())

            // Warm-up (first touch of the weights, compiled kernels): not counted.
            t = SystemClock.elapsedRealtime()
            polish(engine, system, inputs.first())
            out("WARMUP ms=${SystemClock.elapsedRealtime() - t} ${memory()}")

            for (input in inputs) {
                for (r in 1..runs) {
                    if (Thread.currentThread().isInterrupted) return
                    t = SystemClock.elapsedRealtime()
                    val result = polish(engine, system, input)
                    val ms = SystemClock.elapsedRealtime() - t
                    out(
                        String.format(
                            Locale.ROOT,
                            "RESULT backend=%s input=%s words=%d run=%d ms=%d create_ms=%d send_ms=%d %s thermal=%d text=%s",
                            backend, input.name, input.text.split(' ').size, r, ms, result.createMs, result.sendMs,
                            result.stats,
                            power.currentThermalStatus, result.text.replace("\n", "\\n"),
                        ),
                    )
                }
            }
            out("DONE ${memory()}")
        } catch (e: Throwable) {
            Log.e(TAG, "benchmark failed", e)
            out("FAILED $e")
        } finally {
            runCatching { engine?.close() }
            if (wakeLock.isHeld) wakeLock.release()
        }
    }

    private class Polished(val text: String, val stats: String, val createMs: Long, val sendMs: Long)

    /**
     * One dictation in a fresh conversation, as the app will do it. createMs is
     * the time to create the conversation (with preface=true it includes reading
     * the system prompt, which the app can do before the user speaks); sendMs is
     * the time from sending the dictation to the full answer.
     */
    private fun polish(engine: Engine, system: String, input: Input): Polished {
        val config = ConversationConfig(
            systemInstruction = Contents.of(system),
            samplerConfig = SamplerConfig(topK = 40, topP = 0.95, temperature = CleanupPrompt.TEMPERATURE),
            prefillPrefaceOnInit = preface,
            maxOutputToken = CleanupPrompt.maxTokens(input.text),
        )
        val t0 = SystemClock.elapsedRealtime()
        engine.createConversation(config).use { conversation ->
            val t1 = SystemClock.elapsedRealtime()
            val text = conversation.sendMessage(CleanupPrompt.user(input.text, input.language)).toString().trim()
            val t2 = SystemClock.elapsedRealtime()
            val stats = runCatching {
                val b = conversation.getBenchmarkInfo()
                String.format(
                    Locale.ROOT,
                    "prefill_tok=%d decode_tok=%d prefill_tps=%.1f decode_tps=%.1f ttft_s=%.2f",
                    b.lastPrefillTokenCount, b.lastDecodeTokenCount, b.lastPrefillTokensPerSecond,
                    b.lastDecodeTokensPerSecond, b.timeToFirstTokenInSecond,
                )
            }.getOrElse { "stats=unavailable" }
            return Polished(text, stats, t1 - t0, t2 - t1)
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
        private const val TAG = "RFCleanup"
        private const val DEFAULT_MODEL = "gemma-4-E2B-it.litertlm"
    }
}
