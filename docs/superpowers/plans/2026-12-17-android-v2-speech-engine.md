# Android v2, part 2: model download and Parakeet in the keyboard — implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** The voice keyboard dictates with Parakeet through sherpa-onnx, with the model downloaded from the setup screen, and Whisper is gone from the app.

**Architecture:** A pure-Kotlin `ModelStore` downloads and verifies model files; a process-wide `ModelDownloads` runs it for the setup screen. `SherpaEngine` implements a small `SpeechEngine` interface, and the existing `Transcriber` keeps its queue, cancel and idle-release logic but drives that interface. Everything Whisper-specific is deleted, including the native build.

**Tech Stack:** Kotlin 2.4.21, AGP 8.13.2, Gradle 8.13, sherpa-onnx 2.0.4 (local AAR), JUnit 4, the JDK's `com.sun.net.httpserver` for download tests.

**Spec:** `docs/superpowers/specs/2026-12-17-android-voice-keyboard-v2-design.md`, tasks 2 and 3 of its task order. The correction (task 4) and settings/release (task 5) are later plans.

## Global Constraints

- **Worktree:** `E:\claude\rf-android`, branch `feature/android-voice-keyboard`. Gradle runs as `./gradlew.bat` from `/e/claude/rf-android/android` in Git Bash on the home PC, output redirected to a file and grepped (`--console=plain > /tmp/b.log 2>&1; echo exit=$?`).
- **Phone:** Pixel 10 Pro over the server's `phone` CLI. The APK travels PC → `\\100.118.141.78\rudari\.cache\rf-apk\` → server `~/tmp/rf-gate` → `adb install -r`. Only `com.rudariflow.voice` is installed or started; no system setting is changed.
- **Speech model files** (names as stored in the app's `files/models/`, already on the user's phone from the benchmarks), all from `https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/resolve/47ae16ffe8296c615b38407145d645adf5f9e8c0/`:

  | Stored as | Remote file | Bytes | SHA-256 |
  |---|---|---:|---|
  | `sherpa-parakeet-encoder.int8.onnx` | `encoder.int8.onnx` | 653312901 | `269c3819b33395c9a85b68afa6378d76cb52ccb2f38cb9e657285c23e0a1ebe8` |
  | `sherpa-parakeet-decoder.int8.onnx` | `decoder.int8.onnx` | 11845274 | `0222a86147299d4dee90edf95b6d13827edb42ad8b7c9cf0b2582f030937c0b5` |
  | `sherpa-parakeet-joiner.int8.onnx` | `joiner.int8.onnx` | 6355277 | `cbd02f3696e9944970111fb439d9c3fd365a80374565f13f2b9c7007d253fc98` |
  | `sherpa-parakeet-tokens.txt` | `tokens.txt` | 93939 | `d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d` |

- **sherpa-onnx:** `android/app/libs/sherpa-onnx-2.0.4.aar` (git-ignored), from `https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.4/sherpa-onnx-2.0.4.aar`, SHA-256 `1a0408dd0b315e20c2f7a340476c56e5581e923f44e0dc38e9f7750640905efc`. Model type `nemo_transducer`, 4 threads.
- **German strings in Swiss spelling:** ss, never ß.
- **Code, comments and commit messages in English.** `git log origin/feature/android-voice-keyboard..HEAD` before every push.
- **Not in this plan:** AI correction, the AI chip, the dictionary's spelling fix, the settings screen, release signing, README and CHANGELOG.

## File map

| File (under `android/app/src/`) | Action | Responsibility |
|---|---|---|
| `main/java/com/rudariflow/voice/model/ModelCatalog.kt` | create | Which files a model set consists of |
| `main/java/com/rudariflow/voice/model/ModelStore.kt` | create | State of a set on disk; download with resume and checksum |
| `main/java/com/rudariflow/voice/model/ModelDownloads.kt` | create | One background download per process, progress to the main thread |
| `main/java/com/rudariflow/voice/speech/SpeechEngine.kt` | create | The interface the transcriber drives |
| `main/java/com/rudariflow/voice/speech/SherpaEngine.kt` | create | Parakeet through sherpa-onnx |
| `main/java/com/rudariflow/voice/text/LanguageGuess.kt` | create | German or English from a transcript |
| `main/java/com/rudariflow/voice/text/SwissSpelling.kt` | create | ß to ss |
| `main/java/com/rudariflow/voice/ime/Transcriber.kt` | rewrite | Same queue and lifetime logic on `SpeechEngine` |
| `main/java/com/rudariflow/voice/ime/VoiceImeService.kt`, `PanelLogic.kt`, `Plausibility.kt` | modify | No language chip, model-missing state, Whisper-only checks removed |
| `main/java/com/rudariflow/voice/setup/SetupActivity.kt` | modify | Download step |
| `main/java/com/rudariflow/voice/whisper/`, `main/cpp/`, Whisper tests and benchmark activities | delete | — |

---

### Task 1: Model catalogue and store

**Files:**
- Create: `android/app/src/main/java/com/rudariflow/voice/model/ModelCatalog.kt`
- Create: `android/app/src/main/java/com/rudariflow/voice/model/ModelStore.kt`
- Test: `android/app/src/test/java/com/rudariflow/voice/model/ModelStoreTest.kt`

**Interfaces:**
- Consumes: nothing.
- Produces:
  - `data class ModelFile(val name: String, val url: String, val bytes: Long, val sha256: String)`
  - `data class ModelSet(val id: String, val files: List<ModelFile>) { val bytes: Long }`
  - `object ModelCatalog { val SPEECH: ModelSet }`
  - `class ModelStore(dir: File)` with `file(f: ModelFile): File`, `isReady(set: ModelSet): Boolean`, `state(set): State` (`MISSING`, `PARTIAL`, `READY`), `bytesPresent(set): Long`, `download(set, onProgress: (done: Long, total: Long) -> Unit = { _, _ -> }, isCancelled: () -> Boolean = { false }): Result`
  - `sealed class ModelStore.Result { data object Done; data class Failed(val reason: Reason, val detail: String) }`, `enum class ModelStore.Reason { NETWORK, CHECKSUM, STORAGE, CANCELLED }`

- [ ] **Step 1: Write the catalogue**

```kotlin
package com.rudariflow.voice.model

/** One file of a model: where it comes from and what it must be. */
data class ModelFile(val name: String, val url: String, val bytes: Long, val sha256: String)

/** The files one engine needs; all of them or it cannot load. */
data class ModelSet(val id: String, val files: List<ModelFile>) {
    val bytes: Long get() = files.sumOf { it.bytes }
}

object ModelCatalog {
    private const val PARAKEET =
        "https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/resolve/" +
            "47ae16ffe8296c615b38407145d645adf5f9e8c0"

    /** Parakeet TDT 0.6b v3, int8, for sherpa-onnx (671 MB). */
    val SPEECH = ModelSet(
        "speech",
        listOf(
            // The small files first: a broken connection shows before the long download.
            ModelFile(
                "sherpa-parakeet-tokens.txt", "$PARAKEET/tokens.txt", 93_939,
                "d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d",
            ),
            ModelFile(
                "sherpa-parakeet-joiner.int8.onnx", "$PARAKEET/joiner.int8.onnx", 6_355_277,
                "cbd02f3696e9944970111fb439d9c3fd365a80374565f13f2b9c7007d253fc98",
            ),
            ModelFile(
                "sherpa-parakeet-decoder.int8.onnx", "$PARAKEET/decoder.int8.onnx", 11_845_274,
                "0222a86147299d4dee90edf95b6d13827edb42ad8b7c9cf0b2582f030937c0b5",
            ),
            ModelFile(
                "sherpa-parakeet-encoder.int8.onnx", "$PARAKEET/encoder.int8.onnx", 653_312_901,
                "269c3819b33395c9a85b68afa6378d76cb52ccb2f38cb9e657285c23e0a1ebe8",
            ),
        ),
    )
}
```

- [ ] **Step 2: Write the failing tests**

```kotlin
package com.rudariflow.voice.model

import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Collections

class ModelStoreTest {
    private lateinit var server: HttpServer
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
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            val path = ex.requestURI.path
            val range = ex.requestHeaders.getFirst("Range")
            requests.add("$path ${range ?: "-"}")
            val body = bodies[path]
            if (body == null) {
                ex.sendResponseHeaders(500, -1)
            } else if (range != null) {
                val from = range.removePrefix("bytes=").removeSuffix("-").toInt()
                if (from >= body.size) {
                    ex.sendResponseHeaders(416, -1)
                } else {
                    ex.sendResponseHeaders(206, (body.size - from).toLong())
                    ex.responseBody.use { it.write(body, from, body.size - from) }
                }
            } else {
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            ex.close()
        }
        server.start()
        bodies["/a.bin"] = a
        bodies["/b.txt"] = b
    }

    @After
    fun tearDown() {
        server.stop(0)
        dir.deleteRecursively()
    }

    private fun sha(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun url(path: String) = "http://127.0.0.1:${server.address.port}$path"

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
```

- [ ] **Step 3: Run the tests to verify they fail**

```bash
cd /e/claude/rf-android/android
./gradlew.bat :app:testDebugUnitTest --tests "com.rudariflow.voice.model.ModelStoreTest" --console=plain > /tmp/b.log 2>&1; echo exit=$?; grep -n -E "BUILD|^e: " /tmp/b.log | head
```

Expected: `exit=1` with `Unresolved reference 'ModelStore'`.

- [ ] **Step 4: Write the store**

```kotlin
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
```

- [ ] **Step 5: Run the tests to verify they pass**

```bash
./gradlew.bat :app:testDebugUnitTest --tests "com.rudariflow.voice.model.ModelStoreTest" --console=plain > /tmp/b.log 2>&1; echo exit=$?; grep -n -E "BUILD|^e: " /tmp/b.log | head
grep -o 'tests="[0-9]*" skipped="[0-9]*" failures="[0-9]*" errors="[0-9]*"' app/build/test-results/testDebugUnitTest/TEST-com.rudariflow.voice.model.ModelStoreTest.xml
```

Expected: `exit=0`, `tests="8" skipped="0" failures="0" errors="0"`.

- [ ] **Step 6: Commit**

```bash
cd /e/claude/rf-android
git add android/app/src/main/java/com/rudariflow/voice/model android/app/src/test/java/com/rudariflow/voice/model
git commit -m "feat: model catalogue and store with resumable, verified downloads"
```

---

### Task 2: Language guess and Swiss spelling

**Files:**
- Create: `android/app/src/main/java/com/rudariflow/voice/text/LanguageGuess.kt`
- Create: `android/app/src/main/java/com/rudariflow/voice/text/SwissSpelling.kt`
- Modify: `android/app/src/main/java/com/rudariflow/voice/text/Prefs.kt`
- Test: `android/app/src/test/java/com/rudariflow/voice/text/LanguageGuessTest.kt`, `SwissSpellingTest.kt`

**Interfaces:**
- Produces: `LanguageGuess.isGerman(text: String): Boolean`; `SwissSpelling.apply(text: String): String`; `Prefs.swissSpelling: Boolean` (default `true`), `PrefsData.swissSpelling`.

- [ ] **Step 1: Write the failing tests**

`LanguageGuessTest.kt`:

```kotlin
package com.rudariflow.voice.text

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LanguageGuessTest {
    @Test
    fun germanSentences() {
        assertTrue(LanguageGuess.isGerman("Hallo Anna, ich komme heute etwas später nach Hause."))
        assertTrue(LanguageGuess.isGerman("Kannst du bitte die Kinder abholen?"))
        assertTrue(LanguageGuess.isGerman("Danke dir!"))
    }

    @Test
    fun englishSentences() {
        assertFalse(LanguageGuess.isGerman("Hi Mark, thanks for sending the report this morning."))
        assertFalse(LanguageGuess.isGerman("Let me know what works for you."))
        assertFalse(LanguageGuess.isGerman("The numbers look fine."))
    }

    @Test
    fun umlautsCountAsGerman() {
        assertTrue(LanguageGuess.isGerman("Grüsse aus Zürich"))
    }

    @Test
    fun withoutAnyHintItIsGerman() {
        assertTrue(LanguageGuess.isGerman("Hi Mark."))
        assertTrue(LanguageGuess.isGerman(""))
    }
}
```

`SwissSpellingTest.kt`:

```kotlin
package com.rudariflow.voice.text

import org.junit.Assert.assertEquals
import org.junit.Test

class SwissSpellingTest {
    @Test
    fun replacesBothForms() {
        assertEquals("Freundliche Grüsse", SwissSpelling.apply("Freundliche Grüße"))
        assertEquals("STRASSE", SwissSpelling.apply("STRAẞE"))
    }

    @Test
    fun leavesOtherTextAlone() {
        assertEquals("Hi Mark, see you at 5.", SwissSpelling.apply("Hi Mark, see you at 5."))
    }
}
```

- [ ] **Step 2: Run to verify they fail**

```bash
cd /e/claude/rf-android/android
./gradlew.bat :app:testDebugUnitTest --tests "com.rudariflow.voice.text.LanguageGuessTest" --tests "com.rudariflow.voice.text.SwissSpellingTest" --console=plain > /tmp/b.log 2>&1; echo exit=$?; grep -n -E "BUILD|^e: " /tmp/b.log | head -4
```

Expected: `exit=1`, unresolved references `LanguageGuess` and `SwissSpelling`.

- [ ] **Step 3: Write the implementations**

`LanguageGuess.kt`:

```kotlin
package com.rudariflow.voice.text

/**
 * German or English, from a transcript's most common words. The speech model
 * detects the language but does not report it; the app needs it for German or
 * English weekday names in replacements and, later, for the correction prompt.
 */
object LanguageGuess {
    private val GERMAN = setOf(
        "der", "die", "das", "und", "ich", "nicht", "ist", "ein", "eine", "zu", "mit", "auf", "für", "dass",
        "sie", "wir", "du", "es", "den", "dem", "im", "noch", "auch", "bitte", "danke", "heute", "morgen",
        "wie", "was", "kann", "kannst", "um", "von", "aber", "oder", "dir", "mir",
    )
    private val ENGLISH = setOf(
        "the", "and", "is", "to", "of", "you", "that", "it", "for", "with", "on", "this", "have", "are",
        "not", "be", "we", "can", "please", "thanks", "will", "what", "your", "me", "but", "or", "at", "let",
    )
    private val SPLIT = Regex("[^\\p{L}']+")

    /** True for German, and when nothing points either way (the user's main language). */
    fun isGerman(text: String): Boolean {
        var german = text.count { it in "äöüÄÖÜß" } * 2
        var english = 0
        for (word in text.lowercase().split(SPLIT)) {
            if (word in GERMAN) german++
            if (word in ENGLISH) english++
        }
        return german >= english
    }
}
```

`SwissSpelling.kt`:

```kotlin
package com.rudariflow.voice.text

/** Swiss spelling of Standard German: ss in place of ß. */
object SwissSpelling {
    fun apply(text: String): String = text.replace("ß", "ss").replace("ẞ", "SS")
}
```

In `Prefs.kt`: add `val swissSpelling: Boolean = true,` as the last property of `PrefsData`; add to `Prefs`

```kotlin
    /** ss in place of ß in every dictation. */
    var swissSpelling: Boolean
        get() = sp.getBoolean(K_SWISS_SPELLING, d.swissSpelling)
        set(v) = sp.edit().putBoolean(K_SWISS_SPELLING, v).apply()
```

change `snapshot()` to `PrefsData(language, autoStart, autoStopSeconds, switchBack, dictionary, replacements, swissSpelling)` and add `const val K_SWISS_SPELLING = "swissSpelling"` to the companion.

- [ ] **Step 4: Run to verify they pass, with the existing text tests**

```bash
./gradlew.bat :app:testDebugUnitTest --tests "com.rudariflow.voice.text.*" --console=plain > /tmp/b.log 2>&1; echo exit=$?; grep -n -E "BUILD|^e: " /tmp/b.log | head -4
grep -h -o 'tests="[0-9]*" skipped="[0-9]*" failures="[0-9]*" errors="[0-9]*"' app/build/test-results/testDebugUnitTest/TEST-com.rudariflow.voice.text.*.xml
```

Expected: `exit=0`; every line has `failures="0" errors="0"`; `LanguageGuessTest` 4 tests, `SwissSpellingTest` 2.

- [ ] **Step 5: Commit**

```bash
cd /e/claude/rf-android
git add android/app/src/main/java/com/rudariflow/voice/text android/app/src/test/java/com/rudariflow/voice/text
git commit -m "feat: language guess and Swiss spelling for dictations"
```

---

### Task 3: Speech engine on sherpa-onnx, Whisper removed

**Files:**
- Create: `android/app/src/main/java/com/rudariflow/voice/speech/SpeechEngine.kt`, `SherpaEngine.kt`
- Create: `scripts/setup-android.ps1`
- Rewrite: `android/app/src/main/java/com/rudariflow/voice/ime/Transcriber.kt`
- Modify: `android/app/build.gradle.kts`, `android/.gitignore`, `android/app/src/main/AndroidManifest.xml`, `android/app/src/debug/AndroidManifest.xml`, `VoiceImeService.kt`, `PanelLogic.kt`, `Plausibility.kt`, `res/layout/ime_panel.xml`, `res/values/strings.xml`, `res/values-de/strings.xml`, `debug/.../bench/TranscriberCheckActivity.kt`, `debug/.../bench/SherpaBenchActivity.kt`, `test/.../ime/PanelLogicTest.kt`, `test/.../ime/PlausibilityTest.kt`
- Delete: `android/app/src/main/java/com/rudariflow/voice/whisper/` (3 files), `android/app/src/main/cpp/` (tracked files), `android/app/src/test/java/com/rudariflow/voice/whisper/` (2 files), `debug/.../bench/BenchmarkActivity.kt`, `ShortClipCheckActivity.kt`, `SpeechBenchActivity.kt`, `scripts/setup-android-whisper.ps1`, `patches/android-whisper/`

**Interfaces:**
- Consumes: `ModelStore`, `ModelCatalog.SPEECH` (Task 1); `LanguageGuess.isGerman`, `SwissSpelling.apply`, `Prefs.swissSpelling` (Task 2).
- Produces:
  - `interface SpeechEngine { val isLoaded: Boolean; fun load(): Long; fun transcribe(pcm16k: FloatArray): String; fun unload() }`, `class SpeechException(message: String, cause: Throwable? = null) : Exception`
  - `class SherpaEngine(store: ModelStore, threads: Int = 4) : SpeechEngine`
  - `Transcriber.get(context)`, `transcribe(pcm, onStarted, onDone): Job`, `Outcome.Text(text, millis)`, `Outcome.NoSpeech`, `Outcome.Failed(modelMissing, detail)`, `modelDownloaded: Boolean`; `preload`, `cancel`, `onPanelShown`, `onPanelHidden`, `modelState`, `isBusy` unchanged.

- [ ] **Step 1: Write the interface and the engine**

`SpeechEngine.kt`:

```kotlin
package com.rudariflow.voice.speech

/**
 * A speech-to-text model. All calls block and come from one thread (the
 * transcriber's control thread), never from the main thread.
 */
interface SpeechEngine {
    val isLoaded: Boolean

    /** Loads the model unless it is loaded; returns the load time in ms. */
    fun load(): Long

    /** Text for 16 kHz mono samples in [-1, 1], trimmed; empty when nothing was recognised. */
    fun transcribe(pcm16k: FloatArray): String

    /** Frees the model; [load] works again afterwards. */
    fun unload()
}

class SpeechException(message: String, cause: Throwable? = null) : Exception(message, cause)
```

`SherpaEngine.kt`:

```kotlin
package com.rudariflow.voice.speech

import android.os.SystemClock
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.rudariflow.voice.model.ModelCatalog
import com.rudariflow.voice.model.ModelStore

/**
 * Parakeet TDT 0.6b v3 through sherpa-onnx (ONNX Runtime on the CPU). The
 * whole recording is decoded in one piece; the model detects German or
 * English by itself and writes punctuation and capitals.
 */
class SherpaEngine(private val store: ModelStore, private val threads: Int = DEFAULT_THREADS) : SpeechEngine {
    private var recognizer: OfflineRecognizer? = null

    override val isLoaded: Boolean get() = recognizer != null

    override fun load(): Long {
        if (recognizer != null) return 0
        val set = ModelCatalog.SPEECH
        if (!store.isReady(set)) throw SpeechException("the speech model is not downloaded")
        fun path(suffix: String) = store.file(set.files.first { it.name.endsWith(suffix) }).absolutePath
        val start = SystemClock.elapsedRealtime()
        try {
            recognizer = OfflineRecognizer(
                assetManager = null,
                config = OfflineRecognizerConfig(
                    modelConfig = OfflineModelConfig(
                        transducer = OfflineTransducerModelConfig(
                            encoder = path("encoder.int8.onnx"),
                            decoder = path("decoder.int8.onnx"),
                            joiner = path("joiner.int8.onnx"),
                        ),
                        tokens = path("tokens.txt"),
                        modelType = "nemo_transducer",
                        numThreads = threads,
                    ),
                ),
            )
        } catch (e: Throwable) {
            throw SpeechException("could not load the speech model: ${e.message}", e)
        }
        return SystemClock.elapsedRealtime() - start
    }

    override fun transcribe(pcm16k: FloatArray): String {
        val r = recognizer ?: throw SpeechException("no model loaded")
        val stream = r.createStream()
        try {
            stream.acceptWaveform(pcm16k, SAMPLE_RATE)
            r.decode(stream)
            return r.getResult(stream).text.trim()
        } finally {
            stream.release()
        }
    }

    override fun unload() {
        recognizer?.release()
        recognizer = null
    }

    companion object {
        /** Measured on the Pixel 10 Pro: 6 threads gain under 10 % on long clips and lose on short ones. */
        const val DEFAULT_THREADS = 4
        private const val SAMPLE_RATE = 16_000
    }
}
```

- [ ] **Step 2: Rewrite `Transcriber.kt`**

Replace the whole file with:

```kotlin
package com.rudariflow.voice.ime

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.rudariflow.voice.audio.SpeechLevel
import com.rudariflow.voice.model.ModelCatalog
import com.rudariflow.voice.model.ModelStore
import com.rudariflow.voice.speech.SherpaEngine
import com.rudariflow.voice.speech.SpeechEngine
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Runs the speech model for the keyboard: loads it in the background,
 * transcribes one dictation at a time and frees the model after a while
 * unused or under memory pressure.
 *
 * One instance per process ([get]): Android destroys the input method
 * service whenever another keyboard takes over, and the model must survive
 * that. Dictations are queued in order on one control thread, which is the
 * only thread that touches the engine; none is dropped unless its owner
 * cancels it. Results arrive on the main thread.
 */
class Transcriber private constructor(
    private val engine: SpeechEngine,
    private val downloaded: () -> Boolean,
) {
    sealed class Outcome {
        data class Text(
            val text: String,
            /** Speech model time, ms. */
            val millis: Long,
        ) : Outcome()

        /** Silence, noise, or only sound annotations: nothing to insert. */
        data object NoSpeech : Outcome()

        /** [modelMissing]: the model is not downloaded or could not be loaded; otherwise the transcription failed. */
        data class Failed(val modelMissing: Boolean, val detail: String) : Outcome()
    }

    enum class ModelState { NOT_LOADED, LOADING, LOADED, FAILED }

    /** One queued or running dictation; pass it to [cancel]. */
    class Job internal constructor(val id: Int) {
        @Volatile
        internal var cancelled = false
    }

    private val main = Handler(Looper.getMainLooper())

    /** Drives the blocking engine calls in order: load, transcribe, unload. */
    private val control: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "transcriber").apply { priority = Thread.MAX_PRIORITY }
    }

    private val jobIds = AtomicInteger()

    /** Dictations queued or running. */
    private val pending = AtomicInteger()

    @Volatile
    var modelState = ModelState.NOT_LOADED
        private set

    private val releaseIdle = Runnable { release("idle ${KEEP_MODEL_MS / 60_000} min") }

    /** Bumped by every use: a release requested before it is skipped. */
    private val uses = AtomicInteger()

    @Volatile
    private var panelShown = false

    /** True while a dictation is queued or being transcribed. */
    val isBusy: Boolean get() = pending.get() > 0

    /** The speech model's files are on the phone. */
    val modelDownloaded: Boolean get() = downloaded()

    /** The keyboard panel is showing: keep the model, load it if needed. */
    fun onPanelShown() {
        panelShown = true
        preload()
    }

    /** The keyboard panel is gone: free the model after [KEEP_MODEL_MS] unless it is shown again. */
    fun onPanelHidden() {
        panelShown = false
        releaseLater()
    }

    /** Loads the model in the background unless it is loaded or loading; stops a pending idle release. */
    fun preload() {
        main.removeCallbacks(releaseIdle)
        uses.incrementAndGet()
        if (modelState == ModelState.LOADED || modelState == ModelState.LOADING) return
        modelState = ModelState.LOADING
        control.execute { ensureLoaded() }
    }

    /**
     * Queues [pcm] (16 kHz mono). [onStarted] runs (main thread) when the
     * model starts on it, i.e. after a pending model load or an earlier
     * dictation; [onDone] gets the outcome unless the job was cancelled.
     */
    fun transcribe(pcm: FloatArray, onStarted: () -> Unit, onDone: (Outcome) -> Unit): Job {
        main.removeCallbacks(releaseIdle)
        uses.incrementAndGet()
        val job = Job(jobIds.incrementAndGet())
        val ahead = pending.getAndIncrement()
        if (ahead > 0) Log.i(TAG, "DICTATION #${job.id} queued behind $ahead")
        control.execute {
            try {
                val outcome = run(job, pcm) { post(job, onStarted) }
                if (outcome != null) post(job) { onDone(outcome) }
            } finally {
                pending.decrementAndGet()
            }
        }
        return job
    }

    /** Drops [job] (queued or running; its result is not delivered) and logs [reason]. */
    fun cancel(job: Job, reason: String) {
        if (job.cancelled) return
        job.cancelled = true
        Log.i(TAG, "DICTATION #${job.id} cancelled: $reason")
    }

    /** Frees the model after [KEEP_MODEL_MS] unless it is used again before. */
    fun releaseLater() {
        main.removeCallbacks(releaseIdle)
        main.postDelayed(releaseIdle, KEEP_MODEL_MS)
    }

    /** Frees the model (in the background) unless it is used again first or a dictation is pending. */
    fun release(reason: String) {
        main.removeCallbacks(releaseIdle)
        val use = uses.get()
        control.execute {
            if (pending.get() > 0 || uses.get() != use) return@execute
            if (engine.isLoaded) {
                engine.unload()
                Log.i(TAG, "model freed: $reason")
            }
            modelState = ModelState.NOT_LOADED
        }
    }

    /** On the control thread; null when the model is loaded. */
    private fun ensureLoaded(): Outcome.Failed? {
        if (engine.isLoaded) {
            modelState = ModelState.LOADED
            return null
        }
        if (!downloaded()) {
            modelState = ModelState.FAILED
            return Outcome.Failed(modelMissing = true, detail = "the speech model is not downloaded")
        }
        modelState = ModelState.LOADING
        return try {
            val ms = engine.load()
            modelState = ModelState.LOADED
            Log.i(TAG, "model loaded in $ms ms")
            null
        } catch (e: Exception) {
            modelState = ModelState.FAILED
            Log.e(TAG, "model load failed", e)
            Outcome.Failed(modelMissing = true, detail = e.message ?: e.toString())
        }
    }

    /** On the control thread; null when cancelled. */
    private fun run(job: Job, pcm: FloatArray, started: () -> Unit): Outcome? {
        if (job.cancelled) return null
        ensureLoaded()?.let { return it }
        if (job.cancelled) return null
        started()

        val audioS = pcm.size.toFloat() / SpeechLevel.SAMPLE_RATE
        val speechS = SpeechLevel.speechSeconds(pcm)
        if (Plausibility.isSilence(speechS)) {
            Log.i(TAG, "DICTATION #%d audio_s=%.2f speech_s=%.2f skipped=silence".format(job.id, audioS, speechS))
            return Outcome.NoSpeech
        }
        val start = SystemClock.elapsedRealtime()
        val text = try {
            engine.transcribe(pcm)
        } catch (e: Exception) {
            if (job.cancelled) return null
            Log.e(TAG, "transcription failed", e)
            return Outcome.Failed(modelMissing = false, detail = e.message ?: e.toString())
        }
        if (job.cancelled) return null
        val total = SystemClock.elapsedRealtime() - start
        Log.i(
            TAG,
            "DICTATION #%d audio_s=%.2f speech_s=%.2f total_ms=%d words=%d".format(
                job.id, audioS, speechS, total, Plausibility.wordCount(text),
            ),
        )
        return if (text.isBlank() || Plausibility.isNonSpeech(text)) Outcome.NoSpeech else Outcome.Text(text, total)
    }

    private fun post(job: Job, block: () -> Unit) {
        main.post { if (!job.cancelled) block() }
    }

    /** Memory pressure frees the model at once (never while a dictation is pending). */
    private val memoryCallbacks = object : ComponentCallbacks2 {
        override fun onTrimMemory(level: Int) {
            Log.i(TAG, "onTrimMemory($level) shown=$panelShown busy=$isBusy model=$modelState")
            if (PanelLogic.freeModelOnTrim(level) && !panelShown && !isBusy) release("onTrimMemory($level)")
        }

        override fun onConfigurationChanged(newConfig: Configuration) = Unit

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() {
            if (!panelShown && !isBusy) release("onLowMemory")
        }
    }

    companion object {
        private const val TAG = "RFIme"

        /** The model stays loaded this long after the panel hides. */
        const val KEEP_MODEL_MS = 5 * 60 * 1000L

        @Volatile
        private var instance: Transcriber? = null

        /** The process-wide transcriber (created on first use). */
        fun get(context: Context): Transcriber =
            instance ?: synchronized(this) {
                instance ?: run {
                    val app = context.applicationContext
                    val store = ModelStore(File(app.filesDir, "models"))
                    Transcriber(SherpaEngine(store)) { store.isReady(ModelCatalog.SPEECH) }.also {
                        app.registerComponentCallbacks(it.memoryCallbacks)
                        instance = it
                    }
                }
            }
    }
}
```

- [ ] **Step 3: Remove what only Whisper needed from `PanelLogic.kt` and `Plausibility.kt`**

In `PanelLogic.kt` delete the functions `nextLanguage` and `pickModel` and the constant `PREFERRED_MODEL` (with their doc comments). In `Plausibility.kt` delete `needsFullWindow`, `looksRepetitive` and the three constants only they use (`MIN_WORDS_PER_SECOND`, `MIN_SPEECH_FOR_RATE_S`, `MIN_SPEECH_FOR_EMPTY_S`), and replace the object's doc comment with:

```kotlin
/** Checks of a transcript against the recording: silence is not transcribed, sound annotations are not inserted. */
```

and the comment of `isSilence` with `/** True when there is so little sound that there is nothing to transcribe. */`.

In `PanelLogicTest.kt` delete the test methods that call `nextLanguage` and `pickModel`; in `PlausibilityTest.kt` delete the test methods that call `needsFullWindow` or `looksRepetitive`. Remove imports that become unused.

- [ ] **Step 4: Update the keyboard service**

In `VoiceImeService.kt`:

1. Delete the field `languageChip`, the `languageChip = view.findViewById…apply { … }` block in `onCreateInputView`, both calls of `updateLanguageChip()` and the function `updateLanguageChip`.
2. Remove the imports `com.rudariflow.voice.text.Dictionary` and add `com.rudariflow.voice.text.LanguageGuess` and `com.rudariflow.voice.text.SwissSpelling`.
3. In the class doc comment replace "Whisper transcribes on the phone" with "the speech model transcribes on the phone".
4. In `onRecorded`, replace the `transcriber.transcribe(` call with:

```kotlin
        mine = transcriber.transcribe(
            pcm,
            onStarted = { if (job === mine && state == PanelState.TRANSCRIBING) setStatus(getString(R.string.status_transcribing)) },
            onDone = { outcome -> onTranscribed(mine, outcome) },
        )
```

5. In `onTranscribed`, replace `if (!insert(outcome.text, outcome.language)) {` with `if (!insert(outcome.text)) {`, and replace the `is Transcriber.Outcome.Failed ->` branch with:

```kotlin
            is Transcriber.Outcome.Failed -> when {
                !outcome.modelMissing -> showError(R.string.status_failed)
                // Not downloaded: the panel offers the setup screen.
                !transcriber.modelDownloaded -> showReady(currentInputEditorInfo)
                else -> showError(R.string.status_model_failed)
            }
```

6. Replace the function `insert` with:

```kotlin
    /** Swiss spelling, replacements, spacing and capitals, then commit. False when nothing was inserted. */
    private fun insert(text: String): Boolean {
        val ic = currentInputConnection ?: return false.also { Log.w(TAG, "no input connection: result not inserted") }
        val spelled = if (prefs.swissSpelling) SwissSpelling.apply(text) else text
        val replaced = Replacements.apply(
            spelled,
            Replacements.withVariables(prefs.replacements, german = LanguageGuess.isGerman(spelled)),
        )
        val before = ic.getTextBeforeCursor(CONTEXT_CHARS, 0)?.toString().orEmpty()
        val out = TextInserter.prepare(before, replaced)
        if (out.isEmpty()) return false
        ic.commitText(out, 1)
        val after = ic.getTextBeforeCursor(out.length + CONTEXT_CHARS, 0)?.toString().orEmpty()
        lastDictation.record(out, after)
        return true
    }
```

7. Replace `canRecord` and `showReady` with:

```kotlin
    private fun canRecord(info: EditorInfo?): Boolean =
        hasMicPermission() && transcriber.modelDownloaded && !(info != null && PanelLogic.isPasswordField(info.inputType))

    /** Idle panel, or why it can't record here (password field, no permission, no model). */
    private fun showReady(info: EditorInfo?) {
        setState(PanelState.IDLE)
        when {
            info != null && PanelLogic.isPasswordField(info.inputType) -> {
                showMic(enabled = false)
                setStatus(getString(R.string.status_password))
            }
            !hasMicPermission() -> showSetupButton(R.string.open_setup, R.string.status_no_permission)
            !transcriber.modelDownloaded -> showSetupButton(R.string.open_setup_model, R.string.status_model_missing)
            else -> {
                showMic(enabled = true)
                setStatus(getString(R.string.status_idle))
            }
        }
    }

    /** The mic gives way to a button that opens the setup screen. */
    private fun showSetupButton(label: Int, message: Int) {
        mic?.visibility = View.INVISIBLE
        permissionButton?.setText(label)
        permissionButton?.visibility = View.VISIBLE
        setStatus(getString(message))
    }
```

8. In `startListening`, replace the first `if (!hasMicPermission()) {` with `if (!hasMicPermission() || !transcriber.modelDownloaded) {`.

In `res/layout/ime_panel.xml` delete the `<TextView android:id="@+id/language" … />` element.

- [ ] **Step 5: Update the strings**

In `res/values/strings.xml`: delete `key_language`, `language_auto`, `language_de`, `language_en`; replace `status_model_failed`; add the two new ones after it:

```xml
    <string name="status_model_failed">The speech model could not be loaded. Open RudariFlow and check the download.</string>
    <string name="status_model_missing">Speech model not downloaded</string>
    <string name="open_setup_model">Open RudariFlow</string>
```

In `res/values-de/strings.xml`: delete the same four; replace and add:

```xml
    <string name="status_model_failed">Das Sprachmodell lässt sich nicht laden. RudariFlow öffnen und den Download prüfen.</string>
    <string name="status_model_missing">Sprachmodell nicht heruntergeladen</string>
    <string name="open_setup_model">RudariFlow öffnen</string>
```

- [ ] **Step 6: Delete Whisper and the measurement code that is no longer the stack**

```bash
cd /e/claude/rf-android
git rm -r -q android/app/src/main/java/com/rudariflow/voice/whisper android/app/src/test/java/com/rudariflow/voice/whisper
git rm -r -q android/app/src/main/cpp scripts/setup-android-whisper.ps1 patches/android-whisper
git rm -q android/app/src/debug/java/com/rudariflow/voice/bench/BenchmarkActivity.kt android/app/src/debug/java/com/rudariflow/voice/bench/ShortClipCheckActivity.kt android/app/src/debug/java/com/rudariflow/voice/bench/SpeechBenchActivity.kt
rm -rf android/app/src/main/cpp android/app/src/main/assets/models android/app/.cxx
git status --short | head -30
```

Expected: only deletions (`D`) plus the modifications of the earlier steps; no untracked Whisper files remain.

In `android/app/src/debug/AndroidManifest.xml` delete the `<activity>` elements (with their comment lines) of `.bench.BenchmarkActivity`, `.bench.ShortClipCheckActivity` and `.bench.SpeechBenchActivity`, and the `INTERNET` permission with its comment (it moves to the main manifest in Task 4).

- [ ] **Step 7: Update the build**

In `android/app/build.gradle.kts`:

- delete `ndkVersion = "27.2.12479018"`, the `externalNativeBuild { cmake { arguments … } }` block inside `defaultConfig`, the `externalNativeBuild { cmake { path … } }` block and the `androidResources { noCompress += "bin" }` block. Keep `ndk { abiFilters += "arm64-v8a" }`: it keeps only the arm64 libraries of the AARs.
- replace the `dependencies` block with:

```kotlin
dependencies {
    testImplementation("junit:junit:4.13.2")
    // Speech: sherpa-onnx 2.0.4 from its GitHub release, fetched by scripts/setup-android.ps1
    // (sha256 1a0408dd0b315e20c2f7a340476c56e5581e923f44e0dc38e9f7750640905efc); not committed.
    implementation(files("libs/sherpa-onnx-2.0.4.aar"))
    // Correction benchmark only, until the correction is built on it.
    debugImplementation("com.google.ai.edge.litertlm:litertlm-android:0.21.0")
}
```

Replace `android/.gitignore` with:

```
.gradle/
build/
local.properties
keystore.properties
# Fetched by scripts/setup-android.ps1
app/libs/*.aar
```

Create `scripts/setup-android.ps1`:

```powershell
# Fetches what the Android build needs and git does not hold: the sherpa-onnx AAR.
# Usage (from the repo root): powershell -ExecutionPolicy Bypass -File scripts/setup-android.ps1
$ErrorActionPreference = "Stop"

$version = "2.0.4"
$sha256 = "1a0408dd0b315e20c2f7a340476c56e5581e923f44e0dc38e9f7750640905efc"
$url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$version/sherpa-onnx-$version.aar"

$libs = Join-Path $PSScriptRoot "..\android\app\libs"
New-Item -ItemType Directory -Force -Path $libs | Out-Null
$target = Join-Path $libs "sherpa-onnx-$version.aar"

if ((Test-Path $target) -and ((Get-FileHash $target -Algorithm SHA256).Hash.ToLower() -eq $sha256)) {
    Write-Host "sherpa-onnx $version is already there."
    exit 0
}

Write-Host "Downloading sherpa-onnx $version ..."
Invoke-WebRequest -Uri $url -OutFile "$target.part" -UseBasicParsing
$got = (Get-FileHash "$target.part" -Algorithm SHA256).Hash.ToLower()
if ($got -ne $sha256) {
    Remove-Item "$target.part"
    throw "sherpa-onnx-$version.aar: SHA-256 is $got, expected $sha256"
}
Move-Item -Force "$target.part" $target
Write-Host "Done: $target"
```

- [ ] **Step 8: Update the two debug activities that stay**

Replace the body of `TranscriberCheckActivity.kt` below the imports with:

```kotlin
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
```

`SherpaBenchActivity.kt` needs no change (it reads the same file names from `files/models`).

- [ ] **Step 9: Build and run all unit tests**

```bash
cd /e/claude/rf-android/android
./gradlew.bat :app:testDebugUnitTest :app:assembleDebug --console=plain > /tmp/b.log 2>&1; echo exit=$?; grep -n -E "BUILD|^e: |What went wrong" /tmp/b.log | head
grep -h -o 'tests="[0-9]*" skipped="[0-9]*" failures="[0-9]*" errors="[0-9]*"' app/build/test-results/testDebugUnitTest/*.xml | awk -F'"' '{t+=$2;f+=$6;e+=$8} END{print "tests="t" failures="f" errors="e}'
ls -la app/build/outputs/apk/debug/app-debug.apk
unzip -l app/build/outputs/apk/debug/app-debug.apk | grep -E "lib/" | awk '{print $4}'
```

Expected: `exit=0`; `failures=0 errors=0`; the APK is well under 100 MB (the 264 MB Whisper model is gone); the libraries are all under `lib/arm64-v8a/` and include `libsherpa-onnx-jni.so` and `libonnxruntime.so`, not `libwhisper_jni.so` or `libmediapipe_tasks_audio_jni.so`.

- [ ] **Step 10: Check on the phone, without the microphone**

Install (PC → share → server → phone, see Global Constraints), then on the server:

```bash
D=$(phone bg start | grep -o '[0-9]*$')
phone sh "logcat -c; am start -S --display $D --activity-clear-task -n com.rudariflow.voice/.bench.TranscriberCheckActivity"
sleep 25
phone sh "logcat -d -s RFCheck:I RFIme:I" | cut -c34-
phone bg stop
```

Expected: `START downloaded=true …`; a line `model loaded in … ms`; for `clips/de.wav` and `clips/en.wav` an `OUTCOME … Text(text=…` whose text matches the clip's `.txt` with no repeated word; `OUTCOME silence-3s NoSpeech`; `DONE`. `install -r` keeps the models in the app's storage, so nothing is downloaded here.

- [ ] **Step 11: Commit**

```bash
cd /e/claude/rf-android
git add -A android scripts patches
git status --short | head -40
git commit -m "feat: Parakeet through sherpa-onnx replaces Whisper in the voice keyboard"
```

Expected before the commit: no `app/libs/*.aar`, no model file and no build output in the list.

---

### Task 4: Download step in the setup screen

**Files:**
- Create: `android/app/src/main/java/com/rudariflow/voice/model/ModelDownloads.kt`
- Modify: `android/app/src/main/AndroidManifest.xml`, `android/app/src/main/java/com/rudariflow/voice/setup/SetupActivity.kt`, `res/values/strings.xml`, `res/values-de/strings.xml`

**Interfaces:**
- Consumes: `ModelStore`, `ModelSet`, `ModelCatalog.SPEECH` (Task 1).
- Produces: `ModelDownloads.get(context)`, `start(set: ModelSet)`, `cancel()`, `status: Status` (`running`, `setId`, `done`, `total`, `error: ModelStore.Reason?`), `addListener(l: () -> Unit)`, `removeListener(l)`, `store: ModelStore`.

- [ ] **Step 1: Allow the network in the main manifest**

In `android/app/src/main/AndroidManifest.xml` replace the comment and permission lines at the top with:

```xml
    <uses-permission android:name="android.permission.RECORD_AUDIO" />
    <!-- Only for downloading the models from the setup screen; no other request is made. -->
    <uses-permission android:name="android.permission.INTERNET" />
```

- [ ] **Step 2: Write the process-wide download runner**

```kotlin
package com.rudariflow.voice.model

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * One model download at a time for the whole process, so it goes on when the
 * setup screen is left and comes back. Listeners are called on the main thread
 * whenever [status] changes.
 */
class ModelDownloads private constructor(val store: ModelStore) {
    data class Status(
        val running: Boolean = false,
        val setId: String? = null,
        val done: Long = 0,
        val total: Long = 0,
        /** Why the last download of [setId] stopped; null while running or after success. */
        val error: ModelStore.Reason? = null,
    )

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    @Volatile
    var status = Status()
        private set

    @Volatile
    private var cancelRequested = false

    fun addListener(l: () -> Unit) {
        listeners.addIfAbsent(l)
    }

    fun removeListener(l: () -> Unit) {
        listeners.remove(l)
    }

    /** Starts (or continues) downloading [set]; does nothing while a download runs. */
    @Synchronized
    fun start(set: ModelSet) {
        if (status.running) return
        cancelRequested = false
        publish(Status(running = true, setId = set.id, done = store.bytesPresent(set), total = set.bytes))
        Thread({
            val result = store.download(
                set,
                onProgress = { done, total -> publish(Status(running = true, setId = set.id, done = done, total = total)) },
                isCancelled = { cancelRequested },
            )
            val reason = (result as? ModelStore.Result.Failed)?.reason
            Log.i(TAG, "download ${set.id}: $result")
            publish(
                Status(
                    running = false, setId = set.id, done = store.bytesPresent(set), total = set.bytes,
                    error = reason.takeIf { it != ModelStore.Reason.CANCELLED },
                ),
            )
        }, "model-download").start()
    }

    /** Stops the running download; what is there stays and is continued by the next [start]. */
    fun cancel() {
        cancelRequested = true
    }

    private fun publish(s: Status) {
        status = s
        main.post { listeners.forEach { it() } }
    }

    companion object {
        private const val TAG = "RFModels"

        @Volatile
        private var instance: ModelDownloads? = null

        fun get(context: Context): ModelDownloads =
            instance ?: synchronized(this) {
                instance ?: ModelDownloads(ModelStore(File(context.applicationContext.filesDir, "models")))
                    .also { instance = it }
            }
    }
}
```

- [ ] **Step 3: Add the strings**

In `res/values/strings.xml`, replace the two step titles `setup_ime_step` and `setup_test_step` so they start with `3.` and `4.` (text otherwise unchanged), and add before `setup_ime_step`:

```xml
    <string name="setup_model_step">2. Download the speech model (671 MB)</string>
    <string name="setup_model_button">Download</string>
    <string name="setup_model_resume">Continue download</string>
    <string name="setup_model_cancel">Cancel</string>
    <string name="setup_model_done">Speech model ready</string>
    <string name="setup_model_progress">%1$d of %2$d MB</string>
    <string name="setup_model_error_network">Download failed. Check the connection and the app’s Network permission, then continue.</string>
    <string name="setup_model_error_checksum">The downloaded file was damaged and has been removed. Start again.</string>
    <string name="setup_model_error_storage">Not enough free storage.</string>
```

In `res/values-de/strings.xml`, renumber the same two titles and add:

```xml
    <string name="setup_model_step">2. Sprachmodell herunterladen (671 MB)</string>
    <string name="setup_model_button">Herunterladen</string>
    <string name="setup_model_resume">Download fortsetzen</string>
    <string name="setup_model_cancel">Abbrechen</string>
    <string name="setup_model_done">Sprachmodell bereit</string>
    <string name="setup_model_progress">%1$d von %2$d MB</string>
    <string name="setup_model_error_network">Download fehlgeschlagen. Verbindung und die Netzwerk-Berechtigung der App prüfen, dann fortsetzen.</string>
    <string name="setup_model_error_checksum">Die heruntergeladene Datei war beschädigt und wurde entfernt. Neu starten.</string>
    <string name="setup_model_error_storage">Zu wenig freier Speicher.</string>
```

- [ ] **Step 4: Add the step to the setup screen**

In `SetupActivity.kt`:

1. Add the imports `android.view.WindowManager`, `com.rudariflow.voice.model.ModelCatalog`, `com.rudariflow.voice.model.ModelDownloads`, `com.rudariflow.voice.model.ModelStore`.
2. Add the fields:

```kotlin
    private lateinit var modelButton: Button
    private lateinit var modelStatus: TextView
    private lateinit var downloads: ModelDownloads
    private val onDownload: () -> Unit = { refreshModel() }
```

3. In `onCreate`, after `super.onCreate(savedInstanceState)` add `downloads = ModelDownloads.get(this)`, and between the microphone block (after `column.addView(micButton)`) and the keyboard block insert:

```kotlin
        column.addView(text(getString(R.string.setup_model_step), 17f, R.color.rf_text, top = 28))
        modelStatus = text("", 15f, R.color.rf_text_secondary, top = 4)
        column.addView(modelStatus)
        modelButton = button(getString(R.string.setup_model_button)) {
            if (downloads.status.running) downloads.cancel() else downloads.start(ModelCatalog.SPEECH)
        }
        column.addView(modelButton)
```

4. Replace `onResume` and add `onPause` and `refreshModel`:

```kotlin
    override fun onResume() {
        super.onResume()
        downloads.addListener(onDownload)
        refresh()
        refreshModel()
    }

    override fun onPause() {
        downloads.removeListener(onDownload)
        super.onPause()
    }

    private fun refreshModel() {
        val set = ModelCatalog.SPEECH
        val s = downloads.status
        val state = downloads.store.state(set)
        val mb = 1024 * 1024
        // The screen stays on while a download runs, so the phone does not doze in the middle of it.
        if (s.running) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        when {
            state == ModelStore.State.READY -> {
                modelStatus.text = "✓ " + getString(R.string.setup_model_done)
                modelButton.visibility = View.GONE
            }
            s.running -> {
                modelStatus.text = getString(R.string.setup_model_progress, (s.done / mb).toInt(), (s.total / mb).toInt())
                modelButton.text = getString(R.string.setup_model_cancel)
                modelButton.visibility = View.VISIBLE
            }
            else -> {
                modelStatus.text = when (s.error) {
                    ModelStore.Reason.NETWORK -> getString(R.string.setup_model_error_network)
                    ModelStore.Reason.CHECKSUM -> getString(R.string.setup_model_error_checksum)
                    ModelStore.Reason.STORAGE -> getString(R.string.setup_model_error_storage)
                    else -> if (state == ModelStore.State.PARTIAL) getString(
                        R.string.setup_model_progress,
                        (downloads.store.bytesPresent(set) / mb).toInt(), (set.bytes / mb).toInt(),
                    ) else ""
                }
                modelButton.text = getString(
                    if (state == ModelStore.State.PARTIAL) R.string.setup_model_resume else R.string.setup_model_button
                )
                modelButton.visibility = View.VISIBLE
            }
        }
    }
```

5. Replace the class doc comment with:

```kotlin
/**
 * Minimal setup screen: microphone permission, the speech model download,
 * keyboard settings, a test field. The full setup and settings screen
 * replaces it later.
 */
```

- [ ] **Step 5: Build, test, install**

```bash
cd /e/claude/rf-android/android
./gradlew.bat :app:testDebugUnitTest :app:assembleDebug --console=plain > /tmp/b.log 2>&1; echo exit=$?; grep -n -E "BUILD|^e: |What went wrong" /tmp/b.log | head
```

Expected: `exit=0`. Install on the phone (see Global Constraints).

- [ ] **Step 6: Check the download step on the phone**

The models are already on the user's phone, so the real download path is exercised by moving one small file away and back, inside our own app's storage only. On the server:

```bash
D=$(phone bg start com.rudariflow.voice | grep -o '[0-9]*$')
phone --bg ui | head -30          # step 2 shows "✓ Speech model ready" (or the German text)
phone sh "run-as com.rudariflow.voice mv files/models/sherpa-parakeet-tokens.txt files/models/tokens.keep"
phone sh "am start -S --display $D --activity-clear-task -n com.rudariflow.voice/.setup.SetupActivity"
phone --bg ui | head -30          # step 2 now shows the "Continue download" button
phone --bg tapt "Continue download"   # German phone: "Download fortsetzen"
sleep 8
phone --bg ui | head -30          # "✓ Speech model ready" again
phone sh "logcat -d -s RFModels:I | tail -2"
phone sh "run-as com.rudariflow.voice sh -c 'ls -la files/models/sherpa-parakeet-tokens.txt; rm files/models/tokens.keep'"
phone bg stop
```

Expected: the log line `download speech: Done`; the tokens file is back with 93939 bytes. If the download fails with the network error text, the app's Network permission is off on GrapheneOS: report that to the user and do not change the permission.

- [ ] **Step 7: Commit and push**

```bash
cd /e/claude/rf-android
git add android/app/src/main
git commit -m "feat: speech model download step in the setup screen"
git log origin/feature/android-voice-keyboard..HEAD --oneline
git push
```

- [ ] **Step 8: Hand over to the user**

Report what was checked over ADB and what was not. The user then tries the keyboard with real speech: turn on "RudariFlow voice" in the keyboard settings if it is not on (setup step 3), open any text field, tap the stock keyboard's mic key, dictate one short and one long sentence in German and in English. Read `phone sh "logcat -d -s RFIme:I | tail -20"` afterwards for the `DICTATION` lines (audio seconds, total ms, words) and report them. The next plan (the correction) is written only after the user's verdict.
