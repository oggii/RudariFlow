package com.rudariflow.voice.whisper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DecodePolicyTest {
    private fun samples(seconds: Double) = (seconds * 16_000).toInt()

    @Test
    fun tokenCapGrowsWithTheAudio() {
        assertEquals(16, DecodePolicy.maxTokensFor(0))
        assertEquals(34, DecodePolicy.maxTokensFor(samples(2.2))) // 16 + ceil(17.6)
        assertEquals(116, DecodePolicy.maxTokensFor(samples(12.5))) // 16 + 100
    }

    @Test
    fun tokenCapLeavesRoomForFastSpeech() {
        // The German test sentence: 12.24 s, about 50 tokens; 6 tokens/s would still fit.
        val cap = DecodePolicy.maxTokensFor(samples(12.24))
        assertTrue(cap >= 6 * 12.24 + 16)
    }

    @Test
    fun noCapWhereWhispersOwnLimitIsLower() {
        assertEquals(0, DecodePolicy.maxTokensFor(samples(26.0))) // 16 + 208 = 224 >= 220
        assertEquals(0, DecodePolicy.maxTokensFor(samples(30.0)))
        assertEquals(0, DecodePolicy.maxTokensFor(samples(120.0))) // per 30 s window
        assertEquals(204, DecodePolicy.maxTokensFor(samples(23.5)))
    }

    @Test
    fun tokenCapHit() {
        assertTrue(DecodePolicy.hitTokenCap(lastPassTokens = 35, maxTokens = 34))
        assertTrue(DecodePolicy.hitTokenCap(lastPassTokens = 34, maxTokens = 34))
        assertFalse(DecodePolicy.hitTokenCap(lastPassTokens = 12, maxTokens = 34))
        assertFalse(DecodePolicy.hitTokenCap(lastPassTokens = 220, maxTokens = 0)) // no cap
    }

    @Test
    fun budgetIsThreeSecondsPlusHalfTheAudio() {
        assertEquals(3000, DecodePolicy.budgetMsFor(0))
        assertEquals(4100, DecodePolicy.budgetMsFor(samples(2.2)))
        assertEquals(9000, DecodePolicy.budgetMsFor(samples(12.0)))
        assertEquals(63_000, DecodePolicy.budgetMsFor(samples(120.0)))
    }

    @Test
    fun fastPassIsOneCappedGreedyPassWithABudget() {
        val o = DecodePolicy.fastPass(samples(2.2))
        assertEquals(DecodePolicy.MIN_AUDIO_CTX, o.audioCtx)
        assertEquals(34, o.maxTokens)
        assertEquals(0f, o.temperatureInc)
        assertEquals(4100, o.budgetMs)
    }

    @Test
    fun longRecordingsHaveNoBudget() {
        // The full window already: a used-up budget would lose the dictation with nothing better to retry.
        val o = DecodePolicy.fastPass(samples(90.0))
        assertEquals(DecodePolicy.FULL_AUDIO_CTX, o.audioCtx)
        assertEquals(0, o.budgetMs)
    }

    @Test
    fun fallbackDoublesTheWindowUpToTheFullOne() {
        assertEquals(768, DecodePolicy.fallbackAudioCtx(samples(2.2)))
        assertEquals(896, DecodePolicy.fallbackAudioCtx(samples(7.4))) // 448 * 2
        assertEquals(1408, DecodePolicy.fallbackAudioCtx(samples(12.24))) // 704 * 2
        assertEquals(DecodePolicy.FULL_AUDIO_CTX, DecodePolicy.fallbackAudioCtx(samples(15.0)))
        assertEquals(DecodePolicy.FULL_AUDIO_CTX, DecodePolicy.fallbackAudioCtx(samples(60.0)))
    }

    @Test
    fun fallbackPassIsCappedWithoutBudget() {
        val o = DecodePolicy.fallbackPass(samples(2.2))
        assertEquals(768, o.audioCtx)
        assertEquals(34, o.maxTokens)
        assertEquals(0f, o.temperatureInc)
        assertEquals(0, o.budgetMs)
    }
}
