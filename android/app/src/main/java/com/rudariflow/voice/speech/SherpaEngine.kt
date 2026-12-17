package com.rudariflow.voice.speech

import android.os.SystemClock
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.rudariflow.voice.model.ModelCatalog
import com.rudariflow.voice.model.ModelStore

/**
 * Parakeet TDT 0.6b v3 through sherpa-onnx (ONNX Runtime on the CPU). The
 * whole recording is decoded in one piece; the model detects German or
 * English by itself and writes punctuation and capitals.
 */
class SherpaEngine(private val store: ModelStore, private val threads: Int = DEFAULT_THREADS) : SpeechEngine {
    private var recognizer: OfflineRecognizer? = null

    override val isLoaded: Boolean get() = recognizer != null

    override fun load(): Long {
        if (recognizer != null) return 0
        val set = ModelCatalog.SPEECH
        if (!store.isReady(set)) throw SpeechException("the speech model is not downloaded")
        fun path(suffix: String) = store.file(set.files.first { it.name.endsWith(suffix) }).absolutePath
        val start = SystemClock.elapsedRealtime()
        try {
            recognizer = OfflineRecognizer(
                assetManager = null,
                config = OfflineRecognizerConfig(
                    modelConfig = OfflineModelConfig(
                        transducer = OfflineTransducerModelConfig(
                            encoder = path("encoder.int8.onnx"),
                            decoder = path("decoder.int8.onnx"),
                            joiner = path("joiner.int8.onnx"),
                        ),
                        tokens = path("tokens.txt"),
                        modelType = "nemo_transducer",
                        numThreads = threads,
                    ),
                ),
            )
        } catch (e: Throwable) {
            throw SpeechException("could not load the speech model: ${e.message}", e)
        }
        return SystemClock.elapsedRealtime() - start
    }

    override fun transcribe(pcm16k: FloatArray): String {
        val r = recognizer ?: throw SpeechException("no model loaded")
        val stream = r.createStream()
        try {
            stream.acceptWaveform(pcm16k, SAMPLE_RATE)
            r.decode(stream)
            return r.getResult(stream).text.trim()
        } finally {
            stream.release()
        }
    }

    override fun unload() {
        recognizer?.release()
        recognizer = null
    }

    companion object {
        /** Measured on the Pixel 10 Pro: 6 threads gain under 10 % on long clips and lose on short ones. */
        const val DEFAULT_THREADS = 4
        private const val SAMPLE_RATE = 16_000
    }
}
