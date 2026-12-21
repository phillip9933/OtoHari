package app.otohari.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LibraryBoardTest {
    @Test fun phoneDirectoryKeepsEightLinksUntilTheListenerEditsThem() {
        val old = LibraryLayout().renamed(LibraryBlock.Playlists, "My mixes")
        val links = old.forPhone(null, false)
        assertEquals("playlists,artists,albums,tracks,genres,recently-added,recently-played,favorites", links.order)
        assertEquals("My mixes", links.label(LibraryBlock.Playlists, AppLanguage.en))
        assertTrue(links.directory)
        assertEquals(5, links.toolsIndex)
        assertTrue(links.visible.none { links.display(it, false).preview })
        val changed = links.move(LibraryBlock.Artists, -1).toggle(LibraryBlock.Genres).toggle(LibraryBlock.Favorites)
        val reopened = LibraryLayout.restore(changed.order).forPhone(changed.linksByDefault, false)
        assertTrue(reopened.directory)
        assertEquals("artists,playlists,albums,tracks,recently-added,recently-played", reopened.order)
        assertEquals(4, reopened.toolsIndex)
        val preview = reopened.style(LibraryBlock.Albums, ShelfDisplay(true))
        assertFalse(preview.directory)
        assertEquals(listOf(LibraryBlock.Albums), preview.visible.filter { preview.display(it, false).preview })
        assertTrue(preview.style(LibraryBlock.Albums, null).directory)
        assertTrue(links.move(LibraryBlock.Added, -1).toolsIndex == 6)
        assertTrue(old.display(LibraryBlock.Albums, true).preview)
        assertSame(old, old.forPhone(null, true))
        assertSame(old, old.forPhone(false, false))
        val custom = LibraryLayout.restore("tracks,future,artists")
        assertSame(custom, custom.forPhone(null, false))
        val imported = EarlierLibrary.read("""{"modern":true,"hidden":[],"sections":[{"id":"library-tracks"}]}""", links)!!.layout
        assertFalse(imported.linksByDefault)
        assertTrue(imported.display(LibraryBlock.Tracks, false).preview)
    }

    @Test fun headingOnlyEditKeepsDirectoryUntilDisplayOrOrderChanges() {
        val block = LibraryBlock.Albums
        val layout = LibraryLayout().renamed(block, "Records")
        assertTrue(layout.usesDefaultLayout)
        assertEquals("Records", layout.label(block, AppLanguage.ja))
        val shelves = layout.style(block, ShelfDisplay.suggested(block.displayKey))
        assertFalse(shelves.usesDefaultLayout)
        assertTrue(shelves.style(block, null).usesDefaultLayout)
        assertFalse(layout.move(block, 1).usesDefaultLayout)
        assertEquals("Records", layout.move(block, 1).label(block, AppLanguage.en))
    }

    @Test fun libraryCategoryHeadingsKeepEnglishAndLocalizeIndependentlyOfKeys() {
        for (block in LibraryBlock.entries) {
            assertEquals(block.title, AppLanguage.en[block.heading])
            assertNotEquals(block.title, AppLanguage.ja[block.heading])
        }
        assertEquals("アルバム", AppLanguage.ja[LibraryBlock.Albums.heading])
        assertEquals("recently-added", LibraryBlock.Added.key)
    }

    @Test fun savedPlaylistReadsOnlyCurrentMembershipAndKeepsRepeats() {
        val regular = Pin(Kind.Playlist, "shared", "Road trip")
        val smart = regular.copy(kind = Kind.Smart)
        val layout = HomeLayout.restore(pins = listOf(regular, smart))
        val a = DownloadCollection.from(regular)!!
        val b = DownloadCollection.from(smart)!!
        val downloads = DownloadIndex(DownloadPolicy(listOf(a, b)), setOf("skip"),
            mapOf(a.key to listOf("b", "skip", "a", "b"), b.key to listOf("c", "c")))
        assertEquals(listOf("b", "a", "b"), layout.savedBatch(regular.copy(title = "Renamed"), downloads))
        assertEquals(listOf("c", "c"), layout.savedBatch(smart, downloads))
        assertTrue(layout.savedBatch(regular, downloads.copy(policy = DownloadPolicy(listOf(b)))).isEmpty())
        assertTrue(layout.savedBatch(smart, DownloadIndex()).isEmpty())
        assertTrue(layout.savedBatch(regular.copy(kind = Kind.Album), downloads).isEmpty())
    }

    @Test fun downloadedSearchCarriesLibraryYearsThroughPinsAndQueue() = runBlocking {
        val page = boardTracks.replaceFirst("\"date_added\":120", "\"date_added\":120,\"year\":1998,\"format\":\"FLAC\"")
            .replace("\"date_added\":null", "\"year\":1998.5,\"format\":\"not/a/codec\"")
        val songs = client(page).tracks(false).tracks
        assertEquals(listOf(1998, null, null), songs.map { it.year })
        assertEquals(listOf("flac", null, null), songs.map { it.format })
        assertEquals(songs, Pins.decode(Pins.encode(songs.map { it.pin() })).map { it.track() })
        val queue = QueueSnapshot(songs, 1, 0, 0, null)
        assertEquals(songs, QueueSnapshot.decode(queue.encode())!!.tracks)
        val search = DownloadSearch.build(DownloadedLibrary(songs, null, FeedbackLedger()))
        val found = search.results("Bánd １９９８")
        assertEquals(setOf(LibraryBlock.Albums, LibraryBlock.Tracks), found.keys)
        assertEquals(songs.first(), found.getValue(LibraryBlock.Tracks).songs.single())
        assertEquals(listOf("b", "a"), found.getValue(LibraryBlock.Albums).picks.single().tracks.map { it.id })
        assertEquals(listOf(songs.first()), songs.filter(DownloadSearch.matchesSong("1998 guest")))
        assertEquals(listOf(songs.first()), DownloadSearch.savedSongs(songs, "1998 guest"))
        assertEquals(songs.reversed(), DownloadSearch.savedSongs(songs.reversed(), "Band"))
        assertEquals("Guest · 1998 · FLAC", DownloadSearch.subtitle(found.getValue(LibraryBlock.Tracks).picks.single()))
        assertEquals("Band · 1998 · 2 saved", DownloadSearch.subtitle(found.getValue(LibraryBlock.Albums).picks.single()))
    }

    @Test fun downloadedYearAndFormatRulesOnlyUseMembershipForUnknownResults() = runBlocking {
        val tracks = client(boardTracks).tracks(false).tracks
        val songs = listOf(tracks[0].copy(year = 1999, format = "flac"), tracks[1].copy(year = 2000, format = "mp3"), tracks[2])
        val marks = FeedbackLedger().editing("c", FeedbackField.Rating, 5)
        val disk = DownloadedLibrary(songs, null, marks)
        val range = SmartRules(extras = mapOf(Condition.From to "1990", Condition.Through to "1999", Condition.Formats to "FLAC,alac"))
        val row = FilteredSection(name = "Saved", rules = range)
        fun ids(rules: SmartRules) = disk.filtered(row.copy(rules = rules))!!.songs().map { it.id }
        assertEquals(listOf("a"), ids(range))
        assertEquals(listOf("b"), ids(SmartRules(TrackFilter(encoding = Encoding.Lossy))))
        assertEquals(listOf("a"), ids(SmartRules(extras = mapOf(Condition.Without to "mp3"))))
        assertEquals(listOf("a","c"), ids(SmartRules(TrackFilter(rating = 5), any = true, groups = listOf(range))))
        val other = SmartRules(extras = mapOf(Condition.Year to "2000"))
        assertEquals(listOf("b"), ids(other))
        val collection = DownloadCollection.from(row)
        val index = DownloadIndex(DownloadPolicy(listOf(collection)), members = mapOf(collection.key to listOf("b", "c")))
        fun restored(index: DownloadIndex) = DownloadedLibrary(songs, index, marks).filtered(row)!!.songs().map { it.id }
        assertEquals(listOf("a", "c"), restored(index))
        assertEquals(listOf("a"), restored(index.copy(excluded = setOf("c"))))
        assertEquals(emptyList<String>(), ids(SmartRules(TrackFilter(rating = 5), groups = listOf(range))))
    }

    @Test fun deviceSearchKeepsOnlyFilesWithoutLosingRepeatsOrIdentity() = runBlocking {
        val songs = client(boardTracks).tracks(false).tracks
        val source = DownloadCollection.from(Pin(Kind.Playlist, "one", "Café Mix"))!!
        val index = DownloadIndex(DownloadPolicy(listOf(source)),
            members = mapOf(source.key to listOf("b", "missing", "a", "b")))
        val search = DownloadSearch.build(DownloadedLibrary(songs + songs.first(), index, FeedbackLedger()))
        assertEquals(DownloadSearch.categories.toSet(), search.results(" ").keys)
        assertEquals(listOf("b", "a", "b"), search.results("ＭＩＸ  cafe")[LibraryBlock.Playlists]!!
            .picks.single().tracks.map { it.id })
        val term = "  GUEST   rock album Bánd Song rock"
        assertEquals(songs.take(2), search.results(term)[LibraryBlock.Tracks]!!.songs)
        assertEquals(songs.take(2), songs.filter(DownloadSearch.matchesSong(term)))
        val albums = search.results("Band album", LibraryBlock.Albums)
        assertEquals(setOf(LibraryBlock.Albums), albums.keys)
        assertEquals(2, albums.getValue(LibraryBlock.Albums).picks.size)
        assertEquals(2, search.results("band").getValue(LibraryBlock.Artists).picks.size)
        assertEquals(2, search.results("rock").getValue(LibraryBlock.Genres).picks.single().tracks.size)
        assertTrue(search.results("guest", LibraryBlock.Artists).isEmpty())
        assertTrue(DownloadSearch.build(DownloadedLibrary(emptyList(), index, FeedbackLedger())).results("").isEmpty())
    }

    @Test fun mixedHomeChartsKeepRankAndOfferCatalogActions() = runBlocking {
        val api = client("""{"sections":[{"key":"trending_artists","content":{"shape":"shelf","shelf":{"type":"artists","source":"listenbrainz","items":[{"kind":"artist","name":"Band","musicbrainz_id":"514914c2-19cb-4909-930b-c271b6d672af"}]}}},{"key":"popular_albums","content":{"shape":"shelf","shelf":{"type":"albums","source":"listenbrainz","items":[{"kind":"album","title":"New","artist_name":"Band","musicbrainz_id":"5e23baec-7626-4d0f-a73a-5a41d51ceb74","in_library":false},{"kind":"album","title":"Owned","artist_name":"Band","in_library":true,"local_id":"mine"}]}}},{"key":"your_top_albums","content":{"shape":"shelf","shelf":{"type":"albums","source":"listenbrainz","items":[{"kind":"album","title":"Owned","artist_name":"Band","in_library":true,"local_id":"mine"}]}}},{"key":"favorite_artists","content":{"shape":"shelf","shelf":{"type":"tracks","source":"listenbrainz","items":[{"kind":"track","title":"Favorite","artist_name":"Band"}]}}}]}""", """{"items":[{"id":"fav1","album_id":"signal","album_title":"Station","artist_name":"Band","title":"Favorite"}]}""", """{"limit":10,"items":[{"artist_mbid":"514914c2-19cb-4909-930b-c271b6d672af","artist_name":"Band","stated_at":100}]}""", """{"sections":[{"key":"new_from_your_artists","content":{"shape":"new_releases","new_releases":{"releases":[{"album":{"kind":"album","title":"New","artist_name":"Band","musicbrainz_id":"5e23baec-7626-4d0f-a73a-5a41d51ceb74","in_library":false}}]}}}]}""")
        val rows = listOf(HomeShelf.Trending, HomeShelf.Popular, HomeShelf.Top, HomeShelf.Artists,
            HomeShelf.Loved, HomeShelf.NewReleases)
        val board = api.homePicks(rows + HomeShelf.Highlights)
        assertEquals(rows, board.visible)
        assertEquals(4, calls.size)
        assertEquals("album:signal", board.guides(HomeShelf.Artists).single().items.single().tile)
        assertTrue(calls[2].url.encodedPath.endsWith("/discover/stated-artists"))
        assertEquals("mine", board.picks.single().pin.id)
        val chart = board.guides(HomeShelf.Popular).single()
        assertEquals(listOf("New", "Owned"), chart.items.map { it.title })
        assertFalse(chart.items.first().album!!.owned)
        assertEquals("mine", chart.items.last().album!!.albumID)
        assertEquals("New", chart.preview(1).cards.single().guide!!.items.single().title)
        for (shelf in listOf(HomeShelf.Loved, HomeShelf.Trending)) {
            assertEquals("514914c2-19cb-4909-930b-c271b6d672af", board.guides(shelf).single().items.single().artist?.id)
        }
        assertEquals("Favorite", board.guides(HomeShelf.Artists).single().items.single().trackPreview?.title)
        assertTrue(board.guides(HomeShelf.NewReleases).single().releases)
        assertTrue(board.highlights.isEmpty())
    }

    @Test fun playedAlbumsShareHistoryAndResolveOnlyWhenSelected() = runBlocking {
        val doc = """{"sections":[{"key":"recently_played","content":{"shape":"shelf","shelf":{"type":"tracks","source":"local","items":[{"kind":"track","artist_name":"Band","title":"One","album_name":"First","cover_url":"/api/v3/covers/release-group/514914c2-19cb-4909-930b-c271b6d672af?size=250"},{"kind":"track","artist_name":"Band","title":"Two","album_name":"First","release_group_mbid":"514914c2-19cb-4909-930b-c271b6d672af"},{"kind":"track","artist_name":"Band","title":"Three","album_name":"Untrusted","cover_url":"https://example.test/api/v3/covers/release-group/514914c2-19cb-4909-930b-c271b6d672af?size=250"},{"kind":"track","artist_name":"Band","title":"Song &","album_name":"Album","musicbrainz_id":"5e23baec-7626-4d0f-a73a-5a41d51ceb74"},{"kind":"track","artist_name":"Band","title":"Song","album_name":"Direct","local_album_id":"direct"},{"kind":"track","artist_name":"Band","title":"Last","album_name":"Wrong","musicbrainz_id":"514914c2-19cb-4909-930b-c271b6d672af"}]}}}]}"""
        val hit = """{"items": [{"album_id": "resolved", "release_group_mbid": "514914c2-19cb-4909-930b-c271b6d672af"}]}"""
        val api = client(doc, hit, boardSame, boardSame.replace("5e23baec-7626-4d0f-a73a-5a41d51ceb74", "514914c2-19cb-4909-930b-c271b6d672af"),
            hit.replace("514914c2-19cb-4909-930b-c271b6d672af", "5e23baec-7626-4d0f-a73a-5a41d51ceb74"), boardExternal)
        val board = api.homeBoard(listOf(HomeShelf.Listens, HomeShelf.Played))
        assertEquals(listOf(HomeShelf.Listens, HomeShelf.Played), board.visible)
        assertEquals(6, board.history!!.listens.size)
        val albums = board.albumHistory!!.listens
        assertEquals(listOf("First", "Album", "Direct", "Wrong"), albums.map { it.title })
        assertEquals("group:514914c2-19cb-4909-930b-c271b6d672af", albums.first().tile)
        assertNull(api.findListen(albums.first()).track)
        assertEquals("direct", api.listenAlbum(albums[2])?.id)
        assertEquals(1, calls.size)
        assertEquals("resolved", api.listenAlbum(albums.first())?.id)
        assertTrue(calls.last().url.encodedPath.endsWith("/albums/match/514914c2-19cb-4909-930b-c271b6d672af"))
        assertEquals("album", api.listenAlbum(albums[1])?.id)
        assertNull(api.listenAlbum(albums.last()))
        assertTrue(runCatching { api.listenAlbum(albums.first()) }.isFailure)
        val refreshed = board.replacing(api.homeBoard(listOf(HomeShelf.Played)))
        assertNull(refreshed.albumHistory)
        assertEquals(board.history, refreshed.history)
    }

    @Test fun homeCaptionsTranslateOnlyGeneratedDetails() {
        val mix = Pin(Kind.CustomMix, "m", "Personal", "Mix · On this device")
        assertEquals("Mix · On this device", mix.caption(AppLanguage.en, includeKind = true))
        assertEquals("ミックス · この端末", mix.caption(AppLanguage.ja, includeKind = true))
        assertEquals("デイリーミックス", Pin(Kind.Mix, "slot", "My mix").caption(AppLanguage.ja))
        assertEquals("ライブラリラジオ", Pin(Kind.Radio, "genre:jazz", "Jazz", "Library radio").caption(AppLanguage.ja, true))
        val song = Pin(Kind.Track, "id", "Song", "Library radio")
        assertEquals("Library radio", song.caption(AppLanguage.ja))
        assertEquals("曲 · Library radio", song.caption(AppLanguage.ja, true))
    }

    @Test fun downloadedStationAndDailyMixKeepOnlyLastMatchingFilesInOrder() = runBlocking {
        val songs = client(boardTracks).tracks(false).tracks
        val station = Pin(Kind.Radio, "genre:ROCK", "Rock")
        val mix = Pin(Kind.Mix, "slot", "Morning")
        val old = HomeLayout.restore(listOf(station, mix, Pin(Kind.Radio, "artist:guest", "Guest")), recent = false)
        val batch = listOf(songs[2], songs[1], songs[2], songs[0])
        val updated = old.rememberBatch(station, batch).rememberBatch(mix, batch)
            .rememberBatch(mix, emptyList()).refreshDailyMixes(listOf(Pick(mix, "Daily mixes")))
        val layout = HomeLayout.restore(Pins.decode(Pins.encode(updated.pins)), recent = false)
        val disk = DownloadedLibrary(listOf(songs[0], songs[2]), null, FeedbackLedger())
        val picks = disk.home(layout).single().page!!.picks
        assertEquals(listOf(station.key, mix.key), picks.map { it.pin.key })
        assertEquals(listOf("cca", "cca"), picks.map { pick -> pick.tracks.joinToString("") { it.id } })
        assertEquals(batch.map { it.id }, layout.savedBatch(mix))
        assertEquals(batch.map { it.id }, layout.savedBatch(station))
        assertTrue(layout.savedBatch(mix.copy(title = "Evening")).isEmpty())
        assertTrue(layout.toggle(mix).savedBatch(layout.pins[1]).isEmpty())
        val fresh = layout.refreshDailyMixes(emptyList(), mix.copy(title = "Evening")).rememberBatch(mix, batch)
        assertTrue(fresh.savedBatch(mix).isEmpty())
        assertEquals(station.key, disk.home(fresh).single().page!!.picks.single().pin.key)
        assertTrue(disk.home(fresh.toggle(station)).isEmpty())
        val local = DownloadedLibrary(listOf(songs[1]), null, FeedbackLedger())
        assertEquals(listOf(songs[1]), local.home(old).single().page!!.picks.single().tracks)
        assertTrue(DownloadedLibrary(emptyList(), null, FeedbackLedger()).home(layout).isEmpty())
        assertEquals(1, calls.size)
    }

    @Test fun downloadedRowsRecheckFilesAndKeepTheTappedOccurrence() = runBlocking {
        val saved = client(boardTracks).tracks(false).tracks
        val rows = listOf(saved[0], saved[1], saved[2], saved[0], saved[1])
        val local = saved.drop(1).associateBy { it.id }
        fun select(i: Int?) = QuickSelection.fromDownloads(rows, i, local::get)
        assertNull(select(-1))
        assertNull(select(5))
        assertNull(select(3))
        assertNull(QuickSelection.fromDownloads(rows, null) { null })
        assertEquals(0, select(null)!!.index)
        val chosen = select(4)!!
        assertTrue(chosen.downloaded)
        assertNull(chosen.next)
        assertEquals(listOf(saved[1], saved[2], saved[1]), chosen.tracks)
        assertEquals(2, chosen.index)
        assertEquals(4, rows.playingRow(chosen.tracks, chosen.index))
    }

    @Test fun downloadedHomeKeepsPinIdentityAndExactPlaylistOrder() = runBlocking {
        val saved = client(boardTracks).tracks(false).tracks
        val playlist = Pin(Kind.Playlist, "one", "Playlist")
        val smart = Pin(Kind.Smart, "one", "Smart")
        val list = DeviceList("My mix", SmartRules(TrackFilter(rating = 4)))
        val sources = listOf(playlist, smart).map { DownloadCollection.from(it)!! }
        val index = DownloadIndex(DownloadPolicy(sources), members = mapOf(
            sources[0].key to listOf("b", "missing", "a", "b"), sources[1].key to listOf("c")))
        val pins = listOf(Pin(Kind.Album, "album", "Album"), Pin(Kind.Artist, "two", "Band"),
            Pin(Kind.Artist, "guest", "Guest"), Pin(Kind.Track, "a", "Song"),
            playlist, smart, list.pin, Pin(Kind.Genre, "Rock", "Rock"), Pin(Kind.Track, "missing", "Song"),
            Pin(Kind.Album, "missing", "Album"), Pin(Kind.Mix, "mix", "Today"))
        val layout = HomeLayout.restore(pins, false, listOf(HomeShelf.Playlists, HomeShelf.Smart), smart = listOf(list))
        val disk = DownloadedLibrary(saved + saved[0], index, FeedbackLedger())
        val rows = disk.home(layout, matches = mapOf(list.id to listOf("b", "missing")))
        assertEquals(listOf("pins", "playlists", "smart_playlists"), rows.map { it.key })
        val picks = rows.first().page!!.picks
        assertEquals(pins.take(8), picks.map { it.pin })
        assertEquals(listOf(0, 1, 2, 4, 7), (-1..8).filter { rows.first().playbackPin(it) != null })
        assertEquals(listOf("b", "a", "b"), rows.first().playbackPin(4)?.tracks?.map { it.id })
        assertNull(rows[1].playbackPin(0))
        assertEquals(listOf("ba", "c", "bac", "a", "bab", "c", "b", "ba"),
            picks.map { pick -> pick.tracks.joinToString("") { it.id } })
        assertEquals(listOf(playlist), rows[1].preview().map { it.pin })
        assertEquals(listOf(list.pin, smart), rows[2].preview().map { it.pin })
        assertTrue(DownloadedLibrary(emptyList(), index, FeedbackLedger()).home(layout).isEmpty())
        assertEquals(pins, layout.pins)
        assertEquals(1, calls.size)
    }

    @Test fun offlinePinsFillOnlyUnambiguousMissingCreditsAndPreserveOrder() {
        val artist = "514914c2-19cb-4909-930b-c271b6d672af"
        val album = "414914c2-19cb-4909-930b-c271b6d672af"
        val credits = RadioSeed(artist, album, null, null)
        val band = Pin(Kind.Artist, "band", "Band", seed = credits)
        val record = Pin(Kind.Album, "album", "Record", seed = credits)
        val layout = HomeLayout.restore(listOf(record, band))
        val one = Track("1", "One", "Band", "Record", "album", artistId = "band", trackNumber = 1, seed = credits)
        val two = one.copy(id = "2", title = "Two", artistId = null, albumArtistId = "band", albumId = "", trackNumber = 2)
        val three = two.copy(id = "3", title = "Three", albumArtistId = null, trackNumber = 3)
        val sameName = three.copy(id = "4", seed = null)
        val files = listOf(three, two, sameName, one)
        fun project(songs: List<Track>, pins: HomeLayout = layout, index: DownloadIndex? = null) =
            DownloadedLibrary(songs, index, FeedbackLedger()).home(pins).first().page!!.picks
                .associate { it.pin.key to it.tracks.map { track -> track.id } }
        val result = project(files)
        assertEquals(listOf("1", "2", "3"), result[record.key])
        assertEquals(setOf("1", "2", "3"), result[band.key]?.toSet())
        assertEquals(3, result[band.key]?.size)
        val conflict = one.copy(id = "5", albumId = "edition", artistId = "other")
        assertEquals(listOf("1"), project(files + conflict)[record.key])
        assertEquals(setOf("1", "2"), project(files + conflict)[band.key]?.toSet())
        val double = HomeLayout.restore(listOf(record, record.copy(id = "edition")))
        assertEquals(mapOf(record.key to listOf("1")), project(files, double))
        val source = DownloadCollection.from(band)!!
        val index = DownloadIndex(DownloadPolicy(listOf(source)), setOf("2"), mapOf(source.key to listOf("2", "3")))
        assertEquals(listOf("3"), project(files, index = index)[band.key])
    }

    @Test fun offlineMixUsesOnlyMatchingSeedsWhenNoPlannedFilesRemain() {
        val artist = "514914c2-19cb-4909-930b-c271b6d672af"
        val album = "414914c2-19cb-4909-930b-c271b6d672af"
        val other = "314914c2-19cb-4909-930b-c271b6d672af"
        fun track(i: Int, band: String?, record: String?) = Track(i.toString(), "Song", "Band", "Record", album,
            artistId = artist, seed = RadioSeed(band, record, null, null))
        val songs = (1..40).map { track(it, artist, other) } + track(41, other, album) + track(42, null, null)
        val disk = DownloadedLibrary(songs + songs[0], null, FeedbackLedger())
        val artists = LibraryMix("Band", MixMode.Artists, listOf(MixSeed(artist, "Band", "Band", artist)),
            lastPlan = listOf("gone"))
        val albums = LibraryMix("Record", MixMode.Albums, listOf(MixSeed(album, "Record", "Band", artist)))
        val layout = HomeLayout.restore(listOf(artists.pin, albums.pin), recent = false,
            shelves = listOf(HomeShelf.SavedMixes), mixes = listOf(artists, albums))
        fun project(seed: Int) = disk.home(layout, shuffleSeed = seed).map { row ->
            row.page!!.picks.map { pick -> pick.tracks.map { it.id } }
        }
        val batch = project(7)
        assertEquals(batch.first(), batch.last())
        assertEquals(25, batch.first().first().distinct().size)
        assertTrue(batch.first().first().all { it.toInt() in 1..40 })
        assertEquals(listOf("41"), batch.first().last())
        assertEquals(batch, project(7))
        assertNotEquals(batch, project(9))
        val partial = layout.rememberMix(artists, listOf(songs[12], songs[4], track(99, artist, other)))
        assertEquals(listOf("13", "5"), disk.home(partial).first().page!!.picks.first().tracks.map { it.id })
        assertTrue(DownloadedLibrary(listOf(songs.last()), null, FeedbackLedger()).home(layout).isEmpty())
        assertEquals(listOf("gone"), layout.mixes.first().lastPlan)
    }

    @Test fun offlineMixAndPlaylistCollagesUseOnlyAvailableAlbums() = runBlocking {
        val saved = client(boardTracks).tracks(false).tracks
        val id = "514914c2-19cb-4909-930b-c271b6d672af"
        val mix = LibraryMix("My records", MixMode.Albums, listOf(MixSeed(id, "Album", "Band", "")),
            lastPlan = listOf("c", "not-saved", "b", "a"))
        val list = DownloadCollection(CollectionKind.Playlist, "playlist", "My list")
        val index = DownloadIndex(DownloadPolicy(listOf(list)), excluded = setOf("b"),
            members = mapOf(list.key to listOf("a", "b", "a", "c")))
        val layout = HomeLayout.restore(listOf(mix.pin), false,
            listOf(HomeShelf.Playlists, HomeShelf.SavedMixes), mixes = listOf(mix))
        val rows = DownloadedLibrary(saved, index, FeedbackLedger()).home(layout)
        assertEquals(listOf("album:old", "album:album"), rows.first().preview().single().art.parts)
        assertEquals(listOf("album:album", "album:old"), rows[1].preview().single().art.parts)
        assertEquals(listOf("a", "a", "c"), rows[1].preview().single().tracks.map { it.id })
        assertEquals(rows.first().preview().single().art, rows.last().preview().single().art)
    }

    @Test fun offlineArtistScopeKeepsDistinctArtistsAndGuestSongs() = runBlocking {
        val songs = client(boardTracks).tracks(false).tracks
        val library = DownloadedLibrary(songs + songs.first(), null, FeedbackLedger())
        val guest = library.artistPage(ArtistScope.Contributors).picks.single()
        assertEquals("Guest", guest.pin.title)
        assertEquals(3, guest.tracks.size)
        assertEquals(3, library.artistPage(ArtistScope.All).count)
        assertEquals(2, library.contents(LibraryBlock.Artists).count)
    }

    @Test fun offlineHomeHonorsLanguageCustomTitlesAndRemoteDensity() = runBlocking {
        val songs = client(boardTracks).tracks(false).tracks
        val saved = DownloadedLibrary(songs, null, FeedbackLedger())
        val layout = HomeLayout.restore(listOf(songs.first().pin()), true,
            listOf(HomeShelf.LibraryAlbums, HomeShelf.Tracks)).renamed(HomeShelf.Tracks, "My songs")
        val section = FilteredSection(name = "Guest songs", query = "guest", home = SectionSlot())
        fun rows(tv: Boolean, filter: FilteredSection) =
            saved.home(layout, filters = listOf(filter), language = AppLanguage.ja, tv = tv)
        val phone = rows(false, section)
        assertEquals(listOf("ピン留め", "Guest songs", "ライブラリのアルバム", "My songs", "最近追加した曲"),
            phone.map { it.title })
        assertFalse(phone[1].display.grid)
        val remote = rows(true, section)
        assertEquals(phone.map { it.key }, remote.map { it.key })
        assertEquals(5, remote[1].display.capacity)
        val explicit = ShelfDisplay(false, preview = false)
        assertEquals(explicit, rows(true, section.copy(home = SectionSlot(display = explicit)))[1].display)
    }

    @Test fun downloadedHomePositionsRatingsAndLimitedPreviews() = runBlocking {
        val saved = client(boardTracks).tracks(false).tracks
        val marks = FeedbackLedger().editing("a", FeedbackField.Favorite, 1).editing("b", FeedbackField.Rating, 4)
            .editing("c", FeedbackField.Rating, 3)
        val library = DownloadedLibrary(saved, null, marks)
        val layout = HomeLayout.restore(shelves = listOf(HomeShelf.Week, HomeShelf.Rated, HomeShelf.Favorites,
            HomeShelf.LibraryAlbums, HomeShelf.LibraryArtists, HomeShelf.Genres, HomeShelf.Added, HomeShelf.Shuffle))
        val section = FilteredSection(name = "Guest songs", query = "guest", home = SectionSlot(1, ShelfDisplay(false, preview = false)))
        val hidden = FilteredSection(name = "In Library only")
        fun project() = library.home(layout, mapOf(HomeShelf.LibraryAlbums.key to ShelfDisplay(false, rows = 1)),
            listOf(section, hidden), shuffleSeed = 23)
        val combined = library.home(layout.toggle(HomeShelf.LibraryGenres))
        assertTrue(combined.any { it.key == HomeShelf.LibraryGenres.key })
        assertFalse(combined.any { it.key == HomeShelf.Genres.key })
        val rows = project()
        assertEquals(listOf(section.key) + layout.shelves.drop(1).map { it.key } + ShelfDisplay.RECENT, rows.map { it.key })
        assertTrue(rows.first().preview().isEmpty())
        assertEquals(3, rows.first().files!!.count)
        assertEquals("b", rows[1].preview().single().pin.id)
        assertEquals("a", rows[2].preview().single().pin.id)
        assertEquals(1, rows[3].preview().size)
        assertEquals(2, rows[3].page!!.count)
        assertEquals(2, rows[4].page!!.count)
        assertEquals(1, rows[6].page!!.count)
        assertEquals(project()[7].files!!.songs(), rows[7].files!!.songs())
        assertEquals(saved.toSet(), rows[7].files!!.songs().toSet())
        assertEquals(listOf("a", "b"), rows.last().files!!.songs().map { it.id })
    }

    private val calls = mutableListOf<okhttp3.Request>()
    private fun client(vararg data: String) = DroppedNeedle("https://example.test/dn", "client", { call, _ ->
        val json = data[calls.size]
        calls.add(call)
        Reply(200, json.toByteArray())
    }, { 0L }, {}).Session("token", "TV")

    @Test fun independentSourcesAreBoundedAndMergedByShelf() = runBlocking {
        var active = 0
        var peak = 0
        var historyReads = 0
        val api = DroppedNeedle("https://example.test/dn", "client", { request, _ ->
            active++
            peak = maxOf(peak, active)
            try {
                val path = request.url.encodedPath
                kotlinx.coroutines.withTimeout(1_000) {
                    while (peak < 3) kotlinx.coroutines.yield()
                }
                if (path.endsWith("/home")) kotlinx.coroutines.delay(10)
                when {
                    path.endsWith("/home") -> { historyReads++; Reply(200, boardHistory.toByteArray()) }
                    path.endsWith("/tracks") -> Reply(200, boardFirst.toByteArray())
                    else -> Reply(404, byteArrayOf())
                }
            } finally { active-- }
        }, { 0L }, {}).Session("token", "TV")
        val page = api.homeBoard(listOf(HomeShelf.Listens, HomeShelf.Tracks, HomeShelf.PopularMonth,
            HomeShelf.Shuffle, HomeShelf.Played, HomeShelf.Tracks, HomeShelf.TopMonth, HomeShelf.Rated))
        assertEquals(3, peak)
        assertEquals(1, historyReads)
        assertEquals(listOf(HomeShelf.Listens, HomeShelf.Tracks, HomeShelf.Shuffle, HomeShelf.Rated), page.visible)
        assertEquals(listOf(HomeShelf.PopularMonth, HomeShelf.TopMonth), page.unavailable)
        assertEquals("next+1", page.continuation(HomeShelf.Tracks)?.cursor)
        assertEquals(2, page.history?.listens?.size)
    }

    @Test fun expiredBoardFailsAsAWhole() = runBlocking {
        val api = DroppedNeedle("https://example.test/dn", "client", { _, _ -> throw SessionExpired() },
            { 0L }, {}).Session("token", "TV")
        val error = runCatching { api.homeBoard(listOf(HomeShelf.Listens, HomeShelf.Tracks)) }.exceptionOrNull()
        assertTrue(error is SessionExpired)
    }

    @Test fun homeBuildsFinishIndependentlyAcrossTrackPaging() = runBlocking {
        val cold = """{"refreshing":true,"sections":[]}"""
        val session = client(cold, boardFirst, cold, boardTracks, """{"refreshing":false,"sections":[{"key":"daily_mixes","content":{"shape":"mixes","mixes":[{"id":"daily-1","name":"Morning","tracks":[{"local_track_id":"1","title":"First","artist_name":"Band","file_format":"wav","duration_seconds":12}]}]}}]}""", cold, """{"refreshing":false,"sections":[{"key":"popular_albums","content":{"shape":"shelf","shelf":{"type":"albums","source":"local","items":[{"kind":"album","title":"Hot album","in_library":true,"local_id":"hot"}]}}}]}""")
        val order = listOf(HomeShelf.Popular, HomeShelf.Tracks, HomeShelf.Mixes)
        val board = session.homePicks(order)
        val cursor = requireNotNull(board.continuation(HomeShelf.Tracks))
        val paged = board.appending(HomeShelf.Tracks, cursor, cursor.load(session))
        val mixes = requireNotNull(paged.discoverBuild).settled(session) {}
        val partial = paged.replacing(mixes, keepUnavailable = true)
        assertNull(partial.discoverBuild)
        assertEquals(listOf(HomeShelf.Tracks, HomeShelf.Mixes), partial.visible)
        val chart = requireNotNull(partial.homeBuild).settled(session) {}
        val full = partial.replacing(chart, keepUnavailable = true)
        assertNull(full.homeBuild)
        assertEquals(order, full.visible)
        assertEquals(listOf("hot", "a", "b", "c", "daily-1"), full.picks.map { it.pin.id })
        assertEquals(listOf("discover", "home", "home"), calls.takeLast(3).map { it.url.pathSegments.last() })
        assertTrue(calls.all { it.method == "GET" })
    }

    @Test fun homeBuildFailurePreservesRowsAndFinalEmptyClearsThem() = runBlocking {
        val cold = """{"refreshing":true,"sections":[]}"""
        val session = client("""{"refreshing":false,"sections":[{"key":"popular_albums","content":{"shape":"shelf","shelf":{"type":"albums","source":"local","items":[{"kind":"album","title":"Hot album","in_library":true,"local_id":"hot"}]}}}]}""", cold, """{"sections":[]}""", cold, """{"refreshing":false,"sections":[]}""")
        val rows = listOf(HomeShelf.Popular)
        val initial = session.homePicks(rows)
        val updating = initial.replacing(session.homePicks(rows), keepUnavailable = true)
        assertEquals("hot", updating.picks.single().pin.id)
        val failure = requireNotNull(updating.homeBuild).settled(session) {}
        val failed = updating.replacing(failure, keepUnavailable = true)
        assertEquals(rows, failed.unavailable)
        assertEquals("hot", failed.picks.single().pin.id)
        assertNull(failed.homeBuild)
        val retry = failed.replacing(session.homePicks(failed.unavailable), keepUnavailable = true)
        val done = retry.replacing(requireNotNull(retry.homeBuild).settled(session) {}, keepUnavailable = true)
        assertTrue(done.unavailable.isEmpty() && done.picks.isEmpty())
    }

    @Test fun missingRecentPlaysCheckVisibilityOncePerHomeResponse() = runBlocking {
        val missing = """{"refreshing":false,"sections":[]}"""
        val old = """{"pages":{"home":[{"key":"recently_played","enabled":false}]}}"""
        val modern = """{"pages":{"discover":[],"sidebar":[]}}"""
        val hidden = """{"page":"home","document":{"version":1,"hidden":["recently_played"],"items":[]}}"""
        val visible = hidden.replace(""""items":[]""", """"items":[{"kind":"builtin","widget":"recently_played"}]""")
        val incomplete = hidden.replace(""""items":[]""", """"items":[{"kind":"builtin"}]""")
        val api = client(missing, old, missing, modern, hidden, missing, modern, visible, missing, "invalid", missing, modern, incomplete)
        val shelves = listOf(HomeShelf.Listens, HomeShelf.Played)
        val board = api.homeBoard(shelves)
        assertEquals(2, calls.size)
        for (shelf in shelves) {
            assertEquals(InterfaceLabel.HistoryDisabled, board.historyFor(shelf)?.note)
            assertTrue(board.emptyPreview(shelf))
        }
        val page = BrowseSource(Destination.Home, historyShelf = HomeShelf.Played).load(api, HomeLayout.restore())
        assertEquals(InterfaceLabel.HistoryHidden, page.recentPlays?.note)
        assertEquals("/dn/api/v3/me/layouts/home", calls.last().url.encodedPath)
        assertEquals(InterfaceLabel.HistoryNoRecent, api.librarySection(LibraryBlock.Played).note)
        assertEquals(InterfaceLabel.HistoryNoRecent, api.librarySection(LibraryBlock.Played).note)
        assertEquals(InterfaceLabel.HistoryNoRecent, api.librarySection(LibraryBlock.Played).note)
        assertEquals(13, calls.size)
        assertTrue(calls.all { it.method == "GET" })
    }

    @Test fun historyWaitsForMissingDataButDoesNotDelayExistingPlays() = runBlocking {
        val cold = """{"refreshing":true,"sections":[]}"""
        val empty = """{"refreshing":true,"sections":[{"key":"recently_played","content":{"shape":"shelf","shelf":{"source":"local","type":"tracks","items":[]}}}]}"""
        val done = boardHistory.replaceFirst("{", """{"refreshing":false,""")
        val ready = done.replace("false", "true")
        val api = client(cold, ready, ready, empty, ready, cold)
        val rows = listOf(HomeShelf.Listens, HomeShelf.Played)
        val pending = api.homePicks(rows)
        assertFalse(pending.emptyPreview(HomeShelf.Listens))
        assertEquals(1, calls.size)
        val next = requireNotNull(pending.homeBuild).settled(api) {}
        assertNull(next.homeBuild)
        assertEquals(2, next.history!!.listens.size)
        val loaded = api.homePicks(rows)
        assertNull(loaded.homeBuild)
        assertTrue(loaded.history!!.listens.isNotEmpty())
        val waits = mutableListOf<Long>()
        assertEquals(2, api.readHistory(wait = { waits += it }).listens.size)
        assertEquals(listOf(2000L), waits)
        val refreshing = loaded.replacing(api.homePicks(rows), keepUnavailable = true)
        assertEquals(loaded.history, refreshing.history)
        assertNotNull(refreshing.homeBuild)
        assertTrue(calls.all { it.url.encodedPath.endsWith("/home") })
    }

    @Test fun homeBuildSkipsLocalAndHeadingOnlyRowsAndStopsOnTimeout() = runBlocking {
        val cold = """{"refreshing":true,"sections":[]}"""
        val session = client(cold, cold, cold, cold, cold, cold, cold)
        val local = session.homePicks(listOf(HomeShelf.Added, HomeShelf.Listens, HomeShelf.Genres), headings = setOf(HomeShelf.Listens, HomeShelf.Genres))
        assertNull(local.homeBuild)
        val board = session.homePicks(listOf(HomeShelf.Top, HomeShelf.Genres))
        val failure = requireNotNull(board.homeBuild).settled(session) {}
        assertEquals(listOf(HomeShelf.Top, HomeShelf.Genres), failure.unavailable)
        assertEquals(7, calls.size)
    }

    @Test fun homeHistorySharesItsRequestAndSurvivesTrackPaging() = runBlocking {
        val doc = boardHistory.replace("No ID", "Song &")
            .replace(""""kind":"track"""", """"kind":"track","local_album_id":"album","album_name":"Album"""")
        val session = client(doc, boardFirst, boardTracks, boardExternal, boardFirst)
        val rows = listOf(HomeShelf.Listens, HomeShelf.Played, HomeShelf.Tracks)
        val result = session.homePicks(rows)
        assertEquals(rows, result.visible)
        assertEquals(listOf("album", "a"), result.picks.map { it.pin.id })
        assertEquals(listOf("Song &", "Song &"), result.history?.listens?.map { it.title })
        assertEquals(2, calls.size)
        assertEquals("/dn/api/v3/home", calls.first().url.encodedPath)
        val cursor = requireNotNull(result.continuation(HomeShelf.Tracks))
        val next = result.appending(HomeShelf.Tracks, cursor, cursor.load(session))
        for (request in calls.drop(1)) {
            assertEquals("title", request.url.queryParameter("sort"))
            assertEquals("asc", request.url.queryParameter("order"))
            assertNull(request.url.queryParameter("favorites"))
        }
        assertEquals("next+1", calls.last().url.queryParameter("after"))
        assertEquals(listOf("album", "a", "b", "c"), next.picks.map { it.pin.id })
        assertTrue(next.songs(HomeShelf.Played).isEmpty())
        assertTrue(next.songs(HomeShelf.Listens).isEmpty())
        assertEquals(listOf("a", "b", "c"), next.songs(HomeShelf.Tracks).map { it.id })
        assertEquals(result.history?.listens, next.history?.listens)
        assertNull(next.continuation(HomeShelf.Tracks))
        val hidden = next.replacing(session.homePicks(listOf(HomeShelf.Listens)))
        assertTrue(requireNotNull(hidden.history).listens.isEmpty())
        assertEquals(InterfaceLabel.ListenHistoryUnavailable, requireNotNull(hidden.history).note)
        assertEquals(next.picks, hidden.picks)
        val refresh = next.replacing(session.homePicks(listOf(HomeShelf.Tracks)))
        assertEquals(result.history?.listens, refresh.history?.listens)
    }

    @Test fun independentDisplaysKeepFutureSlots() {
        val original = LibraryLayout()
        assertEquals(2, original.display(LibraryBlock.Albums, false).width)
        assertEquals(5, original.display(LibraryBlock.Albums, true).capacity)
        assertFalse(LibraryBlock.Genres in original.visible)
        val configured = LibraryLayout.restore("albums,future,tracks,tracks").move(LibraryBlock.Tracks, -1)
            .toggle(LibraryBlock.Genres).style(LibraryBlock.Tracks, ShelfDisplay(true, 4))
        assertEquals("tracks,future,albums,genres", configured.order)
        val loaded = LibraryLayout.restore(configured.order) { configured.displays[it]?.encode() }
        assertEquals(4, loaded.display(LibraryBlock.Tracks, true).width)
        assertEquals(original.order, LibraryLayout.restore("unknown").order)
    }

    @Test fun addedSortAndFavoriteQueueContinuation() = runBlocking {
        val session = client(boardAlbums, boardFirst)
        assertEquals("album", session.librarySection(LibraryBlock.Added).picks.single().pin.id)
        assertEquals("/dn/api/v3/library/albums", calls.first().url.encodedPath)
        assertEquals("date_added", calls.first().url.queryParameter("sort"))
        assertEquals("desc", calls.first().url.queryParameter("order"))
        val page = session.librarySection(LibraryBlock.Favorites)
        assertEquals("true", calls.last().url.queryParameter("favorites"))
        assertEquals(page.songs.single().pin(), page.picks.single().pin)
        assertNotNull(page.next)
    }

    @Test fun downloadedFiltersRespectNestedRatingsAndConfirmedParentMatches() = runBlocking {
        val saved = client(boardTracks).tracks(false).tracks
        val marks = FeedbackLedger().editing("a", FeedbackField.Favorite, 1).editing("a", FeedbackField.Rating, 5)
            .editing("b", FeedbackField.Rating, 2)
        val group = SmartRules(TrackFilter(rating = 2, atMost = true), any = true,
            extras = mapOf(Condition.ExactRating to "5"))
        val songs = FilteredSection(name = "Rock", query = "gUeSt",
            rules = SmartRules(TrackFilter(sort = TrackSort.Album), groups = listOf(group)))
        val artist = FilteredSection(name = "Band", kind = SectionKind.Artists)
        val source = DownloadCollection.from(artist)
        val index = DownloadIndex(DownloadPolicy(listOf(source)), excluded = setOf("a"),
            members = mapOf(source.key to listOf("b", "missing", "b", "c", "a")))
        val disk = DownloadedLibrary(saved, index, marks)
        val result = disk.filtered(songs)!!
        assertEquals(listOf("b", "a"), result.songs().map { it.id })
        assertEquals("b", result.preview(1).single().pin.id)
        assertEquals("a", disk.filtered(songs.copy(favoritesOnly = true))!!.songs().single().id)
        assertEquals(0, disk.filtered(songs.copy(query = "other"))!!.count)
        assertEquals(listOf("b","c"), disk.filtered(artist)!!.songs().map { it.id })
        // Unknown metadata must not qualify for negative predicates.
        val exclusions = SmartRules(extras = mapOf(Condition.NotGenre to "jazz"))
        assertEquals(listOf("a","b"), disk.filtered(songs.copy(rules = exclusions))!!.songs().map { it.id })
        assertEquals(0, disk.filtered(songs.copy(rules = SmartRules(extras = mapOf(Condition.NotFavorite to "true"))))!!.count)
        val unknown = songs.copy(rules = SmartRules(TrackFilter(encoding = Encoding.Lossless)))
        assertEquals(InterfaceLabel.SavedMissingDetails, disk.filtered(unknown)!!.note)
        val unsynced = DownloadedLibrary(saved, null, marks)
        assertEquals(3, unsynced.filtered(artist)!!.count)
        assertEquals(0, unsynced.filtered(artist.copy(rules = SmartRules(TrackFilter(favorites = true))))!!.count)
    }

    @Test fun offlineSavedSectionsUsePrintedCreditsAndKeepWholeAlbums() = runBlocking {
        val tracks = client(boardTracks).tracks(false).tracks
        val solo = tracks.first().copy(id = "solo", artist = "Band", artistId = "one",
            albumId = "solo", album = "Solo", dateAdded = 400.0)
        val library = DownloadedLibrary(tracks + solo, null, FeedbackLedger())
        val guests = FilteredSection(name = "Guests", kind = SectionKind.Artists, query = "gUeSt",
            scope = ArtistScope.Contributors, home = SectionSlot())
        val albums = FilteredSection(name = "Band", kind = SectionKind.Albums, query = "band",
            order = SectionOrder.Added, rules = SmartRules(TrackFilter(descending = true)), home = SectionSlot())
        val sections = listOf(guests, albums)
        val home = library.home(HomeLayout.restore(), filters = sections)
        val guest = home.single { it.key == guests.key }.page!!.picks.single()
        assertEquals("Guest", guest.pin.title)
        assertEquals(listOf("b", "a", "c"), guest.tracks.map { it.id })
        assertEquals(0, library.filtered(guests.copy(scope = ArtistScope.Albums))!!.count)
        val all = library.filtered(guests.copy(scope = ArtistScope.All, query = ""))!!
        assertEquals(3, all.grouped!!.picks.size)
        assertEquals(4, all.songs().size)
        val page = home.single { it.key == albums.key }.page!!
        assertEquals(listOf("id:solo","id:album","id:old"), page.picks.map { it.pin.id })
        assertEquals(listOf("b","a"), page.picks[1].tracks.map { it.id })
        assertEquals(0, library.filtered(albums.copy(query = "Song &"))!!.count)
        assertEquals(0, library.filtered(albums.copy(rules = SmartRules(TrackFilter(rating = 1))))!!.count)
    }

    @Test fun downloadedFilesRetainAlbumArtistAndPlaylistOrder() = runBlocking {
        val songs = client(boardTracks).tracks(false).tracks
        val saved = Pins.decode(Pins.encode(songs.map { it.pin() })).map { it.track() }
        assertEquals(songs, saved)
        val list = DownloadCollection(CollectionKind.Playlist, "p", "Playlist")
        val index = DownloadIndex(DownloadPolicy(listOf(list)), members = mapOf(list.key to listOf("a","missing","b","a")))
        val library = DownloadedLibrary(saved + saved.first(), index, FeedbackLedger().editing("a", FeedbackField.Favorite, 1))
        assertEquals(2, library.contents(LibraryBlock.Artists).count)
        assertEquals(setOf("Band"), library.contents(LibraryBlock.Artists).picks.map { it.pin.title }.toSet())
        assertEquals(2, library.contents(LibraryBlock.Genres).count)
        assertEquals(listOf("b","a"), library.contents(LibraryBlock.Added).picks.single().tracks.map { it.id })
        assertEquals("a", library.contents(LibraryBlock.Favorites).songs.single().id)
        assertEquals(listOf("a","b","a"), library.contents(LibraryBlock.Playlists).picks.single().tracks.map { it.id })
        assertEquals(3, library.contents(LibraryBlock.Tracks).count)
    }

    @Test fun recentTimesUseServerOffsetAndKeepRepeatedPlaysInOrder() = runBlocking {
        val doc = """{"sections":[{"key":"recently_played","content":{"shape":"shelf","shelf":{"type":"tracks","source":"local","items":[
    {"kind":"track","title":"One","artist_name":"Unit","album_name":"Album","local_album_id":"album","listened_at":"2026-12-15T22:14:32.901+09:00"},
    {"kind":"track","title":"One","artist_name":"Unit","album_name":"Album","local_album_id":"album","listened_at":"2026-12-15T13:10:00Z"},
    {"kind":"track","title":"Two","listened_at":"2026-02-31T04:00:00Z"},
    {"kind":"track","title":"Three","listened_at":"2026-12-15T12:00:00"},
    {"kind":"track","title":"Four","listened_at":"not a date"},
    {"kind":"track","title":"Five"}]}}}]}"""
        val api = client(doc, doc)
        val rows = api.librarySection(LibraryBlock.Played).listens
        assertEquals(listOf(1797340472000L, 1797340200000L, null, null, null, null), rows.map { it.playedAtMs })
        assertEquals("Unit · Album", rows.first().detail)
        val home = api.homeBoard(listOf(HomeShelf.Listens, HomeShelf.Played))
        assertEquals(rows, home.history!!.listens)
        assertNull(home.albumHistory)
        assertEquals("album", home.picks.single().pin.id)
    }

    @Test fun historyRequiresUniqueLocalRecordingEvenOnLaterPages() = runBlocking {
        val api = client(boardHistory, boardFirst, boardSame, boardFirst, boardAmbiguous, boardExternal)
        val history = api.librarySection(LibraryBlock.Played)
        assertFalse(history.listens.last().canShowActions)
        assertTrue(history.listens.first().canShowActions)
        assertNull(api.findListen(history.listens.last()).track)
        assertEquals(1, calls.size)
        val listen = history.listens.first()
        assertEquals("a", api.findListen(listen).track?.id)
        assertEquals("Song &", calls[1].url.queryParameter("q"))
        assertEquals("next+1", calls[2].url.queryParameter("after"))
        assertNull(api.findListen(listen).track)
        assertTrue(api.librarySection(LibraryBlock.Played).listens.isEmpty())
    }
}

private val boardA = """{"id":"a","title":"Song &","artist_name":"Guest","artist_id":"guest","album_artist_name":"Band","album_artist_id":"one","album_id":"album","album_title":"Album","disc_number":1,"track_number":2,"date_added":120,"genre":"Rock","recording_mbid":"5e23baec-7626-4d0f-a73a-5a41d51ceb74"}"""
private val boardB = """{"id":"b","title":"Song &","artist_name":"Guest","artist_id":"guest","album_artist_name":"Band","album_artist_id":"one","album_id":"album","album_title":"Album","disc_number":1,"track_number":1,"date_added":120,"genre":"rock","recording_mbid":"5e23baec-7626-4d0f-a73a-5a41d51ceb74"}"""
private val boardC = """{"id":"c","title":"Song &","artist_name":"Guest","artist_id":"guest","album_artist_name":"Band","album_artist_id":"two","album_id":"old","album_title":"Album","disc_number":1,"track_number":2,"date_added":null,"genre":null,"recording_mbid":"5e23baec-7626-4d0f-a73a-5a41d51ceb74"}"""
private val boardHistory = """{"sections":[{"key":"recently_played","content":{"shape":"shelf","shelf":{"type":"tracks","source":"local","items":[{"kind":"track","title":"Song &","artist_name":"Guest","musicbrainz_id":"5E23BAEC-7626-4D0F-A73A-5A41D51CEB74"},{"kind":"track","title":"No ID"}]}}}]}"""
private val boardExternal = boardHistory.replace("local", "external")
private val boardTracks = """{"items":[$boardA,$boardB,$boardC]}"""
private val boardFirst = """{"items":[$boardA],"next":"next+1"}"""
private val boardSame = """{"items":[$boardA]}"""
private val boardAmbiguous = """{"items":[$boardB]}"""
private val boardAlbums = """{"items":[{"id":"album","title":"Album","artist_name":"Band"}]}"""
