package com.rudariflow.voice.bench

import android.app.Activity
import android.os.Bundle
import android.os.PowerManager
import android.util.Log
import android.view.WindowManager
import android.widget.TextView
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Debug-only: downloads one model file into files/models and checks its
 * SHA-256. Start over adb:
 *
 *   adb shell am start -n com.rudariflow.voice/.bench.ModelFetchActivity \
 *       --es url URL --es name FILE --es sha256 HEX
 *
 * An interrupted download continues from FILE.part when started again.
 * Logcat tag RFFetch: PROGRESS lines, then DONE or FAILED.
 */
class ModelFetchActivity : Activity() {
    private lateinit var view: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        view = TextView(this).apply {
            textSize = 12f
            setPadding(24, 48, 24, 24)
        }
        setContentView(view)

        val url = intent.getStringExtra("url")
        val name = intent.getStringExtra("name")
        val sha = intent.getStringExtra("sha256")?.lowercase()
        if (url == null || name == null || sha == null) {
            out("FAILED need --es url, --es name and --es sha256")
            return
        }
        Thread({ fetch(url, name, sha) }, "fetch").start()
    }

    private fun fetch(url: String, name: String, sha: String) {
        val wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RudariFlow:fetch")
        wakeLock.acquire(60 * 60 * 1000L)
        try {
            val dir = File(filesDir, "models").apply { mkdirs() }
            val target = File(dir, name)
            if (target.exists() && sha256(target) == sha) {
                out("DONE name=$name bytes=${target.length()} already-present")
                return
            }
            val part = File(dir, "$name.part")
            var have = if (part.exists()) part.length() else 0L

            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 60_000
                instanceFollowRedirects = true
                if (have > 0) setRequestProperty("Range", "bytes=$have-")
            }
            val code = conn.responseCode
            when (code) {
                HttpURLConnection.HTTP_OK -> have = 0 // the server ignored the range: start over
                HttpURLConnection.HTTP_PARTIAL -> Unit
                416 -> Unit // the part file is already complete
                else -> {
                    out("FAILED http=$code")
                    return
                }
            }
            if (code != 416) {
                val total = have + conn.contentLengthLong
                out("START name=$name have=$have total=$total")
                RandomAccessFile(part, "rw").use { file ->
                    file.setLength(have)
                    file.seek(have)
                    conn.inputStream.use { input ->
                        val buf = ByteArray(1 shl 20)
                        var nextReport = have + total / 20
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            file.write(buf, 0, n)
                            have += n
                            if (have >= nextReport) {
                                out("PROGRESS name=$name bytes=$have of=$total")
                                nextReport = have + total / 20
                            }
                        }
                    }
                }
            }

            val got = sha256(part)
            if (got != sha) {
                part.delete()
                out("FAILED sha256 got=$got want=$sha (file deleted)")
                return
            }
            if (!part.renameTo(target)) {
                out("FAILED could not rename ${part.name}")
                return
            }
            out("DONE name=$name bytes=${target.length()} sha256=ok")
        } catch (e: Throwable) {
            Log.e(TAG, "fetch failed", e)
            out("FAILED $e (start again to continue)")
        } finally {
            if (wakeLock.isHeld) wakeLock.release()
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(1 shl 20)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun out(line: String) {
        Log.i(TAG, line)
        runOnUiThread { view.append(line + "\n\n") }
    }

    companion object {
        private const val TAG = "RFFetch"
    }
}
