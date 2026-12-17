# RudariFlow for Android, version 2: faster speech model and AI correction (design)

Date: 2026-12-17, revised the same day after the benchmarks. Builds on version 1 (`2026-10-02-android-voice-keyboard-design.md`, same branch `feature/android-voice-keyboard`). Where this document is silent, version 1's design still applies.

Target device: the user's Google Pixel 10 Pro (Tensor G5, 16 GB RAM) running GrapheneOS. Sideloaded APK, no Play Store. Version 1 targeted the Pixel 6 Pro.

Measurements behind this design, all on that phone:

- `2026-12-17-android-benchmark-gate-results.md` (Google's LiteRT stack for both models: not passed)
- `2026-12-17-android-benchmark-round-2-results.md` (sherpa-onnx for speech, tuned LiteRT-LM for correction: passed)
- `2026-12-17-android-self-correction-prompt-test.md`

## Decisions (the user's, 2026-12-17)

- **Form:** unchanged from version 1. A voice panel that opens from the stock keyboard's mic key; typing stays on the GrapheneOS keyboard. No full keyboard.
- **Languages:** mostly Standard German and English. Weak Swiss German recognition is accepted.
- **Speech model:** Parakeet TDT 0.6b v3 replaces Whisper.
- **AI correction:** on the phone, with Gemma 4 E2B. The raw transcript appears at once as draft text and is replaced by the polished text when the model finishes.
- **Models:** downloaded inside the app, not bundled in the APK.
- **Runtime (after the benchmarks):** sherpa-onnx for speech, Google's LiteRT-LM for correction, both on the CPU.
- **Self-corrections:** Gemma 4 E2B with the PC app's prompt unchanged. It applies most one-sentence self-corrections and leaves the others as spoken. The model list is built so that Gemma 4 E4B can be offered as an option later; it is not part of this version.

## Models and libraries

| Role | Library | Repository on Hugging Face | Files | Size | Licence |
|---|---|---|---|---:|---|
| Speech | sherpa-onnx 2.0.4 (`sherpa-onnx-2.0.4.aar` from its GitHub release) | `csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8` at `47ae16ffe8296c615b38407145d645adf5f9e8c0` | `encoder.int8.onnx`, `decoder.int8.onnx`, `joiner.int8.onnx`, `tokens.txt` | 671 MB | CC BY 4.0 |
| Correction | `com.google.ai.edge.litertlm:litertlm-android:0.21.0` | `litert-community/gemma-4-E2B-it-litert-lm` at `ee5aff3ceb300961612fa38b314dd4ff8dfabea0` | `gemma-4-E2B-it.litertlm` | 2,482 MB | Apache 2.0 |

Measured on the phone:

- **Speech,** 4 threads: 324 to 342 ms per 10 seconds of speech, 96 to 119 ms for dictations of 2 to 3 seconds, load 2.5 s, about 1.1 GB. The clip is decoded in one piece.
- **Correction,** system prompt read ahead and speculative decoding on: 0.7 to 0.8 s for 9 words, 1.6 to 1.7 s for 40 words, 4.3 s for 86 words after the dictation arrives; creating the conversation ahead takes 1.5 to 1.6 s; load under 1 s once the library's cache exists; 1.85 GB.

Not used: MediaPipe's `AudioTranscriber` (it joins 5-second windows and repeats a word at the joins), the GPU (slower to write and to load), the Tensor NPU, Swiss German fine-tunes.

## Architecture

The app stays `com.rudariflow.voice` in `android/`. Each unit has one job and the two engines sit behind interfaces.

| Unit | Status | Job | Depends on |
|---|---|---|---|
| `Recorder` | exists | 16 kHz mono float audio, level callback | Android audio |
| `SpeechEngine` (interface) | new | `load()`, `transcribe(pcm): String`, `unload()`, `isLoaded` | nothing |
| `SherpaEngine` | new | `SpeechEngine` on sherpa-onnx's `OfflineRecognizer`, model type `nemo_transducer`, 4 threads | `ModelStore` |
| `LanguageGuess` | new | German or English from the transcript's words; the speech library returns text only | nothing |
| `SwissSpelling` | new | ß becomes ss, without AI; a setting, on by default | nothing |
| `CleanupEngine` (interface) | new | `load()`, `prepare(dictionary)`, `polish(raw, language): String?` with a time limit and cancel, `unload()` | nothing |
| `GemmaEngine` | new | `CleanupEngine` on LiteRT-LM: CPU backend, `prefillPrefaceOnInit`, speculative decoding; `prepare` creates the next conversation ahead of the dictation | `ModelStore` |
| `ModelStore` | new | Model list, download with resume and SHA-256 check, per-model state (missing, partial, ready) | network, app files directory |
| `DictationPipeline` | new | Runs one dictation from audio to final text; owns the draft-then-polish rules | both engine interfaces, `TextInserter` |
| `TextInserter`, `Replacements`, `Dictionary` | exist | Spacing, capitals, replacements, word list; `TextInserter` gains draft and replace operations; `Dictionary` gains the PC's spelling fix | input connection |
| `Transcriber` | exists | Keeps its job queue, cancel, idle release and memory handling; drives `SpeechEngine` in place of Whisper | `SpeechEngine` |
| `VoiceImeService` and panel | exist | Panel gains an AI on/off chip and a "polishing" state; the language chip goes | pipeline |
| `SetupActivity` | exists | Gains a model download step and the AI settings | `ModelStore` |

Removed: `WhisperEngine`, `WhisperNative`, `DecodePolicy`, `whisper_jni.cpp`, the CMake build, the whisper.cpp setup script, the bundled Whisper model, the Whisper benchmark activities and MediaPipe's library. The app then has no C++ of its own; sherpa-onnx ships prebuilt.

**Changes the user sees against version 1:**

- **No language chip.** Parakeet detects the language itself and cannot be told one.
- **The dictionary no longer steers recognition.** Parakeet takes no prompt. The dictionary works through the spelling fix and through the correction's prompt.

**Model lifetime.** Both models load when the panel opens. They are freed 5 minutes after it hides, or at once when Android reports memory pressure, as version 1 does for Whisper.

**Permissions.** `RECORD_AUDIO` and, new, `INTERNET` for the model download only. The app makes no other network request. On GrapheneOS the user can switch the app's Network permission off after the download.

## Dictation flow

1. The user taps the stock keyboard's mic key; the panel opens and recording starts. `CleanupEngine.prepare` creates the conversation for this dictation in the background.
2. The user stops; `SpeechEngine` transcribes.
3. Replacements, the dictionary's spelling fix and Swiss spelling are applied without AI.
4. The raw text is put into the field as composing text (`setComposingText`), which the field shows underlined.
5. `CleanupEngine` polishes it, using the PC app's cleanup prompt (Polished style) with the guessed language named.
6. On success the composing text is replaced by the polished text and committed. On time-out or failure the raw text is committed as it is (`finishComposingText`).
7. If the user types, moves the cursor, switches field or starts a new dictation while the draft is pending, the raw text is committed and the polish is cancelled.

With the AI chip off, or the Gemma model not ready, step 4 commits the text directly and steps 5 to 7 do not run. Password fields refuse to record, as in version 1.

**Time limit for step 5:** the PC app's rule for the CPU, 5 s plus 150 ms per word of the dictation, at most 20 s.

## Battery and memory (the user's requirement, 2026-12-17)

Measured on the phone as CPU time of the app's process: with the speech model loaded and the app in the background, 0 s in 30 s; loading the model and transcribing 57 s of audio, 13.6 s in total. A loaded model costs memory (1.17 GB against 0.25 GB), not battery. The correction is the expensive step (1 to 4 s on several cores per dictation), so the rules aim there:

1. **Gemma is prepared when recording starts,** not when the panel opens. Opening the panel without dictating costs nothing; the 1.5 s of preparation runs during the recording.
2. **Gemma is loaded only while the AI chip is on.** It is freed 2 minutes after the panel hides (the speech model after 5), or at once under memory pressure. Reloading takes under 1 s.
3. **Dictations of up to 3 words are not polished.** The speech model already writes punctuation and capitals.
4. **In Android's battery saver mode nothing is polished.** The raw text is committed directly and the chip shows it is paused.
5. **Nothing polls and nothing runs in the background:** no wake lock, no timer while idle; the setup screen's memory line follows the models by events.
6. **Each dictation logs its CPU time** (speech and correction), so the cost on the phone is read, not estimated.
7. The setup screen says which models are in memory and has one button that unloads them.

**Replacements and the correction:** the model polishes the spoken text (after the dictionary's spelling fix and Swiss spelling); the user's replacements are applied to the raw draft and again to the polished text. The PC's placeholder protection is not ported; a replacement trigger that the model rewords does not fire.

## Errors

| Situation | Behaviour |
|---|---|
| Speech model not ready | The panel shows a button that opens setup; no recording |
| Gemma not ready, or AI chip off | Dictation works; raw text is committed directly |
| Download interrupted | Setup shows the state; the download resumes from where it stopped |
| Checksum wrong | The file is deleted; it is never loaded |
| Network permission off | Setup says the download needs the network; ready models keep working |
| A model fails to load, or Android reclaims memory during a dictation | The panel says so; the model reloads on the next dictation |
| Polish times out, fails, or is implausible | Raw text stays |
| Mic busy, no mic permission, nothing recognised | As in version 1 |

**Implausible** follows the PC app's rules (`src-tauri/src/ai_cleanup.rs`): the polished text is empty; or it has more characters than 2.5 times the raw text plus 80; or the raw text has more than 20 words and the polished text has fewer than 0.3 times its characters; or its language differs from the raw text's.

## Testing

- **JVM unit tests:** `DictationPipeline` with fake engines (success, time-out, failure, implausible output, cancel by typing, cancel by new dictation, AI off); `ModelStore` (resume, checksum mismatch, state changes) against a local fake server; `LanguageGuess`, `SwissSpelling`; version 1's tests for the text units stay.
- **Benchmarks on the phone:** the debug-only activities from the measurement rounds stay for regression checks (`SherpaBenchActivity`, `CleanupBenchActivity`).
- **Keyboard flow on the phone:** driven over ADB where possible; real speech into real apps is checked by the user.

## Task order

1. **Benchmark gate.** Done; see the three result documents above.
2. **Model download.** `ModelStore` and the setup step.
3. **Speech engine swap.** `SherpaEngine` behind `SpeechEngine`, Whisper removed, the panel working end to end again.
4. **Correction.** `CleanupEngine`, `GemmaEngine`, `DictationPipeline`, the draft-then-polish flow, the AI chip, the dictionary's spelling fix.
5. **Settings, release build, docs.** Signed APK that installs over itself from then on; README and CHANGELOG.

Tasks 2 and 3 are one plan, task 4 the next, task 5 the last. Each plan ends with something that runs on the phone, and the user tries it before the next plan starts.

## Not in this version

History, edit mode, per-app rules, the "send it" command, live text while speaking, Gemma 4 E4B as a selectable model, the GPU and the Tensor NPU, Swiss German models, a full typing keyboard.
