package com.rudariflow.voice.bench

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Reads 16-bit PCM mono WAV files (the benchmark clips) into floats in [-1, 1]. */
object WavReader {
    class Wav(val sampleRate: Int, val samples: FloatArray) {
        val seconds: Double get() = samples.size.toDouble() / sampleRate
    }

    fun read(bytes: ByteArray): Wav {
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(bytes.size >= 12 && tag(buf, 0) == "RIFF" && tag(buf, 8) == "WAVE") { "not a WAV file" }
        var pos = 12
        var channels = 0
        var rate = 0
        var bits = 0
        while (pos + 8 <= bytes.size) {
            val id = tag(buf, pos)
            val size = buf.getInt(pos + 4)
            val body = pos + 8
            when (id) {
                "fmt " -> {
                    require(buf.getShort(body).toInt() == 1) { "not PCM" }
                    channels = buf.getShort(body + 2).toInt()
                    rate = buf.getInt(body + 4)
                    bits = buf.getShort(body + 14).toInt()
                }
                "data" -> {
                    require(channels == 1 && bits == 16) { "need 16-bit mono, got $channels ch $bits bit" }
                    val end = minOf(bytes.size, body + size)
                    val samples = FloatArray((end - body) / 2) { i -> buf.getShort(body + 2 * i) / 32768f }
                    return Wav(rate, samples)
                }
            }
            pos = body + size + (size and 1)
        }
        throw IllegalArgumentException("no data chunk")
    }

    private fun tag(buf: ByteBuffer, at: Int): String =
        String(ByteArray(4) { buf.get(at + it) }, Charsets.US_ASCII)
}
