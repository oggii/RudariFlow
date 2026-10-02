package com.rudariflow.voice.bench

import android.app.Activity
import android.os.Bundle
import android.os.PowerManager
import android.util.Log
import android.view.WindowManager
import android.widget.ScrollView
import android.widget.TextView
import com.rudariflow.voice.ime.Transcriber
import com.rudariflow.voice.whisper.DecodeOptions
import com.rudariflow.voice.whisper.DecodePolicy
import com.rudariflow.voice.whisper.WhisperBudgetException
import com.rudariflow.voice.whisper.WhisperEngine
import java.util.Locale
import java.util.concurrent.CountDownLatch

/**
 * Debug only: short dictations (src/debug/assets/clips_short, 2-3 s with
 * 0.6-2.3 s of speech) at different encoder contexts and decode settings, to
 * find and check the slow outliers seen with a tiny trimmed window. Start
 * over adb:
 *
 *   adb shell am start -n com.rudariflow.voice/.bench.ShortClipCheckActivity \
 *       --es ctx 192,256,384,512 --es modes stock,fast --ei runs 3 --es language de
 *
 * ctx: encoder contexts ("policy" = DecodePolicy.audioCtxFor, "full" = 1500).
 * modes: "stock" = Whisper's temperature fallback, no token cap (the old
 * keyboard pass); "fast" = DecodePolicy's cap, one greedy pass, no budget;
 * "budget300" = like fast with a 300 ms budget (checks the time-budget abort);
 * "pipeline" = the keyboard's Transcriber end to end (ctx ignored).
 * language: "clip" (the name's first two letters), "auto", "de" or "en".
 * dir: the asset folder ("clips" for the long clips); clips: names to run.
 * Logs RESULT lines to RFShort, then DONE.
 */
class ShortClipCheckActivity : Activity() {
    private lateinit var view: TextView
    private lateinit var scroll: ScrollView
    private val engine = WhisperEngine()
    private var worker: Thread? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        view = TextView(this).apply {
            textSize = 11f
            setPadding(24, 48, 24, 24)
        }
        scroll = ScrollView(this).apply { addView(view) }
        setContentView(scroll)

        val ctxs = (intent.getStringExtra("ctx") ?: "policy").split(',').map { it.trim() }
        val modes = (intent.getStringExtra("modes") ?: "stock,fast").split(',').map { it.trim() }
        val runs = intent.getIntExtra("runs", 3).coerceAtLeast(1)
        val language = intent.getStringExtra("language") ?: "clip"
        val only = intent.getStringExtra("clips")?.split(',')?.map { it.trim() }
        val dir = intent.getStringExtra("dir") ?: "clips_short"
        worker = Thread({ run(dir, ctxs, modes, runs, language, only) }, "short-check").also { it.start() }
    }

    override fun onDestroy() {
        worker?.interrupt()
        engine.abort()
        Thread { engine.close() }.start()
        super.onDestroy()
    }

    private fun run(dir: String, ctxs: List<String>, modes: List<String>, runs: Int, language: String, only: List<String>?) {
        val wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RudariFlow:short-check")
        wakeLock.acquire(60 * 60 * 1000L)
        try {
            val clips = assets.list(dir).orEmpty().filter { it.endsWith(".wav") }.sorted()
                .map { it.removeSuffix(".wav") }
                .filter { only == null || it in only }
                .map { name ->
                    val wav = WavReader.read(assets.open("$dir/$name.wav").use { it.readBytes() })
                    val ref = assets.open("$dir/$name.txt").use { it.readBytes().toString(Charsets.UTF_8) }.trim()
                    Triple(name, wav, ref)
                }
            out("START ctx=$ctxs modes=$modes runs=$runs language=$language clips=${clips.map { it.first }}")
            if ("pipeline" in modes) pipeline(clips.map { it.first to it.second.samples }, runs, language)
            val engineModes = modes.filter { it != "pipeline" }
            if (engineModes.isEmpty()) {
                out("DONE")
                return
            }
            val loadMs = engine.load(assets, MODEL)
            out("LOAD ms=$loadMs")
            clips.firstOrNull()?.let { engine.transcribe(it.second.samples, "de", "", DecodePolicy.fastPass(it.second.samples.size)) }

            for ((name, wav, ref) in clips) for (mode in engineModes) for (c in ctxs) {
                val n = wav.samples.size
                val audioCtx = when (c) {
                    "policy" -> DecodePolicy.audioCtxFor(n)
                    "full" -> DecodePolicy.FULL_AUDIO_CTX
                    else -> c.toInt()
                }
                val options = when (mode) {
                    "stock" -> DecodeOptions(audioCtx)
                    "fast" -> DecodeOptions(audioCtx, DecodePolicy.maxTokensFor(n), 0f)
                    "budget300" -> DecodeOptions(audioCtx, DecodePolicy.maxTokensFor(n), 0f, budgetMs = 300)
                    else -> error("unknown mode $mode")
                }
                val lang = if (language == "clip") name.take(2) else language
                for (r in 1..runs) {
                    if (Thread.currentThread().isInterrupted) return
                    val line = try {
                        val t = engine.transcribe(wav.samples, lang, "", options)
                        String.format(
                            Locale.ROOT,
                            "RESULT clip=%s audio_s=%.2f mode=%s audio_ctx=%d lang=%s run=%d ms=%d passes=%d tokens=%d " +
                                "last_pass=%d cap=%d wer=%.2f detected=%s text=%s",
                            name, wav.seconds, mode, audioCtx, lang, r, t.millis, t.passes, t.tokens,
                            t.lastPassTokens, options.maxTokens, Wer.rate(ref, t.text), t.language, t.text,
                        )
                    } catch (e: WhisperBudgetException) {
                        "RESULT clip=$name mode=$mode audio_ctx=$audioCtx run=$r TIMEOUT ms=${e.millis} tokens=${e.tokens}"
                    }
                    out(line)
                }
            }
            out("DONE")
        } catch (e: Throwable) {
            Log.e(TAG, "check failed", e)
            out("FAILED $e")
        } finally {
            if (wakeLock.isHeld) wakeLock.release()
        }
    }

    /** The keyboard's Transcriber, [runs] times per clip; model loaded once. */
    private fun pipeline(clips: List<Pair<String, FloatArray>>, runs: Int, language: String) {
        val t = Transcriber.get(applicationContext)
        t.preload()
        for ((name, pcm) in clips) for (r in 1..runs) {
            if (Thread.currentThread().isInterrupted) return
            val lang = if (language == "clip") name.take(2) else language
            val done = CountDownLatch(1)
            val queued = System.currentTimeMillis()
            var line = ""
            t.transcribe(pcm, lang, "", onStarted = {}) { outcome ->
                line = String.format(
                    Locale.ROOT, "RESULT clip=%s mode=pipeline lang=%s run=%d wall_ms=%d outcome=%s",
                    name, lang, r, System.currentTimeMillis() - queued, outcome,
                )
                done.countDown()
            }
            done.await()
            out(line)
        }
    }

    private fun out(line: String) {
        Log.i(TAG, line)
        runOnUiThread {
            view.append(line + "\n")
            scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
        }
    }

    private companion object {
        const val TAG = "RFShort"
        const val MODEL = "models/ggml-small-q8_0.bin"
    }
}
