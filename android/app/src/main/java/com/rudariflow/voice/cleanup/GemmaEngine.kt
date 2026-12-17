package com.rudariflow.voice.cleanup

import android.os.SystemClock
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.SamplerConfig
import com.rudariflow.voice.model.ModelCatalog
import com.rudariflow.voice.model.ModelStore
import java.io.File

/**
 * Gemma 4 E2B through LiteRT-LM on the CPU, set up as measured on the Pixel
 * 10 Pro: the system prompt is read when the conversation is created
 * ([prepare], during the recording) and speculative decoding is on. One
 * conversation per dictation, so no dictation sees another.
 */
@OptIn(ExperimentalApi::class)
class GemmaEngine(private val store: ModelStore, private val cacheDir: File) : CleanupEngine {
    private var engine: Engine? = null
    private var ready: Conversation? = null
    private var readyFor: List<String>? = null

    @Volatile
    private var running: Conversation? = null

    override val isLoaded: Boolean get() = engine != null

    override fun load(): Long {
        if (engine != null) return 0
        val set = ModelCatalog.CLEANUP
        if (!store.isReady(set)) throw CleanupException("the correction model is not downloaded")
        val start = SystemClock.elapsedRealtime()
        try {
            @Suppress("DEPRECATION")
            ExperimentalFlags.enableSpeculativeDecoding = true
            engine = Engine(
                EngineConfig(
                    modelPath = store.file(set.files.first()).absolutePath,
                    backend = Backend.CPU(),
                    cacheDir = cacheDir.path,
                ),
            ).also { it.initialize() }
        } catch (e: Throwable) {
            engine = null
            throw CleanupException("could not load the correction model: ${e.message}", e)
        }
        return SystemClock.elapsedRealtime() - start
    }

    override fun prepare(dictionary: List<String>) {
        if (ready != null && readyFor == dictionary) return
        dropReady()
        ready = create(dictionary)
        readyFor = dictionary
    }

    override fun polish(spoken: String, language: String?, dictionary: List<String>): String {
        if (readyFor != dictionary) dropReady()
        val conversation = ready ?: create(dictionary)
        ready = null
        readyFor = null
        running = conversation
        try {
            return conversation.sendMessage(CleanupPrompt.user(spoken, language)).toString()
        } catch (e: Throwable) {
            throw CleanupException("correction failed: ${e.message}", e)
        } finally {
            running = null
            runCatching { conversation.close() }
        }
    }

    override fun cancel() {
        runCatching { running?.cancelProcess() }
    }

    override fun unload() {
        dropReady()
        runCatching { engine?.close() }
        engine = null
    }

    private fun create(dictionary: List<String>): Conversation {
        val e = engine ?: throw CleanupException("no model loaded")
        return e.createConversation(
            ConversationConfig(
                systemInstruction = Contents.of(CleanupPrompt.system(dictionary)),
                samplerConfig = SamplerConfig(topK = 40, topP = 0.95, temperature = CleanupPrompt.TEMPERATURE),
                prefillPrefaceOnInit = true,
                // The dictation is not known yet; the time limit and the answer check bound the output.
                maxOutputToken = MAX_OUTPUT_TOKENS,
            ),
        )
    }

    private fun dropReady() {
        runCatching { ready?.close() }
        ready = null
        readyFor = null
    }

    private companion object {
        const val MAX_OUTPUT_TOKENS = 1024
    }
}
