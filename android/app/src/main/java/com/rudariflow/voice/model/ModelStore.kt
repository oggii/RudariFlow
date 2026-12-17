package com.rudariflow.voice.model

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * The model files in [dir]: what is there, and downloading what is missing.
 * A file counts once it is complete under its own name; a download in
 * progress lives beside it as NAME.part and is continued, not restarted.
 * No Android classes: [download] blocks and belongs on a background thread.
 */
class ModelStore(private val dir: File) {
    enum class State { MISSING, PARTIAL, READY }

    enum class Reason { NETWORK, CHECKSUM, STORAGE, CANCELLED }

    sealed class Result {
        data object Done : Result()
        data class Failed(val reason: Reason, val detail: String) : Result()
    }

    fun file(f: ModelFile): File = File(dir, f.name)

    private fun part(f: ModelFile): File = File(dir, f.name + ".part")

    private fun complete(f: ModelFile): Boolean = file(f).length() == f.bytes

    /** Every file is there in full. (The checksum was verified when it was downloaded.) */
    fun isReady(set: ModelSet): Boolean = set.files.all(::complete)

    fun state(set: ModelSet): State = when {
        isReady(set) -> State.READY
        set.files.any { file(it).exists() || part(it).exists() } -> State.PARTIAL
        else -> State.MISSING
    }

    /** Bytes of [set] already on the phone, complete files and part files together. */
    fun bytesPresent(set: ModelSet): Long =
        set.files.sumOf { if (complete(it)) it.bytes else part(it).length().coerceAtMost(it.bytes) }

    /**
     * Downloads what is missing of [set], file by file. [onProgress] gets the
     * bytes present and the set's total (call rate: once per megabyte and at
     * the end); [isCancelled] is asked between chunks.
     */
    fun download(
        set: ModelSet,
        onProgress: (done: Long, total: Long) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false },
    ): Result {
        if (!dir.isDirectory && !dir.mkdirs()) return Result.Failed(Reason.STORAGE, "cannot create $dir")
        val missing = set.bytes - bytesPresent(set)
        if (dir.usableSpace < missing) {
            return Result.Failed(Reason.STORAGE, "need $missing bytes, ${dir.usableSpace} free")
        }
        for (f in set.files) {
            if (complete(f)) continue
            file(f).delete() // a file of the wrong size
            val failed = fetch(f, isCancelled) { onProgress(bytesPresent(set), set.bytes) }
            if (failed != null) return failed
        }
        onProgress(set.bytes, set.bytes)
        return Result.Done
    }

    /** Null when [f] is complete and verified. */
    private fun fetch(f: ModelFile, isCancelled: () -> Boolean, progress: () -> Unit): Result.Failed? {
        val part = part(f)
        if (part.length() > f.bytes) part.delete()
        try {
            if (part.length() < f.bytes) {
                var have = part.length()
                val conn = (URL(f.url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 20_000
                    readTimeout = 60_000
                    instanceFollowRedirects = true
                    if (have > 0) setRequestProperty("Range", "bytes=$have-")
                }
                try {
                    when (val code = conn.responseCode) {
                        HttpURLConnection.HTTP_OK -> have = 0 // the server ignored the range: start over
                        HttpURLConnection.HTTP_PARTIAL -> Unit
                        else -> return Result.Failed(Reason.NETWORK, "${f.name}: HTTP $code")
                    }
                    RandomAccessFile(part, "rw").use { out ->
                        out.setLength(have)
                        out.seek(have)
                        conn.inputStream.use { input ->
                            val buf = ByteArray(64 * 1024)
                            var sinceReport = 0
                            while (true) {
                                if (isCancelled()) return Result.Failed(Reason.CANCELLED, f.name)
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                sinceReport += n
                                if (sinceReport >= 1 shl 20) {
                                    sinceReport = 0
                                    progress()
                                }
                            }
                        }
                    }
                } finally {
                    conn.disconnect()
                }
            }
            if (part.length() != f.bytes) {
                return Result.Failed(Reason.NETWORK, "${f.name}: ${part.length()} of ${f.bytes} bytes")
            }
            if (sha256(part) != f.sha256) {
                part.delete()
                return Result.Failed(Reason.CHECKSUM, f.name)
            }
            if (!part.renameTo(file(f))) return Result.Failed(Reason.STORAGE, "cannot rename ${part.name}")
            progress()
            return null
        } catch (e: IOException) {
            return Result.Failed(Reason.NETWORK, "${f.name}: $e")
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
}
