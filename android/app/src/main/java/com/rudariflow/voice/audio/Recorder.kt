package com.rudariflow.voice.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log

/**
 * Records 16 kHz mono from the microphone (VOICE_RECOGNITION source: no
 * automatic gain or noise suppression tuned for calls) on its own thread.
 * Float samples when the device supports them, else 16-bit converted.
 * Listener callbacks arrive on the main thread. One recording at a time.
 */
class Recorder(private val listener: Listener) {
    enum class StopReason { USER, SILENCE, MAX_LENGTH }

    interface Listener {
        /** About 20 times a second: [level] 0..1 for the ring, [elapsedMs] since the start. */
        fun onLevel(level: Float, elapsedMs: Long)

        /** The recording ended (not after [cancel]); the microphone is already released. */
        fun onRecorded(pcm: FloatArray, reason: StopReason)

        /** The microphone could not be used (busy, silenced by another app, or failed). */
        fun onMicError(detail: String)
    }

    private val main = Handler(Looper.getMainLooper())

    /** One recording: its own flags, so a cancelled one can't touch the next. */
    private class Session {
        @Volatile
        var stopReason: StopReason? = null

        @Volatile
        var cancelled = false
    }

    /** The current recording (main thread only). */
    private var session: Session? = null

    val isRecording: Boolean get() = session?.let { it.stopReason == null && !it.cancelled } == true

    /**
     * Starts recording; false (with [Listener.onMicError] posted) when the
     * microphone can't be opened. Throws SecurityException without the
     * RECORD_AUDIO permission.
     */
    @SuppressLint("MissingPermission") // the caller checks the permission
    fun start(autoStopSeconds: Int, maxSeconds: Int = MAX_SECONDS): Boolean {
        cancel()
        val record = open() ?: run {
            postError("AudioRecord could not be initialised")
            return false
        }
        try {
            record.startRecording()
        } catch (e: IllegalStateException) {
            record.release()
            postError("startRecording failed: ${e.message}")
            return false
        }
        if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            record.release()
            postError("not recording after start (microphone busy)")
            return false
        }
        val s = Session()
        session = s
        val t = Thread({ loop(s, record, autoStopSeconds, maxSeconds) }, "recorder")
        t.priority = Thread.MAX_PRIORITY
        t.start()
        return true
    }

    /** Ends the recording; [Listener.onRecorded] follows with the audio. */
    fun stop(reason: StopReason = StopReason.USER) {
        session?.let { if (it.stopReason == null) it.stopReason = reason }
    }

    /** Ends the recording and drops the audio (no callback). */
    fun cancel() {
        session?.cancelled = true
        session = null
    }

    @SuppressLint("MissingPermission")
    private fun open(): AudioRecord? {
        for (encoding in listOf(AudioFormat.ENCODING_PCM_FLOAT, AudioFormat.ENCODING_PCM_16BIT)) {
            val min = AudioRecord.getMinBufferSize(SpeechLevel.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, encoding)
            if (min <= 0) continue
            val bytesPerSample = if (encoding == AudioFormat.ENCODING_PCM_FLOAT) 4 else 2
            val record = try {
                AudioRecord.Builder()
                    .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(encoding)
                            .setSampleRate(SpeechLevel.SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                            .build()
                    )
                    // Half a second of headroom: the reader takes 50 ms chunks.
                    .setBufferSizeInBytes(maxOf(min, SpeechLevel.SAMPLE_RATE / 2 * bytesPerSample))
                    .build()
            } catch (e: UnsupportedOperationException) {
                null
            } catch (e: IllegalArgumentException) {
                null
            }
            if (record == null) continue
            if (record.state == AudioRecord.STATE_INITIALIZED) return record
            record.release()
        }
        return null
    }

    private fun loop(s: Session, record: AudioRecord, autoStopSeconds: Int, maxSeconds: Int) {
        val isFloat = record.audioFormat == AudioFormat.ENCODING_PCM_FLOAT
        val maxSamples = maxSeconds * SpeechLevel.SAMPLE_RATE
        var pcm = FloatArray(SpeechLevel.SAMPLE_RATE * 10)
        var size = 0
        val chunk = FloatArray(CHUNK)
        val shorts = if (isFloat) null else ShortArray(CHUNK)
        val silence = SilenceDetector(autoStopSeconds)
        val start = SystemClock.elapsedRealtime()
        var silencedChecked = false
        var failure: String? = null
        try {
            while (!s.cancelled && s.stopReason == null) {
                val n = if (shorts == null) {
                    record.read(chunk, 0, CHUNK, AudioRecord.READ_BLOCKING)
                } else {
                    val r = record.read(shorts, 0, CHUNK, AudioRecord.READ_BLOCKING)
                    for (i in 0 until maxOf(r, 0)) chunk[i] = shorts[i] / 32768f
                    r
                }
                if (n < 0) {
                    failure = "read failed ($n)"
                    break
                }
                if (n == 0) continue
                val take = minOf(n, maxSamples - size)
                if (size + take > pcm.size) pcm = pcm.copyOf(minOf(maxOf(pcm.size * 2, size + take), maxSamples))
                System.arraycopy(chunk, 0, pcm, size, take)
                size += take

                val rms = SpeechLevel.rms(chunk, 0, n)
                val elapsed = SystemClock.elapsedRealtime() - start
                val level = SpeechLevel.meter(rms)
                main.post { if (session === s && !s.cancelled) listener.onLevel(level, elapsed) }

                // Another app holding the microphone (a call) silences us instead of failing.
                if (!silencedChecked && elapsed >= SILENCED_CHECK_MS) {
                    silencedChecked = true
                    if (record.activeRecordingConfiguration?.isClientSilenced == true) {
                        failure = "silenced by another app"
                        break
                    }
                }
                val auto = when {
                    size >= maxSamples -> StopReason.MAX_LENGTH
                    silence.update(rms, n.toFloat() / SpeechLevel.SAMPLE_RATE) -> StopReason.SILENCE
                    else -> null
                }
                if (auto != null && s.stopReason == null) s.stopReason = auto
            }
        } finally {
            // Release the microphone at once, before anything else happens.
            try {
                record.stop()
            } catch (_: IllegalStateException) {
            }
            record.release()
        }
        if (s.cancelled) return
        if (failure != null) {
            Log.w(TAG, "microphone: $failure")
            main.post {
                if (session === s && !s.cancelled) {
                    session = null
                    listener.onMicError(failure)
                }
            }
            return
        }
        val audio = pcm.copyOf(size)
        val reason = s.stopReason ?: StopReason.USER
        main.post {
            if (session === s && !s.cancelled) {
                session = null
                listener.onRecorded(audio, reason)
            }
        }
    }

    private fun postError(detail: String) {
        main.post { listener.onMicError(detail) }
    }

    companion object {
        private const val TAG = "RFIme"

        /** 50 ms at 16 kHz: about 20 level updates a second. */
        const val CHUNK = 800

        /** Longest dictation; it is transcribed when the limit is reached. */
        const val MAX_SECONDS = 120

        private const val SILENCED_CHECK_MS = 300L
    }
}
