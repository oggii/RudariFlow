package com.rudariflow.voice.whisper

import org.junit.Assert.assertEquals
import org.junit.Test

class AudioCtxTest {
    private fun ctx(seconds: Double) = WhisperEngine.audioCtxFor((seconds * 16_000).toInt())

    @Test
    fun coversTheAudioPlusPadInStepsOf64() {
        assertEquals(128, ctx(0.5)) // 25 + 64 -> 128
        assertEquals(576, ctx(10.0)) // 500 + 64 -> 564 -> 576
        assertEquals(704, ctx(12.24)) // 612 + 64 -> 676 -> 704
    }

    @Test
    fun fullWindowForLongAudio() {
        assertEquals(WhisperEngine.FULL_AUDIO_CTX, ctx(29.0))
        assertEquals(WhisperEngine.FULL_AUDIO_CTX, ctx(30.0))
        assertEquals(WhisperEngine.FULL_AUDIO_CTX, ctx(95.0))
    }
}
