package app.otohari.playback

import app.otohari.core.QueueSnapshot
import okio.BufferedSource
import java.io.OutputStream

/** One atomic file with up to two independently bounded JSON records. The first
 * line remains readable even if the undo record is missing or damaged. */
internal data class QueueRecovery(val current: QueueSnapshot, val previous: QueueSnapshot? = null) {
    // Write each record directly so the two largest queues never need a third combined copy.
    fun writeTo(output: OutputStream) {
        output.write(current.recoveryBytes())
        val undo = previous?.let { runCatching { it.recoveryBytes() }.getOrNull() } ?: return
        output.write(10)
        output.write(undo)
    }

    companion object {
        const val MAX = QueueSnapshot.MAX_BYTES * 2 + 1

        fun readFrom(source: BufferedSource): QueueRecovery? {
            val limit = QueueSnapshot.MAX_BYTES.toLong()
            val split = source.indexOf(10.toByte(), 0, limit + 1)
            if (split < 0) {
                if (source.request(limit + 1)) return null
                return QueueSnapshot.decode(source.readByteArray())?.let { QueueRecovery(it) }
            }
            val active = QueueSnapshot.decode(source.readByteArray(split)) ?: return null
            source.skip(1)
            val undo = if (source.request(limit + 1)) null else QueueSnapshot.decode(source.readByteArray())
            return QueueRecovery(active, undo)
        }
    }
}

/** Collapse a burst of saves to the last snapshot while the serial writer is
 * occupied. Reads and sign-out delimit batches, including across player changes. */
internal class CheckpointWrites {
    private class Batch(var value: QueueRecovery)
    private var pending: Batch? = null

    @Synchronized fun barrier() { pending = null }

    @Synchronized fun offer(value: QueueRecovery): (() -> QueueRecovery)? {
        pending?.let { it.value = value; return null }
        val batch = Batch(value)
        pending = batch
        return {
            synchronized(this) {
                if (pending === batch) pending = null
                batch.value
            }
        }
    }
}
