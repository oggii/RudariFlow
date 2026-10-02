package com.rudariflow.voice.whisper

import kotlin.math.ceil
import kotlin.math.min

/**
 * How the keyboard decodes a dictation (pure, unit-tested). The fast pass
 * encodes only the part of the 30 s window the audio covers; these rules keep
 * that window from getting so small that Whisper's decoder loops, cap the
 * tokens it may produce and bound its time, so a bad pass ends quickly and a
 * wider retry takes over.
 */
object DecodePolicy {
    /** Encoder positions of the full 30 s window (50 per second). */
    const val FULL_AUDIO_CTX = 1500

    /** Extra encoder positions after the end of the audio (about 1.3 s). */
    const val AUDIO_CTX_PAD = 64

    /**
     * Smallest trimmed encoder context. Below it a short dictation (2-2.5 s,
     * context 192) sent the decoder into repetition loops on the phone: up to
     * 220 tokens per pass, rerun by Whisper's temperature fallback, 9-22 s.
     */
    const val MIN_AUDIO_CTX = 384

    /** Whisper's own limit per 30 s window (n_text_ctx / 2 - 4). */
    const val WHISPER_MAX_TOKENS = 220

    /** Token cap: this many for any dictation, plus [TOKENS_PER_SECOND] per second of audio. */
    const val BASE_TOKENS = 16
    const val TOKENS_PER_SECOND = 8.0

    /** Time budget of the fast pass: this much, plus [BUDGET_MS_PER_SECOND] per second of audio. */
    const val BASE_BUDGET_MS = 3000
    const val BUDGET_MS_PER_SECOND = 500

    private const val SAMPLE_RATE = 16_000

    /**
     * Encoder context for [samples] at 16 kHz: the audio plus [AUDIO_CTX_PAD],
     * rounded up to a multiple of 64, at least [MIN_AUDIO_CTX]; the full window
     * from about 28 s on (the decoder skips the rest of the window, so it must
     * cover all the audio).
     */
    fun audioCtxFor(samples: Int): Int {
        val positions = (samples + 319) / 320 + AUDIO_CTX_PAD
        val rounded = (positions + 63) / 64 * 64
        return when {
            rounded >= FULL_AUDIO_CTX -> FULL_AUDIO_CTX
            rounded < MIN_AUDIO_CTX -> MIN_AUDIO_CTX
            else -> rounded
        }
    }

    /**
     * Tokens Whisper may produce per 30 s window for [samples] of audio:
     * [BASE_TOKENS] + [TOKENS_PER_SECOND] per second (fast German dictation
     * needs about 4-5), 0 (= no cap) where that reaches Whisper's own limit.
     */
    fun maxTokensFor(samples: Int): Int {
        val seconds = min(samples.toDouble() / SAMPLE_RATE, 30.0)
        val cap = BASE_TOKENS + ceil(TOKENS_PER_SECOND * seconds).toInt()
        return if (cap >= WHISPER_MAX_TOKENS) 0 else cap
    }

    /** True when a pass stopped at the cap of [maxTokensFor] instead of ending by itself. */
    fun hitTokenCap(lastPassTokens: Int, maxTokens: Int): Boolean =
        maxTokens > 0 && lastPassTokens >= maxTokens

    /** Time budget of the fast pass for [samples] of audio, ms. */
    fun budgetMsFor(samples: Int): Int =
        BASE_BUDGET_MS + (BUDGET_MS_PER_SECOND.toLong() * samples / SAMPLE_RATE).toInt()

    /**
     * The fast pass: trimmed window, token cap, one greedy pass (no
     * temperature fallback), time budget. From about 28 s of audio it is the
     * full window already: no budget then, since no retry could do better.
     */
    fun fastPass(samples: Int): DecodeOptions {
        val ctx = audioCtxFor(samples)
        return DecodeOptions(
            audioCtx = ctx,
            maxTokens = maxTokensFor(samples),
            temperatureInc = 0f,
            budgetMs = if (ctx < FULL_AUDIO_CTX) budgetMsFor(samples) else 0,
        )
    }

    /**
     * Encoder context of the retry: twice the fast pass's, up to the full
     * window. The full window costs 6-8 s even for 2 s of audio (the encoder
     * always runs over all 1500 positions); 768 costs about 2 s and was clean
     * on every clip where 192/256 looped. From about 14 s of audio on it is
     * the full window.
     */
    fun fallbackAudioCtx(samples: Int): Int = min(FULL_AUDIO_CTX, 2 * audioCtxFor(samples))

    /** The retry: a wider window ([fallbackAudioCtx]), still capped, one greedy pass, no budget. */
    fun fallbackPass(samples: Int) = DecodeOptions(
        audioCtx = fallbackAudioCtx(samples),
        maxTokens = maxTokensFor(samples),
        temperatureInc = 0f,
    )
}
