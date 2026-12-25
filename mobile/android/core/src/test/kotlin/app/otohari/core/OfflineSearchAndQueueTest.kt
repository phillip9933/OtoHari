package app.otohari.core

import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OfflineSearchAndQueueTest {
    @get:Rule val temp = TemporaryFolder()

    private val calls = AtomicInteger(0)
    private val api = DroppedNeedle("https://example.test/dn", "client", { request, _ ->
        calls.incrementAndGet()
        throw AssertionError("Unexpected network call: ${request.method} ${request.url}")
    }, { 0L }, {})
    private val session = api.Session("token", "Phone").apply { offlineOnly = true }

    private val audio = "fLaC".toByteArray() + ByteArray(256)
    private val artistMbid = "11111111-1111-4111-8111-111111111111"
    private val albumMbid = "22222222-2222-4222-8222-222222222222"
    private val trackManual = Track(
        id = "manual01",
        title = "Harbor Lights",
        artist = "Blue Lantern",
        album = "Night Pier",
        albumId = "alb01",
        durationSeconds = 210.0,
        seed = RadioSeed(artistMbid, albumMbid, null, "Ambient"),
        trackNumber = 1,
        artistId = "art01",
        dateAdded = 200.0,
        albumArtistId = "art01",
        albumArtistName = "Blue Lantern",
        year = 2021,
        format = "flac"
    )
    private val trackAuto = Track(
        id = "auto01",
        title = "Signal Drift",
        artist = "Blue Lantern",
        album = "Night Pier",
        albumId = "alb01",
        durationSeconds = 185.0,
        seed = RadioSeed(artistMbid, albumMbid, null, "Ambient"),
        trackNumber = 2,
        artistId = "art01",
        dateAdded = 210.0,
        albumArtistId = "art01",
        albumArtistName = "Blue Lantern",
        year = 2021,
        format = "flac"
    )
    private val trackCached = Track(
        id = "cache01",
        title = "Midnight Train",
        artist = "Silver Echo",
        album = "Cached Sessions",
        albumId = "alb02",
        durationSeconds = 240.0,
        seed = RadioSeed(artistMbid, null, null, "Jazz"),
        trackNumber = 1,
        artistId = "art02",
        dateAdded = 220.0,
        albumArtistId = "art02",
        albumArtistName = "Silver Echo",
        year = 2024,
        format = "mp3"
    )

    private suspend fun buildOfflineStore(): OfflineLibrary {
        val store = OfflineLibrary(File(temp.root, "offline"))
        val policy = DownloadPolicy(cachePlayback = true, cacheMiB = 128)
        store.saveIndex(DownloadIndex(policy = policy))
        val savedManual = store.store(trackManual, audio.inputStream(), audio.size.toLong(), "audio/flac") {}
        store.store(trackAuto, audio.inputStream(), audio.size.toLong(), "audio/flac", automaticBudget = 1024L * 1024) {}
        val staged = store.captureFile().apply { writeBytes(audio) }
        try {
            assertNotNull(store.installCache(trackCached, staged, audio.size.toLong(), emptySet()))
        } finally {
            staged.delete()
        }
        store.updateFeedback { ledger ->
            ledger.editing(trackManual.id, FeedbackField.Favorite, 1)
                .editing(trackCached.id, FeedbackField.Favorite, 1)
                .editing(trackCached.id, FeedbackField.Rating, 5)
                .editing(trackAuto.id, FeedbackField.Rating, 4)
        }
        val byId = store.scan().associateBy { it.track.id }
        assertTrue(byId.getValue(trackCached.id).cached)
        assertTrue(byId.getValue(trackAuto.id).automatic)
        assertFalse(byId.getValue(trackManual.id).cached)
        store.savePlayed(byId, mapOf(trackCached.id to 300.0, trackManual.id to 100.0))
        return store
    }

    @Test fun offlineSearchAndCatalogSearchCoverDownloadedAndCachedTracksWithZeroNetworkCalls() = runBlocking {
        val store = buildOfflineStore()
        val saved = store.localLibrary()
        val smartList = DeviceList(
            "Cached Favorites",
            SmartRules(TrackFilter(favorites = true), extras = mapOf(Condition.Formats to "mp3"))
        )
        val layout = HomeLayout.restore(smart = listOf(smartList))

        val cachedTrackHit = QuickMusic.Search("Midnight", LibraryBlock.Tracks).load(session, layout, saved)
        assertEquals(listOf(trackCached.id), cachedTrackHit.map { it.selection!!.song.id })
        assertTrue(cachedTrackHit.single().selection!!.downloaded)

        val albumHits = QuickMusic.Search("Cached Sessions", LibraryBlock.Albums).load(session, layout, saved)
        assertEquals(listOf("Cached Sessions"), albumHits.map { it.title })
        val openedAlbum = albumHits.single().folder!!.load(session, layout, saved)
        assertEquals(listOf(trackCached.id), openedAlbum.map { it.selection!!.song.id })

        val artistHits = QuickMusic.Search("Silver", LibraryBlock.Artists).load(session, layout, saved)
        assertEquals(listOf("Silver Echo"), artistHits.map { it.title })

        val genreHits = QuickMusic.Search("Jazz", LibraryBlock.Genres).load(session, layout, saved)
        assertEquals(listOf("Jazz"), genreHits.map { it.title })

        val playlistHits = QuickMusic.Search("Cached Favorites", LibraryBlock.Playlists).load(session, layout, saved)
        assertEquals(listOf("Cached Favorites"), playlistHits.map { it.title })
        val openedSmart = playlistHits.single().folder!!.load(session, layout, saved)
        assertEquals(listOf(trackCached.id), openedSmart.map { it.selection!!.song.id })

        val favHits = QuickMusic.Search("Midnight", LibraryBlock.Favorites).load(session, layout, saved)
        assertEquals(listOf(trackCached.id), favHits.map { it.selection!!.song.id })

        val allHits = QuickMusic.searchAll("Silver")!!.load(session, layout, saved)
        assertTrue(allHits.any { it.title == "Silver Echo" })
        assertTrue(allHits.any { it.selection?.song?.id == trackCached.id })

        val hintAll = SearchHint.create("Blue", Destination.All)!!
        val repeatedAll = QuickMusic.repeatSearch(hintAll)!!.load(session, layout, saved)
        assertEquals(setOf(trackManual.id, trackAuto.id), repeatedAll.mapNotNull { it.selection?.song?.id }.toSet())

        val hintArtists = SearchHint.create("Silver", Destination.Artists)!!
        assertEquals(listOf("Silver Echo"), QuickMusic.repeatSearch(hintArtists)!!.load(session, layout, saved).map { it.title })

        val topCatalog = QuickMusic.offlineCatalogSearch("Silver", saved, lists = layout.smart)
        assertFalse(topCatalog.incomplete)
        assertTrue(topCatalog.items.isEmpty())
        assertEquals(listOf(trackCached.id), topCatalog.local.map { it.id })
        assertTrue(topCatalog.collections.any { it.kind == Kind.Artist && it.id == "art02" })
        assertTrue(topCatalog.collections.any { it.kind == Kind.Album && it.id == "alb02" })

        val titleCatalog = QuickMusic.offlineCatalogSearch("Midnight", saved, lists = layout.smart)
        assertEquals(listOf(trackCached.id), titleCatalog.local.map { it.id })

        val smartCatalog = QuickMusic.offlineCatalogSearch("Cached Favorites", saved, lists = layout.smart)
        assertTrue(smartCatalog.collections.any { it.kind == Kind.LocalSmart && it.title == "Cached Favorites" })

        val trackPage = QuickMusic.offlineCatalogSearch("Night Pier", saved, CatalogPage(CatalogBucket.Tracks), layout.smart)
        assertEquals(setOf(trackManual.id, trackAuto.id), trackPage.local.map { it.id }.toSet())

        val linkResult = QuickMusic.offlineCatalogSearch("https://song.link/i/123", saved)
        assertNotNull(linkResult.notice)
        assertTrue(linkResult.local.isEmpty())

        assertEquals(0, calls.get())
    }

    @Test fun offlineBrowsePinsShelvesAndServerEndpointsNeverHitNetwork() = runBlocking {
        val store = buildOfflineStore()
        val saved = store.localLibrary()
        val smartList = DeviceList("Ambient Picks", SmartRules(extras = mapOf(Condition.Genre to "Ambient")))
        val customMix = LibraryMix(
            "Late Night Mix",
            MixMode.Artists,
            listOf(MixSeed(artistMbid, "Blue Lantern", "Blue Lantern", artistMbid))
        )
        val pins = listOf(
            trackCached.pin(),
            trackManual.albumPin!!,
            Pin(Kind.Artist, "art01", "Blue Lantern"),
            Pin(Kind.Genre, "Jazz", "Jazz"),
            smartList.pin,
            customMix.pin,
            trackManual.soundRadio!!
        )
        val layout = HomeLayout.restore(pins = pins, mixes = listOf(customMix), smart = listOf(smartList))

        val pinRows = QuickMusic.Pins.load(session, layout, saved, limit = 3, includeSamples = true)
        assertEquals(3, pinRows.size)
        val morePins = pinRows.last().folder!!.load(session, layout, saved, limit = 10, includeSamples = true)
        assertTrue(morePins.isNotEmpty())
        val cachedPin = pinRows.first { it.title == trackCached.title }.selection!!
        assertTrue(cachedPin.downloaded)
        assertEquals(trackCached.id, cachedPin.song.id)

        val albumPinRows = QuickMusic.fromPin(trackCached.albumPin!!).load(session, layout, saved)
        assertEquals(listOf(trackCached.id), albumPinRows.map { it.selection!!.song.id })

        val artistPinRows = QuickMusic.fromPin(Pin(Kind.Artist, "art01", "Blue Lantern")).load(session, layout, saved)
        assertEquals(listOf(trackManual.id, trackAuto.id), artistPinRows.map { it.selection!!.song.id })

        val smartPinRows = QuickMusic.fromPin(smartList.pin).load(session, layout, saved)
        assertEquals(listOf(trackManual.id, trackAuto.id), smartPinRows.map { it.selection!!.song.id })

        val mixPinRows = QuickMusic.fromPin(customMix.pin).load(session, layout, saved)
        assertEquals(setOf(trackManual.id, trackAuto.id, trackCached.id), mixPinRows.map { it.selection!!.song.id }.toSet())

        // Local shelves resolve locally; server-only shelves & routes return empty with zero network calls.
        assertEquals(3, QuickMusic.Shelf(HomeShelf.Shuffle).load(session, layout, saved).size)
        assertEquals(setOf(trackManual.id, trackCached.id),
            QuickMusic.Shelf(HomeShelf.Favorites).load(session, layout, saved).map { it.selection!!.song.id }.toSet())
        assertEquals(setOf(trackAuto.id, trackCached.id),
            QuickMusic.Shelf(HomeShelf.Rated).load(session, layout, saved).map { it.selection!!.song.id }.toSet())
        assertEquals(listOf(trackCached.id, trackManual.id),
            QuickMusic.Shelf(HomeShelf.Listens).load(session, layout, saved).map { it.selection!!.song.id })
        assertEquals(listOf("Cached Sessions", "Night Pier"),
            QuickMusic.Shelf(HomeShelf.Played).load(session, layout, saved).map { it.title })
        assertEquals(listOf("Late Night Mix"),
            QuickMusic.Shelf(HomeShelf.SavedMixes).load(session, layout, saved).map { it.title })

        assertTrue(QuickMusic.Discover.load(session, layout, saved, includeSamples = true).isEmpty())
        assertTrue(QuickMusic.Shelf(HomeShelf.Mixes).load(session, layout, saved, includeSamples = true).isEmpty())
        assertTrue(QuickMusic.Shelf(HomeShelf.Stations).load(session, layout, saved, includeSamples = true).isEmpty())
        assertTrue(QuickMusic.Shelf(HomeShelf.Rediscover).load(session, layout, saved, includeSamples = true).isEmpty())
        assertTrue(QuickMusic.fromPin(trackManual.soundRadio!!).load(session, layout, saved).isEmpty())
        assertTrue(QuickMusic.fromPin(trackManual.similarPin).load(session, layout, saved).isEmpty())

        // Explore this song excludes server-only radio/similarity/credits entries when offlineOnly.
        val songMenu = QuickMusic.fromSong(trackCached).folder!!.load(session, layout, saved)
        assertFalse(songMenu.any { it.title in setOf("Similar songs", "Song radio", "Radio by sound", "Sound mix", "Look up credits") })
        assertTrue(songMenu.any { it.title == "Album" })
        val artistMenu = songMenu.first { it.title == "Artist" }.folder!!.load(session, layout, saved)
        assertFalse(artistMenu.any { it.title == ArtistSection.Related.label })
        assertTrue(artistMenu.any { it.title == ArtistSection.Songs.label })

        // Offline Lists menu omits server-only Daily mixes.
        val listRoots = QuickMusic.Lists.load(session, layout, saved)
        assertFalse(listRoots.any { it.title == HomeShelf.Mixes.title })
        assertTrue(listRoots.any { it.title == HomeShelf.Smart.title })

        assertEquals(0, calls.get())
    }

    @Test fun adHocLocalQueueBuildingAndShuffleWorkOverDownloadedAndCachedTracks() = runBlocking {
        val store = buildOfflineStore()
        val local = store.scan().associateBy { it.track.id }
        val rows = listOf(trackManual, trackAuto, trackCached)

        // Play / QuickSelection across downloaded + cached tracks.
        val selection = QuickSelection.fromDownloads(rows, 2) { local[it]?.track }!!
        assertTrue(selection.downloaded)
        assertEquals(trackCached.id, selection.song.id)
        assertTrue(selection.available(local.keys))
        assertFalse(selection.available(setOf(trackManual.id, trackAuto.id)))

        // Ad-hoc queue building: Play Next, Up Next, Add to Queue (End), and Shuffle.
        var order = UpcomingOrder(1) // [trackManual] playing at index 0
        var queue = listOf(trackManual)

        val nextPos = order.pickPosition(1L, 1L, queue.size, 0, streamingRadio = false, QueuePlacement.Next)!!
        order = order.inserted(nextPos, 1, playNext = true)
        queue = queue.toMutableList().apply { add(nextPos, trackCached) }
        assertEquals(listOf(trackManual.id, trackCached.id), queue.map { it.id })

        val upNextPos = order.pickPosition(1L, 1L, queue.size, 0, streamingRadio = false, QueuePlacement.UpNext)!!
        order = order.inserted(upNextPos, 1, playNext = true)
        queue = queue.toMutableList().apply { add(upNextPos, trackAuto) }
        assertEquals(listOf(trackManual.id, trackCached.id, trackAuto.id), queue.map { it.id })

        val endPos = order.pickPosition(1L, 1L, queue.size, 0, streamingRadio = false, QueuePlacement.End)!!
        order = order.inserted(endPos, 1, playNext = false)
        queue = queue.toMutableList().apply { add(endPos, trackManual) }
        assertEquals(4, queue.size)
        assertEquals(trackManual.id, queue.last().id)

        // Toggle shuffle locally on remaining unpicked items.
        val allTracks = listOf(trackManual, trackAuto, trackCached)
        val unshuffled = UpcomingOrder(allTracks.size)
        val (shuffledOrder, indices) = unshuffled.toggle(0) { positions -> positions.reversed() }!!
        assertTrue(shuffledOrder.shuffled)
        assertEquals(listOf(0, 2, 1), indices)

        // Saved queue filtering + OfflineQueueReview across downloaded + cached tracks.
        val missing = trackManual.copy(id = "cloud_only")
        val snapshot = QueueSnapshot(listOf(trackManual, missing, trackCached), 1, 5000L, 0, null)
        val filtered = snapshot.downloaded(local.keys, restoringSavedQueue = true)!!
        assertEquals(listOf(trackManual.id, trackCached.id), filtered.tracks.map { it.id })
        assertEquals(1, filtered.index)
        assertEquals(0L, filtered.offsetMs)

        val review = OfflineQueueReview.create(snapshot, 7L, 1L, local.keys)!!
        assertEquals(listOf(trackManual.id, trackCached.id), review.result.tracks.map { it.id })
        assertNotNull(review.confirm(snapshot, 7L, 1L, local.keys))

        // QuickSelection.shuffledStart stays local when offlineOnly.
        val pagedSelection = QuickSelection(allTracks, 0, Continuation("c", false, false, null, ""), null, false)
        val reshuffled = pagedSelection.shuffledStart(session)
        assertEquals(allTracks.toSet(), reshuffled.tracks.toSet())
        assertNull(reshuffled.next)

        assertEquals(0, calls.get())
    }

    @Test fun localFilteringAndOfflineSmartMixesIncludeCachedTracks() = runBlocking {
        val store = buildOfflineStore()
        val saved = store.localLibrary()

        val flacOnly = FilteredSection(
            name = "Lossless",
            kind = SectionKind.Songs,
            rules = SmartRules(TrackFilter(encoding = Encoding.Lossless))
        )
        assertEquals(setOf(trackManual.id, trackAuto.id),
            saved.filtered(flacOnly)!!.songs().map { it.id }.toSet())

        val fiveStarJazz = FilteredSection(
            name = "Top Jazz",
            kind = SectionKind.Songs,
            rules = SmartRules(TrackFilter(favorites = true, rating = 5), extras = mapOf(Condition.Genre to "Jazz"))
        )
        assertEquals(listOf(trackCached.id), saved.filtered(fiveStarJazz)!!.songs().map { it.id })

        val mix = LibraryMix(
            "Seeded Mix",
            MixMode.Artists,
            listOf(MixSeed(artistMbid, "Blue Lantern", "Blue Lantern", artistMbid))
        )
        val mixSongs = DownloadedMixIndex(saved.byID, shuffleSeed = 42).songs(mix)
        assertEquals(setOf(trackManual.id, trackAuto.id, trackCached.id), mixSongs.map { it.id }.toSet())

        val smartList = DeviceList(
            "Five Star",
            SmartRules(TrackFilter(favorites = true, rating = 5))
        )
        assertEquals(listOf(trackCached.id), saved.deviceTracks(smartList, emptyList()).map { it.id })

        assertEquals(0, calls.get())
    }
}
