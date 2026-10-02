package com.rudariflow.voice.audio

import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Energy-based speech/silence measures for 16 kHz mono samples in [-1, 1].
 * Rough by design: they drive the level ring, the optional silence auto-stop
 * and the plausibility check of a transcript, not the transcription itself.
 */
object SpeechLevel {
    const val SAMPLE_RATE = 16_000

    /** 20 ms analysis frames. */
    const val FRAME = 320

    /** Below this RMS (about -48 dBFS) a frame is never speech. */
    const val MIN_SPEECH_RMS = 0.004f

    /** Above this RMS (about -34 dBFS) a frame is always speech. */
    const val MAX_SPEECH_THRESHOLD = 0.02f

    /** Speech must be this many times louder than the background. */
    const val NOISE_FACTOR = 2.5f

    fun rms(pcm: FloatArray, from: Int = 0, length: Int = pcm.size - from): Float {
        if (length <= 0) return 0f
        var sum = 0.0
        for (i in from until from + length) {
            val s = pcm[i].toDouble()
            sum += s * s
        }
        return sqrt(sum / length).toFloat()
    }

    /** The RMS a frame needs to count as speech over a background of [noiseFloor]. */
    fun threshold(noiseFloor: Float): Float =
        (noiseFloor * NOISE_FACTOR).coerceIn(MIN_SPEECH_RMS, MAX_SPEECH_THRESHOLD)

    /**
     * Seconds of 20 ms frames that are louder than the threshold, with the
     * background taken from the quietest tenth of the frames.
     */
    fun speechSeconds(pcm: FloatArray): Float {
        val frames = pcm.size / FRAME
        if (frames == 0) return 0f
        val levels = FloatArray(frames) { rms(pcm, it * FRAME, FRAME) }
        val sorted = levels.sortedArray()
        val floor = sorted[(frames - 1) / 10]
        val limit = threshold(floor)
        val speech = levels.count { it > limit }
        return speech * FRAME.toFloat() / SAMPLE_RATE
    }

    /** RMS to 0..1 for the level ring: -60 dBFS (or less) = 0, -10 dBFS (or more) = 1. */
    fun meter(rms: Float): Float {
        if (rms <= 0f) return 0f
        val db = 20f * log10(rms)
        return ((db + 60f) / 50f).coerceIn(0f, 1f)
    }
}

/**
 * Decides when a recording stops by itself after [autoStopSeconds] of quiet
 * (0 = never). Fed with the RMS of consecutive chunks while recording. The
 * quiet only counts once speech has been heard; if nobody speaks at all, the
 * recording stops after [autoStopSeconds] + [NO_SPEECH_GRACE_S].
 */
class SilenceDetector(private val autoStopSeconds: Int) {
    private var floor = -1f
    private var quietSeconds = 0f
    private var totalSeconds = 0f

    var heardSpeech = false
        private set

    /** Adds one chunk; returns true when the recording should stop now. */
    fun update(rms: Float, chunkSeconds: Float): Boolean {
        // Background estimate: follows quieter chunks at once, louder ones slowly.
        floor = if (floor < 0f || rms < floor) rms else floor + (rms - floor) * 0.02f
        val speech = rms > SpeechLevel.threshold(floor)
        totalSeconds += chunkSeconds
        if (speech) {
            heardSpeech = true
            quietSeconds = 0f
        } else {
            quietSeconds += chunkSeconds
        }
        if (autoStopSeconds <= 0) return false
        return if (heardSpeech) quietSeconds >= autoStopSeconds
        else totalSeconds >= autoStopSeconds + NO_SPEECH_GRACE_S
    }

    companion object {
        const val NO_SPEECH_GRACE_S = 5f
    }
}
