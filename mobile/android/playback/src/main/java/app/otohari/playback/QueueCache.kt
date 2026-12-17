package app.otohari.playback

import android.util.AtomicFile
import app.otohari.core.QueueSnapshot
import java.io.File
import kotlinx.coroutines.*
import okio.buffer
import okio.source

/** Ordered across player instances so a pending checkpoint cannot undo a sign-out. */
internal class QueueCache(directory: File, owner: String) {
    private val file = AtomicFile(File(directory, "queue-${owner.substringAfterLast('.')}"))

    private val writes = CheckpointWrites()

    suspend fun load(): QueueRecovery? {
        writes.barrier()
        return withContext(io) {
            runCatching {
                file.openRead().use {
                    if (it.channel.size() > QueueRecovery.MAX) null else QueueRecovery.readFrom(it.source().buffer())
                }
            }.getOrNull()
        }
    }

    fun save(state: QueueSnapshot?, previous: QueueSnapshot? = null) {
        if (state == null) {
            writes.barrier()
            writer.launch { file.delete() }
            return
        }
        val latest = writes.offer(QueueRecovery(state, previous)) ?: return
        writer.launch {
            val recovery = latest()
            val stream = runCatching { file.startWrite() }.getOrNull() ?: return@launch
            try {
                recovery.writeTo(stream)
                file.finishWrite(stream)
            } catch (error: Exception) {
                file.failWrite(stream)
                // Keep the last complete file on I/O failure, never restore a different
                // queue when this one is invalid or exceeds the recovery limit.
                if (error !is java.io.IOException) file.delete()
            }
        }
    }

    private companion object {
        val io = Dispatchers.IO.limitedParallelism(1)
        val writer = CoroutineScope(SupervisorJob() + io)
    }
}
