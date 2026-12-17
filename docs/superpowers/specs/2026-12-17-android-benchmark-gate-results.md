# Android benchmark gate: results on the Pixel 10 Pro

Plan: `docs/superpowers/plans/2026-12-17-android-v2-benchmark-gate.md`. Raw logs: `docs/superpowers/specs/2026-12-17-android-benchmark-gate-logs/`. All times are the median of 3 runs.

## 1. Setup

- **Phone:** Pixel 10 Pro (`blazer`), Tensor G5, 15.2 GB RAM, Android 17 (API 37), GrapheneOS build `2026121001`.
- **Date:** 2026-12-17, 19:12 to 19:17. Battery 34 to 32 %, not charging, battery temperature 32.4 °C after the runs. Thermal status 0 in every run.
- **Libraries:** `com.google.mediapipe:tasks-audio:1.4.0`, `com.google.ai.edge.litertlm:litertlm-android:0.21.0`.
- **Models:** `parakeet_tdt_0.6b_v3_5s_i8_stateful.litertlm` (614,588,752 bytes) and `gemma-4-E2B-it.litertlm` (2,481,831,936 bytes), downloaded on the phone, SHA-256 verified.
- **How it ran:** the phone's own screen was locked. The benchmark activities ran in the foreground of a hidden virtual display (scrcpy), started over ADB. This differs from the plan, which assumed the unlocked main screen; whether the scheduler treats the two the same was not measured.

## 2. Does it run on GrapheneOS

| Model | Backend | Loads | Output |
|---|---|---|---|
| Parakeet | CPU | yes | text |
| Parakeet | GPU | yes | text |
| Gemma 4 E2B | CPU | yes | text |
| Gemma 4 E2B | GPU | yes | text |

No crash in any run. Sandboxed Google Play is installed on the phone; whether the libraries need it was not tested.

## 3. Speech (Parakeet, MediaPipe `AudioTranscriber`)

| | CPU | GPU |
|---|---:|---:|
| Load | 1,047 ms | 12,029 ms |
| Prewarm call | 0 ms | 1 ms |
| Peak memory (RSS) | 956 MB | 467 MB |

| Clip | Audio | CPU ms | CPU real-time factor | GPU ms | WER |
|---|---:|---:|---:|---:|---:|
| `de` | 12.24 s | 1,596 | 0.130 | 2,064 | 0.037 |
| `de_noisy` | 12.24 s | 1,569 | 0.128 | 2,094 | 0.074 |
| `en` | 11.15 s | 1,290 | 0.116 | 1,740 | 0.034 |
| `en_noisy` | 11.15 s | 1,310 | 0.117 | 1,769 | 0.034 |
| `de_danke_2.35` | 2.35 s | 146 | 0.062 | 252 | 0.000 |
| `de_hallo_2.2` | 2.20 s | 146 | 0.066 | 271 | 0.000 |
| `de_head_2.2` | 2.20 s | 154 | 0.070 | 280 | 0.500 |
| `de_komme_2.9` | 2.90 s | 155 | 0.053 | 270 | 0.400 |
| `de_noisy_danke_2.2` | 2.20 s | 143 | 0.065 | 249 | 0.000 |
| `en_himark_2.2` | 2.20 s | 148 | 0.067 | 250 | 0.000 |
| `en_letme_2.45` | 2.45 s | 150 | 0.061 | 263 | 0.000 |

Scaled to 10 seconds of speech, the four long clips take 1,157 to 1,304 ms on the CPU. The first run of the first clip took 2,112 ms (the prewarm call returned at once and warmed nothing).

The two short clips with a high WER are cut mid-sentence; the model wrote the words that are audible beyond the reference text (`Hallo Anna, ich komme heute etwas`, `Ich komme heute etwas später nach Hause.`).

## 4. Correction (Gemma 4 E2B, LiteRT-LM, the PC app's cleanup prompt)

| | CPU | GPU |
|---|---:|---:|
| Load | 2,698 ms | 25,767 ms |
| Warm-up dictation | 3,461 ms | 2,372 ms |
| Peak memory (RSS) | 1,780 MB | 1,778 MB |
| Prompt reading | 257 to 316 tokens/s | 722 to 872 tokens/s |
| Writing | 21.2 to 22.3 tokens/s | 13.2 to 14.1 tokens/s |
| Time to first token | 1.93 to 2.13 s | 0.77 to 0.79 s |

| Input | Words | Prompt tokens | Output tokens | CPU ms | GPU ms |
|---|---:|---:|---:|---:|---:|
| `de_8` | 9 | 519 | 13 | 2,477 | 1,680 |
| `en_8` | 9 | 517 | 9 | 2,398 | 1,397 |
| `de_40` | 38 | 553 | 45 | 4,190 | 4,065 |
| `en_40` | 41 | 550 | 45 (GPU 44) | 3,982 | 3,988 |
| `de_90` | 86 | 617 | 115 | 7,191 | 9,286 |

Every dictation re-reads the whole prompt: about 500 of the prompt tokens are the fixed system prompt. On the CPU that is 1.9 to 2.1 s of each run.

## 5. Quality notes

**Speech, long clips (CPU and GPU alike):** a word is repeated or inserted where the library joins its 5-second windows.

- `de`: "Kannst du bitte die **bitte** Kinder um halb fünf …"
- `de_noisy`: "… weil das Meeting **Das** länger dauert. Kannst du bitte die **bitte** Kinder …"
- `en`, `en_noisy`: "The numbers **The** look fine …"

Everything else in the long clips is correct, including punctuation and capitals. On the GPU the short clips lose their final punctuation in some runs (`Danke dir`, `Hi Mark`).

**Correction:** fillers are removed and punctuation, capitals and sentence breaks are right. No output was translated, answered instead of edited, or implausible by the spec's rule. Defects:

- Self-corrections are not applied, against the prompt's rule. `de_40`: "um halb vier, nein, um halb fünf". `en_40` on the CPU: "to Wednesday, no Thursday afternoon". `de_90`: "bis Freitag, nein, bis Donnerstag".
- `en_40` on the GPU changes the meaning: "to Wednesday, **not** Thursday afternoon".
- `de_90` writes "Grüße"; the app's Swiss spelling step replaces ß afterwards.

## 6. Pass criteria

| Criterion | Measured | Result |
|---|---|---|
| Both models load and produce correct text | Both load and run on CPU and GPU. Speech repeats a word at window joins in every clip over 5 seconds; correction leaves self-corrections in. | Loads: pass. Correct text: fail on both counts. |
| 10 s of speech transcribed in 1 s or less | 1,157 to 1,304 ms per 10 s (CPU, long clips) | Fail |
| A 40-word dictation polished in 3 s or less | 3,982 to 4,190 ms (CPU), 3,988 to 4,065 ms (GPU) | Fail |

## 7. Decision

The gate is not passed as defined. By the plan's rule the fallback stack is measured next. No stack is chosen yet.

What the numbers say about the causes:

- **Speech speed** misses by 16 to 30 %. Clips under 5 seconds take about 150 ms.
- **Speech window joins** are the more serious defect: they put a wrong word into every dictation longer than 5 seconds. `AudioTranscriber`'s options (sample rate, interim results, model architecture, prompt, cache directory) offer no setting for the window overlap or the merge.
- **Correction speed:** the CPU writes 22 tokens per second, so the 45 output tokens of a 40-word dictation alone take about 2.0 s. The other 1.9 to 2.1 s is re-reading the fixed system prompt. The GPU reads the prompt in 0.8 s but writes at 13.5 tokens per second.

Not measured, and needed before a stack is chosen:

1. Parakeet through sherpa-onnx on the same clips: speed, and whether the repeated words disappear when the clip is decoded in one piece.
2. Gemma through LiteRT-LM with the system prompt read once and reused (`Session.clone()` after a prefill) and with speculative decoding switched on.
3. Gemma through llama.cpp, if item 2 stays above 3 s.
4. Whether Gemma 4 E4B applies self-corrections where E2B does not, and its speed.

Values the spec asks for, from these measurements:

- **Polish time limit:** the PC app's CPU rule, 5 s plus 150 ms per word, at most 20 s. It gives 11.0 s for 40 words (measured 4.2 s) and 17.9 s for 86 words (measured 7.2 s on the CPU, 9.3 s on the GPU).
- **Idle period before the models are freed:** 5 minutes, as in version 1. Reloading costs 1.0 s for speech and 2.7 s plus a 3.5 s warm-up for correction on the CPU.
