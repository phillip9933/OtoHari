package app.otohari.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReadAheadTest {
    @get:Rule val temp = TemporaryFolder()
    private fun song(id: String) = Track(id, "Title", "Artist", "Album", "disc")

    @Test fun networkSettingsAreIndependentAndOptIn() {
        val old = DownloadIndex().encode()
        assertFalse(old.decodeToString().contains("readAhead"))
        assertFalse(DownloadIndex.decode(old).policy.readsAhead)
        val policy = DownloadPolicy(aheadWifi = ReadAhead(5), aheadCellular = ReadAhead(1, 64))
        assertFalse(policy.cachePlayback)
        assertEquals(policy, DownloadIndex.decode(DownloadIndex(policy = policy).encode()).policy)
        assertTrue(runCatching { ReadAhead(Int.MAX_VALUE) }.isFailure)
        assertTrue(runCatching { ReadAhead(2, -1) }.isFailure)
        assertEquals(0L, policy.aheadWifi.waitMillis(65536, 0))
        assertEquals(750L, policy.aheadCellular.waitMillis(65536, 250))
        assertEquals(0L, policy.aheadCellular.waitMillis(65536, 1250))
    }

    @Test fun followsQueueOrderAndBoundsDuplicatesWrapAndSleep() {
        val queue = listOf("b", "a", "b", "d", "c").map(::song)
        fun window(index: Int, all: Boolean = false, sleep: Int = 0, one: Boolean = false) =
            ReadAhead(3).upcoming(queue, index, one, all, sleep).map { it.id }
        assertEquals(listOf("a", "d"), window(0))
        assertEquals(listOf("c"), window(3))
        assertEquals(listOf("c", "b", "a"), window(3, all = true))
        assertEquals(listOf("c"), window(3, all = true, sleep = 2))
        assertTrue(window(2, sleep = 1).isEmpty())
        assertTrue(window(2, one = true).isEmpty())
        assertTrue(window(-1, all = true).isEmpty())
    }

    @Test fun diskRechecksNetworkPolicyAtInstall() = runBlocking {
        val disk = OfflineLibrary(temp.root)
        val profile = AheadProfile(false, StreamQuality(), ReadAhead(1))
        disk.saveIndex(DownloadIndex(policy = DownloadPolicy(aheadWifi = profile.settings)))
        suspend fun add(id: String, request: AheadProfile): List<SavedTrack>? {
            val file = disk.captureFile().apply { writeBytes("fLaC".toByteArray() + ByteArray(128)) }
            return try { disk.installCache(song(id), file, file.length(), emptySet(), request) }
            finally { file.delete() }
        }
        assertNull(add("b", profile.copy(cellular = true)))
        assertEquals("b", add("b", profile)?.single()?.track?.id)
        disk.saveIndex(DownloadIndex())
        assertNull(add("c", profile))
    }
}
