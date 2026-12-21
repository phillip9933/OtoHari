package app.otohari.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DiscoveryPreviewTest {
    @Test fun shelfSongUsesPlayablePositionAndPreservesUnseenTail() {
        val first = Track("a", "Again", "Band", "Album", "album")
        val rows = listOf(Pick(first.pin(), "Other"), Pick(first.pin(), "Shelf"),
            Pick(Pin(Kind.Album, "album", "Album"), "Shelf"), Pick(first.pin(), "Shelf"),
            Pick(first.copy(id = "b").pin(), "Shelf"))
        val cursor = Continuation("after", false, false, null)
        val selection = requireNotNull(shelfSong(rows.take(4), 3, rows, cursor))
        assertEquals(listOf("a", "a", "b"), selection.tracks.map { it.id })
        assertEquals(1, selection.index)
        assertSame(cursor, selection.next)
        assertNull(shelfSong(rows, 2, rows, cursor))
        assertNull(shelfSong(rows, 3, rows.drop(2), cursor))
    }

    @Test fun playingRowFollowsRepeatedSongsAcrossAvailabilityFilters() {
        val a = Track("a", "Again", "Band", "Album", "album")
        val b = a.copy(id = "b")
        val songs = listOf(a, b, a)
        val filtered = listOf(a, a)
        assertEquals(2, songs.playingRow(filtered, 1))
        assertEquals(1, filtered.playingRow(songs, 2))
        assertEquals(0, filtered.playingRow(songs, 0))
        assertNull(filtered.playingRow(songs, 1))
        assertNull(songs.playingRow(listOf(a), 0))
        assertNull(songs.playingRow(songs, -1))
    }

    private val calls = mutableListOf<okhttp3.Request>()
    private fun client(vararg data: String) = DroppedNeedle("https://example.test/dn", "client", { call, _ ->
        val json = data[calls.size]
        calls.add(call)
        Reply(if (json == "missing") 404 else 200, json.toByteArray())
    }, { 0L }, {}).Session("token", "TV")

    private val group = "11111111-1111-4111-8111-111111111111"
    private val week = """{"status":"ready","set":{"short_line":"Hello","picks":[
        {"state":"open","reason":{"line":"Near The Harbour"},"album":{"title":"New","artist_name":"Band","musicbrainz_id":"$group","in_library":false,"requested":false}},
        {"state":"arrived","album":{"title":"Owned","artist_name":"Band","in_library":true,"local_id":"local"}}]}}"""

    private val lists = """{"playlists":[{"id":"mix","name":"Quiet","is_owner":true},{"id":"friend","name":"Friends","is_owner":false},
    {"id":"redacted","name":"Secret","is_owner":true,"is_redacted":true},{"id":"bad","name":"Old","is_owner":1},
    {"id":"mix","name":"Duplicate","is_owner":true},{"id":"weekly","name":"Weekly","is_owner":true,"kind":"weekly_mix"}]}"""
    private val suggestions = """{"playlist_id":"mix","suggestions":{"type":"tracks","source":"local","items":[
    {"kind":"track","title":"Song","album_name":"Album","artist_name":"Band","local_album_id":"local","musicbrainz_id":"11111111-1111-4111-8111-111111111111"},
    {"kind":"track","title":"Sample","artist_name":"Band","musicbrainz_id":"22222222-2222-4222-8222-222222222222"}]}}"""

    @Test fun remoteDiscoverFollowsShortcutsAndFetchesOnlySelectedPlaylistAndPeriod() = runBlocking {
        val match = """{"items":[{"id":"track","title":"Song","artist_name":"Band","album_title":"Album","album_id":"local","recording_mbid":"$group"}]}"""
        val account = client(lists, suggestions, match, """{"items":[{"name":"Singer","in_library":true,"local_id":"a"}]}""")
        val home = HomeLayout.restore(recent = false, shelves = listOf(HomeShelf.ForPlaylist, HomeShelf.ByEar))
        assertEquals(listOf("For a playlist", "By ear"), QuickMusic.shortcuts(home).take(2).map { it.title })
        val order = DiscoverLayout.restore("playlist_discovery,charts,sound_bench")
        val page = QuickMusic.Discover.load(account, home, discover = order).first().folder!!.load(account, home)
        assertEquals(listOf("For a playlist", "Charts & following", "By ear"), page.map { it.title })
        assertTrue(calls.isEmpty())
        val seeds = page.first().folder!!.load(account, home)
        assertEquals(listOf("Quiet", "Weekly"), seeds.map { it.title })
        assertEquals(1, calls.size)
        val picks = seeds.first().folder!!.load(account, home)
        assertEquals(listOf("Find library songs", "Song", "Sample"), picks.map { it.title })
        assertEquals("playlist-suggestions", calls.last().url.pathSegments.last())
        assertEquals("track", picks[1].folder!!.load(account, home).single().selection!!.song.id)
        val charts = page[1].folder!!.load(account, home)
        assertEquals(5, charts.size)
        val periods = charts[1].folder!!.load(account, home)
        assertEquals(ChartPeriod.entries.map { it.title }, periods.map { it.title })
        assertEquals(3, calls.size)
        assertEquals("Singer", periods[2].folder!!.load(account, home).single().title)
        assertEquals("this_year", calls.last().url.queryParameter("range"))
    }

    @Test fun byEarRadioUsesChosenMatchAndSessionVotes() = runBlocking {
        val matches = """{"tracks":[{"track_id":"match","title":"Sunrise","artist_name":"Band"},{"track_id":"other","title":"Sunset","artist_name":"Band"}]}"""
        val reply = """{"tracks":[{"in_library":false,"local_file_id":"skip"},{"in_library":1,"local_file_id":"malformed"},{"in_library":true,"local_file_id":"one","track_name":"North","duration_s":12},{"in_library":true,"local_file_id":"one"}]}"""
        val account = client(matches, reply, reply)
        val track = account.soundMatches("seed").last().track
        val station = Station(requireNotNull(track.soundRadio))
        assertTrue(station.isSoundRadio)
        assertFalse(Station(requireNotNull(track.pin().libraryRadio)).isSoundRadio)
        assertFalse(Station(SoundPattern.Trail, track).isSoundRadio)
        val queue = station.next(account, emptyList())
        assertEquals(listOf("one"), queue.map { it.id })
        fun request() = org.json.JSONObject(okio.Buffer().also { calls.last().body!!.writeTo(it) }.readUtf8())
        val body = request()
        assertEquals("library", body.getString("mode"))
        assertEquals("track", body.getString("seed_type"))
        assertEquals("other", body.getString("seed_id"))
        assertTrue(body.getBoolean("sound_only"))
        assertEquals(15, body.getInt("count"))
        val voted = station.voting("one", StationVote.More).voting("one", StationVote.Less)
        assertTrue(voted.isSoundRadio)
        assertTrue(voted.next(account, queue).isEmpty())
        val after = request()
        assertEquals(0, after.getJSONArray("more_like").length())
        assertEquals("one", after.getJSONArray("not_this").getString(0))
    }

    @Test fun remoteByEarKeepsSeedAndQueuesOnlyMatches() = runBlocking {
        val matches = """{"tracks":[{"track_id":"now","title":"Seed"},
          {"track_id":"one","title":"One","artist_name":"Band","closeness":"very_close","shared_tags":["Pop"]},
          {"track_id":"one","title":"Duplicate"},{"track_id":"two","title":" "}]}"""
        val favorites = """{"items":[{"id":"fav","title":"Song","artist_name":"Band","album_title":"A","album_id":"a"}],"next":"n+1"}"""
        val finalPage = """{"items":[{"id":"end","title":"Final song","artist_name":"Band","album_title":"A","album_id":"a"}]}"""
        val account = client(matches, matches, favorites, finalPage, """{"items":[]}""")
        val home = HomeLayout.restore(recent = false, shelves = listOf(HomeShelf.ByEar))
        val song = Track("now", "Seed", "Singer", "", "")
        val options = QuickMusic.shortcuts(home).first().folder!!.load(account, home, playing = song)
        assertTrue(calls.isEmpty())
        val selected = options.first().folder!!
        val rows = selected.load(account, home, playing = song.copy(id = "different"))
        assertTrue(calls.single().url.encodedPath.endsWith("/now/similar"))
        assertEquals(listOf("one", "two"), selected.completeTracks(rows).map { it.id })
        assertEquals("Band · Very close · Pop", rows.first().detail)
        assertEquals("Band · とても近い · Pop", selected.read(account, home, language = AppLanguage.ja).rows.first().detail)
        assertEquals("one", rows.first().homePin?.directTrack?.id)
        assertEquals(1, rows.last().selection!!.index)
        assertEquals("Untitled song", rows.last().title)
        assertNull(rows.last().homePin)
        val seeds = options[1].folder!!.load(account, home)
        assertEquals("true", calls.last().url.queryParameter("favorites"))
        assertNull(seeds.first().selection)
        val last = seeds.last().folder!!.load(account, home)
        assertEquals("n+1", calls.last().url.queryParameter("after"))
        assertEquals("Final song", last.single().title)
        options.last().folder!!.load(account, home)
        assertEquals("date_added", calls.last().url.queryParameter("sort"))
    }

    @Test fun chartPeriodsAreIndependentAndRestoreOlderStyles() = runBlocking {
        val base = "list/2/1/3/normal/show"
        val old = ShelfDisplay.decode(base)!!
        assertEquals(ChartPeriod.Month, old.period)
        assertEquals(base, old.encode())
        for (period in ChartPeriod.entries) {
            val style = old.copy(period = period)
            assertEquals(style, ShelfDisplay.decode(style.encode()))
        }
        assertNull(ShelfDisplay.decode("$base/lifetime"))
        assertTrue(ShelfDisplay.supportsPeriod(HomeShelf.TopMonth.key))
        assertTrue(ShelfDisplay.supportsPeriod(DiscoverBlock.PopularMonth.displayKey))
        assertFalse(ShelfDisplay.supportsPeriod(HomeShelf.Week.key))
        val album = """{"items":[{"title":"One","in_library":true,"local_id":"record","requested":false}]}"""
        val api = client(album, album, album)
        val ranges = mapOf(HomeShelf.TopMonth to ChartPeriod.All, HomeShelf.PopularMonth to ChartPeriod.Year)
        val rows = listOf(HomeShelf.TopMonth, HomeShelf.PopularMonth)
        val result = api.homePicks(rows, periods = ranges)
        assertEquals("Your top albums · All time", result.previews.getValue(HomeShelf.TopMonth).cards.single().guide!!.title)
        api.homeBoard(listOf(HomeShelf.TopMonth), periods = mapOf(HomeShelf.TopMonth to ChartPeriod.Week))
        assertEquals(listOf("all_time", "this_year", "this_week"), calls.map { it.url.queryParameter("range") })
    }

    @Test fun chartPreviewsUseTheSamePeriodAsViewAllAndRespectHeadings() = runBlocking {
        val album = """{"items":[{"title":"One","in_library":true,"local_id":"record","requested":false}]}"""
        val artist = """{"items":[{"name":"Band","musicbrainz_id":"$group","in_library":false,"local_id":"stale"}]}"""
        val session = client(album, artist, album)
        val blocks = DiscoverLayout.restore("popular_month,trending_month,top_month").sections
        val rows = blocks.mapNotNull { it.preview }
        assertEquals(listOf(HomeShelf.PopularMonth, HomeShelf.TrendingMonth, HomeShelf.TopMonth), rows)
        val result = session.homePicks(rows, headings = setOf(HomeShelf.TopMonth))
        assertEquals(rows, result.visible)
        assertEquals(2, calls.size)
        assertTrue(result.previews.getValue(HomeShelf.TopMonth).cards.isEmpty())
        val owned = result.previews.getValue(HomeShelf.PopularMonth).cards.single()
        assertEquals("album:record", owned.tile)
        assertNull(owned.sample)
        val band = result.previews.getValue(HomeShelf.TrendingMonth).cards.single()
        assertEquals("artist:$group", band.tile)
        assertNull(band.guide!!.items.single().local)
        val refreshed = result.replacing(session.homePicks(listOf(HomeShelf.TopMonth)))
        assertEquals("One", refreshed.previews.getValue(HomeShelf.TopMonth).cards.single().title)
        assertEquals(listOf("popular/albums", "trending/artists", "your-top/albums"),
            calls.map { it.url.encodedPath.removePrefix("/dn/api/v3/home/") })
        assertTrue(calls.all { it.url.queryParameter("range") == "this_month" })
    }

    @Test fun playlistChoicesRequireOwnershipAndQueryOnlyTheChosenList() = runBlocking {
        val api = client(lists, suggestions)
        val seeds = api.playlistSeeds()
        assertEquals(listOf("mix", "weekly"), seeds.map { it.id })
        assertEquals("Generated playlists", seeds.last().category)
        assertEquals(1, calls.size)
        val guide = api.suggestionsFor(seeds.first())
        assertEquals(DiscoverBlock.Playlist, guide.block)
        assertEquals("Quiet", guide.title)
        assertTrue(guide.items.first().canPlay)
        assertFalse(guide.items.last().canPlay)
        assertNotNull(guide.items.last().trackPreview)
        val call = calls.last()
        assertEquals("POST", call.method)
        assertEquals("/dn/api/v3/discover/playlist-suggestions", call.url.encodedPath)
        val buffer = okio.Buffer()
        call.body!!.writeTo(buffer)
        val json = org.json.JSONObject(buffer.readUtf8())
        assertEquals(setOf("playlist_id", "count"), json.keys().asSequence().toSet())
        assertEquals("mix", json.getString("playlist_id"))
        assertEquals(15, json.getInt("count"))
    }

    @Test fun suggestionsRejectMismatchedListsAndMissingRoutesWithoutRetry() = runBlocking {
        val api = client(lists, suggestions.replace("mix", "other"), "missing")
        val seed = api.playlistSeeds().first()
        repeat(2) { assertTrue(runCatching { api.suggestionsFor(seed) }.isFailure) }
        assertEquals(3, calls.size)
        assertEquals(listOf(DiscoverBlock.Playlist), DiscoverLayout.restore("playlist_discovery").shortcuts)
        assertFalse(DiscoverBlock.Playlist in DiscoverLayout.restore(null).shortcuts)
    }

    @Test fun shortcutsAndPreviewsAreIndependent() {
        val layout = DiscoverLayout.restore("preview_week,weekly_set,concerts")
        assertEquals(listOf(DiscoverBlock.Week), layout.shortcuts)
        assertEquals(listOf(HomeShelf.Week, HomeShelf.Concerts), layout.rows(emptyList(), emptyList()).map { it.block.preview })
        assertFalse(DiscoverLayout.restore(null).sections.any { it.preview != null })
    }

    @Test fun chartReturnAfterFailedRefreshFollowsReleaseAcrossLibraryArrival() = runBlocking {
        val original = """{"items":[{"title":"Same","musicbrainz_id":"$group"},{"title":"Same","in_library":true,"local_id":"a"}]}"""
        val fresh = """{"items":[{"title":"Same","in_library":true,"local_id":"a"},{"title":"Renamed","musicbrainz_id":"$group","in_library":true,"local_id":"b"}]}"""
        val api = client(original, "missing", fresh)
        val shelf = HomeShelf.PopularMonth
        val first = api.homePicks(listOf(shelf))
        val key = first.previews.getValue(shelf).cards.first().returnKey(0)
        val stale = first.replacing(api.homePicks(listOf(shelf)), keepUnavailable = true)
        assertEquals(listOf(shelf), stale.unavailable)
        assertEquals(0, stale.previews.getValue(shelf).cards.returnIndex(key, 2))
        val retry = stale.replacing(api.homePicks(stale.unavailable), keepUnavailable = true)
        val cards = retry.previews.getValue(shelf).cards
        assertTrue(retry.unavailable.isEmpty())
        assertEquals(1, cards.returnIndex(key, 2))
        assertEquals(0, cards.returnIndex(key, 1))
        assertEquals(0, cards.returnIndex("card:0:", 2))
    }

    @Test fun chartReturnDistinguishesRecordingsWithTheSameCover() = runBlocking {
        val songs = suggestions.replace("\"Sample\"", "\"Song\",\"album_name\":\"Album\",\"local_album_id\":\"local\"")
        val api = client(lists, songs)
        val cards = api.suggestionsFor(api.playlistSeeds().first()).preview(2).cards
        assertEquals("album:local", cards.first().tile)
        assertEquals(cards.first().tile, cards.last().tile)
        assertEquals(1, cards.reversed().returnIndex(cards.first().returnKey(0), 2))
    }

    @Test fun weeklyChecksKeepOtherShelvesAndIgnoreLateCompletions() = runBlocking {
        val pending = """{"status":"being_set_out","set":null}"""
        val api = client(pending, "missing", """{"status":"ready"}""", pending, week, pending)
        val board = api.homeBoard(listOf(HomeShelf.Week, HomeShelf.Later), headings = setOf(HomeShelf.Later))
        val later = board.previews.getValue(HomeShelf.Later)
        val check = requireNotNull(board.previews.getValue(HomeShelf.Week).weeklyRefresh)
        val waits = mutableListOf<Long>()
        val page = requireNotNull(check.settled(api) { waits.add(it) })
        assertEquals(List(4) { 15_000L }, waits)
        val fresh = board.replacingWeek(check, page)
        assertSame(later, fresh.previews[HomeShelf.Later])
        assertNull(fresh.previews.getValue(HomeShelf.Week).weeklyRefresh)
        assertEquals(listOf("New", "Owned"), fresh.previews.getValue(HomeShelf.Week).cards.map { it.title })
        val refreshed = board.replacing(api.homePicks(listOf(HomeShelf.Week)))
        assertSame(refreshed, refreshed.replacingWeek(check, page))
        assertTrue(calls.all { it.method == "GET" && it.url.encodedPath.endsWith("/discover/week") })
    }

    @Test fun weeklyChecksRespectCancellationOfflineAndOneReadBudget() = runBlocking {
        val api = client(*Array(12) { """{"status":"reading_history"}""" })
        val check = WeeklyRefresh()
        val cancelled = runCatching { check.settled(api) { throw kotlinx.coroutines.CancellationException() } }
        assertTrue(cancelled.exceptionOrNull() is kotlinx.coroutines.CancellationException)
        assertNull(check.settled(api) { api.offlineOnly = true })
        assertTrue(calls.isEmpty())
        api.offlineOnly = false
        var waits = 0
        assertNull(check.settled(api) { waits++ })
        assertNull(check.settled(api) { fail("Exhausted checks should not restart") })
        assertEquals(12, waits)
        assertEquals(12, calls.size)
    }

    @Test fun weeklyRemotePositionFollowsIdentityAndClampsToVisibleCards() = runBlocking {
        val cards = client(week).discoveryPreview(HomeShelf.Week).cards
        val owned = cards.last().returnKey(1)
        val suggested = cards.first().returnKey(0)
        val reordered = cards.reversed()
        assertEquals(0, reordered.returnIndex(owned, 2))
        assertEquals(1, reordered.returnIndex(suggested, 2))
        assertEquals(0, reordered.returnIndex(suggested, 1))
        assertEquals(0, cards.take(1).returnIndex(owned, 2))
        assertNull(cards.returnIndex(owned, 0))
        assertNull(cards.returnIndex("card:-1", 2))
    }

    @Test fun independentRetrySkipsHiddenAndDuplicateReads() = runBlocking {
        val api = client(week, "missing", """{"artists":[{"name":"Band","artist_mbid":"$group"}]}""")
        val first = api.homePicks(listOf(HomeShelf.Week, HomeShelf.Following, HomeShelf.Week, HomeShelf.Later),
            headings = setOf(HomeShelf.Later))
        assertEquals(listOf("/dn/api/v3/discover/week", "/dn/api/v3/following/artists"), calls.map { it.url.encodedPath })
        assertEquals(listOf(HomeShelf.Following), first.unavailable)
        val next = first.replacing(api.homePicks(first.unavailable))
        assertTrue(next.unavailable.isEmpty())
        assertEquals(listOf(HomeShelf.Week, HomeShelf.Following, HomeShelf.Later), next.visible)
        assertTrue(next.previews.getValue(HomeShelf.Later).cards.isEmpty())
        assertEquals(listOf("group:$group", "album:local"), next.previews.getValue(HomeShelf.Week).cards.map { it.tile })
        val weekly = next.previews.getValue(HomeShelf.Week)
        assertEquals("1/2 answered · Hello", weekly.summary(AppLanguage.en))
        assertEquals("1/2 回答済み · Hello", weekly.summary(AppLanguage.ja))
        assertEquals("Near The Harbour", weekly.cards.first().matchNote)
        assertEquals("", next.previews.getValue(HomeShelf.Later).summary(AppLanguage.en))
        val artist = next.previews.getValue(HomeShelf.Following).cards.single()
        assertEquals("artist:$group", artist.tile)
        assertNull(artist.guide!!.items.single().local)
    }

    @Test fun nextPickSharesHomeReadAndRechecksIdentityBeforeActions() = runBlocking {
        val teaser = """{"sections":[{"key":"library_albums","content":{"shape":"shelf","shelf":{
            "items":[{"kind":"album","local_id":"b","title":"Two"}]}}}],"discover_preview":{
            "next":{"pick_no":2,"reason":"From a favorite","album":{"title":"New","artist_name":"Band","musicbrainz_id":"$group"}}}}"""
        val done = """{"sections":[],"discover_preview":{"next":null,"next_set_at":1700000000000}}"""
        val api = client(teaser, week, done, """{"sections":[]}""")
        val pick = HomeShelf.NextPick
        assertEquals(pick, DiscoverLayout.restore(pick.key).sections.single().preview)
        assertTrue(api.homePicks(listOf(pick), headings = setOf(pick)).previews.getValue(pick).cards.isEmpty())
        assertTrue(calls.isEmpty())
        val home = api.homeBoard(listOf(pick, HomeShelf.LibraryAlbums))
        assertEquals("/dn/api/v3/home", calls.single().url.encodedPath)
        assertEquals("b", home.picks.single().pin.id)
        val result = home.previews.getValue(pick)
        assertEquals("From a favorite", result.note)
        val card = result.cards.single()
        assertEquals("group:$group", card.tile)
        assertEquals("New", card.sample?.title)
        assertEquals("Band", card.sample?.artist)
        assertEquals("From a favorite", result.summary(AppLanguage.en))
        val selected = api.weekly(pick.weekly!!).selected(card.weekly!!)
        assertEquals("New", selected.albums.single().title)
        val finished = api.homePicks(listOf(pick)).previews.getValue(pick)
        assertTrue(finished.cards.isEmpty())
        assertEquals("Next set " + weeklyDate(1700000000L), finished.note)
        assertTrue(api.homePicks(listOf(pick)).previews.getValue(pick).cards.isEmpty())
    }

    @Test fun weeklyPagingReplacesPicksInPlaceOnlyWithinTheSameWeek() = runBlocking {
        val api = client("""{"items":[{"week_start_at":1700000000000,"picks":[
            {"album":{"title":"Original","musicbrainz_id":"$group","local_id":"a","place":"yours"}},
            {"album":{"title":"Local","local_id":"b","in_library":true}},
            {"album":{"title":"Same","artist_name":"A"}},
            {"album":{"title":"Same","artist_name":"B"}}]},
            {"week_start_at":1699395200000,"picks":[{"album":{"title":"Repeat","musicbrainz_id":"$group"}}]}],
            "next_cursor":"p2"}""", """{"items":[{"week_start_at":1700000000,"picks":[
            {"album":{"title":"Extra"}},
            {"state":"arrived","plays":3,"album":{"title":"Changed","musicbrainz_id":"$group","local_id":"c","place":"waiting"}},
            {"album":{"title":"Renamed","local_id":"b","in_library":true}},
            {"plays":4,"album":{"title":"Same","artist_name":"A"}}]}],
            "record":{"picked":6,"sampled":1,"answers":{"kept":2}},"next_cursor":"p3"}""")
        val first = api.weekly(WeeklyTab.Past)
        assertTrue(first.albums.first().playable)
        val page = first.append(api.weekly(WeeklyTab.Past, first.next))
        assertEquals(listOf("Changed", "Renamed", "Same", "Same", "Extra", "Repeat"), page.albums.map { it.title })
        assertEquals("c", page.albums.first().local?.id)
        assertFalse(page.albums.first().playable)
        assertEquals(3, page.albums.first().plays)
        assertEquals(4, page.albums[2].plays)
        assertEquals("B", page.albums[3].artist)
        assertEquals("p3", page.next)
        assertEquals("All weeks · 6 picks · 1 sampled · 2 kept", page.note)
        assertFalse(page.updating)
    }

    @Test fun weeklyUpdatingOnlyForPendingWeekAndSurvivesSaving() = runBlocking {
        val api = client("""{"status":"being_set_out"}""", """{"status":"reading_history","set":null}""",
            week.replace("ready", "kept_last_week"), week, """{"status":"nothing_yet"}""",
            """{"status":"reading_history","items":[]}""")
        assertTrue(api.weekly(WeeklyTab.Week).updating)
        assertTrue(api.weekly(WeeklyTab.Week).updating)
        val page = api.weekly(WeeklyTab.Week)
        assertTrue(page.updating)
        assertTrue(page.afterLater(WeeklyTab.Week, group, true).updating)
        assertFalse(api.weekly(WeeklyTab.Week).updating)
        assertFalse(api.weekly(WeeklyTab.Week).updating)
        assertFalse(api.weekly(WeeklyTab.Further).updating)
    }

    @Test fun weeklyRejectsMalformedRefreshButAcceptsEmptyAndPartiallyValidSets() = runBlocking {
        val api = client("""{"status":"ready"}""", """{"status":"ready","set":{}}""",
            """{"status":"ready","set":{"picks":{}}}""", """{"status":"ready","set":{"picks":[null,{},{"album":{}}]}}""",
            """{"status":"ready","set":{"picks":[]}}""", """{"status":"ready","set":{"picks":[null,{"album":{"title":"One"}}]}}""")
        repeat(4) { assertTrue(runCatching { api.weekly(WeeklyTab.Week) }.isFailure) }
        assertTrue(api.weekly(WeeklyTab.Week).albums.isEmpty())
        assertEquals("One", api.weekly(WeeklyTab.Week).albums.single().title)
    }

    @Test fun weeklyDatesUseMillisecondsForCurrentAndPastSets() = runBlocking {
        val api = client("""{"status":"ready","set":{"next_set_at":1700000000000,"picks":[]}}""",
            """{"items":[{"week_start_at":1700000000000,"picks":[{"album":{"title":"Test"}}]}]}""")
        val day = weeklyDate(1700000000L)
        assertTrue(day.isNotEmpty())
        assertEquals("Next set $day", api.weekly(WeeklyTab.Week).note)
        assertEquals(day, api.weekly(WeeklyTab.Past).albums.single().heading)
        assertTrue(weeklyDate(Long.MAX_VALUE).isEmpty())
    }

    @Test fun failedOrRemovedPickNeverRestoresOldShelfActions() = runBlocking {
        val api = client(week, "missing", week.replace("open", "later"))
        val pick = api.weekly(WeeklyTab.Week).albums.first()
        assertTrue(PickAction.Request in pick.actions(WeeklyTab.Week))
        val failed = runCatching { api.weekly(WeeklyTab.Week) }.getOrNull()
        assertNull(pick.confirmedIn(failed))
        val refreshed = api.weekly(WeeklyTab.Week).selected(pick)
        val saved = requireNotNull(pick.confirmedIn(refreshed))
        assertTrue(saved.saved)
        assertFalse(saved.canSave)
        assertNull(pick.confirmedIn(refreshed.afterLater(WeeklyTab.Later, group, false)))
        assertEquals(3, calls.size)
    }

    @Test fun changedWeekNeverUsesOldPositionOrTitle() = runBlocking {
        val api = client(week, week.replace("open", "later"), week.replace(group, "22222222-2222-4222-8222-222222222222"))
        val pick = api.homePicks(listOf(HomeShelf.Week)).previews.getValue(HomeShelf.Week).cards.first().weekly!!
        assertTrue(pick.canSave)
        assertTrue(api.weekly(WeeklyTab.Week).selected(pick).albums.single().saved)
        assertTrue(api.weekly(WeeklyTab.Week).selected(pick).albums.isEmpty())
    }

    @Test fun followedReleasesAndUnconfiguredConcerts() = runBlocking {
        val api = client("""{"items":[{"title":"New","artist_name":"Band","release_group_mbid":"$group","in_library":false}]}""",
            """{"configured":false,"items":[]}""")
        val home = api.homePicks(listOf(HomeShelf.FollowedReleases, HomeShelf.Concerts))
        val card = home.previews.getValue(HomeShelf.FollowedReleases).cards.single()
        assertEquals("group:$group", card.tile)
        assertFalse(card.guide!!.items.single().canPlay)
        assertTrue(home.previews.getValue(HomeShelf.Concerts).note.contains("configured"))
    }
}
