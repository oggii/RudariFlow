# Android voice keyboard — implementation plan

Spec: `docs/superpowers/specs/2026-10-02-android-voice-keyboard-design.md` (binding). Branch: `feature/android-voice-keyboard` from main 4ca4ab4.

## Global constraints

- **Device:** the user's Pixel 6 Pro (`raven`, serial 25161FDEE0025A), GrapheneOS on Android 17 (API 37), arm64-v8a; keyboard `com.android.inputmethod.latin/.LatinIME` (AOSP-based). Connected over USB, adb authorised. The user uses the phone: never uninstall/clear other apps, never change system settings except what a step names, never type into other apps. `adb install -r` of our own package and `adb shell am instrument` / `am start` of our own components are fine.
- **Toolchain (installed):** JDK 17 (`JAVA_HOME=C:\Program Files\Microsoft\jdk-17.0.20.101-hotspot`), `ANDROID_HOME=C:\Android\Sdk`, platform `android-35`, build-tools 35.0.0, NDK `C:\Android\Sdk\ndk\27.2.12479018`, CMake 3.22.1, adb `C:\Android\Sdk\platform-tools\adb.exe`. sdkmanager package ids use slashes (`ndk/27.2.12479018`). Long paths are off on this PC: keep build dirs short (Gradle `buildDir` stays under `android\`; if a path-length error appears, move the native build dir, e.g. `externalNativeBuild.cmake.buildStagingDirectory = file("C:/a")`).
- **Project:** `android/` in the repo; Gradle wrapper (Gradle 8.x, AGP 8.x matching compileSdk 35, Kotlin 2.x), one module `app`, `namespace`/`applicationId` `com.rudariflow.voice`, minSdk 31, targetSdk 35, compileSdk 35, `abiFilters "arm64-v8a"`. No Compose (plain Views keep the APK small and the IME simple). No internet permission.
- **whisper.cpp:** v1.8.3 (the PC's version), fetched by `scripts/setup-android-whisper.ps1` into `android/app/src/main/cpp/whisper.cpp` (git-ignored). CMake flags: `GGML_NATIVE=OFF`, `-O3`, `-march=armv8.2-a+fp16+dotprod`, no Vulkan/OpenCL. JNI bridge in `android/app/src/main/cpp/whisper_jni.cpp`.
- **Model:** `ggml-small-q5_1.bin` (~190 MB) from the whisper.cpp Hugging Face repo (`ggerganov/whisper.cpp`), verified by size/SHA-256, placed in `android/app/src/main/assets/models/` by the setup script (git-ignored), `noCompress` so the APK stores it uncompressed. Swap to `ggml-base-q5_1.bin` only if Task 1's benchmark misses the target (10 s speech in ≤ 3 s) by a lot — the controller decides.
- **Strings:** English and German (`values/`, `values-de/`).
- **Tests:** JVM unit tests (`gradlew testDebugUnitTest`) for pure Kotlin; device checks over adb. The build PC can't tap the phone screen: UI flows on the phone are checked by the user; automated device checks use instrumentation or `am start` of our own debug activity.
- **Signing:** release keystore at `C:\Android\keys\rudariflow-release.jks` (created in Task 4; never committed); debug builds for development.
- **Commits:** `feat:`/`fix:`/`docs:`/`test:`/`build:` subject, EMPTY line, then exactly `Co-Authored-By: Claude Opus 5.5 (1M context) <noreply@anthropic.com>`, via `git commit -F -` heredoc. No push.

## Task 1 — Native Whisper on the phone + benchmark (the risk first)

- Setup script (whisper.cpp v1.8.3 + model, checksums), `.gitignore` entries.
- Gradle project skeleton (wrapper committed), CMake + NDK build of whisper.cpp + `whisper_jni.cpp`: `nativeLoad(AssetManager, String assetPath): Long` (loads the model from the APK asset via whisper's loader callbacks or by copying it once to `filesDir` if the asset loader is impractical — prefer direct asset/mmap; report), `nativeTranscribe(handle, FloatArray pcm16k, String lang /* "de","en","auto" */, String prompt, Int threads): String` (auto = detect, restricted to de/en by comparing `whisper_lang_auto_detect` probabilities of the two), `nativeFree(handle)`. Greedy decoding, no timestamps, `single_segment=false`, suppress non-speech tokens.
- Kotlin `WhisperEngine` wrapper (load once, thread-safe single worker).
- A debug-only `BenchmarkActivity` (or an instrumented test) that transcribes bundled test clips: German and English, ~10 s each, 16 kHz mono WAV in `src/debug/assets/clips/` (generate with a TTS on the PC — e.g. Windows' SAPI voices via PowerShell `System.Speech` — or record; resample with ffmpeg), logs model load time, transcription time, real-time factor and the text to logcat with a tag; threads 4 (also try 2, 6, 8 and report).
- Run on the Pixel: `gradlew installDebug`, launch, read logcat. Report numbers; also watch for crashes (GrapheneOS hardened_malloc) and memory (dumpsys meminfo).

## Task 2 — Text logic in Kotlin (JVM tests)

- `Replacements` port of `src-tauri/src/replacements.rs` (whole words, case-insensitive, edge punctuation, `{date}` `{time}` `{weekday}` `{year}` with DE/EN weekday names) with the PC's test cases ported.
- `Dictionary.prompt(words)` like the PC (read `src-tauri/src/dictionary.rs` / `whisper_engine.rs` for how the prompt is built).
- `TextInserter.prepare(before: String, text: String): String` — trim, leading space rules, capitalisation after `.!?`/start/newline, no space after an opening bracket/quote or at field start; plus the "delete last dictation" bookkeeping (what was inserted, so backspace can remove it as a whole if the cursor is still right after it).
- `Prefs` (SharedPreferences: language auto/de/en, auto-start listening, auto-stop seconds (off), switch back after dictation (on), dictionary words, replacements JSON).

## Task 3 — The voice keyboard

- `VoiceImeService : InputMethodService` declared with `android.view.InputMethod` + `res/xml/method.xml` containing a subtype with `android:imeSubtypeMode="voice"` (and `isAuxiliary`/`overridesImplicitlyEnabledSubtype` as the AOSP keyboard needs to offer its mic key — check AOSP LatinIME's `RichInputMethodManager`/`ShortcutImeHelper` logic for what it requires) so the AOSP keyboard's mic key switches to it.
- Panel view (dark theme): big mic button with level ring, status line, language chip, backspace, space, enter (editor action), ⌨ back. States idle/listening/transcribing/error. Password fields refused.
- `Recorder` (AudioRecord 16 kHz mono float, VOICE_RECOGNITION, max 2 min, level callback, optional auto-stop after N s of silence), `Transcriber` (WhisperEngine on a worker; model kept loaded while shown + 5 min, freed on `onTrimMemory`), insertion via `TextInserter` + `commitText`, switch back via `switchToPreviousInputMethod()` when enabled.
- Mic permission: an IME can't request it; if missing, the panel shows a button that opens the setup activity.
- Device check: install; the user enables the keyboard in settings (setup screen guides) and tries it; controller verifies via `adb shell ime list -a` that it's registered with the voice subtype, and logcat shows a dictation's timing.

## Task 4 — Setup/settings app, release build, docs

- Launcher `SetupActivity`: step 1 mic permission (runtime request), step 2 open keyboard settings (`Settings.ACTION_INPUT_METHOD_SETTINGS`) with status ✓ when enabled, step 3 a test text field; below: settings (language, auto-start, auto-stop, switch back), dictionary list, replacements list (add/edit/delete), model info. EN/DE strings, dark theme, app icon from the PC logo (vector).
- Release signing config reading the keystore path/passwords from `android/keystore.properties` (git-ignored) — generate the keystore with `keytool` (store password generated and saved in `C:\Android\keys\README.txt` for the user, told to them), `gradlew assembleRelease`, install the release APK on the Pixel (uninstall the debug one first — same package id with a different signature can't update; only our own package).
- README (EN+DE) Android section, CHANGELOG `[Unreleased]` entry, `android/README.md` build steps.
