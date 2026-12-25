package app.otohari.core

import java.io.File
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AutomaticDownloadsTest {
    @get:Rule val temp = TemporaryFolder()
    private val calls = mutableListOf<Request>()
    private fun session(vararg answers: String) = DroppedNeedle("https://music.example/dn", "otohari", { request, _ ->
        val text = answers[calls.size]
        calls += request
        Reply(200, text.toByteArray())
    }, { 0L }, {}).Session("test", "Phone")

    private val savedFilter = FilteredSection(id = "12345678-1234-4234-8234-123456789abc", name = "Mix",
        kind = SectionKind.Songs)

    @Test fun standaloneImportedFilterSurvivesReloadAndHonorsRemovedSongs() = runBlocking {
        val source = DownloadCollection(CollectionKind.Filter, savedFilter.id, savedFilter.name, savedFilter)
        val policy = DownloadPolicy(sources = listOf(source))
        val index = DownloadIndex(policy, members = mapOf(source.key to emptyList()),
            excludedDigests = setOf(sha256Hex("song")))
        val restored = DownloadIndex.decode(index.encode())
        assertEquals(index, restored)
        val plan = session(one).downloadPlan(restored, emptyList())
        assertFalse(plan.incomplete)
        assertTrue(plan.wanted.isEmpty())
        assertEquals(listOf("song"), plan.index.members.values.single())
        assertNotNull(plan.index.policy.sources.single().importedFilter)
        assertFalse(plan.index.allowing(setOf("song")).excludes("song"))
    }

    @Test fun backgroundRefreshRequiresExplicitOptInAndEligibleNetwork() {
        val original = DownloadIndex(DownloadPolicy(listOf(recent)), members = mapOf(recent.key to listOf("song")))
        val legacy = org.json.JSONObject(String(original.encode())).apply { remove("background") }
        assertFalse(DownloadIndex.decode(legacy.toString().toByteArray()).policy.scheduled)
        assertFalse(DownloadPolicy(background = true).scheduled)
        val enabled = original.editing(original.policy.copy(background = true)).copy(refreshed = 1000)
        val saved = DownloadIndex.decode(enabled.encode())
        val due = 1000 + DownloadIndex.REFRESH_INTERVAL
        assertEquals(enabled, saved)
        assertFalse(saved.backgroundDue(due - 1, 0, true, true))
        assertFalse(saved.backgroundDue(due, due + 1, true, true))
        assertFalse(saved.backgroundDue(due, 0, false, true))
        assertFalse(saved.backgroundDue(due, 0, true, false))
        assertTrue(saved.backgroundDue(due, due, true, true))
        assertTrue(saved.editing(saved.policy.copy(unmetered = false)).backgroundDue(due, 0, true, false))
        assertFalse(saved.editing(saved.policy.copy(sources = emptyList())).backgroundDue(due, 0, true, true))
        assertTrue(saved.due(1, 0))
    }

    @Test fun audioOnlySurvivesReloadWithoutLosingTheWaveformChoice() {
        val draft = DownloadPolicy(waveforms = true)
        val audioOnly = draft.copy(completeDownloads = false)
        assertTrue(draft.completeDownloads)
        assertFalse(audioOnly.completeDownloads)
        assertTrue(audioOnly.waveforms)
        val index = DownloadIndex(policy = audioOnly)
        assertEquals(index, DownloadIndex.decode(index.encode()))
        val legacy = org.json.JSONObject(String(index.encode())).apply { remove("completeDownloads") }
        assertEquals(draft, DownloadIndex.decode(legacy.toString().toByteArray()).policy)
    }

    @Test fun existingIndexesKeepWaveformPreparationOffUntilEnabled() {
        val index = DownloadIndex(policy = DownloadPolicy(unmetered = false))
        val legacy = org.json.JSONObject(String(index.encode())).apply { remove("waveforms") }
        assertEquals(index, DownloadIndex.decode(legacy.toString().toByteArray()))
        val next = index.editing(index.policy.copy(waveforms = true))
        assertEquals(next, DownloadIndex.decode(next.encode()))
    }

    private val song = Track("song", "Song", "Band", "Album", "album")
    private val row = """{"id":"song","title":"Song","artist_name":"Band","album_id":"album","album_title":"Album"}"""
    private val one = """{"items":[$row],"total":1}"""
    private val first = """{"items":[$row],"next":"two+2","total":2}"""
    private val other = row.replace("song", "other")
    private val last = """{"items":[$other],"total":2}"""
    private val playlist = DownloadCollection(CollectionKind.Playlist, "p", "My playlist")
    private val recent = DownloadCollection(CollectionKind.Recent)
    private val artist = DownloadCollection(CollectionKind.Artist, "band", "Band")
    private val detail = """{"id":"p","name":"List","is_owner":true,"is_redacted":false,"track_count":2,"tracks":[
        {"position":0,"id":"a","track_name":"Song","artist_name":"Band","album_name":"Album","source_type":"local","track_source_id":"song"},
        {"position":1,"id":"b","track_name":"Song","artist_name":"Band","album_name":"Album","source_type":"local","track_source_id":"song"}]}"""

    private val imported = detail.replaceFirst(""""source_type":"local","track_source_id":"song"""",
        """"source_type":"","album_id":"album"""")
    private val links = """{"sources":{"a":["local"],"b":["local"]}}"""

    @Test fun manualAlbumChecksEveryPageBeforeSavingEvenWhenFirstIsAlreadyOffline() = runBlocking {
        val album = Pin(Kind.Album, "album", "Album")
        val api = session(first, last, first, one, first, first, last.replace("2}", "1}"),
            one.replace("\"album\"", "\"another\""))
        val songs = api.albumDownloadTracks(album, listOf(song))
        assertEquals(listOf("song", "other"), songs.map { it.id })
        assertEquals("two+2", calls.last().url.queryParameter("after"))
        assertTrue(calls.all { it.url.queryParameter("album_id") == "album" })
        val disk = OfflineLibrary(temp.newFolder())
        assertEquals(listOf("other"), disk.manualQueue(setOf("song"), songs).map { it.id })
        repeat(4) {
            assertTrue(runCatching { api.albumDownloadTracks(album, listOf(song)) }.isFailure)
        }
        assertEquals(8, calls.size)
        assertTrue(calls.all { it.method == "GET" })
    }

    @Test fun ownerResolvesMissingRowsButOnlyUsesConfirmedFileIdentifiers() = runBlocking {
        val api = session(imported, links, detail, imported.replace("is_owner\":true", "is_owner\":false"),
            imported, links, imported)
        val pin = Pin(Kind.Playlist, "p", "List")
        assertEquals(listOf("song", "song"), api.open(pin).tracks.map { it.id })
        assertEquals("POST", calls[1].method)
        assertTrue(calls[1].url.encodedPath.endsWith("/playlists/p/resolve-sources"))
        assertEquals(listOf("song"), api.open(pin).tracks.map { it.id })
        assertEquals(4, calls.size)
        val old = DownloadIndex(DownloadPolicy(listOf(playlist)))
        assertTrue(runCatching { api.downloadPlan(old, emptyList()) }.isFailure)
        assertEquals(7, calls.size)
    }

    @Test fun smartDownloadPlanRejectsTruncatedAndAmbiguousResults() = runBlocking {
        val source = DownloadCollection(CollectionKind.Smart, "smart", "Rated")
        val api = session(one, """{"items":[],"total":3,"next_cursor":null}""")
        repeat(2) {
            assertTrue(runCatching { api.downloadPlan(DownloadIndex(DownloadPolicy(listOf(source))), emptyList()) }.isFailure)
        }
    }

    @Test fun completeSnapshotPreservesPlaylistOrderAndUsesOneFilePerId() = runBlocking {
        val list = DeviceList("Test", SmartRules(extras = mapOf(Condition.Genre to "Pop")))
        val sources = listOf(playlist, artist, recent, DownloadCollection(CollectionKind.Favorites),
            DownloadCollection.from(list.pin)!!, DownloadCollection(CollectionKind.Smart, "smart", "Rated"))
        val index = DownloadIndex(DownloadPolicy(sources), excluded = setOf("other"))
        val plan = session(detail, first, last, one, one, one, one.dropLast(1) + ""","next_cursor":null}""").downloadPlan(index, listOf(list))
        assertEquals(listOf("song"), plan.wanted.map { it.id })
        assertEquals(listOf("song", "song"), plan.index.members[playlist.key])
        assertEquals(listOf("song", "other"), plan.index.members[artist.key])
        assertEquals("band", calls[1].url.queryParameter("artist_id"))
        assertEquals("two+2", calls[2].url.queryParameter("after"))
        assertEquals("25", calls[3].url.queryParameter("limit"))
        assertEquals("true", calls[4].url.queryParameter("favorites"))
        assertEquals("Pop", calls[5].url.queryParameter("genre"))
        assertTrue(calls[6].url.encodedPath.endsWith("/smart-playlists/smart/tracks"))
        assertEquals(plan.index, DownloadIndex.decode(plan.index.encode()))
        assertEquals(mapOf(sources[4].key to list.rules), plan.index.deviceRules)
        assertTrue(plan.index.editing(DownloadPolicy()).deviceRules.isEmpty())
        assertTrue(plan.index.editing(DownloadPolicy()).members.isEmpty())
    }

    @Test fun removedDeviceListKeepsItsFilesAndDoesNotBlockOtherSources() = runBlocking {
        val list = DeviceList("Gone", SmartRules(limit = 1))
        val device = DownloadCollection.from(list.pin)!!
        val index = DownloadIndex(DownloadPolicy(listOf(device, recent)), members = mapOf(device.key to listOf("old")))
        val plan = session(one).downloadPlan(index, emptyList())
        assertTrue(plan.incomplete)
        assertEquals(listOf("old"), plan.index.members[device.key])
        assertEquals(listOf("song"), plan.wanted.map { it.id })
        assertTrue(plan.reconcile(listOf(SavedTrack(song.copy(id = "old"), temp.root, 200, true)), emptySet()).obsolete.isEmpty())
    }

    @Test fun changingOrIncompletePagesNeverBecomeDeletionPlans() = runBlocking {
        val api = session(first, one, last, first, first, one)
        val index = DownloadIndex(DownloadPolicy(listOf(artist)))
        repeat(3) { assertTrue(runCatching { api.downloadPlan(index, emptyList()) }.isFailure) }
        val wrong = DownloadCollection(CollectionKind.Album, "wrong", "Wrong")
        assertTrue(runCatching { api.downloadPlan(DownloadIndex(DownloadPolicy(listOf(wrong))), emptyList()) }.isFailure)
    }

    @Test fun staleRemoteEntriesNeverAuthorizePruning() = runBlocking {
        val plan = session(detail.replace("local","remote")).downloadPlan(DownloadIndex(DownloadPolicy(listOf(playlist))), emptyList())
        assertTrue(plan.incomplete)
        val saved = SavedTrack(song, temp.root, 200, true)
        assertTrue(plan.reconcile(listOf(saved), emptySet()).obsolete.isEmpty())
    }

    @Test fun trimRespectsManualAndQueuedSongsAndAudioBudget() {
        val manual = SavedTrack(song.copy(id = "manual"), temp.root, 999999999, false)
        val queued = SavedTrack(song.copy(id = "queued"), temp.root, 100, true)
        val index = DownloadIndex(DownloadPolicy(listOf(artist), 128))
        val over = SavedTrack(song, temp.root, index.policy.bytes, true)
        val plan = DownloadPlan(index, listOf(song, manual.track, song.copy(id = "new")), false)
        val batch = plan.reconcile(listOf(manual, queued, over), setOf("queued"))
        assertEquals(listOf(over), batch.obsolete)
        assertEquals(index.policy.bytes - 100, batch.remaining)
        assertEquals(listOf("new"), batch.missing.map { it.id })
        assertTrue(batch.limited)
    }

    @Test fun automaticOriginAndExclusionsSurviveRestartAndPromotionProtectsFromStaleCleanup() = runBlocking {
        val dir = File(temp.root, "music")
        val store = OfflineLibrary(dir)
        val data = "fLaC".toByteArray() + ByteArray(128)
        val index = DownloadIndex(DownloadPolicy(listOf(artist)), setOf("other"), mapOf(artist.key to listOf(song.id)))
        store.saveIndex(index)
        assertTrue(runCatching { store.store(song, data.inputStream(), data.size.toLong(), "audio/flac", 128) {} }
            .exceptionOrNull() is DownloadLimit)
        assertTrue(store.scan().isEmpty())
        val saved = store.store(song, data.inputStream(), data.size.toLong(), "audio/flac", 132) {}
        val cold = OfflineLibrary(dir)
        assertEquals(saved, cold.scan().single())
        assertTrue(saved.automatic)
        assertEquals(index, cold.loadIndex())
        assertTrue(OfflineLibrary(File(temp.root,"other")).loadIndex().policy.sources.isEmpty())
        cold.makeManual(saved)
        assertFalse(store.scan().single().automatic)
        assertTrue(runCatching { store.removeAutomatic(saved) }.isFailure)
        assertTrue(saved.file.exists())
        store.clear()
        assertFalse(dir.exists())
    }
}
