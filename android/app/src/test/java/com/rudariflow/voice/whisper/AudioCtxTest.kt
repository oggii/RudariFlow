package com.rudariflow.voice.whisper

import org.junit.Assert.assertEquals
import org.junit.Test

class AudioCtxTest {
    private fun ctx(seconds: Double) = DecodePolicy.audioCtxFor((seconds * 16_000).toInt())

    @Test
    fun coversTheAudioPlusPadInStepsOf64() {
        assertEquals(576, ctx(10.0)) // 500 + 64 -> 564 -> 576
        assertEquals(704, ctx(12.24)) // 612 + 64 -> 676 -> 704
        assertEquals(448, ctx(7.4)) // 370 + 64 -> 434 -> 448
    }

    @Test
    fun shortDictationsGetTheMinimumContext() {
        // 192 (2.2 s) and 256 (2.6 s) were the trimmed windows of the slow outliers.
        assertEquals(DecodePolicy.MIN_AUDIO_CTX, ctx(0.5))
        assertEquals(DecodePolicy.MIN_AUDIO_CTX, ctx(2.2))
        assertEquals(DecodePolicy.MIN_AUDIO_CTX, ctx(2.6))
        assertEquals(DecodePolicy.MIN_AUDIO_CTX, ctx(0.0))
    }

    @Test
    fun fullWindowForLongAudio() {
        assertEquals(DecodePolicy.FULL_AUDIO_CTX, ctx(29.0))
        assertEquals(DecodePolicy.FULL_AUDIO_CTX, ctx(30.0))
        assertEquals(DecodePolicy.FULL_AUDIO_CTX, ctx(95.0))
    }
}
