package com.rudariflow.voice.model

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Collections

class ModelStoreTest {
    /** A minimal HTTP server (the JDK's own is not on an Android module's compile classpath). */
    private lateinit var server: ServerSocket
    private lateinit var dir: File
    private lateinit var store: ModelStore

    /** path -> body served; a missing path answers 500. */
    private val bodies = HashMap<String, ByteArray>()

    /** "path range-header" of every request, in order. */
    private val requests = Collections.synchronizedList(ArrayList<String>())

    private val a = ByteArray(300_000) { (it % 251).toByte() }
    private val b = ByteArray(1_000) { (it % 7).toByte() }

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("models").toFile()
        store = ModelStore(dir)
        server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        Thread({
            while (true) {
                val socket = try {
                    server.accept()
                } catch (e: IOException) {
                    return@Thread // the test closed the server
                }
                socket.use(::serve)
            }
        }, "test-http").apply { isDaemon = true }.start()
        bodies["/a.bin"] = a
        bodies["/b.txt"] = b
    }

    /** One request per connection: GET with an optional "Range: bytes=N-". */
    private fun serve(socket: Socket) {
        try {
            val reader = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
            val path = reader.readLine()?.split(' ')?.getOrNull(1) ?: return
            var range: String? = null
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                if (line.startsWith("Range:", ignoreCase = true)) range = line.substringAfter(':').trim()
            }
            requests.add("$path ${range ?: "-"}")
            val out = socket.getOutputStream()
            fun head(status: String, length: Int) =
                out.write("HTTP/1.1 $status\r\nContent-Length: $length\r\nConnection: close\r\n\r\n".toByteArray())
            val body = bodies[path]
            val from = range?.removePrefix("bytes=")?.removeSuffix("-")?.toInt()
            when {
                body == null -> head("500 Internal Server Error", 0)
                from == null -> {
                    head("200 OK", body.size)
                    out.write(body)
                }
                from >= body.size -> head("416 Range Not Satisfiable", 0)
                else -> {
                    head("206 Partial Content", body.size - from)
                    out.write(body, from, body.size - from)
                }
            }
            out.flush()
        } catch (e: IOException) {
            // The client went away (a cancelled download): nothing to do.
        }
    }

    @After
    fun tearDown() {
        server.close()
        dir.deleteRecursively()
    }

    private fun sha(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun url(path: String) = "http://127.0.0.1:${server.localPort}$path"

    private fun set(aSha: String = sha(a)) = ModelSet(
        "test",
        listOf(
            ModelFile("b.txt", url("/b.txt"), b.size.toLong(), sha(b)),
            ModelFile("a.bin", url("/a.bin"), a.size.toLong(), aSha),
        ),
    )

    @Test
    fun downloadsEveryFileAndBecomesReady() {
        val set = set()
        assertEquals(ModelStore.State.MISSING, store.state(set))
        var last = 0L to 0L
        val result = store.download(set, onProgress = { done, total -> last = done to total })
        assertEquals(ModelStore.Result.Done, result)
        assertEquals(ModelStore.State.READY, store.state(set))
        assertTrue(store.isReady(set))
        assertArrayEquals(a, store.file(set.files[1]).readBytes())
        assertArrayEquals(b, store.file(set.files[0]).readBytes())
        assertEquals(set.bytes to set.bytes, last)
        assertFalse(File(dir, "a.bin.part").exists())
    }

    @Test
    fun continuesAPartFileWithARangeRequest() {
        val set = set()
        File(dir, "a.bin.part").writeBytes(a.copyOf(100_000))
        assertEquals(ModelStore.State.PARTIAL, store.state(set))
        assertEquals(100_000L, store.bytesPresent(set))
        assertEquals(ModelStore.Result.Done, store.download(set))
        assertTrue(requests.contains("/a.bin bytes=100000-"))
        assertArrayEquals(a, store.file(set.files[1]).readBytes())
    }

    @Test
    fun aCompletePartFileIsVerifiedWithoutDownloadingAgain() {
        val set = set()
        File(dir, "a.bin.part").writeBytes(a)
        assertEquals(ModelStore.Result.Done, store.download(set))
        assertTrue(store.isReady(set))
    }

    @Test
    fun aWrongChecksumDeletesTheFile() {
        val set = set(aSha = "00".repeat(32))
        val result = store.download(set)
        assertEquals(ModelStore.Reason.CHECKSUM, (result as ModelStore.Result.Failed).reason)
        assertFalse(File(dir, "a.bin").exists())
        assertFalse(File(dir, "a.bin.part").exists())
        assertEquals(ModelStore.State.PARTIAL, store.state(set)) // b.txt is there
        assertFalse(store.isReady(set))
    }

    @Test
    fun aServerErrorIsANetworkFailureAndKeepsWhatIsThere() {
        val set = set()
        File(dir, "a.bin.part").writeBytes(a.copyOf(50_000))
        bodies.remove("/a.bin")
        val result = store.download(set)
        assertEquals(ModelStore.Reason.NETWORK, (result as ModelStore.Result.Failed).reason)
        assertEquals(50_000L, File(dir, "a.bin.part").length())
    }

    @Test
    fun cancellingStopsAndKeepsThePartFile() {
        val set = set()
        var calls = 0
        val result = store.download(set, isCancelled = { ++calls > 3 })
        assertEquals(ModelStore.Reason.CANCELLED, (result as ModelStore.Result.Failed).reason)
        assertFalse(store.isReady(set))
    }

    @Test
    fun aReadySetIsNotRequestedAgain() {
        val set = set()
        store.download(set)
        requests.clear()
        assertEquals(ModelStore.Result.Done, store.download(set))
        assertTrue(requests.isEmpty())
    }

    @Test
    fun aFileOfTheWrongSizeIsNotReady() {
        val set = set()
        File(dir, "b.txt").writeBytes(b)
        File(dir, "a.bin").writeBytes(a.copyOf(10))
        assertFalse(store.isReady(set))
        assertEquals(ModelStore.State.PARTIAL, store.state(set))
    }
}
