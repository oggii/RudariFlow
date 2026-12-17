# RudariFlow for Android: voice keyboard

A voice panel for Android that opens from the stock keyboard's mic key. Speech is transcribed on the phone, and an on-device AI correction can polish the text afterwards. Nothing is sent to a server.

Built for and measured on a Pixel 10 Pro (GrapheneOS, Android 17). Package `com.rudariflow.voice`, sideloaded debug build, no Play Store.

## How it works

1. Tap the mic key of the stock keyboard; the panel opens and records.
2. Stop. The transcript goes into the field at once: 10 seconds of speech take about 0.4 s.
3. With the AI chip on, the text is underlined as a draft and replaced by the polished text about a second later. If you type, move the cursor or dictate again meanwhile, the raw text stays.

| Step | Model | Runtime | Size |
|---|---|---|---:|
| Speech | Parakeet TDT 0.6b v3 (int8) | sherpa-onnx 2.0.4 | 671 MB |
| Correction (optional) | Gemma 4 E2B | LiteRT-LM 0.21.0, CPU | 2.5 GB |

The models are downloaded inside the app (setup screen) from Hugging Face, pinned to a commit and checked by SHA-256. The internet permission is used for that only; on GrapheneOS you can switch the app's Network permission off afterwards.

## Settings

The setup screen is also the settings screen (open the app, or hold the AI chip in the panel):

- AI correction on or off (also the "AI" chip in the key row)
- Start recording when the panel opens
- Swiss spelling (ss instead of ß)
- Return to the previous keyboard after each dictation
- Dictionary: names and terms, one per line. They are written as stored in the transcript and passed to the correction.
- Which models are in memory, and a button that unloads them

## Battery and memory

- Loaded models cost memory (speech about 1.1 GB, correction about 1.9 GB), not CPU: measured 0 s of CPU in 30 s with the app in the background.
- The speech model is freed 5 minutes after the panel hides, the correction model after 2, both at once under memory pressure.
- The correction model loads only when a recording starts with the AI chip on. Dictations of up to 3 words, and all dictations in battery saver mode, are not polished.
- No wake lock, no background work, no polling.
- Each dictation logs its time and CPU time: `adb logcat -s RFIme:I RFPolish:I`.

## Build

Needs the Android SDK and JDK 17. From the repo root on Windows:

```powershell
powershell -ExecutionPolicy Bypass -File scripts/setup-android.ps1   # fetches the sherpa-onnx AAR
cd android
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug
```

The APK is `android/app/build/outputs/apk/debug/app-debug.apk` (about 75 MB). A debug build installs over itself only when built with the same debug keystore.

## Known limits

- The speech model picks the language itself (25 European languages) and cannot be limited to German and English; now and then a short dictation comes out in another language.
- Swiss German is recognised poorly.
- Gemma 4 E2B applies most spoken self-corrections in one sentence ("am Mittwoch, äh nein, am Donnerstag") but often leaves them as spoken in longer dictations.
- A replacement trigger that the correction rewords does not fire.

Design, measurements and plans: `docs/superpowers/specs/2026-12-17-android-*.md`, `docs/superpowers/plans/2026-12-17-android-*.md`.
