package app.otohari.core

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OfflineLibraryTest {
    @Test fun retryOnlyLastAttemptedFailuresStillInTheManualQueue() {
        val paused = song.copy(id = "paused")
        val failures = ManualDownloadFailures()
        val pending = listOf(paused, song)
        assertTrue(failures.remaining(pending).isEmpty())
        failures.record(song)
        assertEquals(listOf(song), failures.remaining(pending + song))
        assertTrue(failures.remaining(listOf(paused)).isEmpty())
        assertTrue(failures.remaining(pending).isEmpty())
        failures.record(song)
        failures.begin()
        assertTrue(failures.remaining(pending).isEmpty())
    }

    @get:Rule val temp = TemporaryFolder()
    private val song = Track("id:2", "A / B", "Band", "Album", "album")
    private val bytes = "fLaC".toByteArray() + ByteArray(262144)

    @Test fun selectedCopiesAreScopedToTheConfirmedFilesAndKeepOnlyTemporaryCopies() {
        val manual = SavedTrack(song, temp.newFile(), 100)
        val automatic = SavedTrack(song.copy(id = "auto"), temp.newFile(), 100, automatic = true)
        val cache = SavedTrack(song.copy(id = "cache"), temp.newFile(), 100, cached = true)
        val inventory = listOf(manual, automatic, cache).associateBy { it.track.id }
        assertNull(SavedCopyBatch.select(emptyList(), inventory))
        assertNull(SavedCopyBatch.select(listOf(song, song.copy(id = "missing")), inventory))
        assertFalse(SavedCopyBatch.select(listOf(song), inventory)!!.canKeep)
        assertTrue(SavedCopyBatch.select(listOf(cache.track), inventory)!!.canKeep)
        val batch = SavedCopyBatch.select(listOf(automatic.track, song, automatic.track), inventory)!!
        assertTrue(batch.canKeep)
        assertEquals(listOf(automatic, manual), batch.files)
        assertTrue(batch.current(inventory - "cache"))
        assertFalse(batch.current(inventory - "auto"))
        assertFalse(batch.current(inventory + ("auto" to automatic.copy(automatic = false))))
        assertFalse(batch.current(inventory + (song.id to manual.copy(file = temp.newFile()))))
    }

    @Test fun playOrderRequiresCompletePagesAndMatchesUniqueIDs() = runBlocking {
        val row = """{"id":"id:2","album_id":"album","title":"Song","artist_name":"Band","album_title":"A"}"""
        val first = """{"items":[$row],"play_stats":{"id:2":{"play_count":3,"last_played":130},"other":{"play_count":8,"last_played":191}},"next":"p+1"}"""
        val last = """{"items":[],"play_stats":{}}"""
        val old = """{"items":[]}"""
        val replies = listOf(first, last, first, first.substringBefore(",\"next\"") + "}", first, old, old)
        val calls = mutableListOf<okhttp3.Request>()
        val api = DroppedNeedle("https://example.test/dn", "client", { request, _ ->
            val reply = replies[calls.size]
            calls += request
            Reply(200, reply.toByteArray())
        }, { 0L }, {}).Session("token", "phone")
        val batch = LibraryDetails.batches(listOf(song)).single()
        assertEquals(mapOf("id:2" to 130.0), batch.played(api))
        assertEquals("p+1", calls.last().url.queryParameter("after"))
        assertTrue(batch.played(api).isEmpty())
        assertTrue(runCatching { batch.played(api) }.exceptionOrNull() is HistoryUnavailable)
        assertTrue(calls.all { it.method == "GET" && it.url.queryParameter("include_play_stats") == "true" })
        assertTrue(batch.resolve(api).isEmpty())
        assertNull(calls.last().url.queryParameter("include_play_stats"))
    }

    @Test fun recentDownloadsSurviveRestartAndRemainLocalToEachCopy() = runBlocking {
        val root = File(temp.root, "first")
        val store = OfflineLibrary(root)
        suspend fun save(track: Track) = store.store(track, bytes.inputStream(), bytes.size.toLong(), "audio/flac") {}
        val first = save(song)
        val second = save(song.copy(id = "b"))
        val files = listOf(first, second).associateBy { it.track.id }
        assertEquals(2, store.savePlayed(files, mapOf("id:2" to 38.0, "b" to 90.0)))
        val cold = OfflineLibrary(root)
        assertEquals(listOf("b","id:2"), cold.loadPlayed(cold.scan()))
        assertFalse(File(root, "recent-downloads.json").readText().contains("id:2"))
        assertNull(OfflineLibrary(File(temp.root, "other")).loadPlayed(emptyList()))
        cold.remove(second)
        save(second.track)
        assertEquals(listOf("id:2"), cold.loadPlayed(cold.scan()))
        cold.clearPlayed()
        assertNull(cold.loadPlayed(cold.scan()))
        assertEquals(2, cold.scan().size)
    }

    @Test fun downloadedHistoryIsBoundedAndDamageDoesNotHideSongs() = runBlocking {
        val root = File(temp.root, "bounded")
        val store = OfflineLibrary(root)
        val files = (1..101).associate { i ->
            val track = song.copy(id = i.toString())
            track.id to store.store(track, bytes.inputStream(0, 16), 16, "audio/flac") {}
        }
        val times = files.keys.associateWith { it.toDouble() }
        assertEquals(100, store.savePlayed(files, times))
        assertEquals((101 downTo 2).map { it.toString() }, store.loadPlayed(store.scan()))
        File(root, "recent-downloads.json").writeBytes(ByteArray(16385))
        assertTrue(runCatching { store.loadPlayed(store.scan()) }.isFailure)
        assertEquals(101, store.scan().size)
        store.clearPlayed()
        assertNull(store.loadPlayed(store.scan()))
    }

    @Test fun explicitSaveProtectsCachedAndAutomaticCopiesAndJournalsOnlyMissing() = runBlocking {
        val store = OfflineLibrary(temp.root)
        store.saveIndex(DownloadIndex(policy = DownloadPolicy(cachePlayback = true, cacheMiB = 128)))
        val size = bytes.size.toLong()
        store.store(song, bytes.inputStream(), size, "audio/flac", size) {}
        val manual = song.copy(id = "manual")
        store.store(manual, bytes.inputStream(), size, "audio/flac") {}
        val cache = song.copy(id = "cached")
        val staged = store.captureFile().apply { writeBytes(bytes) }
        val local = requireNotNull(store.installCache(cache, staged, size, emptySet())).associateBy { it.track.id }
        val missing = song.copy(id = "new")
        val paused = song.copy(id = "paused")
        store.manualQueue(local.keys, listOf(paused))
        val tooMany = List(10000) { song.copy(id = "track$it") }
        assertTrue(runCatching { store.prepareManual(listOf(song, cache) + tooMany, local) }.isFailure)
        assertEquals(local, store.scan().associateBy { it.track.id })
        assertEquals(listOf(missing), store.prepareManual(listOf(song, cache, manual, missing, song, missing), local))
        val cold = OfflineLibrary(temp.root)
        assertEquals(listOf(paused, missing), cold.manualQueue(local.keys))
        assertEquals(local.keys, cold.scan().map { it.track.id }.toSet())
        assertTrue(cold.scan().none { it.cached || it.automatic })
    }

    @Test fun failedPreparationDoesNotReturnAnUnjournaledTransfer() = runBlocking {
        val store = OfflineLibrary(temp.root)
        val tooMany = List(10001) { song.copy(id = "id$it") }
        assertTrue(runCatching { store.prepareManual(tooMany, emptyMap()) }.isFailure)
        assertTrue(store.manualQueue(emptySet()).isEmpty())
        val file = File(temp.root, "manual-v1.json").apply { writeText("broken") }
        assertTrue(runCatching { store.prepareManual(listOf(song), emptyMap()) }.isFailure)
        assertEquals("broken", file.readText())
    }

    @Test fun manualRecoverySkipsCompletedFilesAfterColdStart() = runBlocking {
        val root = File(temp.root, "first")
        val store = OfflineLibrary(root)
        val next = song.copy(id = "second", title = "Second", durationSeconds = 172.0)
        assertEquals(listOf(song, next), store.manualQueue(emptySet(), listOf(song, next, song)))
        val saved = store.store(song, bytes.inputStream(), bytes.size.toLong(), "audio/flac") {}
        val cold = OfflineLibrary(root)
        cold.discardPartial()
        val completed = cold.scan().map { it.track.id }.toSet()
        assertEquals(listOf(next), cold.manualQueue(completed))
        assertTrue(OfflineLibrary(File(temp.root, "other")).manualQueue(emptySet()).isEmpty())
        assertTrue(runCatching { cold.manualQueue(completed, listOf(song.copy(id = "../bad"))) }.isFailure)
        val third = song.copy(id = "third")
        assertEquals(listOf(next, third), cold.manualQueue(completed, listOf(next, third)))
        cold.discardManualQueue()
        assertTrue(cold.manualQueue(emptySet()).isEmpty())
        assertEquals(listOf(saved), cold.scan())
        cold.manualQueue(completed, listOf(next))
        cold.clear()
        assertTrue(OfflineLibrary(root).manualQueue(emptySet()).isEmpty())
    }

    @Test fun damagedRecoveryListIsPreservedUntilExplicitlyDiscarded() {
        val file = File(temp.root, "manual-v1.json").apply { writeText("broken") }
        val store = OfflineLibrary(temp.root)
        assertTrue(runCatching { store.manualQueue(emptySet(), listOf(song)) }.isFailure)
        assertEquals("broken", file.readText())
        store.discardManualQueue()
        assertEquals(listOf(song), store.manualQueue(emptySet(), listOf(song)))
    }

    @Test fun cachedSmartOrderRequiresSameSessionAndRules() {
        val folder = File(temp.root, "first")
        val store = OfflineLibrary(folder)
        val list = DeviceList("Test", SmartRules(TrackFilter(rating = 5)))
        val tracks = listOf(song, song.copy(id = "a"))
        store.rememberMatches(list, tracks)
        val cold = OfflineLibrary(folder)
        assertEquals(listOf("id:2", "a"), cold.matches(list.copy(title = "Renamed")))
        assertTrue(cold.matches(list.copy(rules = SmartRules(TrackFilter(favorites = true)))).isEmpty())
        assertTrue(OfflineLibrary(File(temp.root, "other")).matches(list).isEmpty())
        assertTrue(cold.scan().isEmpty())
        store.rememberMatches(list, emptyList())
        assertTrue(cold.matches(list).isEmpty())
        repeat(17) { store.rememberMatches(DeviceList("Another", list.rules), tracks) }
        assertEquals(16, folder.listFiles()!!.size)
        store.clear()
        assertFalse(folder.exists())
    }

    @Test fun detailsPreserveAudioAndRejectStaleOrWrongFile() = runBlocking {
        val folder = File(temp.root, "first")
        val store = OfflineLibrary(folder)
        val saved = store.store(song, bytes.inputStream(), bytes.size.toLong(), "audio/flac", bytes.size.toLong()) {}
        store.saveWaveform(saved, List(112) { .5f })
        val fresh = song.copy(artistId = "guest", dateAdded = 100.0, albumArtistId = "band", year = 1999, format = "flac")
        for (bad in listOf(fresh.copy(id = "wrong"), fresh.copy(albumId = "wrong"), fresh.copy(title = "x".repeat(66000)))) {
            assertTrue(runCatching { store.refreshDetails(saved, bad) }.isFailure)
            assertEquals(saved, store.scan().single())
        }
        store.refreshDetails(saved, fresh)
        assertTrue(runCatching { store.refreshDetails(saved, song) }.isFailure)
        val cold = OfflineLibrary(folder)
        val restored = cold.scan().single()
        assertEquals(saved.copy(track = fresh), restored)
        assertEquals(112, cold.savedWaveform(restored)?.size)
        assertArrayEquals(bytes, restored.file.readBytes())
    }

    @Test fun detailBatchesRequireUniqueIdsAcrossPagesAndKeepOldTags() = runBlocking {
        val calls = mutableListOf<okhttp3.Request>()
        val replies = listOf("""{"items":[{"id":"one","album_id":"a","artist_name":"Guest","album_title":"Album","title":"Song","artist_id":"lead","album_artist_id":"group","date_added":234.0},{"id":"two","album_id":"a","artist_name":"Guest","album_title":"Album","title":"Song","artist_id":"lead","album_artist_id":"group","date_added":234.0},{"id":"three","album_id":"wrong","artist_name":"Guest","album_title":"Album","title":"Song","artist_id":"lead","album_artist_id":"group","date_added":234.0}],"next":"more"}""",
            """{"items":[{"id":"two","album_id":"a","artist_name":"Guest","album_title":"Album","title":"Song","artist_id":"lead","album_artist_id":"group","date_added":234.0},{"id":"four","album_id":"a","artist_name":"Guest","album_title":"Album","title":"Song","artist_id":"lead","album_artist_id":"group","date_added":234.0}]}""",
            """{"items":[{"id":"other","album_id":"a","artist_name":"Guest","album_title":"Album","title":"Song","artist_id":"lead","album_artist_id":"group","date_added":234.0},{"id":"old","album_id":"a","artist_name":"Guest","album_title":"Album","title":"Song","artist_id":"lead","album_artist_id":"group","date_added":234.0}]}""")
        val session = DroppedNeedle("https://example.test/dn", "client", { request, _ ->
            val reply = replies[calls.size]
            calls += request
            Reply(200, reply.toByteArray())
        }, { 0L }, {}).Session("token", "phone")
        val album = listOf("one", "two", "three", "four").map {
            song.copy(id = it, albumId = "a", loudness = Loudness(-3.0), durationSeconds = 14.0,
                seed = RadioSeed(null, null, null, "Folk"), year = 1983, format = "mp3")
        }
        val groups = LibraryDetails.batches(album + song.copy(id = "old", albumId = ""))
        assertEquals(2, groups.size)
        val result = groups.first().resolve(session)
        assertEquals(setOf("one", "four"), result.keys)
        val first = result.getValue("one")
        assertEquals("lead", first.artistId)
        assertEquals("group", first.albumArtistId)
        assertEquals(234.0, first.dateAdded)
        assertEquals(14.0, first.durationSeconds)
        assertEquals("Folk", first.seed?.genre)
        assertEquals(1983, first.year)
        assertEquals("mp3", first.format)
        assertEquals(-3.0, first.loudness.trackGain)
        assertEquals("a", groups.last().resolve(session)["old"]?.albumId)
        assertEquals("a", calls.first().url.queryParameter("album_id"))
        assertEquals("more", calls[1].url.queryParameter("after"))
        assertEquals("A / B", calls.last().url.queryParameter("q"))
        assertTrue(calls.all { it.method == "GET" && it.url.encodedPath.endsWith("/library/tracks") })
    }

    @Test fun interruptedPageDoesNotCommitPartialDetails() = runBlocking {
        val store = OfflineLibrary(File(temp.root, "first"))
        val saved = store.store(song, bytes.inputStream(), bytes.size.toLong(), "audio/flac") {}
        var calls = 0
        val session = DroppedNeedle("https://example.test/dn", "client", { _, _ ->
            if (++calls == 2) throw java.io.IOException()
            Reply(200, """{"items":[{"id":"id:2","title":"New","album_id":"album","artist_name":"Band","album_title":"Album"}],"next":"more"}""".toByteArray())
        }, { 0L }, {}).Session("token", "phone")
        try {
            LibraryDetails.batches(listOf(song)).single().resolve(session).values.forEach { store.refreshDetails(saved, it) }
            fail("Expected an interrupted album read")
        } catch (_: java.io.IOException) { }
        assertEquals(2, calls)
        assertEquals(saved, store.scan().single())
    }

    @Test fun commitAndColdStart() = runBlocking {
        val folder = File(temp.root, "first")
        val store = OfflineLibrary(folder)
        val steps = mutableListOf<Float>()
        val saved = store.store(song, bytes.inputStream(), bytes.size.toLong(), "application/octet-stream") {
            assertTrue(store.scan().isEmpty())
            steps.add(it)
        }
        assertEquals(1f, steps.last())
        assertEquals(listOf(saved), OfflineLibrary(folder).scan())
        assertTrue(OfflineLibrary(File(temp.root, "second")).scan().isEmpty())
        saved.file.writeBytes(byteArrayOf(1))
        assertTrue(store.scan().isEmpty())
        store.remove(saved)
        assertFalse(saved.file.exists())
    }

    @Test fun rejectedDownloadsLeaveNoFiles() = runBlocking {
        val store = OfflineLibrary(temp.root)
        for (size in listOf(-1, 0, 5, bytes.size + 1, Int.MAX_VALUE)) {
            assertTrue(runCatching { store.store(song, bytes.inputStream(), size.toLong(), "audio/flac") {} }.isFailure)
        }
        for (mime in listOf("text/html", "application/octet-stream")) {
            assertTrue(runCatching { store.store(song, ByteArray(32).inputStream(), 32, mime) {} }.isFailure)
        }
        assertTrue(temp.root.listFiles()!!.isEmpty())
    }

    @Test fun optionalFilesShareAlbumButNeverCrossAccounts() = runBlocking {
        val root = File(temp.root, "one")
        val store = OfflineLibrary(root)
        val other = OfflineLibrary(File(temp.root, "two"))
        suspend fun save(track: Track) = store.store(track, bytes.inputStream(), bytes.size.toLong(), "audio/flac") {}
        val first = save(song)
        val second = save(song.copy(id = "second"))
        val cover = byteArrayOf(3, 2, 1)
        store.saveCover(first, cover)
        val lines = listOf(LyricLine("🎵 <00:01.2>A", 1000), LyricLine("B"),
            LyricLine("C D", 2000, 3000, listOf(LyricPhrase("C ", 2000, 2500), LyricPhrase("D", 2500, 3000))))
        store.saveLyrics(first, lines)
        val peaks = List(112) { it / 111f }
        store.saveWaveform(first, peaks)
        assertTrue(runCatching { store.saveWaveform(first, peaks.drop(1)) }.isFailure)
        assertTrue(runCatching { store.saveWaveform(first, List(112) { Float.NaN }) }.isFailure)
        val loaded = requireNotNull(OfflineLibrary(root).savedWaveform(first))
        peaks.indices.forEach { assertEquals(peaks[it], loaded[it], .002f) }
        assertNull(other.savedWaveform(first))
        assertNull(store.savedWaveform(second))
        File(first.file.parentFile, "peaks-v2").writeBytes(byteArrayOf(0))
        assertNull(store.savedWaveform(first))
        assertEquals(lines, OfflineLibrary(root).savedLyrics(first))
        assertNull(other.savedLyrics(first))
        assertNull(other.savedCover(first))
        assertTrue(runCatching { other.saveCover(first, cover) }.isFailure)
        assertTrue(runCatching { store.saveCover(first, ByteArray(2097153)) }.isFailure)
        assertTrue(store.shareCover(first, second) { source, target ->
            java.nio.file.Files.createLink(File(target).toPath(), File(source).toPath())
        })
        store.removeLyrics(first)
        assertNull(store.savedLyrics(first))
        assertArrayEquals(cover, store.savedCover(first))
        File(first.file.parentFile, "lyrics.json").writeText("invalid")
        assertNull(store.savedLyrics(first))
        assertEquals(2, store.scan().size)
        store.remove(first)
        assertArrayEquals(cover, store.savedCover(second))
        assertNull(store.savedLyrics(second))
        store.clear()
        assertNull(store.savedCover(second))
    }
}
