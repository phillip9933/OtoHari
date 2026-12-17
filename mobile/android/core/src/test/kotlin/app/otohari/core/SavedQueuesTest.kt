package app.otohari.core

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SavedQueuesTest {
    @get:Rule val temp = TemporaryFolder()
    private val song = Track("a", "Song", "Singer", "Album", "id")
    private val state = QueueSnapshot(listOf(song, song), 1, 42700, 2, null)
    private fun store() = SavedQueues(temp.root, "pins.v1." + "a".repeat(64))

    @Test fun currentQueueComesFirstByIdentityEvenWithDuplicateNames() {
        val store = store()
        val other = store.save("A", state)
        store.save("Mix", state)
        store.save("Mix", state.copy(index = 0))
        val sorted = store.list()
        val current = sorted.last()
        assertEquals(listOf(current) + sorted.dropLast(1), store.list(current.id))
        assertEquals(other, store.list().first())
        store.remove(current.id)
        assertEquals(sorted.dropLast(1), store.list(current.id))
    }

    @Test fun scopedOrderedSnapshotsAndRenames() {
        val store = store()
        val item = store.save("  Late / night  ", state)
        assertEquals("Late / night", item.name)
        assertEquals(2, item.count)
        assertTrue(SavedQueues(temp.root, "b".repeat(64)).list().isEmpty())
        val other = store.save("早朝", state.copy(index = 0))
        val first = store.rename(item.id, "After dark")
        assertEquals(listOf(first, other), store.list())
        assertEquals(first, store().info(item.id))
        assertTrue(runCatching { SavedQueues(temp.root, "b".repeat(64)).info(item.id) }.isFailure)
        assertEquals(state, store().load(item.id))
        assertTrue(runCatching { store.rename(first.id, "  ") }.isFailure)
        assertEquals(first, store.list().first())
        store.remove(first.id)
        assertTrue(runCatching { store.info(first.id) }.isFailure)
        assertEquals(listOf(other), store.list())
        assertTrue(runCatching { store.load(first.id) }.isFailure)
    }

    @Test fun loadedCopyKeepsOccurrencesAndPicksWithoutSavingTheCursorOrSourceName() {
        val order = UpcomingOrder(4).toggle(1)!!.first.inserted(2, 1, true)
        val live = state.copy(tracks = List(5) { song }, next = Continuation("after", false, true, null),
            order = order, savedID = java.util.UUID.randomUUID())
        val copy = requireNotNull(live.loadedCopy())
        val row = store().save("Loaded", copy)
        assertEquals(live.copy(next = null, savedID = null), store().load(row.id))
        assertTrue(copy.order!!.picked(2))
        assertEquals("after", live.next?.cursor)
        assertFalse(live.canShareOnDN)
        assertNull(live.copy(tracks = List(10001) { song }).loadedCopy())
        assertNull(live.copy(index = -1).loadedCopy())
    }

    @Test fun rejectsTruncatedAndIncompleteQueues() {
        val store = store()
        val item = store.save("Main", state)
        temp.root.walkTopDown().first { it.extension == "ohq" }.writeBytes(byteArrayOf(0))
        assertTrue(store.list().isEmpty())
        assertTrue(runCatching { store.load(item.id) }.isFailure)
        assertTrue(runCatching { SavedQueues(temp.root, "../wrong") }.isFailure)
        assertTrue(runCatching { store.save("x".repeat(101), state) }.isFailure)
        val partial = state.copy(next = Continuation("after", false, true, null))
        assertTrue(runCatching { store.save("Partial", partial) }.isFailure)
        val big = state.copy(tracks = List(10000) { song })
        assertEquals(big, QueueSnapshot.decode(big.recoveryBytes()))
        val excess = big.copy(tracks = big.tracks + song)
        assertTrue(runCatching { excess.recoveryBytes() }.isFailure)
        assertTrue(runCatching { store.save("Excess", excess) }.isFailure)
        assertEquals(big, store.load(store.save("Full", big).id))
    }
}
