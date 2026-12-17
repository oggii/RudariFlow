package com.rudariflow.voice.model

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * One model download at a time for the whole process, so it goes on when the
 * setup screen is left and comes back. Listeners are called on the main thread
 * whenever [status] changes.
 */
class ModelDownloads private constructor(val store: ModelStore) {
    data class Status(
        val running: Boolean = false,
        val setId: String? = null,
        val done: Long = 0,
        val total: Long = 0,
        /** Why the last download of [setId] stopped; null while running or after success. */
        val error: ModelStore.Reason? = null,
    )

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    @Volatile
    var status = Status()
        private set

    @Volatile
    private var cancelRequested = false

    fun addListener(l: () -> Unit) {
        listeners.addIfAbsent(l)
    }

    fun removeListener(l: () -> Unit) {
        listeners.remove(l)
    }

    /** Starts (or continues) downloading [set]; does nothing while a download runs. */
    @Synchronized
    fun start(set: ModelSet) {
        if (status.running) return
        cancelRequested = false
        publish(Status(running = true, setId = set.id, done = store.bytesPresent(set), total = set.bytes))
        Thread({
            val result = store.download(
                set,
                onProgress = { done, total -> publish(Status(running = true, setId = set.id, done = done, total = total)) },
                isCancelled = { cancelRequested },
            )
            val reason = (result as? ModelStore.Result.Failed)?.reason
            Log.i(TAG, "download ${set.id}: $result")
            publish(
                Status(
                    running = false, setId = set.id, done = store.bytesPresent(set), total = set.bytes,
                    error = reason.takeIf { it != ModelStore.Reason.CANCELLED },
                ),
            )
        }, "model-download").start()
    }

    /** Stops the running download; what is there stays and is continued by the next [start]. */
    fun cancel() {
        cancelRequested = true
    }

    private fun publish(s: Status) {
        status = s
        main.post { listeners.forEach { it() } }
    }

    companion object {
        private const val TAG = "RFModels"

        @Volatile
        private var instance: ModelDownloads? = null

        fun get(context: Context): ModelDownloads =
            instance ?: synchronized(this) {
                instance ?: ModelDownloads(ModelStore(File(context.applicationContext.filesDir, "models")))
                    .also { instance = it }
            }
    }
}
