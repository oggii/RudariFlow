package com.rudariflow.voice.bench

import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class WavReaderTest {
    private fun wav(samples: ShortArray, extraChunk: Boolean): ByteArray {
        val extra = if (extraChunk) 8 + 3 + 1 else 0 // odd-sized chunk + pad byte
        val buf = ByteBuffer.allocate(44 + extra + samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray()).putInt(36 + extra + samples.size * 2).put("WAVE".toByteArray())
        buf.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(16000).putInt(32000)
            .putShort(2).putShort(16)
        if (extraChunk) buf.put("LIST".toByteArray()).putInt(3).put(byteArrayOf(1, 2, 3, 0))
        buf.put("data".toByteArray()).putInt(samples.size * 2)
        samples.forEach { buf.putShort(it) }
        return buf.array()
    }

    @Test
    fun readsSamplesAsFloats() {
        val w = WavReader.read(wav(shortArrayOf(0, 16384, -32768), extraChunk = false))
        assertEquals(16000, w.sampleRate)
        assertEquals(listOf(0f, 0.5f, -1f), w.samples.toList())
    }

    @Test
    fun skipsOtherChunksWithPadding() {
        val w = WavReader.read(wav(shortArrayOf(8192), extraChunk = true))
        assertEquals(listOf(0.25f), w.samples.toList())
    }
}
