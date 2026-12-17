# Android v2, part 3: AI correction with Gemma, built to spare the battery — implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A dictation appears at once as underlined draft text and is replaced by Gemma's polished text about one to two seconds later, with the battery rules of the spec built in.

**Architecture:** Pure-Kotlin units decide and check (`CleanupPolicy`, `CleanupGuard`, `DraftSession`, the dictionary's spelling fix) and are unit-tested with fakes. `GemmaEngine` wraps LiteRT-LM behind a `CleanupEngine` interface; a process-wide `Polisher` runs it on one thread with a time limit, cancel and idle release, the way `Transcriber` runs the speech model. `VoiceImeService` wires them to the text field.

**Tech Stack:** Kotlin 2.4.21, AGP 8.13.2, `com.google.ai.edge.litertlm:litertlm-android:0.21.0` (now `implementation`), JUnit 4.

**Spec:** `docs/superpowers/specs/2026-12-17-android-voice-keyboard-v2-design.md`, task 4 of its task order and its section "Battery and memory".

## Global Constraints

- **Worktree, build, phone, APK route, language of code and strings:** as in `2026-12-17-android-v2-speech-engine.md`, Global Constraints.
- **Editing existing files:** they have CRLF line endings; multi-line edits go through a small Python script that asserts each replacement count and keeps the line endings (`MSYS_NO_PATHCONV=1 python -I C:/t/rf-edit/<name>.py E:/claude/rf-android`).
- **Correction model** (already on the user's phone from the benchmarks): `gemma-4-E2B-it.litertlm`, 2481831936 bytes, SHA-256 `3bbd6af6e175fec302cf1a0ebbbf13a0dd15a446215e20abec980042d9f27415`, from `https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/ee5aff3ceb300961612fa38b314dd4ff8dfabea0/gemma-4-E2B-it.litertlm`.
- **Runtime settings as benchmarked:** CPU backend, `prefillPrefaceOnInit = true`, speculative decoding on, temperature `CleanupPrompt.TEMPERATURE`, topK 40, topP 0.95.
- **Battery rules (spec):** Gemma is prepared at recording start; loaded only with the AI chip on; freed 2 minutes after the panel hides; no polish for dictations of up to 3 words or in battery saver mode; no polling, no wake lock; CPU time per dictation in the log.
- **Not in this plan:** the settings screen, the release build, README and CHANGELOG, Gemma E4B.

## File map

| File (under `android/app/src/`) | Action | Responsibility |
|---|---|---|
| `main/.../text/Dictionary.kt` | modify | `applySpelling`: the PC's spelling fix |
| `main/.../text/LanguageGuess.kt` | modify | `score`, `changed` |
| `main/.../cleanup/CleanupPolicy.kt` | create | Whether a dictation is polished, and its time limit |
| `main/.../cleanup/CleanupGuard.kt` | create | The PC's check of the model's answer |
| `main/.../cleanup/CleanupEngine.kt` | create | The interface the polisher drives |
| `main/.../cleanup/GemmaEngine.kt` | create | Gemma through LiteRT-LM |
| `main/.../cleanup/Polisher.kt` | create | One thread, time limit, cancel, idle release |
| `main/.../ime/DraftSession.kt` | create | Draft text in the field until the polish ends |
| `main/.../model/ModelCatalog.kt` | modify | `CLEANUP` set |
| `main/.../ime/Transcriber.kt` | modify | Model-state listener, CPU time in the log |
| `main/.../ime/VoiceImeService.kt`, `res/layout/ime_panel.xml` | modify | Draft-then-polish, AI chip, bottom inset |
| `main/.../setup/SetupActivity.kt` | modify | Second download row, event-driven memory line |
| `debug/.../bench/PolishCheckActivity.kt` | create | Polisher on fixed texts over ADB |

---

### Task 1: The dictionary's spelling fix and the language check

**Files:**
- Modify: `android/app/src/main/java/com/rudariflow/voice/text/Dictionary.kt`, `LanguageGuess.kt`
- Test: `android/app/src/test/java/com/rudariflow/voice/text/DictionaryTest.kt`, `LanguageGuessTest.kt`

**Interfaces:**
- Produces: `Dictionary.applySpelling(text: String, terms: List<String>): String`; `LanguageGuess.score(text): Int` (positive German, negative English), `LanguageGuess.changed(input, output): Boolean`; `isGerman` unchanged.

- [ ] **Step 1: Add the failing tests**

Append to `DictionaryTest`:

```kotlin
    @Test
    fun spellingWritesEntriesAsStored() {
        val terms = listOf("GitHub", "Tauri", "Rudarion", "Polars", "Heinrich")
        assertEquals("ich nutze GitHub und Tauri", Dictionary.applySpelling("ich nutze github und tauri", terms))
        assertEquals("Hallo GitHub!", Dictionary.applySpelling("Hallo git hub!", terms))
        // One letter off is allowed from 8 letters on.
        assertEquals("das Rudarion Projekt", Dictionary.applySpelling("das Rudarian Projekt", terms))
    }

    @Test
    fun spellingLeavesOtherWordsAlone() {
        val terms = listOf("Polars", "Heinrich")
        assertEquals("polar bears", Dictionary.applySpelling("polar bears", terms))
        assertEquals("Heinrichs Auto", Dictionary.applySpelling("Heinrichs Auto", terms))
        assertEquals("nichts davon", Dictionary.applySpelling("nichts davon", terms))
        assertEquals("", Dictionary.applySpelling("", terms))
    }
```

Append to `LanguageGuessTest`:

```kotlin
    @Test
    fun aTranslationCountsAsChanged() {
        val de = "Kannst du bitte die Kinder abholen und mir danach schreiben?"
        val en = "Can you please pick up the children and write to me after that?"
        assertTrue(LanguageGuess.changed(de, en))
        assertTrue(LanguageGuess.changed(en, de))
        assertFalse(LanguageGuess.changed(de, "Kannst du bitte die Kinder abholen? Schreib mir danach."))
        // Too little to tell: not a change.
        assertFalse(LanguageGuess.changed("Okay.", "OK."))
    }
```

- [ ] **Step 2: Run to verify they fail** (`--tests "com.rudariflow.voice.text.*"`): unresolved `applySpelling`, `changed`.

- [ ] **Step 3: Implement**

In `Dictionary.kt`, replace the last paragraph of the class comment ("Not ported: apply_spelling …") with "`applySpelling` is the PC's `dictionary::apply_spelling`." and add inside the object:

```kotlin
    private class Match(val start: Int, val end: Int, val tokens: Int, val exact: Boolean, val term: Int)

    /**
     * Writes dictionary entries the way they are stored wherever [text] has
     * them in another form: other case, spaces, hyphens or apostrophes, ß/ss,
     * or, for longer entries, a letter or two off. Word forms that only add or
     * drop an ending ("Heinrichs" for "Heinrich") are left alone.
     */
    fun applySpelling(text: String, terms: List<String>): String {
        // Words with their spans, punctuation around them excluded.
        val words = ArrayList<IntArray>()
        var pos = 0
        for (token in text.split(WS)) {
            if (token.isEmpty()) continue
            val start = text.indexOf(token, pos)
            pos = start + token.length
            val lead = token.indexOfFirst { it.isLetterOrDigit() }
            if (lead < 0) continue
            words.add(intArrayOf(start + lead, start + token.indexOfLast { it.isLetterOrDigit() } + 1))
        }
        val found = ArrayList<Match>()
        terms.forEachIndexed { index, term ->
            val folded = fold(term)
            if (folded.isEmpty()) return@forEachIndexed
            val termWords = term.split(WS).count { it.isNotEmpty() }.coerceAtLeast(1)
            val typos = allowedTypos(folded.length)
            for (len in (termWords - 1).coerceAtLeast(1)..termWords + 1) {
                for (first in 0..words.size - len) {
                    val start = words[first][0]
                    val end = words[first + len - 1][1]
                    val span = fold(text.substring(start, end))
                    val exact = span == folded
                    val near = !exact && typos > 0 && !span.startsWith(folded) && !folded.startsWith(span) &&
                        levenshtein(span, folded) <= typos
                    if (exact || near) found.add(Match(start, end, len, exact, index))
                }
            }
        }
        // Leftmost first; at the same place prefer exact, then longer matches.
        found.sortWith(compareBy<Match> { it.start }.thenByDescending { it.exact }.thenByDescending { it.tokens })
        val out = StringBuilder(text.length)
        var cursor = 0
        for (m in found) {
            if (m.start < cursor) continue
            out.append(text, cursor, m.start).append(terms[m.term])
            cursor = m.end
        }
        return out.append(text, cursor, text.length).toString()
    }

    /** Lower case, accents and ß folded, everything but letters and digits dropped. */
    private fun fold(s: String): String {
        val out = StringBuilder(s.length)
        for (c in s.lowercase()) {
            when (c) {
                'ß' -> out.append("ss")
                'ä', 'à', 'á', 'â', 'ã', 'å' -> out.append('a')
                'ö', 'ò', 'ó', 'ô', 'õ' -> out.append('o')
                'ü', 'ù', 'ú', 'û' -> out.append('u')
                'é', 'è', 'ê', 'ë' -> out.append('e')
                'í', 'ì', 'î', 'ï' -> out.append('i')
                'ç' -> out.append('c')
                'ñ' -> out.append('n')
                else -> if (c.isLetterOrDigit()) out.append(c)
            }
        }
        return out.toString()
    }

    /** Letters that may differ: none for short entries, one from 8 folded characters, two from 12. */
    private fun allowedTypos(foldedLength: Int): Int = when {
        foldedLength < 8 -> 0
        foldedLength < 12 -> 1
        else -> 2
    }

    private fun levenshtein(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        for (i in a.indices) {
            val cur = IntArray(b.length + 1)
            cur[0] = i + 1
            for (j in b.indices) {
                val cost = if (a[i] != b[j]) 1 else 0
                cur[j + 1] = minOf(prev[j] + cost, prev[j + 1] + 1, cur[j] + 1)
            }
            prev = cur
        }
        return prev[b.length]
    }
```

In `LanguageGuess.kt`, replace `isGerman` with:

```kotlin
    /** Positive for German, negative for English, by how many hints. */
    fun score(text: String): Int {
        var score = text.count { it in "äöüÄÖÜß" } * 2
        for (word in text.lowercase().split(SPLIT)) {
            if (word in GERMAN) score++
            if (word in ENGLISH) score--
        }
        return score
    }

    /** True for German, and when nothing points either way (the user's main language). */
    fun isGerman(text: String): Boolean = score(text) >= 0

    /** True when [output] is clearly in the other language than [input] (a translation). */
    fun changed(input: String, output: String): Boolean {
        val a = score(input)
        val b = score(output)
        return (a >= CLEAR && b <= -CLEAR) || (a <= -CLEAR && b >= CLEAR)
    }

    private const val CLEAR = 2
```

- [ ] **Step 4: Run to verify they pass**; every `TEST-com.rudariflow.voice.text.*.xml` has `failures="0" errors="0"`.

- [ ] **Step 5: Commit** — `feat: the dictionary's spelling fix and a language-change check`

---

### Task 2: Policy and guard for the correction

**Files:**
- Create: `android/app/src/main/java/com/rudariflow/voice/cleanup/CleanupPolicy.kt`, `CleanupGuard.kt`
- Test: `android/app/src/test/java/com/rudariflow/voice/cleanup/CleanupPolicyTest.kt`, `CleanupGuardTest.kt`

**Interfaces:**
- Produces: `CleanupPolicy.skip(aiOn: Boolean, modelReady: Boolean, powerSave: Boolean, words: Int): CleanupPolicy.Skip?` (`OFF`, `NO_MODEL`, `POWER_SAVE`, `SHORT`; null = polish), `CleanupPolicy.timeoutMs(words: Int): Long`, `CleanupPolicy.MIN_WORDS = 4`; `CleanupGuard.check(input: String, output: String): CleanupGuard.Result` (`Ok(text)` or `Rejected(reason)`).

- [ ] **Step 1: Write the failing tests**

```kotlin
package com.rudariflow.voice.cleanup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CleanupPolicyTest {
    @Test
    fun polishesANormalDictation() {
        assertNull(CleanupPolicy.skip(aiOn = true, modelReady = true, powerSave = false, words = 4))
    }

    @Test
    fun skipsInOrderOfCheapestReason() {
        assertEquals(CleanupPolicy.Skip.OFF, CleanupPolicy.skip(false, true, false, 40))
        assertEquals(CleanupPolicy.Skip.NO_MODEL, CleanupPolicy.skip(true, false, false, 40))
        assertEquals(CleanupPolicy.Skip.POWER_SAVE, CleanupPolicy.skip(true, true, true, 40))
        assertEquals(CleanupPolicy.Skip.SHORT, CleanupPolicy.skip(true, true, false, 3))
    }

    @Test
    fun timeLimitIsThePcRuleForTheCpu() {
        assertEquals(5_150L, CleanupPolicy.timeoutMs(1))
        assertEquals(11_000L, CleanupPolicy.timeoutMs(40))
        assertEquals(20_000L, CleanupPolicy.timeoutMs(500))
    }
}
```

```kotlin
package com.rudariflow.voice.cleanup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CleanupGuardTest {
    private fun ok(input: String, output: String) = (CleanupGuard.check(input, output) as CleanupGuard.Result.Ok).text

    private fun rejected(input: String, output: String) = CleanupGuard.check(input, output) is CleanupGuard.Result.Rejected

    private val long = "also ich wollte dir nur kurz sagen dass ich heute etwas später komme weil das meeting länger " +
        "dauert und ich danach noch einkaufen muss bevor die läden schliessen"

    @Test
    fun keepsANormalAnswer() {
        assertEquals("Ich komme heute später.", ok("ähm ich komme heute später", "  Ich komme heute später.\n"))
    }

    @Test
    fun stripsWrappersTheModelAdds() {
        assertEquals("Ich komme später.", ok("ich komme später", "<dictation>\nIch komme später.\n</dictation>"))
        assertEquals("Ich komme später.", ok("ich komme später", "\"Ich komme später.\""))
        assertEquals("Ich komme später.", ok("ich komme später", "<think>hm</think>Ich komme später."))
        // Quotes the speaker dictated stay.
        assertEquals("\"Ja\", sagte er.", ok("\"ja\" sagte er", "\"Ja\", sagte er."))
    }

    @Test
    fun rejectsEmptyTooLongAndTooShort() {
        assertTrue(rejected("ich komme später", ""))
        assertTrue(rejected("ich komme später", "<think>nothing else"))
        assertTrue(rejected("ja", "x".repeat(2 * 2 + 81 + 5)))
        assertTrue(rejected(long, "Ich komme später."))
    }

    @Test
    fun rejectsATranslation() {
        assertTrue(
            rejected(
                "kannst du bitte die kinder abholen und mir danach schreiben",
                "Can you please pick up the children and write to me after that?",
            ),
        )
    }
}
```

- [ ] **Step 2: Run to verify they fail** (`--tests "com.rudariflow.voice.cleanup.*"`).

- [ ] **Step 3: Implement**

`CleanupPolicy.kt`:

```kotlin
package com.rudariflow.voice.cleanup

import kotlin.math.min

/** Whether a dictation gets the AI correction, and how long that may take. */
object CleanupPolicy {
    enum class Skip { OFF, NO_MODEL, POWER_SAVE, SHORT }

    /** Dictations with fewer words go in as spoken: the speech model already punctuates and capitalises. */
    const val MIN_WORDS = 4

    /** Why this dictation is not polished, or null when it is. */
    fun skip(aiOn: Boolean, modelReady: Boolean, powerSave: Boolean, words: Int): Skip? = when {
        !aiOn -> Skip.OFF
        !modelReady -> Skip.NO_MODEL
        powerSave -> Skip.POWER_SAVE
        words < MIN_WORDS -> Skip.SHORT
        else -> null
    }

    /** The PC app's limit on the CPU: 5 s plus 150 ms per word, at most 20 s. */
    fun timeoutMs(words: Int): Long = min(5_000L + 150L * words, 20_000L)
}
```

`CleanupGuard.kt`:

```kotlin
package com.rudariflow.voice.cleanup

import com.rudariflow.voice.text.LanguageGuess

/**
 * Checks the model's answer before it replaces the draft: the PC app's
 * `guard` (src-tauri/src/ai_cleanup.rs) without its replacement placeholders.
 */
object CleanupGuard {
    sealed class Result {
        data class Ok(val text: String) : Result()
        data class Rejected(val reason: String) : Result()
    }

    private val QUOTES = listOf('"' to '"', '“' to '”', '„' to '“', '«' to '»', '\'' to '\'')
    private val WS = Regex("\\s+")

    fun check(input: String, output: String): Result {
        var out = stripThink(output).trim()
        out = out.removePrefix("<dictation>").trim().removeSuffix("</dictation>").trim()
        val raw = input.trim()
        for ((open, close) in QUOTES) {
            if (out.length >= 2 && out.first() == open && out.last() == close && raw.firstOrNull() != open) {
                out = out.substring(1, out.length - 1).trim()
                break
            }
        }
        return when {
            out.isEmpty() -> Result.Rejected("empty answer")
            out.length > raw.length * 2.5f + 80f -> Result.Rejected("answer much longer than the dictation")
            raw.split(WS).count { it.isNotEmpty() } > 20 && out.length < raw.length * 0.3f ->
                Result.Rejected("answer much shorter than the dictation")
            LanguageGuess.changed(raw, out) -> Result.Rejected("the answer is in another language than the dictation")
            else -> Result.Ok(out)
        }
    }

    /** Removes `<think>…</think>` blocks; an unclosed block is dropped to the end. */
    private fun stripThink(s: String): String {
        var out = s
        while (true) {
            val start = out.indexOf("<think>")
            if (start < 0) return out
            val end = out.indexOf("</think>", start)
            out = if (end < 0) out.substring(0, start) else out.removeRange(start, end + "</think>".length)
        }
    }
}
```

- [ ] **Step 4: Run to verify they pass.**
- [ ] **Step 5: Commit** — `feat: policy and answer check for the AI correction`

---

### Task 3: Draft session

**Files:**
- Create: `android/app/src/main/java/com/rudariflow/voice/ime/DraftSession.kt`
- Test: `android/app/src/test/java/com/rudariflow/voice/ime/DraftSessionTest.kt`

**Interfaces:**
- Consumes: `CleanupGuard.check`.
- Produces:
  - `interface DraftSession.Field { fun setDraft(text: String); fun commit(text: String); fun keepDraft() }`
  - `fun interface DraftSession.Runner { fun polish(spoken: String, onDone: (String?) -> Unit): () -> Unit }` (returns a cancel function; `onDone(null)` = failed or timed out)
  - `class DraftSession(field, runner, log: (String) -> Unit = {})` with `start(spoken: String, format: (String) -> String, onEnd: (finalText: String, polished: Boolean) -> Unit)`, `abandon(reason: String)`, `val isPending: Boolean`.

- [ ] **Step 1: Write the failing tests**

```kotlin
package com.rudariflow.voice.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DraftSessionTest {
    private val events = ArrayList<String>()
    private var deliver: ((String?) -> Unit)? = null

    private val field = object : DraftSession.Field {
        override fun setDraft(text: String) { events.add("draft:$text") }
        override fun commit(text: String) { events.add("commit:$text") }
        override fun keepDraft() { events.add("keep") }
    }
    private val runner = DraftSession.Runner { spoken, onDone ->
        events.add("polish:$spoken")
        deliver = onDone
        return@Runner { events.add("cancel") }
    }
    private val session = DraftSession(field, runner)
    private val format: (String) -> String = { " $it" }
    private val end: (String, Boolean) -> Unit = { text, polished -> events.add("end:$text:$polished") }

    @Test
    fun polishedTextReplacesTheDraft() {
        session.start("ähm ich komme später", format, end)
        assertTrue(session.isPending)
        deliver!!("Ich komme später.")
        assertEquals(
            listOf("draft: ähm ich komme später", "polish:ähm ich komme später", "commit: Ich komme später.", "end: Ich komme später.:true"),
            events,
        )
        assertFalse(session.isPending)
    }

    @Test
    fun aFailedPolishKeepsTheDraft() {
        session.start("ich komme später", format, end)
        deliver!!(null)
        assertEquals("keep", events[2])
        assertEquals("end: ich komme später:false", events[3])
    }

    @Test
    fun anImplausibleAnswerKeepsTheDraft() {
        session.start("ich komme später", format, end)
        deliver!!("")
        assertEquals("keep", events[2])
    }

    @Test
    fun abandoningKeepsTheDraftAndIgnoresALateAnswer() {
        session.start("ich komme später", format, end)
        session.abandon("typed")
        assertEquals(listOf("keep", "cancel", "end: ich komme später:false"), events.drop(2))
        deliver!!("Ich komme später.")
        assertEquals(5, events.size)
    }

    @Test
    fun aNewDictationAbandonsThePendingOne() {
        session.start("eins zwei drei vier", format, end)
        val first = deliver!!
        session.start("fünf sechs sieben acht", format, end)
        first("Eins, zwei, drei, vier.")
        assertEquals("keep", events[2])
        assertEquals("draft: fünf sechs sieben acht", events[5])
        assertTrue(session.isPending)
    }

    @Test
    fun abandoningWithNothingPendingDoesNothing() {
        session.abandon("typed")
        assertTrue(events.isEmpty())
    }
}
```

- [ ] **Step 2: Run to verify it fails** (`--tests "com.rudariflow.voice.ime.DraftSessionTest"`).

- [ ] **Step 3: Implement**

```kotlin
package com.rudariflow.voice.ime

import com.rudariflow.voice.cleanup.CleanupGuard

/**
 * One dictation between "raw text is in the field as a draft" and "final text
 * is committed". The draft stays as it is when the polish fails, times out,
 * gives an implausible answer, or the user goes on (types, moves the cursor,
 * dictates again): text is never lost and never changes under the user's hands.
 * All calls on the main thread.
 */
class DraftSession(
    private val field: Field,
    private val runner: Runner,
    private val log: (String) -> Unit = {},
) {
    /** The text field, reduced to what a draft needs. */
    interface Field {
        /** Shows [text] as composing (underlined) text at the cursor. */
        fun setDraft(text: String)

        /** Replaces the draft with [text] and ends composing. */
        fun commit(text: String)

        /** Ends composing; the draft stays as normal text. */
        fun keepDraft()
    }

    fun interface Runner {
        /** Starts polishing; [onDone] gets the model's answer or null. Returns a function that cancels. */
        fun polish(spoken: String, onDone: (String?) -> Unit): () -> Unit
    }

    private class Pending(val draft: String, val onEnd: (String, Boolean) -> Unit) {
        var cancel: () -> Unit = {}
    }

    private var pending: Pending? = null

    val isPending: Boolean get() = pending != null

    /**
     * Puts `format(spoken)` into the field as a draft and starts the polish.
     * [format] turns spoken or polished text into what is inserted
     * (replacements, spacing, capitals); [onEnd] gets the committed text.
     */
    fun start(spoken: String, format: (String) -> String, onEnd: (finalText: String, polished: Boolean) -> Unit) {
        abandon("new dictation")
        val mine = Pending(format(spoken), onEnd)
        pending = mine
        field.setDraft(mine.draft)
        mine.cancel = runner.polish(spoken) { answer ->
            if (pending !== mine) return@polish
            pending = null
            val checked = answer?.let { CleanupGuard.check(spoken, it) }
            if (checked is CleanupGuard.Result.Ok) {
                val out = format(checked.text)
                field.commit(out)
                mine.onEnd(out, true)
            } else {
                log("polish dropped: ${(checked as? CleanupGuard.Result.Rejected)?.reason ?: "no answer"}")
                field.keepDraft()
                mine.onEnd(mine.draft, false)
            }
        }
    }

    /** The user went on: the draft stays, the polish is cancelled. */
    fun abandon(reason: String) {
        val mine = pending ?: return
        pending = null
        log("polish abandoned: $reason")
        field.keepDraft()
        mine.cancel()
        mine.onEnd(mine.draft, false)
    }
}
```

- [ ] **Step 4: Run to verify it passes** (6 tests).
- [ ] **Step 5: Commit** — `feat: draft session, the raw text stays unless a checked polish arrives`

---

### Task 4: Gemma engine, polisher, and a check on the phone

**Files:**
- Create: `android/app/src/main/java/com/rudariflow/voice/cleanup/CleanupEngine.kt`, `GemmaEngine.kt`, `Polisher.kt`
- Create: `android/app/src/debug/java/com/rudariflow/voice/bench/PolishCheckActivity.kt`
- Modify: `android/app/src/main/java/com/rudariflow/voice/model/ModelCatalog.kt`, `android/app/build.gradle.kts`, `android/app/src/main/AndroidManifest.xml`, `android/app/src/debug/AndroidManifest.xml`

**Interfaces:**
- Produces:
  - `ModelCatalog.CLEANUP: ModelSet` (id `"cleanup"`)
  - `interface CleanupEngine { val isLoaded: Boolean; fun load(): Long; fun prepare(dictionary: List<String>); fun polish(spoken: String, language: String?, dictionary: List<String>): String; fun cancel(); fun unload() }`, `class CleanupException`
  - `Polisher.get(context)`, `modelDownloaded`, `isLoaded`, `prepare(dictionary)`, `polish(spoken, language, dictionary, timeoutMs, onDone: (String?) -> Unit): () -> Unit`, `onPanelHidden()`, `release(reason)`, `var onStateChanged: (() -> Unit)?`

- [ ] **Step 1: Catalogue and build**

In `ModelCatalog.kt` add:

```kotlin
    /** Gemma 4 E2B for LiteRT-LM (2.5 GB). */
    val CLEANUP = ModelSet(
        "cleanup",
        listOf(
            ModelFile(
                "gemma-4-E2B-it.litertlm",
                "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/" +
                    "ee5aff3ceb300961612fa38b314dd4ff8dfabea0/gemma-4-E2B-it.litertlm",
                2_481_831_936,
                "3bbd6af6e175fec302cf1a0ebbbf13a0dd15a446215e20abec980042d9f27415",
            ),
        ),
    )
```

In `build.gradle.kts` replace the two LiteRT-LM lines with:

```kotlin
    // Correction: Gemma through LiteRT-LM.
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.21.0")
```

Move the two `<uses-native-library …>` lines (with their comment) from the debug manifest into the main manifest's `<application>`.

- [ ] **Step 2: Interface and engine**

`CleanupEngine.kt`:

```kotlin
package com.rudariflow.voice.cleanup

/**
 * A model that polishes dictated text. [load], [prepare], [polish] and
 * [unload] block and come from one thread (the polisher's); [cancel] may come
 * from any thread.
 */
interface CleanupEngine {
    val isLoaded: Boolean

    /** Loads the model unless it is loaded; returns the load time in ms. */
    fun load(): Long

    /** Reads the instructions for the next dictation ahead of it, so [polish] only reads the dictation. */
    fun prepare(dictionary: List<String>)

    /** The model's answer for [spoken]; [language] is "German", "English" or null. */
    fun polish(spoken: String, language: String?, dictionary: List<String>): String

    /** Stops a running [polish], which then throws or returns early. */
    fun cancel()

    fun unload()
}

class CleanupException(message: String, cause: Throwable? = null) : Exception(message, cause)
```

`GemmaEngine.kt`:

```kotlin
package com.rudariflow.voice.cleanup

import android.os.SystemClock
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.SamplerConfig
import com.rudariflow.voice.model.ModelCatalog
import com.rudariflow.voice.model.ModelStore
import java.io.File

/**
 * Gemma 4 E2B through LiteRT-LM on the CPU, set up as measured on the Pixel
 * 10 Pro: the system prompt is read when the conversation is created
 * ([prepare], during the recording) and speculative decoding is on. One
 * conversation per dictation, so no dictation sees another.
 */
@OptIn(ExperimentalApi::class)
class GemmaEngine(private val store: ModelStore, private val cacheDir: File) : CleanupEngine {
    private var engine: Engine? = null
    private var ready: Conversation? = null
    private var readyFor: List<String>? = null

    @Volatile
    private var running: Conversation? = null

    override val isLoaded: Boolean get() = engine != null

    override fun load(): Long {
        if (engine != null) return 0
        val set = ModelCatalog.CLEANUP
        if (!store.isReady(set)) throw CleanupException("the correction model is not downloaded")
        val start = SystemClock.elapsedRealtime()
        try {
            @Suppress("DEPRECATION")
            ExperimentalFlags.enableSpeculativeDecoding = true
            engine = Engine(
                EngineConfig(
                    modelPath = store.file(set.files.first()).absolutePath,
                    backend = Backend.CPU(),
                    cacheDir = cacheDir.path,
                ),
            ).also { it.initialize() }
        } catch (e: Throwable) {
            engine = null
            throw CleanupException("could not load the correction model: ${e.message}", e)
        }
        return SystemClock.elapsedRealtime() - start
    }

    override fun prepare(dictionary: List<String>) {
        if (ready != null && readyFor == dictionary) return
        dropReady()
        ready = create(dictionary)
        readyFor = dictionary
    }

    override fun polish(spoken: String, language: String?, dictionary: List<String>): String {
        if (readyFor != dictionary) dropReady()
        val conversation = ready ?: create(dictionary)
        ready = null
        readyFor = null
        running = conversation
        try {
            return conversation.sendMessage(CleanupPrompt.user(spoken, language)).toString()
        } catch (e: Throwable) {
            throw CleanupException("correction failed: ${e.message}", e)
        } finally {
            running = null
            runCatching { conversation.close() }
        }
    }

    override fun cancel() {
        runCatching { running?.cancelProcess() }
    }

    override fun unload() {
        dropReady()
        runCatching { engine?.close() }
        engine = null
    }

    private fun create(dictionary: List<String>): Conversation {
        val e = engine ?: throw CleanupException("no model loaded")
        return e.createConversation(
            ConversationConfig(
                systemInstruction = Contents.of(CleanupPrompt.system(dictionary)),
                samplerConfig = SamplerConfig(topK = 40, topP = 0.95, temperature = CleanupPrompt.TEMPERATURE),
                prefillPrefaceOnInit = true,
                // The dictation is not known yet; the time limit and the answer check bound the output.
                maxOutputToken = MAX_OUTPUT_TOKENS,
            ),
        )
    }

    private fun dropReady() {
        runCatching { ready?.close() }
        ready = null
        readyFor = null
    }

    private companion object {
        const val MAX_OUTPUT_TOKENS = 1024
    }
}
```

- [ ] **Step 3: Polisher**

```kotlin
package com.rudariflow.voice.cleanup

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.rudariflow.voice.ime.PanelLogic
import com.rudariflow.voice.model.ModelCatalog
import com.rudariflow.voice.model.ModelStore
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Runs the correction model for the keyboard, one request at a time on one
 * thread, with a time limit and cancel. One instance per process ([get]).
 * To spare the battery it does nothing until the first [prepare] (a recording
 * started with the AI chip on) and frees the model [KEEP_MODEL_MS] after the
 * panel hides or at once under memory pressure. Results arrive on the main thread.
 */
class Polisher private constructor(
    private val engine: CleanupEngine,
    private val downloaded: () -> Boolean,
) {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "polisher") }
    private val uses = AtomicInteger()
    private val running = AtomicInteger()
    private val releaseIdle = Runnable { release("idle ${KEEP_MODEL_MS / 60_000} min") }

    @Volatile
    var isLoaded = false
        private set

    /** Called on the main thread when [isLoaded] changes. */
    var onStateChanged: (() -> Unit)? = null

    /** The correction model's files are on the phone. */
    val modelDownloaded: Boolean get() = downloaded()

    /** Loads the model if needed and reads the instructions for the next dictation. */
    fun prepare(dictionary: List<String>) {
        if (!downloaded()) return
        touch()
        worker.execute {
            try {
                ensureLoaded()
                val start = SystemClock.elapsedRealtime()
                engine.prepare(dictionary)
                Log.i(TAG, "prepared in ${SystemClock.elapsedRealtime() - start} ms")
            } catch (e: Exception) {
                Log.e(TAG, "prepare failed", e)
            }
        }
    }

    /**
     * Polishes [spoken]; [onDone] gets the model's answer, or null when it
     * failed, took longer than [timeoutMs] or was cancelled by the returned function.
     */
    fun polish(
        spoken: String,
        language: String?,
        dictionary: List<String>,
        timeoutMs: Long,
        onDone: (String?) -> Unit,
    ): () -> Unit {
        touch()
        var open = true // main thread only
        fun finish(answer: String?, why: String) {
            if (!open) return
            open = false
            if (answer == null) Log.i(TAG, "POLISH no result: $why")
            onDone(answer)
        }
        val timeout = Runnable {
            engine.cancel()
            finish(null, "over $timeoutMs ms")
        }
        main.postDelayed(timeout, timeoutMs)
        running.incrementAndGet()
        worker.execute {
            val start = SystemClock.elapsedRealtime()
            val cpu = Process.getElapsedCpuTime()
            val answer = try {
                ensureLoaded()
                engine.polish(spoken, language, dictionary)
            } catch (e: Exception) {
                Log.w(TAG, "polish failed: ${e.message}")
                null
            } finally {
                running.decrementAndGet()
            }
            Log.i(
                TAG,
                "POLISH words=%d ms=%d cpu_ms=%d answer=%s".format(
                    spoken.split(' ').size, SystemClock.elapsedRealtime() - start,
                    Process.getElapsedCpuTime() - cpu, if (answer == null) "none" else "ok",
                ),
            )
            main.post {
                main.removeCallbacks(timeout)
                finish(answer, "failed")
            }
        }
        return {
            main.removeCallbacks(timeout)
            if (open) {
                engine.cancel()
                finish(null, "cancelled")
            }
        }
    }

    /** The keyboard panel is gone: free the model after [KEEP_MODEL_MS] unless it is used again. */
    fun onPanelHidden() {
        main.removeCallbacks(releaseIdle)
        if (isLoaded) main.postDelayed(releaseIdle, KEEP_MODEL_MS)
    }

    /** Frees the model (in the background) unless it is used again first or a request runs. */
    fun release(reason: String) {
        main.removeCallbacks(releaseIdle)
        val use = uses.get()
        worker.execute {
            if (running.get() > 0 || uses.get() != use || !engine.isLoaded) return@execute
            engine.unload()
            Log.i(TAG, "model freed: $reason")
            setLoaded(false)
        }
    }

    private fun touch() {
        main.removeCallbacks(releaseIdle)
        uses.incrementAndGet()
    }

    /** On the worker thread. */
    private fun ensureLoaded() {
        if (engine.isLoaded) return
        val ms = engine.load()
        Log.i(TAG, "model loaded in $ms ms")
        setLoaded(true)
    }

    private fun setLoaded(loaded: Boolean) {
        isLoaded = loaded
        main.post { onStateChanged?.invoke() }
    }

    private val memoryCallbacks = object : ComponentCallbacks2 {
        override fun onTrimMemory(level: Int) {
            if (PanelLogic.freeModelOnTrim(level)) release("onTrimMemory($level)")
        }

        override fun onConfigurationChanged(newConfig: Configuration) = Unit

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() = release("onLowMemory")
    }

    companion object {
        private const val TAG = "RFPolish"

        /** Shorter than the speech model's five minutes: this one is bigger and reloads in under a second. */
        const val KEEP_MODEL_MS = 2 * 60 * 1000L

        @Volatile
        private var instance: Polisher? = null

        fun get(context: Context): Polisher =
            instance ?: synchronized(this) {
                instance ?: run {
                    val app = context.applicationContext
                    val store = ModelStore(File(app.filesDir, "models"))
                    Polisher(GemmaEngine(store, app.cacheDir)) { store.isReady(ModelCatalog.CLEANUP) }.also {
                        app.registerComponentCallbacks(it.memoryCallbacks)
                        instance = it
                    }
                }
            }
    }
}
```

- [ ] **Step 4: Debug check activity**

`PolishCheckActivity.kt` (registered in the debug manifest like `TranscriberCheckActivity`) runs four fixed texts through the polisher as the keyboard will (prepare, a pause standing in for the recording, polish, answer check), then one request it cancels after 300 ms and one with a 200 ms time limit:

```kotlin
package com.rudariflow.voice.bench

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import com.rudariflow.voice.cleanup.CleanupGuard
import com.rudariflow.voice.cleanup.CleanupPolicy
import com.rudariflow.voice.cleanup.Polisher

/**
 * Debug only: runs the keyboard's Polisher (prepare ahead, polish, cancel,
 * time limit) on fixed texts. Logs to RFCheck and RFPolish. Start over adb:
 *
 *   adb shell am start -n com.rudariflow.voice/.bench.PolishCheckActivity
 */
class PolishCheckActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())

    private class Case(val name: String, val language: String, val text: String, val mode: String = "normal")

    private val cases = listOf(
        Case("de_8", "German", "ähm ja ich komme heute etwas später danke dir"),
        Case(
            "de_40", "German",
            "hallo anna ähm ich komme heute etwas später nach hause weil das meeting länger dauert also kannst " +
                "du bitte die kinder um halb vier nein um halb fünf vom kindergarten abholen und ähm vergiss " +
                "nicht die jacke von mia die liegt noch im auto danke dir",
        ),
        Case(
            "en_40", "English",
            "hi mark um thanks for sending the report this morning the numbers look fine but uh could we move " +
                "our call to wednesday no thursday afternoon i have a dentist appointment and you know i would " +
                "rather not rush it let me know what works for you",
        ),
        Case("de_selfcorr", "German", "ähm wir treffen uns am mittwoch äh nein am donnerstag um zehn uhr im büro"),
        Case("cancel", "German", "ähm ja ich komme heute etwas später danke dir und bis morgen dann", "cancel"),
        Case("timeout", "German", "ähm ja ich komme heute etwas später danke dir und bis morgen dann", "timeout"),
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val polisher = Polisher.get(applicationContext)
        Log.i(TAG, "START downloaded=${polisher.modelDownloaded}")
        fun next(i: Int) {
            if (i >= cases.size) {
                Log.i(TAG, "DONE")
                return
            }
            val c = cases[i]
            polisher.prepare(emptyList())
            // As in the keyboard: the instructions are read while the user speaks.
            main.postDelayed({
                val words = c.text.split(' ').size
                val start = SystemClock.elapsedRealtime()
                val limit = if (c.mode == "timeout") 200L else CleanupPolicy.timeoutMs(words)
                val cancel = polisher.polish(c.text, c.language, emptyList(), limit) { answer ->
                    val ms = SystemClock.elapsedRealtime() - start
                    val checked = answer?.let { CleanupGuard.check(c.text, it) }
                    Log.i(TAG, "RESULT ${c.name} mode=${c.mode} words=$words ms=$ms answer=${answer != null} checked=$checked")
                    // Let a cancelled run wind down before the next one starts.
                    main.postDelayed({ next(i + 1) }, 1500)
                }
                if (c.mode == "cancel") main.postDelayed(cancel, 300)
            }, if (i == 0) 6000 else 2500)
        }
        next(0)
    }

    private companion object {
        const val TAG = "RFCheck"
    }
}
```

- [ ] **Step 5: Build, tests, install, run**

Build and unit tests as in the earlier plan (expect `failures=0 errors=0`). Install, then on the server:

```bash
D=$(phone bg start | grep -o '[0-9]*$')
phone sh "logcat -c; am start -S --display $D --activity-clear-task -n com.rudariflow.voice/.bench.PolishCheckActivity"
# poll for DONE, then:
phone sh "logcat -d -s RFCheck:I RFPolish:I RFPolish:W RFPolish:E" | cut -c34-
phone sh "logcat -d -b crash" | tail -5
phone bg stop
```

Expected: four `RESULT … answer=true checked=Ok(text=…)` with `ms` near the benchmark (about 0.8 s for 9 words, 1.7 s for 40) and sensible text; `RESULT cancel … answer=false`; `RESULT timeout … answer=false`; `DONE`; no crash. If a later run fails after the cancel or the time-out, the engine does not survive `cancelProcess`: change `GemmaEngine.cancel` to only mark the request (the answer is then dropped by the polisher, which already ignores it) and note the cost.

- [ ] **Step 6: Commit** — `feat: Gemma correction engine and polisher with time limit, cancel and idle release`

---

### Task 5: Draft-then-polish in the keyboard, AI chip, setup, battery logging

**Files:**
- Modify: `VoiceImeService.kt`, `Transcriber.kt`, `SetupActivity.kt`, `text/Prefs.kt`, `res/layout/ime_panel.xml`, `res/values/strings.xml`, `res/values-de/strings.xml`

**Interfaces:**
- Consumes: everything above.
- Produces: `Prefs.aiCleanup: Boolean` (default true); `Transcriber.onModelStateChanged: (() -> Unit)?`.

- [ ] **Step 1: Prefs and Transcriber**

`Prefs`: add `aiCleanup` exactly like `swissSpelling` (key `"aiCleanup"`, default `true`, last in `PrefsData` and `snapshot()`).

`Transcriber`: add `var onModelStateChanged: (() -> Unit)? = null` (called on the main thread); turn `modelState` into a property whose private setter posts `onModelStateChanged` when the value changes. In `run`, take `Process.getElapsedCpuTime()` before `engine.transcribe` and add `cpu_ms=%d` to the `DICTATION` log line.

- [ ] **Step 2: Strings**

English / German (Swiss spelling):

| Name | English | German |
|---|---|---|
| `status_polishing` | Polishing… | Wird poliert… |
| `key_ai_on` | AI correction on. Tap to turn off. | KI-Korrektur an. Tippen zum Ausschalten. |
| `key_ai_off` | AI correction off. Tap to turn on. | KI-Korrektur aus. Tippen zum Einschalten. |
| `key_ai_paused` | AI correction paused: battery saver | KI-Korrektur pausiert: Energiesparmodus |
| `key_ai_missing` | AI correction: model not downloaded | KI-Korrektur: Modell nicht heruntergeladen |
| `key_ai` | AI | KI |
| `setup_cleanup_step` | Optional: AI correction model (2.5 GB) | Optional: Modell für die KI-Korrektur (2,5 GB) |
| `setup_cleanup_done` | Correction model ready | Korrekturmodell bereit |
| `setup_memory_in` | In memory now: %1$s | Jetzt im Arbeitsspeicher: %1$s |
| `setup_memory_speech` | speech (about 1.1 GB) | Sprache (ca. 1,1 GB) |
| `setup_memory_cleanup` | correction (about 1.9 GB) | Korrektur (ca. 1,9 GB) |

Remove `setup_memory_loaded` and `setup_memory_busy`.

- [ ] **Step 3: Panel layout**

In `ime_panel.xml`, between the keyboard key and the space key, add the chip:

```xml
        <TextView
            android:id="@+id/ai"
            android:layout_width="52dp"
            android:layout_height="match_parent"
            android:layout_marginStart="6dp"
            android:background="@drawable/key_bg"
            android:gravity="center"
            android:text="@string/key_ai"
            android:textColor="@color/rf_text"
            android:textSize="15sp"
            android:textStyle="bold" />
```

- [ ] **Step 4: Keyboard service**

In `VoiceImeService`:

1. Fields: `private lateinit var polisher: Polisher` (`Polisher.get(this)` in `onCreate`), `private var aiChip: TextView? = null`, and

```kotlin
    private val draft = DraftSession(
        object : DraftSession.Field {
            override fun setDraft(text: String) { currentInputConnection?.setComposingText(text, 1) }
            override fun commit(text: String) { currentInputConnection?.commitText(text, 1) }
            override fun keepDraft() { currentInputConnection?.finishComposingText() }
        },
        DraftSession.Runner { spoken, onDone ->
            polisher.polish(
                spoken, if (LanguageGuess.isGerman(spoken)) "German" else "English",
                Dictionary.terms(prefs.dictionary), CleanupPolicy.timeoutMs(Plausibility.wordCount(spoken)), onDone,
            )
        },
        log = { Log.i(TAG, it) },
    )
```

2. Chip: in `onCreateInputView` bind `R.id.ai`; a tap toggles `prefs.aiCleanup` and calls `updateAiChip()`. `updateAiChip()` (also called from `onStartInputView`) sets alpha 1.0 when the correction will run and 0.4 otherwise, and the content description from `key_ai_on` / `key_ai_off` / `key_ai_paused` / `key_ai_missing`. Helper:

```kotlin
    private fun powerSave() = getSystemService(PowerManager::class.java)?.isPowerSaveMode == true

    /** The correction can run for a dictation that is long enough. */
    private fun aiReady() = prefs.aiCleanup && polisher.modelDownloaded && !powerSave()
```

3. `startListening`: first `draft.abandon("new dictation")`; after the recorder started, `if (aiReady()) polisher.prepare(Dictionary.terms(prefs.dictionary))`.

4. Replace `insert(text)` by two steps. `spoken(text)` = dictionary spelling fix then Swiss spelling (if on). `formatter()` captures the text before the cursor once and returns `(String) -> String` applying replacements (language guessed per text) and `TextInserter.prepare(before, …)`. In `onTranscribed` for `Outcome.Text`:

```kotlin
                val ic = currentInputConnection
                val spoken = spoken(outcome.text)
                val format = formatter()
                val skip = CleanupPolicy.skip(prefs.aiCleanup, polisher.modelDownloaded, powerSave(), Plausibility.wordCount(spoken))
                val out = format(spoken)
                if (ic == null || out.isEmpty()) {
                    showError(R.string.status_no_speech)
                    return
                }
                Log.i(TAG, "INSERT words=${Plausibility.wordCount(spoken)} polish=${skip?.name ?: "yes"}")
                setState(PanelState.IDLE)
                if (skip != null) {
                    ic.commitText(out, 1)
                    onInserted(out)
                } else {
                    setStatus(getString(R.string.status_polishing))
                    draft.start(spoken, format) { finalText, _ -> onInserted(finalText) }
                }
```

`onInserted(out)` records `lastDictation` (as `insert` did after its commit), sets the idle or max-length status, and switches back to the previous keyboard when `prefs.switchBack` is on.

5. The user goes on: call `draft.abandon(...)` at the start of the space, enter and backspace handlers and in `stopAll`. Add:

```kotlin
    override fun onUpdateSelection(
        oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int, candidatesStart: Int, candidatesEnd: Int,
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        // Our own draft leaves the cursor at the end of the composing text; anything else is the user.
        if (draft.isPending && (candidatesStart < 0 || newSelStart != candidatesEnd || newSelEnd != candidatesEnd)) {
            draft.abandon("cursor moved or text changed")
        }
    }
```

6. `onWindowHidden` and `onDestroy`: also `polisher.onPanelHidden()`.

7. Bottom inset (the system's keyboard-switcher icons overlapped the key row on the user's phone): in `onCreateInputView`, keep the layout's bottom padding and add the navigation bar's inset:

```kotlin
        val basePadding = view.paddingBottom
        view.setOnApplyWindowInsetsListener { v, insets ->
            val bar = insets.getInsets(WindowInsets.Type.navigationBars() or WindowInsets.Type.mandatorySystemGestures()).bottom
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, basePadding + bar)
            insets
        }
```

This one is checked on the user's own screen (a screenshot after install); the hidden display has no navigation bar. If the inset arrives as 0 there, report it and leave the row as it is rather than guessing a fixed height.

- [ ] **Step 5: Setup screen**

Generalise the model row into a small inner class `ModelRow(set, stepTitle, doneText)` holding its status line and button, with the `refresh()` logic of today's `refreshModel` (a row's button is disabled while the other set downloads). Two rows: speech (step 2) and, after it, the correction (`setup_cleanup_step`, no number, optional). Memory line: remove the one-second tick; register `Transcriber.get(this).onModelStateChanged` and `Polisher.get(this).onStateChanged` in `onResume` (cleared in `onPause`), each calling `refreshMemory()`. `refreshMemory()` lists the loaded models with `setup_memory_in` (parts joined by ", ") or shows `setup_memory_unloaded`; the "Unload now" button shows when either is loaded and releases both.

- [ ] **Step 6: Build, tests, install; check over ADB**

Unit tests `failures=0 errors=0`. On the hidden display: the setup screen shows both models ready; the memory line changes after `TranscriberCheckActivity` loaded the speech model and after "Unload now", with the setup screen's CPU time over 30 s at the level of a blank screen (about 0.1 s; it was 0.54 s with the tick). `PolishCheckActivity` still passes.

- [ ] **Step 7: Commit and push** — `feat: draft-then-polish dictation with an AI chip; battery rules; correction model in setup`

- [ ] **Step 8: Hand over to the user**

The user dictates into a real app: one sentence under four words (goes in at once, no polish), a normal sentence with an "ähm" (underlined draft, then polished), one with a self-correction, one long dictation, one where they type or tap space while the draft is underlined (raw stays), and one with the AI chip off. Then read `logcat -d -s RFIme:I RFPolish:I` for the `DICTATION`, `INSERT` and `POLISH` lines (times and `cpu_ms`) and report them with a screenshot of the key row. The last plan (settings, release build, docs) follows the user's verdict.
