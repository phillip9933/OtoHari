package app.otohari.core

import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PlaybackCacheTest {
    @get:Rule val temp = TemporaryFolder()
    private val audio = "fLaC".toByteArray() + ByteArray(128)
    private val size = audio.size.toLong()
    private val enabled = DownloadIndex(policy = DownloadPolicy(cachePlayback = true, cacheMiB = 128))
    private fun song(id: String) = Track(id, "Title", "Artist", "Album", "disc")
    private fun store() = OfflineLibrary(temp.root).apply { saveIndex(enabled) }
    private suspend fun OfflineLibrary.add(id: String, data: ByteArray = audio): List<SavedTrack>? {
        val file = captureFile().apply { writeBytes(data) }
        try { return installCache(song(id), file, size, emptySet()) }
        finally { file.delete() }
    }

    @Test fun cacheRequiresExplicitConsentAndHasItsOwnLimit() {
        val old = DownloadIndex().encode()
        assertFalse(old.decodeToString().contains("cachePlayback"))
        val policy = DownloadIndex.decode(old).policy
        assertFalse(policy.cachePlayback)
        assertTrue(policy.unmetered)
        assertEquals(512 * 1048576L, policy.cacheBytes)
        assertEquals(enabled, DownloadIndex.decode(enabled.encode()))
        assertEquals(512 * 1048576L, enabled.policy.bytes)
        assertEquals(128 * 1048576L, enabled.policy.cacheBytes)
        val json = JSONObject(old.decodeToString()).put("cachePlayback", "true")
        assertFalse(DownloadIndex.decode(json.toString().toByteArray()).policy.cachePlayback)
        assertTrue(runCatching { enabled.policy.copy(cacheMiB = Int.MAX_VALUE) }.isFailure)
    }

    @Test fun rechecksSettingsExclusionsAndContentBeforeInstalling() = runBlocking {
        val disk = store()
        disk.saveIndex(DownloadIndex())
        assertNull(disk.add("a"))
        disk.saveIndex(enabled.copy(excluded = setOf("a"), excludedDigests = setOf(EarlierDownloads.digest("b"))))
        assertNull(disk.add("a"))
        assertNull(disk.add("b"))
        assertTrue(runCatching { disk.add("c", ByteArray(audio.size)) }.isFailure)
        assertTrue(runCatching { disk.add("d", audio.copyOf(13)) }.isFailure)
        assertTrue(disk.scan().isEmpty())
        assertFalse(temp.root.listFiles()!!.any { it.name.startsWith(".saving-") })
    }

    @Test fun cachePromotionKeepsFilesAndCountsAgainstOnlyTheChosenBudget() = runBlocking {
        val disk = store()
        val first = disk.add("a")!!.single()
        val second = disk.add("b")!!.first()
        disk.add("c")
        assertEquals(3, disk.scan().count { it.cached })
        val plan = DownloadPlan(enabled, listOf(song("b"), song("b")), false)
        val batch = plan.reconcile(disk.scan(), setOf("b"))
        assertEquals(listOf(second), batch.promotions)
        assertTrue(batch.missing.isEmpty())
        assertEquals(enabled.policy.bytes - size, batch.remaining)
        disk.promoteCache(second)
        disk.makeManual(first)
        assertNull(disk.add("a"))
        assertTrue(disk.trimCache(0, emptySet()))
        val cold = OfflineLibrary(temp.root).scan().associateBy { it.track.id }
        assertEquals(setOf("a", "b"), cold.keys)
        assertEquals(first.file, cold.getValue("a").file)
        assertEquals(second.file, cold.getValue("b").file)
        assertTrue(cold.getValue("b").automatic)
        assertFalse(cold.getValue("a").automatic)
        assertFalse(cold.values.any { it.cached })
    }

    @Test fun leastRecentlyPlayedEvictionHonorsPlayingAndPendingEdits() = runBlocking {
        val disk = store()
        val first = disk.add("a")!!.single()
        for (key in listOf("b", "c", "d")) disk.add(key)
        disk.scan().forEach { assertTrue(File(it.file.parentFile, "cached").setLastModified(1L)) }
        disk.touchCache(first)
        val protected = setOf("b", "d")
        assertTrue(disk.trimCache(3 * size, protected))
        assertEquals(setOf("a", "b", "d"), disk.scan().map { it.track.id }.toSet())
        assertFalse(disk.trimCache(0L, protected))
        assertEquals(protected, disk.scan().map { it.track.id }.toSet())
        assertTrue(disk.trimCache(0L, emptySet()))
        assertTrue(disk.scan().isEmpty())
    }

    @Test fun oldPartialCapturesAreDiscardedAndCannotCrossSessions() = runBlocking {
        val disk = store()
        val file = disk.captureFile().apply { writeBytes(audio) }
        val other = OfflineLibrary(temp.newFolder()).apply { saveIndex(enabled) }
        assertTrue(runCatching { other.installCache(song("a"), file, size, emptySet()) }.isFailure)
        assertTrue(other.scan().isEmpty())
        disk.discardPartial()
        assertFalse(file.exists())
        assertTrue(disk.scan().isEmpty())
    }
}
