# RudariFlow for Android: a voice keyboard (design)

Date: 2026-10-02. Target device: the user's Google Pixel 6 Pro (Tensor G1: 2× Cortex-X1, 2× A76, 4× A55; 12 GB RAM) running **GrapheneOS** with its default (AOSP-based) keyboard; no Google services needed. Sideloaded APK, no Play Store.

## Decisions (the user's)

- **Form:** a voice keyboard (Android input method). In any app the user opens it, speaks, and the text is typed into the field.
- **Processing:** on the phone, offline. Whisper only in version 1; AI cleanup (a small Gemma) is version 2.
- **Languages:** German and English.
- **Model:** inside the APK (works offline right after install).
- **Toolchain:** Android SDK + NDK + JDK 17 installed on the build PC; the app goes onto the phone over USB (adb).

## How the user uses it

1. Install the APK, open "RudariFlow" once: a setup screen walks through (a) allow the microphone, (b) turn on the "RudariFlow voice" keyboard in Android's keyboard settings, (c) a test field.
2. In any app, the user taps the **mic key of the GrapheneOS keyboard** (AOSP LatinIME-based keyboards show it when a voice input method is installed; its keyboard settings have a "Voice input key" switch). RudariFlow declares a `voice` subtype, so it is that voice input method: the keyboard switches to RudariFlow. Fallback if the mic key is missing: the keyboard-switch button (⌨ in the navigation bar) or a long press on the space bar → RudariFlow. The first test on the phone checks which works.
3. The RudariFlow panel opens and starts listening at once (setting, on by default). The user speaks, taps the big button (or stays quiet for the auto-stop time, setting, off by default), the text appears in the field, and — setting, on by default — the previous keyboard (GrapheneOS's) comes back.

## The panel (keyboard area, about Gboard's height)

- A large round mic button: idle → tap starts; listening (level ring) → tap stops and transcribes; transcribing (spinner) → done.
- A status line: "Listening… 0:07", "Transcribing…", an error ("Microphone in use", "Speech not recognised").
- Language chip: **Auto** / **DE** / **EN** (Auto lets Whisper choose between German and English only: detection is limited to those two).
- Small keys: backspace (deletes the last inserted dictation as a whole on the first tap after it, then characters), space, enter (sends the editor's action, e.g. Send/Search), ⌨ back to the previous keyboard.
- Dark theme matching the PC app; strings in English and German (system language).

## Text handling

- Before inserting, RudariFlow reads the text before the cursor (`getTextBeforeCursor`) to decide on a leading space and capitalisation (no space after a space/newline/start, capital after `.!?` or at the start), and trims Whisper's leading space.
- **Dictionary:** the user's words (names, terms) are joined into Whisper's initial prompt, as on the PC.
- **Replacements:** a spoken phrase expands to text ("meine Mail" → address), whole words, case-insensitive, with `{date}`, `{time}`, `{weekday}`, `{year}` variables — the PC's rules, ported to Kotlin with the PC's test cases.
- Password fields: the panel shows "Not in password fields" and does not record.

## Architecture

- `android/` in the RudariFlow repo: a Gradle (Kotlin DSL) project, one app module, package `com.rudariflow.voice`, minSdk 31, targetSdk 35, ABI `arm64-v8a` only.
- **Kotlin:** `VoiceImeService` (InputMethodService + the panel view), `Recorder` (AudioRecord, 16 kHz mono float, `VOICE_RECOGNITION` source, max 2 minutes per dictation), `Transcriber` (one background thread, keeps the model loaded while the keyboard is shown and for 5 minutes after, then frees it), `TextInserter` (spacing/capitals, replacements, commit), `SettingsActivity` (setup steps, default language, auto-start, auto-stop, switch-back, dictionary, replacements, a test field), `Prefs` (SharedPreferences + a JSON list for dictionary/replacements).
- **Native:** whisper.cpp **1.8.3** (the PC's version) built by CMake through the NDK with `-O3` and `-march=armv8.2-a+fp16+dotprod` (all Tensor G1 cores support both), GGML_NATIVE off, no GPU backend in v1 (Mali Vulkan is unreliable for ggml; measured later). A small JNI bridge `whisper_jni.cpp`: `load(AssetManager, path)`, `transcribe(float[] pcm, String language, String prompt, int threads) → String`, `free()`. Threads: 4 (the two X1 and two A76 cores). whisper.cpp source comes from a setup script (`scripts/setup-android-whisper.ps1`, the v1.8.3 tag from GitHub, git-ignored), like the PC's setup scripts.
- **Model:** `ggml-small-q5_1.bin` (multilingual, ~190 MB) in `assets/`, stored uncompressed in the APK. Fallback if it is too slow on the Pixel: `base` q5_1 (~60 MB). Target: 10 s of speech transcribed in ≤ 3 s.
- **Permissions:** `RECORD_AUDIO` only. No internet permission: nothing leaves the phone (GrapheneOS's Network toggle doesn't matter). GrapheneOS's hardened_malloc: whisper.cpp's allocations are checked on the phone in the first benchmark; if a crash shows up there, GrapheneOS's per-app "Exploit protection compatibility mode" is the documented fallback, but the goal is to run without it.
- **Signing:** a release keystore generated once on the build PC, kept outside the repo (`C:\Android\keys\rudariflow-release.jks`, password in the user's hands; backed up), so later versions install over earlier ones.

## Errors

- No microphone permission → the panel shows a button that opens RudariFlow's setup.
- Microphone busy (a call, another recorder) → "Microphone in use".
- Nothing recognised / only noise → nothing inserted, "Speech not recognised".
- The model fails to load (corrupt install) → the panel says so; settings show the model status.

## Testing

- **JVM unit tests:** replacements (the PC's cases), spacing/capitalisation, dictionary prompt, prefs round-trip.
- **On the Pixel over adb:** an instrumented benchmark that transcribes bundled German and English test clips (generated once with the PC app's voice or recorded) and reports real-time factor and text; the keyboard flow checked by the user (the build PC can't tap the phone screen for them).
- Build: `gradlew assembleRelease`, `adb install -r`.

## Version 2 (not now)

AI cleanup with a small on-device Gemma; history; long dictations transcribed while speaking; a Gboard-like full keyboard so no switching is needed; GPU/NPU acceleration.
