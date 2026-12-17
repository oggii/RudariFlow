# RudariFlow for Android, version 2: faster speech model and AI correction (design)

Date: 2026-12-17. Builds on version 1 (`2026-10-02-android-voice-keyboard-design.md`, same branch `feature/android-voice-keyboard`). Where this document is silent, version 1's design still applies.

Target device: the user's Google Pixel 10 Pro (Tensor G5, 16 GB RAM) running GrapheneOS. Sideloaded APK, no Play Store. Version 1 targeted the Pixel 6 Pro.

## Decisions (the user's, 2026-12-17)

- **Form:** unchanged from version 1. A voice panel that opens from the stock keyboard's mic key; typing stays on the GrapheneOS keyboard. No full keyboard.
- **Languages:** mostly Standard German and English. Weak Swiss German recognition is accepted.
- **Speech model:** Parakeet TDT 0.6b v3 replaces Whisper.
- **AI correction:** on the phone, with Gemma 4 E2B. The raw transcript appears at once as draft text and is replaced by the polished text when the model finishes.
- **Models:** downloaded inside the app, not bundled in the APK.
- **Runtime:** Google's LiteRT stack for both models, confirmed by a benchmark on the phone before any app code is written. Fallback if the benchmark fails: sherpa-onnx for speech and llama.cpp for correction.

## Models

| Role | Repository on Hugging Face | File | Size | Licence |
|---|---|---|---:|---|
| Speech | `litert-community/parakeet-tdt-0.6b-v3` | `parakeet_tdt_0.6b_v3_5s_i8_stateful.litertlm` | 615 MB | CC BY 4.0 |
| Correction | `litert-community/gemma-4-E2B-it-litert-lm` | `gemma-4-E2B-it.litertlm` | 2,482 MB | Apache 2.0 |

Figures from the model cards, none measured on a Pixel 10:

- Parakeet: 9.5 to 15.6 times faster than real time on a Galaxy S24 Ultra CPU, 765 to 779 MB peak memory, automatic language detection across 25 languages with punctuation and capitals. The card recommends the CPU backend; its GPU numbers are slower.
- Gemma 4 E2B: 46.9 tokens per second decode on an S26 Ultra CPU and 52.1 on its GPU, CPU memory 676 to 1,733 MB depending on backend.

Both models together are expected to need 2 to 3 GB of the phone's 16 GB.

Not used: the Tensor NPU files (the community's G5 build is unconfirmed on hardware, and NPU access on GrapheneOS is unknown) and Swiss German fine-tunes.

## Architecture

The app stays `com.rudariflow.voice` in `android/`. Each unit has one job and the two engines sit behind interfaces, so the fallback stack can replace them without touching the rest.

| Unit | Status | Job | Depends on |
|---|---|---|---|
| `Recorder` | exists | 16 kHz mono float audio, level callback | Android audio |
| `SpeechEngine` (interface) | new | `load()`, `transcribe(pcm): String`, `free()` | nothing |
| `ParakeetEngine` | new | `SpeechEngine` on MediaPipe's `AudioTranscriber` (`com.google.mediapipe:tasks-audio:1.4.0`), CPU backend, prewarmed | `ModelStore` |
| `LanguageGuess` | new | German or English from the transcript's words; the speech library returns text only, no language | nothing |
| `CleanupEngine` (interface) | new | `load()`, `polish(raw, language, dictionary): String?` with a time limit and cancel, `free()` | nothing |
| `GemmaEngine` | new | `CleanupEngine` on the LiteRT-LM Android library (`com.google.ai.edge.litertlm:litertlm-android:0.21.0`) | `ModelStore` |
| `ModelStore` | new | Model list, download with resume and SHA-256 check, per-model state (missing, downloading, ready, broken) | network, app files directory |
| `DictationPipeline` | new | Runs one dictation from audio to final text; owns the draft-then-polish rules | both engine interfaces, `TextInserter` |
| `TextInserter`, `Replacements`, `Dictionary` | exist | Spacing, capitals, replacements, word list; `TextInserter` gains draft and replace operations | input connection |
| `VoiceImeService` and panel | exist | Panel gains an AI on/off chip and a "polishing" state | pipeline |
| `SetupActivity` | exists | Gains a model download step and the AI settings | `ModelStore` |

Removed once the benchmark passes: `WhisperEngine`, `WhisperNative`, `DecodePolicy`, `whisper_jni.cpp`, the CMake build, the whisper.cpp setup script and the bundled Whisper model. The app then has no C++ of its own.

**Model lifetime.** Both models load when the panel opens and get a warm-up run. They are freed after an idle period or when Android asks for memory (`onTrimMemory`), as version 1 does for Whisper. The idle period is set from the benchmark's load times.

**Permissions.** `RECORD_AUDIO` and, new, `INTERNET` for the model download only. The app makes no other network request. On GrapheneOS the user can switch the app's Network permission off after the download.

## Dictation flow

1. The user taps the stock keyboard's mic key; the panel opens and recording starts.
2. The user stops; `SpeechEngine` transcribes.
3. Replacements, the dictionary's spelling fix and Swiss spelling (ss for ß) are applied without AI.
4. The raw text is put into the field as composing text (`setComposingText`), which the field shows underlined.
5. `CleanupEngine` polishes it, using the PC app's cleanup prompt (Polished style) with the detected language named.
6. On success the composing text is replaced by the polished text and committed. On time-out or failure the raw text is committed as it is (`finishComposingText`).
7. If the user types, moves the cursor, switches field or starts a new dictation while the draft is pending, the raw text is committed and the polish is cancelled.

With the AI chip off, or the Gemma model not ready, step 4 commits the text directly and steps 5 to 7 do not run. Password fields refuse to record, as in version 1.

The time limit for step 5 is set from the benchmark's numbers.

## Errors

| Situation | Behaviour |
|---|---|
| Speech model not ready | The panel shows a button that opens setup; no recording |
| Gemma not ready, or AI chip off | Dictation works; raw text is committed directly |
| Download interrupted | Setup shows the state; the download resumes from where it stopped |
| Checksum wrong | The file is deleted and marked broken; it is never loaded |
| Network permission off | Setup says the download needs the network; ready models keep working |
| A model fails to load, or Android reclaims memory during a dictation | The panel says so; the model reloads on the next dictation |
| Polish times out, fails, or is implausible | Raw text stays |
| Mic busy, no mic permission, nothing recognised | As in version 1 |

**Implausible** follows the PC app's rules (`src-tauri/src/ai_cleanup.rs`): the polished text is empty; or it has more characters than 2.5 times the raw text plus 80; or the raw text has more than 20 words and the polished text has fewer than 0.3 times its characters; or its language differs from the raw text's.

## Testing

- **JVM unit tests:** `DictationPipeline` with fake engines (success, time-out, failure, implausible output, cancel by typing, cancel by new dictation, AI off); `ModelStore` (resume, checksum mismatch, state changes) against a local fake server; version 1's tests for the text units stay.
- **Benchmark on the phone:** a debug-only activity that runs fixed German and English clips through both engines and logs load time, transcription speed, tokens per second, memory and the output text to logcat. Driven and read over ADB.
- **Keyboard flow on the phone:** driven over ADB where possible; real speech into real apps is checked by the user.

## Task order

1. **Benchmark gate.** Both models on the Pixel 10 through the LiteRT stack: does it run on GrapheneOS without Google services, how fast, how much memory, does the GPU backend work for Gemma. Outcome: stay on this stack, or switch to the fallback. Also yields the polish time limit and the idle period.
2. **Model download.** `ModelStore` and the setup step.
3. **Speech engine swap.** `ParakeetEngine` behind `SpeechEngine`, Whisper removed, the version 1 panel working end to end again.
4. **Correction.** `CleanupEngine`, `GemmaEngine`, `DictationPipeline`, the draft-then-polish flow and the AI chip.
5. **Settings, release build, docs.** Signed APK that installs over itself from then on; README and CHANGELOG.

Each task ends with something that runs on the phone, and the user tries it before the next task starts.

**Pass criteria for task 1:** both models load and produce correct text on the phone; 10 seconds of speech are transcribed in 1 second or less; a 40-word dictation is polished in 3 seconds or less. If only the speech criterion passes, the stack stays for speech and the fallback is measured for correction.

## Not in this version

History, edit mode, per-app rules, the "send it" command, live text while speaking, the Tensor NPU, Swiss German models, a full typing keyboard.
