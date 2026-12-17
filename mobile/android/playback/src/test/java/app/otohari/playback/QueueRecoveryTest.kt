package app.otohari.playback

import app.otohari.core.*
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class QueueRecoveryTest {
    private fun decode(data: ByteArray) = QueueRecovery.readFrom(okio.Buffer().write(data))
    private fun QueueRecovery.bytes() = java.io.ByteArrayOutputStream().also { writeTo(it) }.toByteArray()

    private val song = Track("track", "One\nTwo", "Artist", "", "")
    private val first = QueueSnapshot(listOf(song, song), 1, 4500, 2, null, savedID = UUID.randomUUID())
    private val second = QueueSnapshot(listOf(song), 0, 1200, 0, Continuation("page", false, false, null, "", false))

    @Test fun replacementSwapAndLegacyRecovery() {
        assertEquals(QueueRecovery(first), decode(first.encode()))
        val both = QueueRecovery(first, second)
        assertEquals(both, decode(both.bytes()))
        val swap = QueueRecovery(second, first)
        assertEquals(swap, decode(swap.bytes()))
        assertNull(decode(byteArrayOf()))
        assertEquals(QueueRecovery(first), decode(first.encode() + "\n{".toByteArray()))
        assertEquals(QueueRecovery(first), decode(QueueRecovery(first, second.copy(index = 12)).bytes()))
    }

    @Test fun rapidEditsKeepLastUndoWithoutCrossingReadOrDeletion() {
        val writes = CheckpointWrites()
        val load = requireNotNull(writes.offer(QueueRecovery(first)))
        repeat(100) { assertNull(writes.offer(QueueRecovery(second.copy(offsetMs = it.toLong()), first))) }
        writes.barrier()
        val after = requireNotNull(writes.offer(QueueRecovery(first)))
        assertEquals(QueueRecovery(second.copy(offsetMs = 99), first), load())
        assertNull(writes.offer(QueueRecovery(second)))
        assertEquals(QueueRecovery(second), after())
        assertNotNull(writes.offer(QueueRecovery(first)))
    }

    @Test fun oversizedUndoDoesNotInvalidateCurrentAndOversizedCurrentIsRejected() {
        val large = ByteArray(QueueSnapshot.MAX_BYTES + 1)
        assertEquals(QueueRecovery(first), decode(first.encode() + 10.toByte() + large))
        assertNull(decode(large + 10.toByte() + first.encode()))
    }
}
