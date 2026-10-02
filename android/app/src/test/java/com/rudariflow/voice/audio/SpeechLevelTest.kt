package com.rudariflow.voice.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.sin

class SpeechLevelTest {
    private val rate = SpeechLevel.SAMPLE_RATE

    private fun silence(seconds: Float, noise: Float = 0.0005f, seed: Long = 1): FloatArray {
        val r = Random(seed)
        return FloatArray((seconds * rate).toInt()) { (r.nextGaussian() * noise).toFloat() }
    }

    private fun tone(seconds: Float, amplitude: Float = 0.1f) =
        FloatArray((seconds * rate).toInt()) { (amplitude * sin(2 * PI * 220 * it / rate)).toFloat() }

    private fun concat(vararg parts: FloatArray): FloatArray {
        val out = FloatArray(parts.sumOf { it.size })
        var at = 0
        for (p in parts) {
            p.copyInto(out, at)
            at += p.size
        }
        return out
    }

    @Test
    fun rmsOfASine() {
        assertEquals(0.1f / Math.sqrt(2.0).toFloat(), SpeechLevel.rms(tone(1f)), 0.001f)
        assertEquals(0f, SpeechLevel.rms(FloatArray(0)), 0f)
    }

    @Test
    fun speechSecondsCountsLoudFrames() {
        val pcm = concat(silence(2f), tone(3f), silence(1f, seed = 2))
        assertEquals(3f, SpeechLevel.speechSeconds(pcm), 0.05f)
    }

    @Test
    fun quietRoomHasNoSpeech() {
        assertEquals(0f, SpeechLevel.speechSeconds(silence(5f)), 0f)
        assertEquals(0f, SpeechLevel.speechSeconds(FloatArray(100)), 0f)
    }

    @Test
    fun speechWithoutPausesStillCounts() {
        // No quiet frames to learn the background from: the threshold is capped.
        assertEquals(4f, SpeechLevel.speechSeconds(tone(4f)), 0.05f)
    }

    @Test
    fun meterMapsDecibels() {
        assertEquals(0f, SpeechLevel.meter(0f), 0f)
        assertEquals(0f, SpeechLevel.meter(0.0005f), 0f) // -66 dBFS
        assertEquals(0.4f, SpeechLevel.meter(0.01f), 0.01f) // -40 dBFS
        assertEquals(0.8f, SpeechLevel.meter(0.1f), 0.01f) // -20 dBFS
        assertEquals(1f, SpeechLevel.meter(0.5f), 0f)
    }

    private fun feed(d: SilenceDetector, rms: Float, seconds: Float): Boolean {
        var stop = false
        repeat((seconds / 0.05f).toInt()) { stop = d.update(rms, 0.05f) || stop }
        return stop
    }

    @Test
    fun autoStopAfterQuietFollowingSpeech() {
        val d = SilenceDetector(2)
        assertFalse(feed(d, 0.0005f, 1f))
        assertFalse(feed(d, 0.05f, 3f))
        assertTrue(d.heardSpeech)
        assertFalse(feed(d, 0.0005f, 1.5f))
        assertTrue(feed(d, 0.0005f, 0.6f))
    }

    @Test
    fun shortPausesDoNotStop() {
        val d = SilenceDetector(2)
        feed(d, 0.05f, 1f)
        assertFalse(feed(d, 0.0005f, 1.5f))
        assertFalse(feed(d, 0.05f, 0.5f))
        assertFalse(feed(d, 0.0005f, 1.5f))
    }

    @Test
    fun noSpeechStopsAfterTheGrace() {
        val d = SilenceDetector(2)
        assertFalse(feed(d, 0.0005f, 6.5f))
        assertTrue(feed(d, 0.0005f, 0.6f))
        assertFalse(d.heardSpeech)
    }

    @Test
    fun offNeverStops() {
        val d = SilenceDetector(0)
        feed(d, 0.05f, 1f)
        assertFalse(feed(d, 0.0005f, 60f))
    }
}
