# Android: does a changed prompt make Gemma 4 E2B apply self-corrections?

Follows `2026-12-17-android-benchmark-round-2-results.md`, section 5. Raw logs: `docs/superpowers/specs/2026-12-17-android-self-correction-prompt-test-logs/`.

## Setup

Pixel 10 Pro, 2026-12-17, 20:35 to 20:40, same method as the benchmark rounds. Gemma 4 E2B on LiteRT-LM, CPU, system prompt read ahead, speculative decoding. Battery 20 %, 36.0 °C at the end; thermal status 0.

Three prompts (`CleanupBenchActivity`, `--es variant`):

- **base:** the app's prompt as ported from the PC.
- **b:** the self-correction rule rewritten: it names the correction words in English and German, says to write only the final version, gives one English and one German example, and says an answering "no" stays.
- **c:** b plus two worked examples given as earlier turns of the conversation (one German, one English). None of the examples in b or c occurs in the test inputs.

Two input sets: ten one-sentence dictations written for this test (six with a self-correction, three with a genuine "no"/"nein", one with neither; 2 runs each, both runs identical everywhere), and the five inputs of the benchmark rounds (3 runs).

## One-sentence dictations

| Input (raw) | base | b | c |
|---|---|---|---|
| "am mittwoch äh nein am donnerstag" | applied | applied | applied |
| "zweihundert franken nein zweihundertfünfzig franken" | applied | applied | applied |
| "an thomas ich meine an stefan" | kept | kept | applied |
| "at three no wait at four pm" | applied | applied | applied |
| "to john sorry i mean to sarah" | applied | applied | applied |
| "twelve no fifteen chairs" | kept | kept | applied |
| Self-corrections applied | 4 of 6 | 4 of 6 | 6 of 6 |
| Genuine "nein"/"no" kept (3 inputs) | 3 of 3 | 3 of 3 | 3 of 3 |
| "den vertrag und die zwei offerten" | wrong word: "die zwei offerierten" | "Offerten" | "offerten" (not capitalised) |

## The benchmark inputs with prompt c

| Input | base (round 2) | c |
|---|---|---|
| `de_40` "um halb vier nein um halb fünf" | kept as spoken | kept as spoken |
| `en_40` "to wednesday no thursday afternoon" | kept: "Wednesday, no Thursday afternoon?" | kept, split into two sentences: "to Wednesday? No, Thursday afternoon." |
| `de_90` "bis freitag nein bis donnerstag" | kept as spoken | **meaning changed:** "bis Freitag oder Donnerstag" |
| `en_8` "um yeah let me know …" | "Let me know what works for you." | filler kept: "Yeah, let me know what works for you." |

## Cost of prompt c

Creating the conversation takes 2.3 to 2.6 s against 1.5 to 1.6 s (done ahead of the dictation). The wait after the dictation arrives is unchanged: 0.6 to 0.9 s for the one-sentence inputs, 1.7 to 1.8 s for 40 words, 4.5 s for 86 words.

## Finding

- Prompt b changes nothing that was measured for self-corrections.
- Prompt c fixes the two remaining one-sentence cases, but in dictations of several sentences it applies none of the three self-corrections and makes one of them worse than the base prompt (a changed meaning, where the base prompt leaves the words as spoken).
- With the base prompt, a self-correction E2B does not apply stays in the text as spoken. In neither round did the base prompt on the CPU change a meaning.

Not tested: prompt b on the benchmark inputs, other example wordings, E4B with these prompts.
