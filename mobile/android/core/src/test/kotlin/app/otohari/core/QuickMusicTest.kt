package app.otohari.core

import app.otohari.core.QuickMusic.CarIcon
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class QuickMusicTest {
    @Test fun weeklyReviewOnlyOpensAnInteractiveDiscoverPanel() = runBlocking {
        val account = client()
        val home = HomeLayout.restore(emptyList())
        val remote = QuickMusic.Discover.load(account, home, includeSamples = true)
        val car = QuickMusic.Discover.load(account, home)
        val review = remote.single { it.title == "Weekly picks" }
        assertEquals(QuickMusic.Screen.WeeklyPicks, review.folder?.screen)
        assertNull(review.selection)
        assertEquals(car.map { it.title }, remote.filterNot { it === review }.map { it.title })
    }

    @Test fun pinnedWindowsFollowCurrentHomeWhileSongPagesStayInOrder() = runBlocking {
        val pins = (1..5).map { Pin(Kind.Playlist, it.toString(), "Playlist $it") }
        val home = HomeLayout.restore(pins)
        val session = client()
        val first = QuickMusic.Pins.load(session, home, limit = 3, includeSamples = true)
        val more = requireNotNull(first.last().folder)
        val current = QuickHistory().open(QuickMusic.Pins, first).open(more,
            more.load(session, home, limit = 3, includeSamples = true)).remember(QuickTarget.Row(2))
        val changed = home.toggle(pins.first())
        val rows = current.current.visibleRows(changed.pins, 3)
        assertEquals(listOf("Playlist 4", "Playlist 5"), rows.map { it.title })
        assertEquals(QuickTarget.Row(1), current.current.destination(rows, false))
        assertEquals(listOf("Playlist 2", "Playlist 3", "More"),
            current.back()!!.current.visibleRows(changed.pins, 3).map { it.title })
        assertEquals(QuickTarget.Back, current.current.destination(current.current.visibleRows(emptyList(), 3), false))
        val songPage = QuickHistory().open(QuickMusic.Lists, first).current
        assertSame(first, songPage.visibleRows(emptyList()))
    }

    @Test fun discoverUsesTheSameLocalizedShelfNamesAsHome() {
        val named = DiscoverLayout().renamed(DiscoverBlock.TopPicks, "Picks for me")
        for (block in DiscoverBlock.entries) {
            assertNotEquals(block.key, block.label(AppLanguage.en), block.label(AppLanguage.ja))
            val shelf = block.preview ?: block.recommendation ?: continue
            for (language in AppLanguage.entries) assertEquals(block.key, shelf.label(language), block.label(language))
        }
        assertEquals("Picks for me", named.label(DiscoverBlock.TopPicks, AppLanguage.ja))
    }

    @Test fun unconfiguredPhonePromotesTopPicksWithoutEditingTheBoard() {
        val guide = DiscoverGuide("Picks", emptyList(), block = DiscoverBlock.TopPicks)
        val plain = DiscoverLayout()
        val custom = DiscoverLayout.restore("suggestions")
        assertEquals(DiscoverBlock.TopPicks, plain.rows(emptyList(), listOf(guide), phone = true).single().block)
        assertEquals(DiscoverBlock.Suggestions, plain.rows(emptyList(), listOf(guide)).single().block)
        assertEquals(DiscoverBlock.Suggestions, custom.rows(emptyList(), listOf(guide), phone = true).single().block)
    }

    private val calls = mutableListOf<okhttp3.Request>()
    private fun client(vararg data: String) = DroppedNeedle("https://example.test/dn", "client", { call, _ ->
        val json = data[calls.size]
        calls.add(call)
        Reply(200, json.toByteArray())
    }, { 0L }, {}).Session("token", "TV")

    private val layout = HomeLayout.restore(listOf(Pin(Kind.Playlist, "list", "Music")),
        shelves = listOf(HomeShelf.Rated, HomeShelf.Mixes))
    private fun data(id: String) = """{"id":"$id","title":"Song","artist_name":"Band","album_title":"Album","album_id":"a"}"""

    private val milestones = """{"sections":[{"key":"anniversaries","content":{"shape":"shelf","shelf":{"title":"Jubilæer","items":[{"kind":"album","title":"Milestone record","artist_name":"Band","in_library":true,"local_id":"record01"},{"kind":"album","title":"Repeat","local_id":"record01"},{"kind":"album","title":"Unavailable","in_library":false,"local_id":"other"},{"kind":"album","title":"External"}]}}}]}"""

    @Test fun anniversaryRemoteDefersModernHomeUntilOpeningTheShelf() = runBlocking {
        val account = client("""{"sections":[]}""", milestones, """{"items":[${data("birthday")}]}""")
        val order = DiscoverLayout.restore("anniversaries").named(mapOf(DiscoverBlock.Anniversaries to "Birthdays"))
        assertTrue(order.needsAnniversaries(emptyList()))
        val menu = QuickMusic.Discover.load(account, layout, discover = order).first().folder!!
        val section = menu.load(account, layout).single()
        assertEquals("Birthdays", section.title)
        assertEquals(listOf("/dn/api/v3/discover"), calls.map { it.url.encodedPath })
        val album = section.folder!!.load(account, layout).single()
        assertEquals("Milestone record", album.title)
        assertEquals("/dn/api/v3/home", calls.last().url.encodedPath)
        val result = album.folder!!.load(account, layout)
        assertEquals("birthday", result.first().selection!!.song.id)
        assertEquals("record01", calls.last().url.queryParameter("album_id"))
        assertTrue(calls.all { it.method == "GET" })
    }

    @Test fun anniversaryModernDoesNotHideOtherResultsOrOverrideExplicitLayout() = runBlocking {
        val order = DiscoverLayout.restore("genre_list,anniversaries,preview_week")
        val album = Pick(Pin(Kind.Album, "other", "Other"), "Milestone anniversaries")
        val picks = listOf(album, Pick(Pin(Kind.Genre, "g", "Jazz"), "Genres"))
        val account = client("{}", milestones)
        assertTrue(order.needsAnniversaries(picks))
        val failure = account.homeBoard(listOf(HomeShelf.Anniversaries))
        assertEquals(listOf(HomeShelf.Anniversaries), failure.unavailable)
        assertEquals(listOf("Genres", "This week"), order.rows(picks, emptyList(), failure).map { it.title })
        val retried = failure.replacing(account.homeBoard(failure.unavailable))
        val rows = order.rows(picks, emptyList(), retried)
        assertEquals(order.sections, rows.map { it.block })
        assertEquals("record01", rows[1].rows.single().pin.id)
        assertTrue(order.toggle(DiscoverBlock.Anniversaries).rows(picks, emptyList(), retried).none { it.block == DiscoverBlock.Anniversaries })
    }

    @Test fun anniversaryLegacyUsesStableKeyAndNeverLeaksIntoOtherGroups() = runBlocking {
        val order = DiscoverLayout.restore("from_your_shelves,anniversaries")
        val account = client(milestones, milestones)
        val page = BrowseSource(Destination.Discover).load(account, layout)
        assertFalse(order.needsAnniversaries(page.picks))
        assertEquals("record01", order.rows(page.picks, page.guides).single().rows.single().pin.id)
        val hidden = order.toggle(DiscoverBlock.Anniversaries).toggle(DiscoverBlock.Suggestions)
        assertTrue(hidden.rows(page.picks, page.guides).isEmpty())
        assertFalse(hidden.needsAnniversaries(emptyList()))
        val board = QuickMusic.Discover.load(account, layout, discover = order).first().folder!!
        val album = board.load(account, layout).single().folder!!.load(account, layout).single()
        assertEquals("Milestone record", album.title)
        assertEquals(listOf("/dn/api/v3/discover", "/dn/api/v3/discover"), calls.map { it.url.encodedPath })
    }

    @Test fun remoteLibraryFollowsDeviceOrderFiltersAndArtistRadio() = runBlocking {
        val id = "11111111-1111-4111-8111-111111111111"
        val session = client("""{"items":[{"id":"guest","name":"Band","artist_mbid":"$id"}]}""",
            """{"tracks":[{"in_library":true,"local_file_id":"radio-song"}]}""")
        val library = LibraryLayout.restore("playlists,tracks")
        val saved = FilteredSection(name = "Guests", kind = SectionKind.Artists, scope = ArtistScope.Contributors,
            library = SectionSlot(1), query = "Band")
        val rows = QuickMusic.Library.load(session, layout, libraryLayout = library, filters = listOf(saved,
            saved.copy(name = "Hidden", library = null), FilteredSection(name = "Last", library = SectionSlot(8))))
        assertEquals(listOf("Playlists", "Guests", "Tracks", "Last", "Other sections"), rows.map { it.title })
        val extras = rows.last().folder!!.load(session, layout)
        assertTrue(extras.any { it.title == "Artists" })
        assertFalse(extras.any { it.title == "Tracks" })
        assertTrue(calls.isEmpty())
        val artist = rows[1].folder!!.load(session, layout).single()
        assertEquals("contributors", calls.single().url.queryParameter("scope"))
        assertEquals("Band", calls.single().url.queryParameter("q"))
        val options = artist.explore!!.load(session, layout)
        assertEquals(ArtistSection.entries.map { it.label } + "Artist radio", options.map { it.title })
        assertEquals("guest", options.first().homePin?.id)
        assertEquals("artist:$id", options.last().homePin?.id)
        assertEquals(1, calls.size)
        val radio = options.last().folder!!.load(session, layout).single().selection!!
        assertEquals("artist:$id", radio.station?.pin?.id)
        assertEquals("radio-song", radio.song.id)
    }

    @Test fun remoteExplorePreservesOccurrenceCursorAndActionFocus() = runBlocking {
        val session = client("""{"items":[${data("s")},${data("s")}],"next":"more"}""")
        val search = QuickMusic.Search("Song")
        val rows = search.load(session, layout)
        var history = QuickHistory().open(search, rows).remember(QuickTarget.Explore(1))
        for (index in 0..1) {
            val detail = rows[index].explore!!
            val actions = detail.load(session, layout)
            val play = actions.first()
            assertEquals("Play from here", play.title)
            assertSame(rows[index].selection, play.selection)
            assertEquals(index, play.selection!!.index)
            assertEquals("more", play.selection!!.next?.cursor)
            assertEquals("s", play.homePin?.id)
            assertNull(play.explore)
            assertNull(detail.pagedStart(actions))
            assertTrue(detail.completeTracks(actions).isEmpty())
            assertEquals("a", actions.single { it.title == "Album" }.homePin?.id)
            history = history.open(detail, actions).back()!!
        }
        assertEquals(QuickTarget.Explore(1), history.current.destination(rows, station = true))
        assertEquals(QuickTarget.Row(0), history.current.destination(rows.takeLast(1), station = false))
        assertEquals(1, calls.size)
    }

    @Test fun appearancesSkipEmptyCompilationsButKeepTheAlbumCursor() = runBlocking {
        val session = client("""{"items":[{"id":"artist","name":"Group"}]}""",
            """{"items":[{"id":"other","title":"Various","artist_name":"VA"}],"next":"p2"}""",
            """{"items":[]}""", """{"items":[{"id":"a","title":"Collection","artist_name":"VA"}]}""",
            """{"items":[${data("guest")}]}""")
        val artist = QuickMusic.Search("Group", LibraryBlock.Artists).load(session, layout).single()
        val actions = artist.explore!!.load(session, layout)
        assertFalse(actions.any { it.title == "Artist radio" })
        val empty = actions.single { it.title == "Appears on" }.folder!!.load(session, layout)
        assertEquals("More", empty.single().title)
        val match = empty.single().folder!!.load(session, layout).single().selection!!
        assertEquals("guest", match.song.id)
        assertNull(match.next)
        assertEquals("p2", calls[3].url.queryParameter("after"))
        assertEquals("artist", calls.last().url.queryParameter("artist_id"))
    }

    @Test fun soundMixUsesTheChosenSeedAndPreviewsOnlyFreshSongs() = runBlocking {
        val seed = Track("seed", "Starting song", "Band", "", "")
        val home = HomeLayout.restore(emptyList(), recent = false, shelves = listOf(HomeShelf.ByEar))
        val api = client("""{"tracks":[{"track_id":"seed","title":"Repeat"},
            {"track_id":"one","title":"First","artist_name":"Band"},
            {"track_id":"two","title":"Second","artist_name":"Band"},
            {"track_id":"three","title":"Third","artist_name":"Other"},
            {"track_id":"one","title":"Duplicate"}]}""", """{"tracks":[]}""")
        val byEar = QuickMusic.shortcuts(home).first().folder!!
        val action = byEar.load(api, home, playing = seed, includeSamples = true).first()
        assertEquals("Sound mix", action.exploreLabel)
        val patterns = action.explore!!.load(api, home, playing = seed.copy(id = "changed"))
        assertEquals(SoundPattern.entries.map { it.label }, patterns.map { it.title })
        assertEquals(SoundPattern.entries.map { it.hint }, patterns.map { it.detail })
        assertTrue(calls.isEmpty())
        val route = patterns.single { it.title == "Artist rotation" }.folder!!
        val preview = route.load(api, home)
        assertEquals(listOf("Start mix", "First", "Third", "Second"), preview.map { it.title })
        assertTrue(route.completeTracks(preview).isEmpty())
        val start = preview.first().selection!!
        assertTrue(start.startsMix)
        assertEquals("seed", start.song.id)
        assertEquals(SoundPattern.Artists, start.station?.pattern)
        assertEquals(listOf("one", "two"), unqueuedMixTracks(start.tracks, listOf(seed, start.tracks[2])).map { it.id })
        assertTrue(unqueuedMixTracks(start.tracks, start.tracks).isEmpty())
        assertEquals(2, preview[2].selection!!.index)
        assertFalse(preview[2].selection!!.startsMix)
        assertEquals(start.station, preview[2].selection!!.station)
        assertEquals("/dn/api/v3/library/tracks/seed/similar", calls.single().url.encodedPath)
        assertEquals("50", calls.single().url.queryParameter("limit"))
        assertTrue(route.load(api, home).isEmpty())
    }

    @Test fun explorePlayingSongKeepsDistinctLocalIdentitiesAndRadioContext() = runBlocking {
        val song = Track("t", "Song", "Guest", "Record", "release", artistId = "singer",
            albumArtistId = "band", albumArtistName = "Band")
        val tracks = "{\"items\":[" + data("hit") + "]}"
        val session = client(tracks, tracks, tracks, """{"tracks":[{"in_library":true,"local_file_id":"on-air"}]}""")
        suspend fun List<QuickRow>.open(name: String) = single { it.title == name }.folder!!.load(session, layout)
        val root = QuickMusic.fromSong(song)
        assertEquals(song, root.homePin?.directTrack)
        val choices = root.folder!!.load(session, layout)
        val pins = choices.mapNotNull { it.homePin }
        assertEquals(listOf("release", "singer", "band", "t", "track:t", "sound:t"), pins.map { it.id })
        val saved = pins.fold(layout) { current, pin -> current.toggle(pin) }
        assertTrue(pins.all { it in saved })
        assertTrue(pins.dropLast(1).all { it in saved.toggle(pins.last()) })
        assertEquals(listOf("Album", "Artist", "Album artist", "Similar songs", "Song radio", "Radio by sound", "Sound mix"), choices.map { it.title })
        val guest = choices.open("Artist")
        val band = choices.open("Album artist")
        assertTrue(calls.isEmpty())
        assertEquals(ArtistSection.entries.map { it.label }, guest.map { it.title })
        assertEquals("hit", choices.open("Album").single().selection!!.song.id)
        guest.open("Songs")
        band.open("Rated")
        assertEquals("release", calls[0].url.queryParameter("album_id"))
        assertEquals("singer", calls[1].url.queryParameter("artist_id"))
        assertEquals("band", calls[2].url.queryParameter("artist_id"))
        val broadcast = choices.open("Radio by sound").single().selection!!
        assertEquals("Radio by sound · Song", broadcast.station?.label)
        assertEquals("on-air", broadcast.song.id)
        assertEquals("sound:t", broadcast.station?.pin?.id)
    }

    @Test fun exploreSkipsDuplicateAndMissingIdentities() = runBlocking {
        val song = Track("s", "One", "Band", "", "", artistId = "band", albumArtistId = "band")
        val routes = QuickMusic.fromSong(song).folder!!.load(client(), layout)
        assertEquals(listOf("Artist", "Look up credits", "Similar songs", "Song radio", "Radio by sound", "Sound mix"), routes.map { it.title })
        assertTrue(calls.isEmpty())
    }

    @Test fun lookupFindsCreditsAndDistinctStationsOnlyOnDemand() = runBlocking {
        val page = """{"items":[{"id":"song","title":"Song","artist_id":"lead","artist_name":"Guest","album_artist_id":"group","album_artist_name":"Band","artist_mbid":"11111111-1111-4111-8111-111111111111","release_group_mbid":"22222222-2222-4222-8222-222222222222","genre":"Neo Soul","album_id":"album","album_title":"Album"}]}"""
        val session = client(page, page)
        val song = Track("song", "Song", "Guest", "", "")
        val rows = QuickMusic.fromSong(song).folder!!.load(session, layout)
        val lookup = rows.single { it.title == "Look up credits" }.folder!!
        assertTrue(calls.isEmpty())
        val choices = lookup.load(session, layout)
        assertEquals(listOf("Album", "Artist", "Album artist", "Genre", "Album radio", "Artist radio", "Genre radio"),
            choices.map { it.title })
        assertEquals(listOf("album", "lead", "group", "Neo Soul", "album:22222222-2222-4222-8222-222222222222",
            "artist:11111111-1111-4111-8111-111111111111", "genre:Neo Soul"), choices.map { it.homePin?.id })
        assertNull(choices[2].homePin?.libraryRadio)
        val other = QuickMusic.fromSong(song.copy(id = "missing")).folder!!.load(session, layout)
        assertTrue(other.single { it.title == "Look up credits" }.folder!!.load(session, layout).isEmpty())
    }

    private val history = """{"items":[{"week_start_at":1700000000000,"picks":[
        {"state":"asked","album":{"title":"Waiting","musicbrainz_id":"22222222-2222-4222-8222-222222222222"}},
        {"state":"no","album":{"title":"Passed"}},
        {"state":"arrived","plays":3,"album":{"title":"Found","artist_name":"R+B","musicbrainz_id":"11111111-1111-4111-8111-111111111111"}}]}],
        "next_cursor":"n+1","record":{"picked":14,"sampled":5,"answers":{"kept":2}}}"""

    @Test fun weeklyHistoryLanguageDoesNotChangeSearchOrAnswerCodes() = runBlocking {
        val session = client(history)
        val filter = PastFilter("  R+B  ", PastAnswer.Kept)
        val page = session.weekly(WeeklyTab.Past, filter = filter, language = AppLanguage.ja)
        assertEquals("保存済み · R+B", filter.label(AppLanguage.ja))
        assertEquals("全期間 · おすすめ14件 · 試聴5件 · 保存2件", page.note)
        assertEquals("追加済み · 3回再生", page.albums.last().status(AppLanguage.ja))
        assertEquals("R+B", calls.single().url.queryParameter("q"))
        assertEquals("kept", calls.single().url.queryParameter("state"))
        for (language in AppLanguage.entries) {
            assertEquals(6, PastAnswer.entries.map { language[it.title] }.distinct().size)
            assertEquals(5, PickAction.entries.map { language[it.title] }.distinct().size)
        }
    }

    @Test fun keptPicksFilterAndPageWithoutChangingAnswers() = runBlocking {
        val session = client(history, history, history)
        val preview = session.homePicks(listOf(HomeShelf.Kept)).previews.getValue(HomeShelf.Kept)
        assertEquals(listOf("Waiting", "Found"), preview.cards.map { it.title })
        assertEquals("kept", calls.single().url.queryParameter("state"))
        val filter = PastFilter("  R+B  ", PastAnswer.Kept)
        val page = session.weekly(WeeklyTab.Past, filter = filter)
        assertEquals("All weeks · 14 picks · 5 sampled · 2 kept", page.note)
        assertEquals(listOf(false, true), page.albums.map { it.playable })
        assertTrue(page.albums.last().actions(WeeklyTab.Kept).isEmpty())
        assertEquals("Arrived · 3 plays", page.albums.last().status)
        assertEquals(page.albums.last(), page.selected(preview.cards.last().weekly!!).albums.single())
        assertNull(page.append(session.weekly(WeeklyTab.Past, page.next, filter)).next)
        assertEquals("R+B", calls.last().url.queryParameter("q"))
        assertEquals("n+1", calls.last().url.queryParameter("cursor"))
        assertTrue(calls.all { it.method == "GET" && it.url.encodedPath.endsWith("/discover/weeks") })
        assertFalse(PastFilter("X".repeat(129)).valid)
        assertFalse(PastFilter("a\nb").valid)
    }

    @Test fun genreFromPlayingSongKeepsLibraryActionsAndPagesOnlyOnRequest() = runBlocking {
        val first = """{"genre":"Jazz","library":{"albums":[{"title":"Owned","local_id":"local","in_library":true}]},
            "popular":{"albums":[{"title":"Sample","artist_name":"Singer","in_library":false,"local_id":"wrong"}],
            "artists":[{"name":"Band","musicbrainz_id":"11111111-1111-4111-8111-111111111111"}],"has_more_artists":true}}"""
        val second = """{"genre":"Jazz","library":{"albums":[{"title":"Owned","local_id":"local","in_library":true}]},
            "popular":{"artists":[{"name":"Next","local_id":"next","in_library":true}]}}"""
        val session = client(first, second, """{"items":[{"id":"playable","title":"Song","artist_name":"Band","album_id":"local","album_title":"Owned"}]}""")
        suspend fun QuickMusic.open() = load(session, layout, includeSamples = true)
        val song = Track("id", "Playing", "Artist", "", "", seed = RadioSeed(null, null, null, "Jazz"))
        val rows = QuickMusic.fromSong(song).folder!!.open()
        val menu = rows.single { it.title == "Genre" }.explore!!
        val options = menu.open()
        assertEquals(listOf("Songs", "Genre radio", "Discover genre"), options.map { it.title })
        assertEquals("Jazz", options.first().homePin?.id)
        assertEquals("genre:Jazz", options[1].homePin?.id)
        assertEquals(2, menu.load(session, layout).size)
        val route = options.last().folder!!
        assertTrue(route.load(session, layout).isEmpty())
        assertTrue(calls.isEmpty())
        val groups = route.open()
        assertEquals(listOf("In your library", "Popular albums", "Popular artists", "More"), groups.map { it.title })
        val sample = groups[1].folder!!.open().single()
        assertEquals("Sample", sample.sample?.title)
        assertNull(sample.selection)
        val artist = groups[2].folder!!.open().single()
        assertTrue(artist.folder!!.open().any { it.title == "Artist radio" })
        assertEquals(1, calls.size)
        val more = groups.last().folder!!.open().single()
        assertEquals("Popular artists", more.title)
        assertEquals("next", more.folder!!.open().single().homePin?.id)
        assertEquals("24", calls.last().url.queryParameter("artist_offset"))
        val album = groups.first().folder!!.open().single()
        assertEquals("playable", album.folder!!.open().single().selection?.song?.id)
        assertEquals("local", calls.last().url.queryParameter("album_id"))
    }

    @Test fun libraryGenresUseListenerCountsAndOpenFromThePlayer() = runBlocking {
        val data = """{"items":[{"name":"Soul","track_count":1},{"name":"R&B","track_count":8}]}"""
        val account = client(data, data)
        val shelf = HomeShelf.LibraryGenres
        val genres = HomeLayout.restore(shelves = listOf(shelf))
        val link = account.homeBoard(genres.shelves, headings = setOf(shelf))
        assertEquals(genres.shelves, link.visible)
        assertTrue(calls.isEmpty())
        assertEquals(Destination.Genres, shelf.librarySource()?.destination)
        val board = account.homeBoard(genres.shelves)
        assertEquals(listOf("Soul", "R&B"), board.picks.map { it.pin.title })
        assertTrue(board.picks.all { it.shelf == shelf.title && it.pin.kind == Kind.Genre })
        val rows = QuickMusic.shortcuts(genres).first().folder!!.load(account, genres)
        assertEquals(listOf("1 track", "8 tracks"), rows.map { it.detail })
        assertTrue(rows.all { it.folder != null })
        assertEquals("Discover genre", rows.first().explore!!.load(account, genres, includeSamples = true).last().title)
        assertEquals(listOf("/dn/api/v3/library/genres", "/dn/api/v3/library/genres"), calls.map { it.url.encodedPath })
    }

    @Test fun homeLinksSurviveEmptyFailedAndPendingPreviewsWithoutInventingContent() = runBlocking {
        val sections = listOf(HomeShelf.Genres, HomeShelf.Top, HomeShelf.Played, HomeShelf.ByEar)
        val links = sections - HomeShelf.Top
        val api = client("""{"sections":[]}""", """{"pages":{"home":[]}}""", "invalid", """{"sections":[],"refreshing":true}""")
        assertEquals(links, HomePicks().sections(sections))
        val empty = api.homeBoard(sections)
        assertEquals(links, empty.sections(sections))
        assertTrue(empty.emptyPreview(HomeShelf.Genres))
        assertTrue(empty.emptyPreview(HomeShelf.Played))
        assertFalse(empty.emptyPreview(HomeShelf.ByEar))
        val failed = api.homeBoard(sections)
        assertEquals(links, failed.sections(sections))
        assertTrue(HomeShelf.Genres in failed.unavailable)
        assertFalse(failed.emptyPreview(HomeShelf.Genres))
        val pending = api.homeBoard(sections)
        assertEquals(links, pending.sections(sections))
        assertFalse(pending.emptyPreview(HomeShelf.Genres))
        assertFalse(pending.emptyPreview(HomeShelf.Played))
        assertEquals(4, calls.size)
    }

    @Test fun historyHeadingsKeepRepeatedPlaysAndResolveAlbumsOnlyOnDemand() = runBlocking {
        val doc = """{"sections":[{"key":"recently_played","content":{"shape":"shelf","shelf":{"type":"tracks","source":"local","items":[{"kind":"track","title":"Rivers","artist_name":"Unit","album_name":"Signals","local_album_id":"record01"},{"kind":"track","title":"Rivers","artist_name":"Unit","album_name":"Signals","local_album_id":"record01"},{"kind":"track","title":"You and I","album_name":"Night","release_group_mbid":"514914c2-19cb-4909-930b-c271b6d672af"}]}}}]}"""
        val api = client(doc, doc, doc)
        val shelves = listOf(HomeShelf.Listens, HomeShelf.Played, HomeShelf.Week)
        val board = api.homeBoard(shelves, headings = shelves.toSet())
        assertEquals(shelves, board.visible)
        assertTrue(calls.isEmpty())
        val layout = HomeLayout.restore(shelves = shelves)
        for (shelf in listOf(HomeShelf.Listens, HomeShelf.Played)) {
            assertNull(shelf.headingSource(ArtistScope.Albums, preview = true))
            val source = requireNotNull(shelf.headingSource(ArtistScope.Albums, preview = false))
            assertTrue(source.returnHome && source.usesPlayHistory && !source.isHome)
            val data = requireNotNull(source.load(api, layout).recentPlays)
            if (shelf == HomeShelf.Listens) {
                assertEquals(listOf("Rivers", "Rivers", "You and I"), data.listens.map { it.title })
                assertTrue(data.albumNeighbors().isEmpty())
            } else {
                assertEquals(listOf("Signals", "Night"), data.listens.map { it.title })
                assertEquals(listOf("record01"), data.albumNeighbors().map { it.id })
            }
        }
        val mixed = api.homeBoard(shelves, headings = setOf(HomeShelf.Listens, HomeShelf.Week))
        assertNull(mixed.history)
        assertEquals(2, mixed.albumHistory?.count)
        assertEquals(shelves, mixed.visible)
        assertEquals(List(3) { "/dn/api/v3/home" }, calls.map { it.url.encodedPath })
    }

    @Test fun songHeadingsOpenTheRightLibraryQueryOnlyOnDemand() = runBlocking {
        val shelves = listOf(HomeShelf.Tracks, HomeShelf.Favorites, HomeShelf.Rated)
        val layout = HomeLayout.restore(shelves = shelves)
        val first = """{"items":[${data("first")}],"next":"more"}"""
        val second = """{"items":[${data("second")}]}"""
        val account = client(first, second, first, second, first, second)
        val board = account.homeBoard(shelves, headings = shelves.toSet())
        assertEquals(shelves, board.visible)
        assertTrue(board.picks.isEmpty() && board.unavailable.isEmpty() && calls.isEmpty())
        val roots = QuickMusic.shortcuts(layout, displays = shelves.associate { it.key to ShelfDisplay(false, preview = false) })
        for ((i, shelf) in shelves.withIndex()) {
            assertNull(shelf.librarySource(preview = true))
            assertTrue(requireNotNull(shelf.librarySource()).returnHome)
            val rows = roots[i].folder!!.load(account, layout)
            assertEquals("first", rows.first().selection!!.song.id)
            val more = rows.last().folder!!.load(account, layout)
            assertTrue(more.any { it.selection?.song?.id == "second" })
            assertEquals("more", calls.last().url.queryParameter("after"))
            for (call in calls.takeLast(2)) {
                val url = call.url
                assertEquals("/dn/api/v3/library/tracks", url.encodedPath)
                assertEquals(if (i == 1) "true" else null, url.queryParameter("favorites"))
                if (i == 0) assertEquals("title", url.queryParameter("sort"))
                if (i == 2) {
                    assertEquals("4", url.queryParameter("rating"))
                    assertEquals("at_least", url.queryParameter("rating_mode"))
                    assertEquals("date_added", url.queryParameter("sort"))
                    assertEquals("desc", url.queryParameter("order"))
                }
            }
        }
    }

    @Test fun headingOnlyHomeListsUseLibraryPagingWithoutPrefetchingPreviews() = runBlocking {
        val session = client("""{"items":[{"id":"album","title":"Record","artist_name":"Band"}],"next":"more"}""",
            """{"items":[]}""", """{"items":[]}""")
        val shelves = listOf(HomeShelf.Added, HomeShelf.LibraryAlbums, HomeShelf.LibraryArtists, HomeShelf.Playlists, HomeShelf.Genres)
        val layout = HomeLayout.restore(shelves = shelves)
        val board = session.homeBoard(shelves, headings = shelves.toSet())
        assertEquals(shelves, board.visible)
        assertTrue(calls.isEmpty())
        assertEquals(listOf(Destination.Added, Destination.Albums, Destination.Artists, Destination.Playlists, Destination.Genres),
            shelves.map { it.libraryDestination })
        assertNull(HomeShelf.Played.librarySource())
        val displays = shelves.associate { it.key to ShelfDisplay(false, preview = false) }
        val roots = QuickMusic.shortcuts(layout, displays = displays)
        val rows = roots.first().folder!!.load(session, layout)
        assertEquals(listOf("Record", "More"), rows.map { it.title })
        assertEquals("date_added", calls.single().url.queryParameter("sort"))
        assertEquals("desc", calls.single().url.queryParameter("order"))
        rows.last().folder!!.load(session, layout)
        assertEquals("more", calls[1].url.queryParameter("after"))
        val artists = requireNotNull(HomeShelf.LibraryArtists.librarySource(ArtistScope.Contributors))
        assertTrue(artists.returnHome)
        artists.load(session, layout)
        assertEquals("contributors", calls.last().url.queryParameter("scope"))
    }

    @Test fun weeklyRoutesAreLazyAndRespectShelfOrderAndOwnership() = runBlocking {
        val session = client("""{"status":"ready","set":{"picks":[{"album":{"title":"Catalog","local_id":"stale","in_library":false}},
            {"album":{"title":"Mine","artist_name":"Band","local_id":"owned","in_library":true}}]}}""", history, """{"items":[]}""")
        val home = HomeLayout.restore(shelves = listOf(HomeShelf.Week, HomeShelf.Past))
        val roots = QuickMusic.shortcuts(home)
        assertEquals(listOf("This week", "Past weeks"), roots.take(2).map { it.title })
        val order = DiscoverLayout.restore("weekly_set,later,preview_past,preview_week")
        val board = QuickMusic.Discover.load(session, home, discover = order).first().folder!!
        val options = board.load(session, home)
        assertEquals(listOf("Later", "Past weeks", "This week"), options.map { it.title })
        assertTrue(calls.isEmpty())
        assertEquals("Mine", options.last().folder!!.load(session, home).single().title)
        val previous = roots[1].folder!!.load(session, home)
        assertEquals("More", previous.last().title)
        assertTrue(previous.last().folder!!.load(session, home).isEmpty())
        assertEquals(listOf("week", "weeks", "weeks"), calls.map { it.url.pathSegments.last() })
        assertTrue(calls.all { it.method == "GET" && it.url.queryParameter("state") == null })
        assertEquals("n+1", calls.last().url.queryParameter("cursor"))
    }

    @Test fun remoteNextPickChecksTheCurrentWeekAndNeverSubstitutesAnAlbum() = runBlocking {
        val group = "11111111-1111-4111-8111-111111111111"
        val album = """{"title":"Outside","artist_name":"First + Last","musicbrainz_id":"$group","in_library":false}"""
        val teaser = """{"sections":[],"discover_preview":{"next":{"pick_no":1,"album":$album}}}"""
        val week = """{"status":"ready","set":{"picks":[{"state":"open","album":$album}]}}"""
        val api = client(teaser, week, teaser, week.replace("open", "later"),
            teaser, week.replace(group, "22222222-2222-4222-8222-222222222222"), """{"sections":[]}""")
        val home = HomeLayout.restore(recent = false, shelves = listOf(HomeShelf.NextPick))
        val route = QuickMusic.shortcuts(home).first().folder!!
        assertEquals("Next Discover pick", route.title)
        assertTrue(QuickMusic.Library.load(api, home).none { it.title == "Home" })
        val board = QuickMusic.Discover.load(api, home, discover = DiscoverLayout.restore("discover_preview")).first().folder!!
        val shortcut = board.load(api, home, includeSamples = true).single()
        assertTrue(calls.isEmpty())
        val row = shortcut.folder!!.load(api, home, includeSamples = true).single()
        assertEquals(group, row.weekly?.group)
        assertEquals("First + Last", row.sample?.artist)
        assertNull(row.selection)
        assertNull(row.homePin)
        assertNull(row.explore)
        repeat(3) { assertTrue(route.load(api, home, includeSamples = true).isEmpty()) }
        assertEquals(listOf("home", "week", "home", "week", "home", "week", "home"), calls.map { it.url.pathSegments.last() })
        assertTrue(calls.all { it.method == "GET" })
    }

    @Test fun weeklyArtistsUseTheCreditedMBIDAndLeaveCarRowsAlone() = runBlocking {
        val id = "abcd1111-1111-4111-8111-111111111111"
        val week = """{"status":"ready","set":{"picks":[
            {"album":{"title":"Outside","artist_name":"Band","artist_id":"${id.uppercase()}"}},
            {"album":{"title":"Mine","artist_name":"Band","artist_id":"$id","local_id":"lp","in_library":true}},
            {"album":{"title":"Other","artist_name":"Band","artist_id":"library-artist"}},
            {"album":{"title":"Blank","artist_name":" ","artist_id":"$id","local_id":"x","in_library":true}}]}}"""
        val api = client(week, """{"songs":[{"title":"One"}]}""", week)
        val home = HomeLayout.restore(shelves = listOf(HomeShelf.Week))
        val route = QuickMusic.shortcuts(home).first().folder!!
        val rows = route.load(api, home, includeSamples = true)
        assertEquals("Artist", rows.first().exploreLabel)
        assertNotNull(rows.first().sample)
        assertNotNull(rows[1].folder)
        assertNull(rows[2].explore)
        assertNull(rows[3].explore)
        val artist = rows.first().explore!!.load(api, home, includeSamples = true)
        assertEquals("artist:$id", artist.first().homePin?.id)
        assertEquals(artist.first().homePin?.key, rows[1].explore!!.load(api, home).first().homePin?.key)
        assertEquals(1, calls.size)
        val hits = artist.single { it.title == "Top songs" }.folder!!.load(api, home, includeSamples = true)
        assertEquals("One", hits.single().sample?.title)
        assertEquals("/dn/api/v3/artists/$id/top-songs", calls.last().url.encodedPath)
        assertTrue(route.load(api, home).all { it.explore == null && it.sample == null })
        assertTrue(calls.all { it.method == "GET" })
    }

    @Test fun remoteWeeklySamplesStaySeparateFromLibraryAndCarPlayback() = runBlocking {
        val week = """{"status":"ready","set":{"picks":[
            {"album":{"title":"Outside","artist_name":"Band","local_id":"stale","in_library":false}},
            {"album":{"title":"Incomplete"}},
            {"album":{"title":"Mine","artist_name":"Band","local_id":"local","in_library":true}}]}}"""
        val api = client(week, week)
        val home = HomeLayout.restore(shelves = listOf(HomeShelf.Week))
        val route = QuickMusic.shortcuts(home).first().folder!!
        val rows = route.load(api, home, includeSamples = true)
        assertEquals(listOf("Outside", "Mine"), rows.map { it.title })
        assertEquals(CatalogKind.Album, rows.first().sample?.kind)
        assertNull(rows.first().folder)
        assertNotNull(rows.last().folder)
        assertNull(rows.last().sample)
        assertTrue(route.completeTracks(rows).isEmpty())
        assertNull(route.pagedStart(rows))
        assertEquals("Mine", route.load(api, home).single().title)
        assertEquals(2, calls.size)
    }

    @Test fun remoteChartsOfferPreviewsOnlyWhenThereIsNoLibraryMatch() = runBlocking {
        val chart = chartDoc.replace(""""title":"Other"""", """"title":"Other","artist_name":"Band"""")
        val api = client(chart, """{"items":[]}""", matchDoc)
        val order = DiscoverLayout.restore("weekly_exploration,top_picks")
        val board = QuickMusic.Discover.load(api, layout, discover = order).first().folder!!
        val groups = board.load(api, layout, includeSamples = true)
        val entries = groups.last().folder!!.load(api, layout, includeSamples = true)
        assertEquals(listOf("One", "Other", "Two"), entries.map { it.title })
        assertEquals(CatalogKind.Album, entries[1].sample?.kind)
        val track = groups.first().folder!!.load(api, layout, includeSamples = true).single().folder!!
        assertEquals(1, calls.size)
        val missing = track.load(api, layout, includeSamples = true).single()
        assertEquals(CatalogKind.Track, missing.sample?.kind)
        assertNull(missing.weekly)
        val found = track.load(api, layout, includeSamples = true).single()
        assertNull(found.sample)
        assertEquals("track", found.selection?.song?.id)
    }

    @Test fun tvArrivalsResolveOnlySelectedLocalAlbums() = runBlocking {
        val session = client(history, """{"items":[{"album_id":"local"}]}""", """{"items":[{"id":"a","title":"Song","artist_name":"Band","album_title":"Album","album_id":"local"}]}""", history)
        val home = HomeLayout.restore(shelves = listOf(HomeShelf.Kept))
        val rows = QuickMusic.shortcuts(home).first().folder!!.load(session, home)
        assertEquals(listOf("Found", "More"), rows.map { it.title })
        assertEquals(1, calls.size)
        val track = rows.first().folder!!.load(session, home).single().selection!!
        assertTrue(calls[1].url.encodedPath.endsWith("/library/albums/match/11111111-1111-4111-8111-111111111111"))
        assertEquals("local", calls[2].url.queryParameter("album_id"))
        assertEquals("a", track.song.id)
        assertEquals("Found", rows.last().folder!!.load(session, home).single().title)
        assertEquals("n+1", calls.last().url.queryParameter("cursor"))
    }

    @Test fun weeklyAlbumUsesOnlyTheOwnedLocalIDWithoutCatalogLookup() = runBlocking {
        val session = client("""{"status":"ready","set":{"picks":[
            {"state":"open","album":{"title":"Signals","local_id":"record01","in_library":true}},
            {"state":"open","album":{"title":"Signals","local_id":"wrong","in_library":false}}
        ]}}""")
        val picks = session.weekly(WeeklyTab.Week).albums
        assertEquals("record01", session.weeklyPin(picks.first()).id)
        assertTrue(!picks.last().playable)
        assertTrue(runCatching { session.weeklyPin(picks.last()) }.isFailure)
        assertEquals(1, calls.size)
    }

    @Test fun staleAndPendingPicksCannotStartUnrelatedMusic() = runBlocking {
        val session = client(history, """{"items":[{"album_id":"wrong","release_group_mbid":"22222222-2222-4222-8222-222222222222"}]}""")
        for (entry in session.weekly(WeeklyTab.Kept).albums) assertTrue(runCatching { session.weeklyPin(entry) }.isFailure)
        assertEquals(2, calls.size)
    }

    @Test fun queueArrivalRequiresCompleteAlbum() = runBlocking {
        val match = """{"items":[{"album_id":"local"}]}"""
        val song = """{"items":[{"id":"a","title":"Song","artist_name":"Band","album_title":"Album","album_id":"local"}]}"""
        val first = song.dropLast(1) + ""","next":"two"}"""
        val session = client(history, match, first, song.replace("\"a\"", "\"b\""),
            match, first, first, match, first, song.replace("local", "unrelated"))
        val pick = session.weekly(WeeklyTab.Kept).albums.last()
        assertEquals(listOf("a", "b"), session.weeklyTracks(pick).map { it.id })
        assertEquals("two", calls[3].url.queryParameter("after"))
        repeat(2) { assertTrue(runCatching { session.weeklyTracks(pick) }.isFailure) }
        assertEquals(10, calls.size)
    }

    private val chartDoc = """{"sections":[
        {"key":"top_picks","content":{"shape":"shelf","shelf":{"title":"Chart","items":[
            {"kind":"album","title":"One","in_library":true,"local_id":"album","artist_name":"A"},
            {"kind":"album","title":"Other","in_library":false,"local_id":"stale","musicbrainz_id":"11111111-1111-4111-8111-111111111111"},
            {"kind":"artist","name":"Wrong","in_library":false,"local_id":"stale"},
            {"kind":"artist","name":"Two","in_library":true,"local_id":"artist"}]}}},
        {"key":"genre_list","content":{"shape":"shelf","shelf":{"title":"Genres","items":[{"kind":"genre","name":"Soul"}]}}},
        {"key":"weekly_exploration","content":{"shape":"weekly","weekly":{"tracks":[
            {"title":"Song &","artist_name":"Band","recording_mbid":"514914c2-19cb-4909-930b-c271b6d672af"},
            {"title":"Unidentified"}]}}}]}"""

    @Test fun customHeadingsFollowTheSelectedRouteAndItsNextPage() = runBlocking {
        val next = """{"offset":0,"limit":24,"has_more":true,"items":[{"title":"Outside","in_library":false}]}"""
        val session = client(next, next)
        val home = HomeLayout.restore(shelves = listOf(HomeShelf.PopularMonth, HomeShelf.Rated))
            .renamed(HomeShelf.PopularMonth, "Family albums").renamed(HomeShelf.Rated, "Keepers")
        val roots = QuickMusic.shortcuts(home)
        val order = DiscoverLayout.restore("popular_month").renamed(DiscoverBlock.PopularMonth, "Classics")
        val board = QuickMusic.Discover.load(session, home, discover = order).first().folder!!
        val chart = board.load(session, home, includeSamples = true).single()
        assertEquals("Keepers", roots[1].folder!!.title)
        for ((entry, expected) in listOf(roots.first() to "Family albums", chart to "Classics")) {
            val folder = entry.folder!!
            assertEquals(expected, entry.title)
            assertEquals(expected, folder.title)
            val rows = folder.load(session, home)
            val page = QuickHistory().open(folder, rows)
            assertEquals(expected, page.current.title)
            assertEquals("More", rows.single().title)
            assertEquals(expected, rows.single().folder!!.title)
        }
        assertEquals(2, calls.size)
        assertEquals(HomeShelf.Rated.title, QuickMusic.Shelf(HomeShelf.Rated).title)
    }

    @Test fun periodChartsKeepSeparateHomeAndDiscoverRangesAndPageBeyondCatalogOnlyResults() = runBlocking {
        val skip = """{"offset":0,"limit":24,"has_more":true,"items":[{"title":"Outside","in_library":false}]}"""
        val held = """{"items":[{"title":"Inside","in_library":true,"local_id":"a"}]}"""
        val session = client(skip, held, held)
        val shelf = HomeShelf.PopularMonth
        val home = HomeLayout.restore(shelves = listOf(shelf))
        val styles = mapOf(shelf.key to ShelfDisplay(false, period = ChartPeriod.Year))
        val year = QuickMusic.shortcuts(home, displays = styles).first()
        assertEquals("Popular albums · This year", year.title)
        val more = year.folder!!.load(session, home).single()
        assertEquals("More", more.title)
        assertEquals("Inside", more.folder!!.load(session, home).single().title)
        assertEquals("24", calls.last().url.queryParameter("offset"))
        assertTrue(calls.all { it.url.queryParameter("range") == "this_year" })
        val order = DiscoverLayout.restore("popular_month").style(DiscoverBlock.PopularMonth, ShelfDisplay(true, period = ChartPeriod.All))
        val board = QuickMusic.Discover.load(session, home, discover = order).first().folder!!
        val all = board.load(session, home).single()
        assertEquals(2, calls.size)
        assertEquals("Popular albums · All time", all.title)
        assertEquals("Inside", all.folder!!.load(session, home).single().title)
        assertEquals("all_time", calls.last().url.queryParameter("range"))
        assertTrue(calls.all { it.method == "GET" })
    }

    @Test fun carHomeIsBoundedAndHasNoRecursiveLibraryOrExtraFallbacks() = runBlocking {
        val session = client()
        val saved = (1..48).map { FilteredSection(name = "Set " + it, home = SectionSlot()) }
        val home = HomeLayout.restore(recent = false, shelves = listOf(HomeShelf.Requests))
        val roots = QuickMusic.shortcuts(home, saved)
        assertEquals(41, roots.size)
        assertEquals("Set 41", roots.last().folder!!.load(session, home).first().title)
        val library = QuickMusic.Library.load(session, home, filters = saved)
        val first = library.first { it.title == "Home" }.folder!!.load(session, home)
        val last = first.last().folder!!.load(session, home)
        assertEquals(saved.map { it.name }, (first.dropLast(1) + last).map { it.title })
        assertTrue(QuickMusic.Library.load(session, home).none { it.title == "Home" })
        assertTrue(calls.isEmpty())
    }

    @Test fun weeklyBatchUsesExactMatchesAndKeepsRepeatsAcrossRemotePages() = runBlocking {
        val song = """{"title":"Song &","artist_name":"Band","recording_mbid":"514914c2-19cb-4909-930b-c271b6d672af"}"""
        val other = song.replace("Song &", "Second").replace("514914c2", "614914c2")
        val session = client(chartDoc.replace("""{"title":"Unidentified"}""", "$other,$song"),
            matchDoc, matchDoc.replace("514914c2", "614914c2").replace("\"track\"", "\"another\""))
        val board = QuickMusic.Discover.load(session, layout, discover = DiscoverLayout.restore("weekly_exploration")).first().folder!!
        val rows = board.load(session, layout).first().folder!!.load(session, layout)
        assertEquals("Find library songs", rows.first().title)
        assertEquals(1, calls.size)
        val folder = rows.first().folder!!
        val results = folder.load(session, layout, limit = 2)
        assertEquals(listOf("track", "another", "track"), folder.completeTracks(results).map { it.id })
        assertEquals(3, calls.size)
        assertTrue(calls.all { it.method == "GET" })
    }

    @Test fun myDiscoverFollowsSectionOrderResolvesOnlyTheSelectionAndKeepsTheChart() = runBlocking {
        val session = client(chartDoc, matchDoc, matchDoc)
        val order = DiscoverLayout.restore("weekly_exploration,top_picks,from_your_shelves")
        val board = QuickMusic.Discover.load(session, layout, discover = order).first().folder!!
        assertTrue(calls.isEmpty())
        val sections = board.load(session, layout)
        assertEquals(listOf("Weekly exploration", "Top picks for you"), sections.map { it.title })
        val weekly = sections.first().folder!!.load(session, layout).single().folder!!
        val chart = sections.last().folder!!
        val entries = chart.load(session, layout)
        assertEquals(listOf("One", "Two"), entries.map { it.title })
        assertTrue(chart.completeTracks(entries).isEmpty())
        assertEquals(1, calls.size)
        assertEquals("track", entries.first().folder!!.load(session, layout).single().selection!!.song.id)
        assertEquals("album", calls.last().url.queryParameter("album_id"))
        assertEquals("track", weekly.load(session, layout).single().selection!!.song.id)
        assertEquals("Song &", calls.last().url.queryParameter("q"))
        assertEquals(3, calls.size)
        assertTrue(calls.all { it.method == "GET" })
    }

    @Test fun shortcutsPreserveSavedFiltersAcrossHiddenSectionsAndUseLibraryMatchesInMixedCharts() = runBlocking {
        val home = HomeLayout.restore(recent = false, shelves = listOf(HomeShelf.SavedMixes, HomeShelf.TopPicks, HomeShelf.Popular))
        val filter = FilteredSection(name = "My songs", query = "Song &", favoritesOnly = true, home = SectionSlot(1))
        val artists = FilteredSection(name = "Guests", kind = SectionKind.Artists, scope = ArtistScope.Contributors, home = SectionSlot(99))
        val roots = QuickMusic.shortcuts(home, listOf(filter, artists, FilteredSection(name = "Library only")))
        assertEquals(listOf("My songs", "Top picks for you", "Popular albums", "Guests"), roots.take(4).map { it.title })
        assertFalse(roots.any { it.title in listOf("Library only", "Recently added tracks") })
        val session = client(matchDoc, chartDoc, chartDoc.replace("top_picks", "popular_albums"), """{"items":[]}""")
        assertEquals("track", roots.first().folder!!.load(session, home).single().selection!!.song.id)
        assertEquals("Song &", calls.last().url.queryParameter("q"))
        for (index in 1..2) assertEquals(listOf("One", "Two"), roots[index].folder!!.load(session, home).map { it.title })
        assertTrue(calls.last().url.encodedPath.endsWith("/home"))
        roots[3].folder!!.load(session, home)
        assertEquals("contributors", calls.last().url.queryParameter("scope"))
    }

    private val eventsDoc = """{"sections":[{"key":"recently_played","content":{"shape":"shelf","shelf":{"source":"local","type":"tracks","items":[{"kind":"track","title":"Song &","artist_name":"Band","album_name":"First","musicbrainz_id":"514914c2-19cb-4909-930b-c271b6d672af"},{"kind":"track","title":"Unknown"},{"kind":"track","title":"Second","album_name":"Direct","local_album_id":"album"}]}}}]}"""
    private val matchDoc = """{"items":[{"id":"track","title":"Song &","artist_name":"Band","album_id":"album","album_title":"First","recording_mbid":"514914c2-19cb-4909-930b-c271b6d672af"}]}"""
    private val ownDoc = """{"sections":[{"key":"from_your_shelves","content":{"shape":"own_shelves","own_shelves":{"played_a_lot":[{"album":{"local_id":"a","title":"Frequent"}}],"never_played":[{"album":{"local_id":"b","title":"Unheard"}}]}}}]}"""

    @Test fun untaggedRecentPlayRequiresOneExactLocalSongAcrossPages() = runBlocking {
        val home = HomeLayout.restore(shelves = listOf(HomeShelf.Listens))
        val doc = """{"sections":[{"key":"recently_played","content":{"shape":"shelf","shelf":{"source":"local","type":"tracks","items":[
            {"kind":"track","title":"River 01","artist_name":"Studio Lab","album_name":"Night Drive"},
            {"kind":"track","title":"River 01","artist_name":"Studio Lab","album_name":"Night Drive","musicbrainz_id":"invalid"},
            {"kind":"track","title":"River 01","artist_name":"Studio Lab"}
        ]}}}]}"""
        val hit = """{"id":"a","title":"River 01","artist_name":"Studio Lab","album_id":"album","album_title":"Night Drive"}"""
        val first = """{"items":[$hit],"next":"more"}"""
        val other = hit.replace("\"a\"", "\"b\"")
        val api = client("""{"sections":[]}""", """{"pages":{"home":[]}}""", doc, first, """{"items":[$other]}""", first,
            """{"items":[${other.replace("Studio Lab","Other")}]}""",
            """{"items":[${hit.replace("Night Drive","Remixes")},${other.replace("River 01","River 02")}]}""")
        val empty = requireNotNull(api.librarySection(LibraryBlock.Played).note)
        assertEquals(InterfaceLabel.HistoryNoRecent, empty)
        assertEquals("最近再生した曲はありません。", AppLanguage.ja[empty])
        val row = QuickMusic.shortcuts(home).first().folder!!.load(api, home).single()
        assertEquals("River 01", row.title)
        assertEquals(3, calls.size)
        val replay = requireNotNull(row.folder)
        assertTrue(replay.load(api, home).isEmpty())
        assertEquals("a", replay.load(api, home).single().selection!!.song.id)
        assertTrue(replay.load(api, home).isEmpty())
        assertEquals(8, calls.size)
    }

    @Test fun historyResolvesOnDemandAndNeverChoosesAnAmbiguousFile() = runBlocking {
        val duplicate = matchDoc.replace("]}", "," + matchDoc.substringAfter("[").replace("\"track\"", "\"other\""))
        val session = client(eventsDoc, matchDoc, duplicate, eventsDoc, matchDoc, matchDoc)
        val home = HomeLayout.restore(shelves = listOf(HomeShelf.Listens, HomeShelf.Played))
        val roots = QuickMusic.shortcuts(home)
        val tracks = roots[0].folder!!.load(session, home)
        assertEquals(listOf("Song &"), tracks.map { it.title })
        assertEquals(1, calls.size)
        val song = tracks.single().folder!!
        assertEquals("track", song.load(session, home).single().selection!!.song.id)
        assertTrue(song.load(session, home).isEmpty())
        val albums = roots[1].folder!!.load(session, home)
        assertEquals(listOf("First", "Direct"), albums.map { it.title })
        assertEquals(4, calls.size)
        val album = albums.first().folder!!.load(session, home)
        assertEquals("album", calls.last().url.queryParameter("album_id"))
        assertEquals("track", album.single().selection!!.song.id)
        assertEquals(6, calls.size)
    }

    @Test fun carAndTvDiscoverReachBothLocalShelves() = runBlocking {
        val session = client(ownDoc, ownDoc)
        val car = QuickMusic.Library.load(session, layout)
        val discover = car.single { it.title == "Discover" }.folder!!
        assertTrue(car.any { it.title == HomeShelf.Listens.title })
        val rows = discover.load(session, layout)
        assertTrue(calls.isEmpty())
        assertEquals("Frequent", rows.single { it.title == "Rediscover" }.folder!!.load(session, layout).single().title)
        val home = HomeLayout.restore(shelves = listOf(HomeShelf.NeverPlayed))
        val shortcut = QuickMusic.shortcuts(home).first().folder!!
        assertEquals("Unheard", shortcut.load(session, home).single().title)
        assertTrue(calls.all { it.method == "GET" })
    }

    @Test fun remoteHomeOrderAndBatchActionsStayWithinTheSelectedList() = runBlocking {
        val album = """{"sections":[{"key":"library_albums","content":{"shape":"shelf","shelf":{
            "items":[{"kind":"album","local_id":"b","title":"Two"}]}}}]}"""
        val tracks = """{"items":[""" + data("s") + "," + data("t") + "]}"
        val session = client(album, tracks, tracks.dropLast(1) + ""","next":"n"}""", tracks)
        val shelves = listOf(HomeShelf.Latest, HomeShelf.LibraryAlbums, HomeShelf.Genres, HomeShelf.Anniversaries,
            HomeShelf.LibraryArtists, HomeShelf.Added)
        val home = HomeLayout.restore(shelves = shelves)
        val roots = QuickMusic.shortcuts(home)
        assertEquals(shelves.map { it.title }, roots.take(shelves.size).map { it.title })
        val folder = roots[1].folder!!.load(session, home).single().folder!!
        assertEquals(listOf("s", "t"), folder.completeTracks(folder.load(session, home)).map { it.id })
        assertEquals("b", calls.last().url.queryParameter("album_id"))
        val search = QuickMusic.Search("Song")
        val first = search.load(session, home)
        assertTrue(search.completeTracks(first).isEmpty())
        val later = first.last().folder!!
        assertTrue(later.completeTracks(later.load(session, home)).isEmpty())
    }

    @Test fun pagedPlaybackAndShuffleKeepQueryButNeverReuseOrderedCursor() = runBlocking {
        fun page(next: String) = """{"items":[""" + data("s") + "," + data("t") + """],"next":"$next"}"""
        val session = client(page("ordered"), page("random"), page("later"), page("more").replace(data("s"), data("u")))
        val search = QuickMusic.Search("Hot + Cold", LibraryBlock.Favorites)
        val rows = search.load(session, layout)
        val first = search.pagedStart(rows)!!
        assertEquals("ordered", first.next?.cursor)
        assertTrue(search.completeTracks(rows).isEmpty())
        val shuffled = first.shuffledStart(session)
        assertTrue(shuffled.next!!.shuffle)
        assertEquals("random", shuffled.next!!.cursor)
        assertNull(calls[1].url.queryParameter("after"))
        shuffled.next!!.load(session)
        for (call in calls.drop(1)) {
            assertEquals("Hot + Cold", call.url.queryParameter("q"))
            assertEquals("true", call.url.queryParameter("favorites"))
            assertEquals("random", call.url.queryParameter("sort"))
        }
        assertEquals("random", calls.last().url.queryParameter("after"))
        val later = rows.last().folder!!
        val more = later.load(session, layout)
        assertNull(later.pagedStart(more))
        assertEquals(listOf("s", "t", "u"), more.first().selection!!.tracks.map { it.id })
        assertEquals(2, more.first().selection!!.index)
        assertEquals("ordered", calls.last().url.queryParameter("after"))
    }

    @Test fun shortcutsRespectOrderAndCarBudget() {
        val rows = QuickMusic.shortcuts(layout)
        assertSame(QuickMusic.Pins, rows[0].folder)
        assertEquals(listOf(HomeShelf.Rated.title, HomeShelf.Mixes.title), rows.drop(1).take(2).map { it.title })
        assertEquals(rows.size, rows.distinctBy { it.title }.size)
        assertEquals(4, QuickMusic.carRoots(0, true).size)
        assertEquals("Downloads", QuickMusic.carRoots(4, true).last().title)
        assertFalse(QuickMusic.carRoots(8, false).any { it.folder is QuickMusic.Files })
    }

    @Test fun carIconsFollowTheRouteEvenWhenTitlesAreReused() = runBlocking {
        val session = client()
        val tabs = CarLayout(tabs = listOf(CarTab.Playlists, CarTab.Pinned, CarTab.Library, CarTab.Discover))
        val roots = QuickMusic.carRoots(4, true, layout = tabs)
        assertEquals(listOf(CarIcon.Playlists, CarIcon.Pinned, CarIcon.Library, CarIcon.Discover),
            roots.map { it.folder?.carIcon })
        assertEquals(CarIcon.Playlists, QuickMusic.Lists.load(session, layout).first().folder?.carIcon)
        assertEquals(CarIcon.Playlists, QuickMusic.Pins.load(session, layout).single().folder?.carIcon)
        assertEquals(CarIcon.Radio, QuickMusic.Shelf(HomeShelf.Stations, "Library").carIcon)
        assertEquals(CarIcon.Artists, QuickMusic.fromPin(Pin(Kind.Artist, "a", "Library")).carIcon)
        val library = QuickMusic.Library.load(session, layout)
        assertTrue(library.any { it.folder?.carIcon == CarIcon.Home })
        assertTrue(library.any { it.folder?.carIcon == CarIcon.Albums })
        assertEquals(CarIcon.Discover, QuickMusic.Discover.load(session, layout).first().folder?.carIcon)
        assertTrue(calls.isEmpty())
    }

    @Test fun carPlaylistsKeepTypedCoverKeysWithoutOpeningThePlaylist() = runBlocking {
        val session = client("""{"playlists":[
            {"id":"list","name":"Music","custom_cover_url":"https://example.invalid/custom?token=ignore"},
            {"id":"two","name":"Second","cover_urls":["https://example.invalid/art","/api/v3/covers/album/a?token=ignore",
                "/api/v3/covers/release-group/g","/api/v3/library/albums/a/artwork"]}]}""")
        val folder = QuickMusic.Lists.load(session, layout).first().folder!!
        val rows = folder.load(session, layout)
        assertEquals(listOf("playlist:list"), rows.first().art.parts)
        assertEquals(listOf("album:a", "group:g"), rows.last().art.parts)
        assertEquals(QuickMusic.Pins.load(session, layout).single().homePin?.key, rows.first().homePin?.key)
        assertFalse(rows.first().folder!!.isDownloadedCollection)
        assertEquals(listOf("/dn/api/v3/playlists"), calls.map { it.url.encodedPath })
    }

    @Test fun pinKeepsPlaylistOccurrencesAcrossHostPages() = runBlocking {
        val session = client("""{"id":"list","tracks":[
            {"source_type":"local","track_source_id":"a"},{"source_type":"local","track_source_id":"b"},
            {"source_type":"local","track_source_id":"a"}]}""")
        val pin = QuickMusic.Pins.load(session, layout).single()
        val page = pin.folder!!.load(session, layout, limit = 2)
        val more = page.last().folder!!.load(session, layout, limit = 2)
        assertEquals(listOf("a", "b", "a"), pin.folder!!.completeTracks(page).map { it.id })
        assertTrue(page.last().folder!!.completeTracks(more).isEmpty())
        val last = more.last().selection!!
        assertEquals(listOf("a", "b", "a"), last.tracks.map { it.id })
        assertEquals(2, last.index)
        assertEquals(1, calls.size)
    }

    @Test fun voiceSearchUsesDownloadedMetadataAndRejectsRemovedSongs() = runBlocking {
        val session = client().apply { offlineOnly = true }
        val saved = DownloadedLibrary(listOf(Track("a", "Song", "Band", "Café", "x"),
            Track("b", "Song", "Band", "Other", "y")), null, FeedbackLedger())
        val match = QuickMusic.voice("cafe BAND").load(session, layout, saved).single().selection!!
        assertEquals("a", match.tracks.single().id)
        assertFalse(match.available(setOf("b")))
        assertTrue(match.available(setOf("a")))
        assertTrue(calls.isEmpty())
    }

    @Test fun localFoldersStayOfflineAndRemovedFilesInvalidateSelections() = runBlocking {
        val session = client()
        val saved = DownloadedLibrary(listOf(Track("a","Song","Band","Album","x")), null, FeedbackLedger())
        val album = QuickMusic.Files(LibraryBlock.Albums).load(session, layout, saved).single()
        assertEquals(listOf("album:x"), album.art.parts)
        assertNull(album.homePin)
        assertEquals(CarIcon.Albums, album.folder?.carIcon)
        assertTrue(album.folder!!.isDownloadedCollection)
        val selection = album.folder!!.load(session, layout, saved).single().selection!!
        assertFalse(selection.available(emptySet()))
        assertTrue(selection.available(setOf("a")))
        assertTrue(calls.isEmpty())
    }

    @Test fun remoteMixPreviewsKeepLibraryOccurrencesAndSkipCarPlayback() = runBlocking {
        val discover = """{"sections":[{"key":"daily_mixes","content":{"shape":"mixes","mixes":[
            {"id":"m","name":"Today","tracks":[{"title":"New","artist_name":"Guest"},
            {"local_track_id":"s","title":"Song"},{"title":"Another","artist_name":"Guest"},
            {"local_track_id":"s","title":"Reprise"}]},
            {"id":"n","name":"All new","tracks":[{"title":"Outside","artist_name":"Guest"}]}
            ]}}]}"""
        val session = client(discover, discover, discover, discover)
        val shelf = QuickMusic.Shelf(HomeShelf.Mixes)
        val lists = shelf.load(session, layout, includeSamples = true)
        assertEquals(listOf("Today", "All new"), lists.map { it.title })
        val folder = lists.first().folder!!
        val mix = folder.load(session, layout, includeSamples = true)
        assertEquals(listOf("New", "Song", "Another", "Reprise"), mix.map { it.title })
        assertEquals(listOf("Guest", "Guest"), mix.mapNotNull { it.sample?.artist })
        assertEquals(listOf(0, 1), mix.mapNotNull { it.selection?.index })
        assertNull(mix.first().homePin)
        assertNull(mix.first().explore)
        assertEquals(listOf("Song", "Reprise"), folder.completeTracks(mix).map { it.title })
        val firstWindow = folder.load(session, layout, limit = 2, includeSamples = true)
        assertEquals(2, folder.completeTracks(firstWindow).size)
        val onlySamples = lists.last().folder!!
        val rows = onlySamples.load(session, layout, includeSamples = true)
        assertEquals("Outside", rows.single().sample!!.title)
        assertTrue(onlySamples.completeTracks(rows).isEmpty())
        val mixedPin = HomeLayout.restore(listOf(lists.first().homePin!!))
        val linked = QuickMusic.Pins.load(session, mixedPin, includeSamples = true).single().folder!!
        val window = linked.load(session, mixedPin, limit = 2, includeSamples = true)
        assertEquals(listOf("Song", "Reprise"), linked.completeTracks(window).map { it.title })
        assertTrue(window.last().folder!!.completeTracks(mix).isEmpty())
        val pinned = HomeLayout.restore(listOf(lists.last().homePin!!))
        val opened = QuickMusic.Pins.load(session, pinned, includeSamples = true).single().folder!!
            .load(session, pinned, includeSamples = true)
        assertEquals("Outside", opened.single().sample!!.title)
        val cars = shelf.load(session, layout)
        assertEquals(listOf("Today"), cars.map { it.title })
        val playable = cars.first().folder!!.load(session, layout)
        assertEquals(listOf(0, 1), playable.map { it.selection!!.index })
    }

    @Test fun stationsCarryTheSeedWhileMixesPlayTheirOwnSongs() = runBlocking {
        val discover = """{"sections":[
            {"key":"radio_sections","content":{"shape":"shelves","shelves":[{"title":"Radio: Rock","radio_seed_type":"genre","radio_seed_id":"Rock","items":[]}]}},
            {"key":"daily_mixes","content":{"shape":"mixes","mixes":[{"id":"m","name":"Today","tracks":[{"local_track_id":"s","title":"Song"}]}]}}]}"""
        val session = client(discover, discover, """{"tracks":[{"in_library":true,"local_file_id":"a"},
            {"in_library":false,"local_file_id":"b"},{"in_library":true,"local_file_id":"c"}]}""")
        val mix = QuickMusic.Shelf(HomeShelf.Mixes).load(session, layout).single().folder!!
        val mixed = mix.load(session, layout).single().selection!!
        assertEquals("s", mixed.song.id)
        assertNull(mixed.station)
        val radio = QuickMusic.Shelf(HomeShelf.Stations).load(session, layout).single().folder!!
        val stationRows = radio.load(session, layout)
        assertTrue(radio.completeTracks(stationRows).isEmpty())
        val chosen = stationRows.last().selection!!
        assertEquals("c", chosen.song.id)
        assertEquals(1, chosen.index)
        assertEquals("Library radio · Rock", chosen.station?.label)
        assertEquals(3, calls.size)
    }

    @Test fun voiceUsesShuffleOnlyForAnEmptyRequest() = runBlocking {
        val session = client("""{"items":[]}""")
        assertEquals(HomeShelf.Shuffle, (QuickMusic.voice(" ") as QuickMusic.Shelf).shelf)
        assertTrue(QuickMusic.voice("no match").load(session, layout).isEmpty())
        assertEquals("no match", calls.single().url.queryParameter("q"))
        assertThrows(IllegalArgumentException::class.java) { QuickMusic.voice("a".repeat(129)) }
        assertThrows(IllegalArgumentException::class.java) { QuickMusic.voice("a\nb") }
        Unit
    }

    @Test fun artworkHistoryReturnsToTheSelectedOccurrenceAndSearchCategory() = runBlocking {
        val response = """{"items":[""" + data("s") + "," + data("t") + "]}"
        val folder = QuickMusic.Search("Song")
        val rows = folder.load(client(response), layout)
        val menu = QuickHistory().beginSearch().editQuery("Song").remember(QuickTarget.Category(LibraryBlock.Tracks))
        val history = menu.open(folder, rows)
        val page = history.current
        for (action in listOf(QuickTarget.Play, QuickTarget.Shuffle, QuickTarget.QueueAll)) {
            assertEquals(action, history.remember(action).current.destination(rows, false))
        }
        val repeated = listOf(rows.first(), rows.first())
        val saved = history.remember(QuickTarget.Row(1, true))
        assertEquals(QuickTarget.Row(1, true), saved.current.destination(repeated, false))
        assertEquals(QuickTarget.Row(1), saved.current.destination(repeated, true))
        assertEquals(QuickTarget.Row(0, true), saved.current.destination(rows.take(1), false))
        val nested = saved.open(folder, emptyList())
        assertEquals(QuickTarget.Back, nested.current.destination(emptyList(), false))
        assertEquals(page.id, nested.back()!!.current.id)
        val returned = saved.back()!!
        assertEquals("Song", returned.current.query)
        assertEquals(QuickTarget.Category(LibraryBlock.Tracks), returned.current.destination(emptyList(), false))
        val root = returned.back()!!
        assertTrue(root.atRoot)
        assertEquals(QuickTarget.Search, root.current.destination(rows, false))
        assertEquals("Song", root.beginSearch().current.query)
        assertEquals("", QuickHistory().beginSearch().current.query)
    }

    @Test fun artworkHistoryKeepsRootAndLimitsMemoryDuringDeepPaging() {
        val first = QuickHistory()
        var history = first
        repeat(25) { history = history.open(QuickMusic.Search("page $it"), emptyList()) }
        repeat(19) { history = history.back()!! }
        assertEquals(first.current.id, history.current.id)
        assertNull(history.back())
    }

    @Test fun tvSearchAllKeepsLibraryBucketsAndQueuesOnlySongs() = runBlocking {
        val session = client("""{"artists":[{"kind":"artist","id":"a","title":"Rivers","in_library":true}],"albums":[{"kind":"album","id":"b","title":"River","in_library":true}],"tracks":[{"kind":"track","id":"1","title":"River road","in_library":true,"track":{"album_id":"b"}},{"kind":"track","id":"2","title":"External","in_library":false,"track":{"album_id":"c"}}]}""")
        val route = QuickMusic.searchAll(" River ")!!
        val rows = route.load(session, layout)
        assertEquals("library", calls.single().url.queryParameter("scope"))
        assertEquals("River", calls.single().url.queryParameter("q"))
        assertEquals(listOf("Rivers", "River", "River road"), rows.map { it.title })
        assertTrue(rows.take(2).all { it.folder != null && it.folder?.searchHint == null })
        assertEquals(listOf("1"), rows.last().selection!!.tracks.map { it.id })
        assertEquals(Destination.All, route.searchHint!!.destination)
        assertNull(QuickMusic.searchAll("   "))
        assertNull(QuickMusic.searchAll("X")!!.searchHint)
    }

    @Test fun tvRecentSearchRetainsContributorScopeAndRestoresFocusByKey() = runBlocking {
        val session = client("""{"items":[{"id":"artist","name":"Rivers"}]}""")
        val hint = SearchHint.create("Rivers", Destination.Artists, ArtistScope.Contributors)!!
        val route = QuickMusic.repeatSearch(hint)!!
        val page = QuickHistory().beginSearch().editQuery("riv").remember(QuickTarget.Recent(hint.key))
        val rows = route.load(session, layout)
        assertEquals("contributors", calls.single().url.queryParameter("scope"))
        assertEquals(hint.key, route.searchHint!!.key)
        val history = RecentSearches().adding(hint).adding(SearchHint.create("riv".repeat(50), Destination.All)!!)
            .adding(SearchHint.create("River", Destination.Tracks)!!).adding(SearchHint.create("Other", Destination.All)!!)
        val returned = page.open(route, rows).back()!!.current
        val recent = returned.recent(history)
        assertEquals(listOf("River", "Rivers"), recent.map { it.term })
        assertEquals(QuickTarget.Recent(hint.key), returned.destination(emptyList(), false, recent))
        assertEquals(QuickTarget.Query, returned.destination(emptyList(), false))
        assertEquals("riv", returned.query)
    }

    @Test fun remoteSearchSanitizesBeforeOpeningResults() {
        assertNull(QuickMusic.searchTerm("   "))
        assertNull(QuickMusic.searchTerm("a\nb"))
        assertNull(QuickMusic.searchTerm("🌻".repeat(65)))
        assertEquals("A + B", QuickMusic.searchTerm("  A + B "))
    }

    @Test fun remoteSearchKeepsTheTermOnTheListButOpensAWholeAlbum() = runBlocking {
        val session = client(
            """{"items":[{"id":"a","title":"Mix","artist_name":"Band"}],"next":"n+1"}""",
            """{"items":[{"id":"b","title":"Mix 2","artist_name":"Band"}]}""",
            """{"items":[{"id":"song","title":"Entire album","artist_name":"Band","album_title":"Mix 2","album_id":"b"}]}""",
            """{"items":[{"id":"artist","name":"Mix Band"}]}""",
            """{"items":[{"name":"Remix"},{"name":"Ambient"}]}""",
            """{"playlists":[{"name":"My Mix","id":"p"},{"name":"Hidden Mix","id":"x","is_redacted":true}]}""",
            """{"items":[]}""")
        suspend fun search(block: LibraryBlock) = QuickMusic.Search(" mix ", block).load(session, layout)
        val first = search(LibraryBlock.Albums)
        val more = first.last().folder!!.load(session, layout)
        val song = more.single().folder!!.load(session, layout).single().selection!!.song
        assertEquals("Entire album", song.title)
        assertEquals("n+1", calls[1].url.queryParameter("after"))
        assertEquals("mix", calls[1].url.queryParameter("q"))
        assertEquals("b", calls[2].url.queryParameter("album_id"))
        assertNull(calls[2].url.queryParameter("q"))
        assertEquals("Mix Band", search(LibraryBlock.Artists).single().title)
        assertEquals("all", calls.last().url.queryParameter("scope"))
        assertEquals("Remix", search(LibraryBlock.Genres).single().title)
        assertEquals("My Mix", search(LibraryBlock.Playlists).single().title)
        assertTrue(search(LibraryBlock.Favorites).isEmpty())
        assertEquals("true", calls.last().url.queryParameter("favorites"))
        assertTrue(runCatching { search(LibraryBlock.Added) }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(7, calls.size)
    }

    @Test fun libraryPagingPreservesAlbumOrderAndSkipsRepeatedSongs() = runBlocking {
        val session = client("""{"items":[${data("a")}],"next":"n1"}""",
            """{"items":[${data("a")}],"next":"n2"}""",
            """{"items":[${data("a")},${data("b")},${data("b")}],"next":"n3"}""")
        val source = BrowseSource(Destination.Library, detail = Pin(Kind.Album, "record01", "Record"))
        val page = source.load(session, layout)
        val more = source.load(session, layout, page.next, visibleTracks = page.page!!.tracks)
        assertEquals(listOf("a", "b"), page.append(more).page!!.tracks.map { it.id })
        assertEquals("n3", more.next)
        assertEquals(listOf(null, "n1", "n2"), calls.map { it.url.queryParameter("after") })
        assertTrue(calls.all { it.url.queryParameter("album_id") == "record01" && it.url.queryParameter("sort") == "album" })
    }

    @Test fun explicitCatalogSearchGroupsPreviewsAndReplacesPartialResults() = runBlocking {
        val session = client("""{"artist_status":"ok","album_status":"partial","artists":[{"kind":"artist","musicbrainz_id":"11111111-1111-4111-8111-111111111111","title":"River","disambiguation":"Tokyo duo","in_library":true,"id":"band01"}],"albums":[{"kind":"album","artist":"River","title":"On tour","type_info":"EP","year":2024,"in_library":false}],"tracks":[{"kind":"track","artist":"River","title":"Local","in_library":true},{"kind":"track","title":"New song","artist":"River","in_library":false,"requested":true}]}""",
            """{"artists":[],"albums":[],"tracks":[]}""")
        val route = QuickMusic.catalog("  R+B  ")!!
        assertNull(route.searchHint)
        assertNull(QuickMusic.catalog("  "))
        assertNull(QuickMusic.catalog("https://example.invalid/song"))
        assertTrue(route.load(session, layout).isEmpty())
        assertTrue(calls.isEmpty())
        val rows = route.load(session, layout, includeSamples = true)
        assertEquals(listOf("Artists", "Albums", "Tracks", "Browse by category", "Refresh results"), rows.map { it.title })
        assertEquals("all", calls.single().url.queryParameter("scope"))
        assertEquals("R+B", calls.single().url.queryParameter("q"))
        val artists = rows.first().folder!!.load(session, layout, includeSamples = true)
        assertEquals("Tokyo duo · In library", artists.single().detail)
        val artist = artists.single().folder!!.load(session, layout, includeSamples = true)
        assertEquals("band01", artist.first().homePin!!.id)
        val samples = rows.first { it.title == "Tracks" }.folder!!.load(session, layout, includeSamples = true)
        assertEquals("New song", samples.single().sample!!.title)
        assertNull(samples.single().selection)
        assertTrue(route.completeTracks(samples).isEmpty())
        assertEquals(1, calls.size)
        val history = QuickHistory().beginSearch().editQuery("R+B").remember(QuickTarget.Catalog).open(route, rows)
        val choices = rows.first { it.title == "Browse by category" }.folder!!.load(session, layout, includeSamples = true)
        assertEquals(listOf("All artists", "All albums", "All tracks"), choices.map { it.title })
        assertEquals(1, calls.size)
        val refresh = rows.last().folder!!
        val empty = refresh.load(session, layout, includeSamples = true)
        assertTrue(empty.isEmpty())
        val page = history.open(refresh, empty).back()!!.current
        assertEquals(QuickTarget.Catalog, page.destination(emptyList(), false))
        assertEquals("R+B", page.query)
        assertTrue(calls.all { it.method == "GET" })
    }

    @Test fun tvCatalogPagesReplaceLocalWindowsAndKeepPreviewRowsOutOfPlayback() = runBlocking {
        val local = """{"kind":"track","in_library":true,"id":"song01","title":"Live","artist":"River","track":{"album_id":"album01","album_title":"Disc","duration_seconds":162}}"""
        val sample = """{"kind":"track","in_library":false,"title":"Unreleased","artist":"River"}"""
        val hits = (List(23) { local } + sample).joinToString(",")
        val first = """{"bucket":"tracks","offset":0,"limit":24,"results":[$hits]}"""
        val last = """{"bucket":"tracks","offset":24,"limit":24,"results":[]}"""
        val session = client("""{"artists":[],"albums":[],"tracks":[$local]}""", first, last, first)
        val route = QuickMusic.catalog("River")!!
        val summary = route.load(session, layout, includeSamples = true)
        var history = QuickHistory().beginSearch().editQuery("River").remember(QuickTarget.Catalog).open(route, summary)
        assertEquals("All tracks", summary.single().title)
        val category = summary.single().folder!!
        assertTrue(category.load(session, layout).isEmpty())
        assertEquals(1, calls.size)
        val page = category.load(session, layout, limit = 2, includeSamples = true)
        history = history.open(category, page)
        assertEquals(listOf("song01"), page.first().selection!!.tracks.map { it.id })
        val more = page.last().folder!!
        val extra = more.load(session, layout, includeSamples = true)
        history = history.open(more, extra)
        assertEquals("Unreleased", extra.first().sample!!.title)
        assertNull(extra.first().selection)
        val next = extra.last().folder!!
        assertNull(next.searchHint)
        val end = next.load(session, layout, includeSamples = true)
        history = history.open(next, end)
        assertEquals("Tracks · Page 2", history.current.title)
        assertEquals("Previous page", end.single().title)
        val previous = end.single().folder!!
        val again = previous.load(session, layout, includeSamples = true)
        history = history.open(previous, again)
        assertEquals(listOf("Live", "Unreleased", "Next page"), again.map { it.title })
        val back = history.back()!!
        assertEquals("All tracks", back.current.rows.single().title)
        assertEquals(QuickTarget.Catalog, back.back()!!.current.destination(emptyList(), false))
        assertEquals(listOf("0", "24", "0"), calls.drop(1).map { it.url.queryParameter("offset") })
    }

    @Test fun tvSongLinkOnlySendsCanonicalIDAndKeepsPreviewsOutOfQueue() = runBlocking {
        val session = client("""{"link":"read","tracks":[{"kind":"track","in_library":true,"id":"track01","title":"Here","artist":"Band","track":{"album_id":"album01","album_title":"Disc","duration_seconds":162}},{"kind":"track","in_library":false,"title":"Missing","artist":"Band"}]}""", """{"link":"no_match"}""")
        val input = "Private https://music.apple.com/JP/album/a/201?i=407&share=" + "x".repeat(140)
        val route = QuickMusic.catalog(input)!!
        assertNull(QuickMusic.searchAll(input))
        assertNull(route.searchHint)
        val history = QuickHistory().beginSearch().editQuery(input)
        assertEquals("https://music.apple.com/jp/song/407", history.current.query)
        val rows = route.load(session, layout, includeSamples = true)
        assertEquals(listOf("track01"), rows.first().selection!!.tracks.map { it.id })
        assertEquals("Missing", rows.last().sample!!.title)
        assertNull(rows.last().selection)
        assertEquals("https://music.apple.com/jp/song/407", calls.single().url.queryParameter("q"))
        assertEquals("tracks", calls.single().url.queryParameter("buckets"))
        val search = history.remember(QuickTarget.Catalog).open(route, rows).back()!!
        assertEquals(QuickTarget.Catalog, search.current.destination(emptyList(), false))
        assertEquals("", search.back()!!.beginSearch().current.query)
        val failure = runCatching { route.load(session, layout, includeSamples = true) }.exceptionOrNull()
        assertTrue(failure is QuickMenuNotice && failure.text.contains("No matching"))
    }

    @Test fun followedArtistKeepsLocalLibraryAccessAndCarSkipsCatalogOnlyShelves() = runBlocking {
        val data = """{"artists":[{"name":"Local","artist_mbid":"11111111-1111-4111-8111-111111111111",
            "in_library":true,"local_id":"band01"},{"name":"Remote","artist_mbid":"22222222-2222-4222-8222-222222222222"}]}"""
        val session = client(data, data)
        val home = HomeLayout.restore(recent = false, shelves = listOf(HomeShelf.Following, HomeShelf.Loved, HomeShelf.Concerts))
        val following = QuickMusic.shortcuts(home).first().folder!!
        val artists = following.load(session, home, includeSamples = true)
        assertEquals(listOf("Local", "Remote"), artists.map { it.title })
        val local = artists.first().folder!!.load(session, home, includeSamples = true).first()
        assertEquals("In your library", local.title)
        assertEquals("band01", local.homePin!!.id)
        val library = QuickMusic.Library.load(session, home)
        val carHome = library.first { it.title == "Home" }.folder!!.load(session, home)
        val car = carHome.single().folder!!.load(session, home)
        assertEquals("band01", car.single().homePin!!.id)
        assertEquals(listOf("/dn/api/v3/following/artists", "/dn/api/v3/following/artists"), calls.map { it.url.encodedPath })
    }

    @Test fun tvDiscoverChoicesFollowBothLayoutsWithoutFetchingOrEnteringTheCarMenu() = runBlocking {
        val session = client()
        val home = HomeLayout.restore(recent = false, shelves = listOf(HomeShelf.Told))
        assertTrue(QuickMusic.shortcuts(home).first().folder!!.screen == QuickMusic.Screen.Choices)
        assertFalse(QuickMusic.Library.load(session, home).any { it.title == "Home" })
        val order = DiscoverLayout.restore("told").renamed(DiscoverBlock.Told, "Feedback")
        val board = QuickMusic.Discover.load(session, home, discover = order).first().folder!!
        assertTrue(board.load(session, home).isEmpty())
        val row = board.load(session, home, includeSamples = true).single()
        assertEquals("Feedback", row.title)
        assertTrue(row.folder!!.screen == QuickMusic.Screen.Choices)
        assertNull(row.selection)
        assertNull(row.homePin)
        assertTrue(calls.isEmpty())
    }

    @Test fun tvDiscoverFailureLeavesShortcutsAndRetryReplacesLocalWindows() = runBlocking {
        val order = DiscoverLayout.restore("year,requests,weekly_settings,top_picks")
        val session = client("invalid", """{"refreshing":true,"sections":[]}""", chartDoc)
        val menu = QuickMusic.Discover.load(session, layout, discover = order)
        val board = menu.first().folder!!
        var history = QuickHistory().open(QuickMusic.Discover, menu)
        val rows = board.load(session, layout, includeSamples = true, limit = 3)
        assertEquals(listOf("Your Year", "Requests", "More"), rows.map { it.title })
        val more = rows.last().folder!!
        val next = more.load(session, layout, includeSamples = true)
        assertEquals(listOf("Weekly settings", "Retry recommendations"), next.map { it.title })
        history = history.open(board, rows).open(more, next)
        val retry = next.last().folder!!
        val updating = retry.load(session, layout, includeSamples = true)
        assertEquals("Updating recommendations…", updating.last().detail)
        history = history.open(retry, updating)
        val check = updating.last().folder!!
        val ready = check.load(session, layout, includeSamples = true)
        assertEquals(listOf("Your Year", "Requests", "Weekly settings", "Top picks for you"), ready.map { it.title })
        assertEquals("Discover", history.open(check, ready).back()!!.current.title)
        assertEquals(3, calls.size)
        assertTrue(calls.all { it.method == "GET" && it.url.encodedPath == "/dn/api/v3/discover" })
    }

    @Test fun discoverNeverConcealsExpiredSignInOrCancellation() = runBlocking {
        val order = DiscoverLayout.restore("requests,top_picks")
        for (failure in listOf(SessionExpired(), kotlinx.coroutines.CancellationException())) {
            val session = DroppedNeedle("https://example.test/dn", "client", { _, _ -> throw failure }, { 0L }, {}).Session("token", "TV")
            val board = QuickMusic.Discover.load(session, layout, discover = order).first().folder!!
            val result = runCatching { board.load(session, layout, includeSamples = true) }
            assertSame(failure, result.exceptionOrNull())
        }
    }

    @Test fun tvAccountPanelsKeepFilterOrderAndLabelsAndStayOutOfCars() = runBlocking {
        val session = client()
        val home = HomeLayout.restore(recent = false, shelves = listOf(HomeShelf.Requests))
        val filter = FilteredSection(name = "My songs", home = SectionSlot(1))
        val roots = QuickMusic.shortcuts(home, listOf(filter))
        assertEquals(QuickMusic.Screen.Requests, roots.first().folder!!.screen)
        assertEquals("My songs", roots[1].title)
        val order = DiscoverLayout.restore("weekly_settings,requests,year").renamed(DiscoverBlock.Year, "Recap")
        val board = QuickMusic.Discover.load(session, home, discover = order).first().folder!!
        assertTrue(board.load(session, home).isEmpty())
        val rows = board.load(session, home, includeSamples = true)
        assertEquals(listOf("Weekly settings", "Requests", "Recap"), rows.map { it.title })
        assertEquals(listOf(QuickMusic.Screen.WeeklySettings, QuickMusic.Screen.Requests, QuickMusic.Screen.Year),
            rows.map { it.folder!!.screen })
        assertTrue(rows.all { it.selection == null && it.homePin == null })
        assertTrue(calls.isEmpty())
    }

    @Test fun homeShortcutFocusSurvivesFirstPinAndLastUnpin() {
        val home = HomeLayout.restore(recent = false, shelves = listOf(HomeShelf.Groups, HomeShelf.Loved))
        val pin = Pin(Kind.Radio, "artist:11111111-1111-4111-8111-111111111111", "Band")
        val song = QuickMusic.fromSong(Track("song", "Playing", "Band", "", ""))
        val before = listOf(song) + QuickMusic.shortcuts(home)
        val after = listOf(song) + QuickMusic.shortcuts(home.toggle(pin))
        assertEquals("Listening groups", before[1].title)
        assertEquals("Pinned to Home", after[1].title)
        fun back(rows: List<QuickRow>, index: Int) = QuickHistory().rememberRow(index, rows)
            .open(rows[index].folder!!, emptyList()).back()!!.current
        assertEquals(QuickTarget.Row(2), back(before, 1).destination(after, false))
        assertEquals(QuickTarget.Row(1), back(after, 2).destination(before, false))
        assertEquals(QuickTarget.Row(0), back(before, 0).destination(after, false))
        assertEquals(QuickTarget.Row(1), back(after, 1).destination(before, false))
    }

    @Test fun listeningGroupsResolveArtistIdentityOnlyWhenOpened() = runBlocking {
        val first = "11111111-1111-4111-8111-111111111111"
        val second = "22222222-2222-4222-8222-222222222222"
        val session = client("""{"updating":false,"groups":[
            {"anchor_name":"Missing","share":0.25,"artists":[]},
            {"anchor_name":"Soul","share":0.75,"artists":[
                {"artist_mbid":"$first","name":"Band","plays":1},
                {"artist_mbid":"$second","name":"Band","plays":5,"imported_listens":3},
                {"artist_mbid":"$second","name":"Duplicate"},{"artist_mbid":"invalid","name":"Bad"}]}]}""",
            """{"updating":true,"groups":[]}""", """{"updating":false,"groups":[]}""")
        val home = HomeLayout.restore(recent = false, shelves = listOf(HomeShelf.Taste, HomeShelf.Groups))
        val roots = QuickMusic.shortcuts(home)
        assertEquals(listOf("Your taste", "Listening groups"), roots.take(2).map { it.title })
        assertFalse(QuickMusic.Library.load(session, home).any { it.title == "Home" })
        val order = DiscoverLayout.restore("taste,taste_groups").renamed(DiscoverBlock.Groups, "Scenes")
        val board = QuickMusic.Discover.load(session, home, discover = order).first().folder!!
        assertTrue(board.load(session, home).isEmpty())
        val options = board.load(session, home, includeSamples = true)
        assertEquals(listOf("Your taste", "Scenes"), options.map { it.title })
        assertEquals("Scenes", options.last().folder!!.title)
        val taste = options.first().folder!!.load(session, home, includeSamples = true)
        assertEquals(listOf("Listening groups", "Artists you love", "What you told Discover"), taste.map { it.title })
        assertTrue(taste.last().folder!!.screen == QuickMusic.Screen.Choices)
        assertTrue(calls.isEmpty())
        val group = options.last().folder!!.load(session, home, includeSamples = true).single()
        assertEquals("Soul", group.title)
        assertEquals("75% of picks", group.detail)
        val members = group.folder!!.load(session, home, includeSamples = true)
        assertEquals(listOf("1 play", "5 plays · 3 imported"), members.map { it.detail })
        assertTrue(members.all { it.selection == null && it.homePin == null })
        val actions = members.last().folder!!.load(session, home, includeSamples = true)
        assertEquals("artist:$second", actions.first().homePin!!.id)
        assertTrue(actions.any { it.title == "Top songs" })
        assertEquals(1, calls.size)
        val notice = runCatching { taste.first().folder!!.load(session, home, includeSamples = true) }.exceptionOrNull()
        assertTrue(notice is QuickMenuNotice && notice.text.contains("updating"))
        assertTrue(roots[1].folder!!.load(session, home, includeSamples = true).isEmpty())
        assertTrue(calls.all { it.method == "GET" && it.url.encodedPath == "/dn/api/v3/discover/taste" })
    }

    @Test fun lovedArtistChartKeepsPreviewsOutOfPlayback() = runBlocking {
        val artist = "11111111-1111-4111-8111-111111111111"
        val group = "22222222-2222-4222-8222-222222222222"
        val session = client(
            """{"limit":10,"items":[{"artist_mbid":"$artist","artist_name":"Band","stated_at":1}]}""",
            """{"songs":[{"title":"One","release_group_mbid":"$group","track_number":1},
                {"title":"Clip","release_group_mbid":"$group","track_number":2},
                {"title":"Two","release_group_mbid":"$group","track_number":3}]}""",
            """{"items":[{"source":"local","release_group_mbid":"$group","track_number":3,"track_source_id":"b"},
                {"source":"remote","release_group_mbid":"$group","track_number":2,"track_source_id":"bad"},
                {"source":"local","release_group_mbid":"$group","track_number":1,"track_source_id":"a"}]}""",
            """{"albums":[],"needs_account":["listenbrainz"]}""")
        val home = HomeLayout.restore(shelves = listOf(HomeShelf.Loved))
        val artists = QuickMusic.shortcuts(home).first().folder!!.load(session, home, includeSamples = true)
        assertEquals("Band", artists.single().title)
        val actions = artists.single().folder!!.load(session, home, includeSamples = true)
        assertEquals("artist:$artist", actions.first().homePin!!.id)
        assertEquals(1, calls.size)
        val top = actions.first { it.title == "Top songs" }.folder!!
        val rows = top.load(session, home, includeSamples = true)
        assertEquals(listOf("One", "Clip", "Two"), rows.map { it.title })
        assertNull(rows[1].selection)
        assertEquals("Band", rows[1].sample!!.artist)
        assertEquals(1, rows[2].selection!!.index)
        assertEquals(listOf("a", "b"), top.completeTracks(rows).map { it.id })
        assertEquals("/dn/api/v3/artists/$artist/top-songs", calls[1].url.encodedPath)
        val notice = runCatching {
            actions.first { it.title == "Top albums" }.folder!!.load(session, home, includeSamples = true)
        }.exceptionOrNull()
        assertTrue(notice is QuickMenuNotice && notice.text.contains("account"))
    }

    @Test fun concertOpensArtistThenPagesReleasesAndResolvesLibraryAlbum() = runBlocking {
        val artist = "11111111-1111-4111-8111-111111111111"
        val group = "22222222-2222-4222-8222-222222222222"
        val session = client(
            """{"items":[{"artist_mbid":"$artist","artist_name":"Band","event_name":"Live","city":"Tokyo","source":"jambase"}]}""",
            """{"albums":[{"title":"Clip","in_library":false}],"has_more":true,"next_offset":100}""",
            """{"offset":100,"albums":[{"id":"$group","title":"Record","in_library":true}]}""",
            """{"items":[{"album_id":"local","release_group_mbid":"$group"}]}""",
            """{"items":[{"id":"song","title":"Track","artist_name":"Band","album_id":"local","album_title":"Record"}]}""")
        val home = HomeLayout.restore(shelves = listOf(HomeShelf.Concerts))
        val root = QuickMusic.shortcuts(home).first().folder!!
        val events = root.load(session, home, includeSamples = true)
        assertEquals("Live", events.first().title)
        assertEquals("JamBase · Band · Tokyo", events.first().detail)
        val actions = events.first().folder!!.load(session, home, includeSamples = true)
        val albums = actions.first { it.title == "Albums" }.folder!!
        val first = albums.load(session, home, includeSamples = true)
        assertEquals("Clip", first.first().sample!!.title)
        val second = first.last().folder!!.load(session, home, includeSamples = true)
        assertEquals("100", calls.last().url.queryParameter("offset"))
        assertNull(second.first().sample)
        val tracks = second.first().folder!!.load(session, home, includeSamples = true)
        assertEquals("song", tracks.first().selection!!.song.id)
        assertEquals("local", calls.last().url.queryParameter("album_id"))
        assertTrue(calls.all { it.method == "GET" })
    }

    @Test fun moreKeepsEarlierSongsThroughOverlappingSearchPages() = runBlocking {
        val session = client("""{"items":[${data("a")}],"next":"1"}""",
            """{"items":[${data("a")}],"next":"2"}""", """{"items":[${data("b")}],"next":"3"}""",
            """{"items":[${data("a")},${data("c")}]}""")
        val rows = QuickMusic.Search("Band", LibraryBlock.Favorites).load(session, layout)
        val next = rows.last().folder!!.load(session, layout)
        assertEquals(listOf("Song", "More"), next.map { it.title })
        val middle = next.first().selection!!
        assertEquals("3", middle.next!!.cursor)
        assertEquals(1, middle.index)
        val selected = next.last().folder!!.load(session, layout).single().selection!!
        assertEquals(listOf("a", "b", "c"), selected.tracks.map { it.id })
        assertEquals(2, selected.index)
        assertNull(selected.next)
        assertEquals(listOf("a", "b"), middle.tracks.map { it.id })
        assertTrue(calls.all { it.url.queryParameter("favorites") == "true" && it.url.queryParameter("q") == "Band" })
    }

    @Test fun moreStopsAfterFourEmptyHomePagesAndResumes() = runBlocking {
        fun page(cursor: Int) = """{"items":[${data("a")}],"next":"$cursor"}"""
        val session = client(page(1), page(2), page(3), page(4), page(5), """{"items":[${data("b")}]}""")
        val folder = QuickMusic.shortcuts(layout).first { it.title == HomeShelf.Rated.title }.folder!!
        val rows = folder.load(session, layout)
        val paused = rows.last().folder!!.load(session, layout)
        assertEquals("More", paused.single().title)
        assertEquals(5, calls.size)
        val end = paused.single().folder!!.load(session, layout).single().selection!!
        assertEquals(listOf("a", "b"), end.tracks.map { it.id })
        assertEquals(1, end.index)
        assertEquals("5", calls.last().url.queryParameter("after"))
        assertEquals("4", calls.last().url.queryParameter("rating"))
    }

    @Test fun searchAndQueueUseTheSameQueryAndCursor() = runBlocking {
        val one = """{"items":[${data("a")}],"next":"n+1"}"""
        val two = """{"items":[${data("b")}]}"""
        val session = client(one, two, two)
        val page = QuickMusic.Search("  A & B  ").load(session, layout)
        val queue = page.first().selection!!.next!!.load(session)
        val more = page.last().folder!!.load(session, layout)
        assertEquals(queue.tracks.single(), more.single().selection!!.song)
        assertEquals("n+1", calls.last().url.queryParameter("after"))
        assertTrue(calls.all { it.url.queryParameter("q") == "A & B" })
        assertTrue(runCatching { QuickMusic.Search(" ").load(session, layout) }.exceptionOrNull() is IllegalArgumentException)
    }
}
