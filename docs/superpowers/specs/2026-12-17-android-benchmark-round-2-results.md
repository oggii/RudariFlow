# Android benchmark, round 2: results on the Pixel 10 Pro

Follows `2026-12-17-android-benchmark-gate-results.md`, which ended without a chosen stack. This round measures the three open points from its section 7. Raw logs: `docs/superpowers/specs/2026-12-17-android-benchmark-round-2-logs/`. All times are the median of 3 runs.

## 1. Setup

Same phone, build and method as round 1 (phone locked, activities in the foreground of a hidden virtual display, on battery). 2026-12-17, 19:38 to 19:47. Battery 26 % and 37.5 °C at the end; thermal status 0 in every run.

Added for this round:

- **sherpa-onnx 2.0.4** (`sherpa-onnx-2.0.4.aar` from the GitHub release, SHA-256 `1a0408dd…`), with `csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8` at revision `47ae16ff…`: encoder 653,312,901 bytes, decoder 11,845,274, joiner 6,355,277, tokens 93,939 (671 MB together). The same Parakeet weights as round 1, run by ONNX Runtime, with the clip decoded in one piece.
- **Gemma 4 E4B:** `litert-community/gemma-4-E4B-it-litert-lm`, `gemma-4-E4B-it.litertlm`, 3,486,040,064 bytes, SHA-256 `5fe10535…`.
- **Two LiteRT-LM settings:** `prefillPrefaceOnInit = true` (the system prompt is read when the conversation is created, not when the dictation arrives) and speculative decoding (`ExperimentalFlags.enableSpeculativeDecoding`).

In the correction tables, **create** is the time to create the conversation, which the app can do before the user stops speaking. **Send** is the time from handing over the dictation to the complete answer, which is what the user waits for.

## 2. Speech: Parakeet through sherpa-onnx (CPU)

| Threads | Load | Long clips, per 10 s of speech | Short clips (2.2 to 2.9 s) |
|---:|---:|---:|---:|
| 2 | 2,485 ms | 541 to 548 ms | 129 to 171 ms |
| 4 | 2,568 ms | 324 to 342 ms | 96 to 119 ms |
| 6 | 2,511 ms | 297 to 323 ms | 116 to 147 ms |

- Peak memory 960 MB after loading, 1,075 MB after the first clip (4 threads).
- Word error rate 0.000 on all four long clips; round 1's MediaPipe runs had 0.034 to 0.074.
- **No repeated or inserted words.** Round 1's "bitte die bitte Kinder" and "The numbers The look" do not occur.
- The two clips cut mid-sentence behave as in round 1.
- Round 1 through MediaPipe for comparison: 1,157 to 1,304 ms per 10 s, about 150 ms for short clips.

## 3. Correction: Gemma 4 E2B with the system prompt read ahead

| Variant | Load | Create | Send, 9 words | Send, 40 words | Send, 86 words | Writing | Peak memory |
|---|---:|---:|---:|---:|---:|---:|---:|
| Round 1, CPU, nothing ahead | 2.7 s | – | 2.4 to 2.5 s | 4.0 to 4.2 s | 7.2 s | 22 tokens/s | 1,780 MB |
| CPU, prompt ahead | 0.5 s | 1.5 to 1.6 s | 0.8 to 1.0 s | 2.4 s | 6.1 s | 22 tokens/s | 1,777 MB |
| CPU, prompt ahead, speculative | 0.7 s | 1.5 to 1.6 s | 0.7 to 0.8 s | 1.6 to 1.7 s | 4.3 s | 30 to 36 tokens/s | 1,852 MB |
| GPU, prompt ahead, speculative | 5.1 s | 0.8 s | 0.5 to 0.7 s | 1.8 to 2.2 s | 5.8 s | 22 to 27 tokens/s | 1,161 MB |

Load times in this round are with the library's cache from round 1 present (GPU 5.1 s against 25.8 s on the first ever load).

## 4. Correction: Gemma 4 E4B (prompt ahead, speculative)

| Backend | Load | Create | Send, 9 words | Send, 40 words | Send, 86 words | Writing | Peak memory |
|---|---:|---:|---:|---:|---:|---:|---:|
| CPU | 7.0 s | 4.2 to 5.5 s | 1.5 to 1.8 s | 3.3 to 3.5 s | 9.4 s | 17 to 22 tokens/s | 3,347 MB |
| GPU | 37.2 s (first load) | 1.9 to 2.0 s | 1.0 to 1.4 s | 2.7 to 2.9 s | 8.0 s | 15 to 20 tokens/s | 2,732 MB |

## 5. Quality of the correction

| Input | E2B | E4B |
|---|---|---|
| `de_40` "um halb vier nein um halb fünf" | kept: "um halb vier, nein, um halb fünf" | applied: "um halb fünf" |
| `de_90` "bis freitag nein bis donnerstag" | kept: "bis Freitag, nein, bis Donnerstag" | applied: "bis Donnerstag" |
| `en_40` "to wednesday no thursday afternoon" | CPU kept: "Wednesday, no Thursday"; GPU wrong: "Wednesday, **not** Thursday" | wrong on both: "Wednesday **or** Thursday" |
| `de_90` layout | CPU one paragraph; GPU a two-item list | greeting line, a two-item list, closing line |

- E2B never applied a self-correction in either round. E4B applied both German ones and got the English one wrong.
- No output was translated, answered instead of edited, or implausible by the spec's rule.
- Whether a change to the prompt makes E2B apply self-corrections was not tested.

## 6. Pass criteria, with the best measured variant

| Criterion | Variant | Measured | Result |
|---|---|---|---|
| 10 s of speech in 1 s or less | sherpa-onnx, 4 threads | 324 to 342 ms | Pass |
| Speech text correct | sherpa-onnx | WER 0.000 on the long clips, no repeated words | Pass |
| 40-word dictation polished in 3 s or less | E2B, CPU, prompt ahead, speculative | 1.6 to 1.7 s after the dictation arrives (plus 1.5 to 1.6 s done ahead) | Pass, on the condition that the conversation is created ahead |
| Correction text correct | E2B | self-corrections are left in | Fail |
| Correction text correct | E4B | German self-corrections applied, the English one wrong | Partly |

## 7. What this means for the stack

- **Speech:** sherpa-onnx is 3.5 to 4 times faster than MediaPipe on the long clips and has no window-join errors. 4 threads is the setting: 6 threads gain under 10 % on long clips and are slower on short ones.
- **Correction:** LiteRT-LM is fast enough with E2B on the CPU once the system prompt is read ahead and speculative decoding is on. llama.cpp was not measured; the condition for measuring it (still above 3 s) did not occur.
- **Open:** the self-correction defect. E2B is fast and leaves them in. E4B fixes the German cases at roughly twice the wait (2.7 to 2.9 s for 40 words on the GPU, 3.3 to 3.5 s on the CPU), about 1.5 GB more memory and a 3.5 GB download.

Not measured in either round: the unlocked main screen, a second dictation while the first is still being polished, battery drain, and behaviour when the phone is warm (thermal status stayed 0).
