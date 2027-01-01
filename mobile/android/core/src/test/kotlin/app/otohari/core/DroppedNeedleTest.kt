package app.otohari.core

import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test

class DroppedNeedleTest {
    @Test fun dn35NestedRulesValidateAndRoundTripWithPlaylistOrder() {
        val window = AccountRule(RuleField.Added, "not_in_last", "30")
        val match = RuleGroup(listOf(window, AccountRule(RuleField.AlbumArtist, "is_not", "band")), true)
        val duration = AccountRule(RuleField.Duration, "between", "0", "86400")
        val spec = AccountRules(listOf(duration, RuleField.Lossless.rule("no")), groups = listOf(match))
        assertTrue(spec.usesClock)
        assertTrue(runCatching { spec.browseQuery(Destination.Albums) }.isFailure)
        assertFalse(AccountRule(RuleField.Duration, "at_least", "0").valid)
        assertFalse(AccountRule(RuleField.Duration, "at_most", "86401").valid)
        assertFalse(AccountRule(RuleField.Added, "never").valid)
        assertFalse(spec.copy(groups = listOf(RuleGroup(emptyList(), true))).valid)
        for (order in PlaylistOrder.entries) {
            val saved = spec.copy(playlistOrder = order)
            assertEquals(saved, AccountRules.parse(saved.snapshot()))
        }
        assertTrue(spec.copy(rules = List(14) { duration }).valid)
        assertFalse(spec.copy(rules = List(15) { duration }).valid)
        val nested = spec.copy(rules = emptyList())
        assertTrue(nested.valid)
        assertNull(nested.removingGroup(0))
    }

    @Test fun playlistDestinationsUseStableIdAndFallBackToAlphabeticalOrder() {
        val choices = listOf(Pin(Kind.Playlist, "z", "Zoo"), Pin(Kind.Playlist, "m", "Mix"), Pin(Kind.Playlist, "a", "April"))
        assertEquals(listOf("m", "a", "z"), choices.playlistDestinations("m").map { it.id })
        assertEquals(listOf("a", "m", "z"), choices.playlistDestinations("removed").map { it.id })
        assertEquals(listOf("a", "m", "z"), choices.playlistDestinations(null).map { it.id })
    }

    private val server = "https://music.example/dn"
    private val supported = """{"device_authorization":true}"""
    private val grant = """{"user_code":"ABC-234","device_code":"private","expires_in":60,"interval":2,
        "verification_uri":"$server/connect/device","verification_uri_complete":"$server/connect/device#code=ABC-234"}"""
    private val ok = """{"access_token":"test","token_type":"Bearer","credential_kind":"device_session"}"""
    private val calls = mutableListOf<Request>()
    private val delays = mutableListOf<Long>()
    private fun fixture(vararg responses: String): DroppedNeedle {
        var now = 0L
        return DroppedNeedle(server, "otohari-tv", { request, _ ->
            val text = responses[calls.size]
            calls.add(request)
            if (text == "expired-session") throw SessionExpired()
            Reply(if (text == "missing") 404 else if (text == "logout") 204
                else if (text == "conflict") 409
                else if (request.url.encodedPath.endsWith("/listening-history/import")) 202 else if (text.contains("\"error\"")) 400 else 200, text.toByteArray())
        }, { now }, { delays += it; now += it })
    }



    private val watchDoc = """{"items":[{"musicbrainz_id":"11111111-1111-4111-8111-111111111111","kind":"partial","state":"watching","created_at":44,"artist_name":"Artist","album_title":"Record","user_name":"Private","next_check_at":1440,"new_candidate_count":2}],"count":1,"retrying":[{"musicbrainz_id":"11111111-1111-4111-8111-111111111111","retry_count":2,"max_attempts":5,"next_retry_at":1500}]}"""
    private val watchUser = """{"id":"a","role":"user"}"""

    @Test fun watchesRespectListenerAndCheckAgainBeforeWriting() = runBlocking {
        val session = fixture(watchUser, watchDoc, watchUser, watchDoc, """{"success":true}""").Session("test", "TV")
        val list = session.wanted()
        val row = list.watches.single()
        assertEquals("Artist", row.detail)
        assertEquals(row.id, row.album.group)
        assertEquals("Artist", row.album.artist)
        assertEquals("Record", row.album.title)
        assertFalse(row.album.requestable)
        assertEquals("", list.retries.single().album.artist)
        assertTrue(row.status.contains("Missing tracks · 2 new matches"))
        assertEquals(listOf(WatchAction.Check, WatchAction.Stop, WatchAction.Seen, WatchAction.Remove), row.actions)
        assertTrue(list.retries.single().actions.isEmpty())
        assertEquals(1500L, list.retries.single().due)
        assertFalse(list.canClear)
        session.changeWatch(row, WatchAction.Check)
        assertEquals("POST", calls.last().method)
        assertEquals("/dn/api/v3/requests/wanted/11111111-1111-4111-8111-111111111111/resume", calls.last().url.encodedPath)
    }

    @Test fun replacedWatchCannotBeRemoved() = runBlocking {
        val session = fixture(watchUser, watchDoc, watchUser, watchDoc.replace(":44,", ":45,")).Session("test", "TV")
        val watch = session.wanted().watches.single()
        val failure = runCatching { session.changeWatch(watch, WatchAction.Remove) }.exceptionOrNull()
        assertTrue(failure is RequestChanged)
        assertTrue(calls.all { it.method == "GET" })
    }

    @Test fun finishedWatchesRequireUnchangedScopeAndCount() = runBlocking {
        val stopped = watchDoc.replace("watching", "stopped")
        val session = fixture(watchUser, stopped, watchUser, stopped, """{"removed":1}""").Session("test", "TV")
        val list = session.wanted()
        assertTrue(list.canClear)
        assertTrue(WatchAction.Resume in list.watches.single().actions)
        session.clearFinishedWatches(list)
        assertTrue(calls.last().url.encodedPath.endsWith("/requests/wanted/clear-finished"))
    }

    @Test fun foreignWatchIsReadOnlyForNonAdmin() = runBlocking {
        val doc = watchDoc.replace("user_name", """user_id":"b","user_name""")
        val session = fixture(watchUser, doc).Session("test", "TV")
        assertTrue(session.wanted().watches.single().actions.isEmpty())
    }

    @Test fun playlistLibrarySeparatesSameIdsAndRecoversPartialReads() = runBlocking {
        val id = "11111111-1111-4111-8111-111111111111"
        val local = DeviceList("Stars", SmartRules(TrackFilter(rating = 3)), id)
        val layout = HomeLayout.restore(smart = listOf(local))
        val saved = """{"playlists":[{"id":"g","name":"Weekly","kind":"weekly_mix"},{"id":"$id","name":"Stars"}]}"""
        val account = """[{"id":"$id","name":"Stars","min_rating":4,"cover_urls":["/api/v3/library/albums/a/artwork","https://elsewhere.invalid"]}]"""
        val session = fixture(saved, account, saved, "missing", "conflict", account, saved, "conflict",
            "conflict", "conflict", saved, "expired-session").Session("test", "Phone")
        suspend fun load(query: String = "") = BrowseSource(Destination.Playlists, query = query)
            .load(session, layout, includeSmartPlaylists = true)
        val all = load()
        assertFalse(all.playlistsIncomplete)
        assertEquals(listOf(Kind.Playlist, Kind.LocalSmart, Kind.Smart, Kind.Playlist), all.picks.map { it.pin.kind })
        assertEquals(4, all.picks.map { it.pin.key }.distinct().size)
        assertEquals(listOf("album:a"), all.picks[2].art.parts)
        val older = load(" StaRS ")
        assertFalse(older.playlistsIncomplete)
        assertEquals(all.picks.take(2), older.picks)
        val smartOnly = load()
        assertTrue(smartOnly.playlistsIncomplete)
        assertEquals(all.picks.slice(1..2), smartOnly.picks)
        val withoutAccount = load()
        assertTrue(withoutAccount.playlistsIncomplete)
        assertEquals(all.picks.filterNot { it.pin.kind == Kind.Smart }, withoutAccount.picks)
        assertEquals(local.pin, load().picks.single().pin)
        try { load(); fail("Sign-out was swallowed") } catch (_: SessionExpired) {}
        assertTrue(calls.all { it.method == "GET" })
    }

    @Test fun playlistCountsKeepOwnerAndRejectMissingOrInvalidTotals() {
        val cards = playlistPicks(org.json.JSONObject("""{"playlists":[
            {"id":"a","name":"Empty","track_count":0},
            {"id":"b","name":"Weekly","kind":"weekly_mix","track_count":12,"owner_name":"Sam"},
            {"id":"c","name":"Older server"},
            {"id":"d","name":"Invalid","track_count":-1},
            {"id":"e","name":"Invalid","track_count":true},
            {"id":"f","name":"Hidden","track_count":20,"is_redacted":true}]}"""))
        assertEquals(listOf(0, 12, null, null, null), cards.map { it.playlistTrackCount })
        assertEquals("Sam", cards[1].subtitle)
        assertEquals(12, cards[1].copy(art = CollectionArt()).playlistTrackCount)
    }

    @Test fun generatedPlaylistsAndSafeCoverRoutes() = runBlocking {
        val session = fixture("""{"playlists":[
            {"id":"g","name":"Weekly","source_ref":"personal-mix:x","cover_urls":[
                "https://elsewhere.invalid/cover","/api/v3/library/albums/lib/artwork?token=ignored",
                "/api/v3/library/albums/lib/artwork","/api/v3/covers/release-group/a-b?size=200",
                "/api/v3/library/albums/../artwork","/api/v3/library/albums/a%2Fb/artwork"]},
            {"id":"p","name":"Saved","custom_cover_url":"https://elsewhere.invalid/file"},
            {"id":"x","name":"Hidden","is_redacted":true}]}""", "cover", "group", "art").Session("test", "TV")
        val cards = BrowseSource(Destination.Playlists).load(session, HomeLayout.restore()).picks
        assertEquals(listOf("Playlists", "Generated playlists"), cards.map { it.shelf })
        assertEquals(listOf("playlist:p"), cards[0].art.parts)
        assertEquals(listOf("album:lib", "group:a-b"), cards[1].art.parts)
        assertNull(session.artwork("album:../api"))
        cards.flatMap { it.art.parts }.forEach { assertNotNull(session.artwork(it)) }
        assertEquals(listOf("$server/api/v3/playlists/p/cover", "$server/api/v3/covers/album/lib?size=500",
            "$server/api/v3/covers/release-group/a-b?size=500"), calls.drop(1).map { it.url.toString() })
        val refreshed = CollectionGallery().updating(cards).updating(emptyList(), cards.first().pin, emptyList())
        assertEquals(listOf("playlist:p"), refreshed.art(cards.first().pin.key).parts)
    }

    @Test fun smartArtworkDeduplicatesAndPersistsOnlyFourAlbums() {
        val pin = Pin(Kind.LocalSmart, "abc", "Local")
        val songs = listOf("", "a", "b", "b", "c", "d", "e").map { Track("song", "Private title", "", "", it) }
        val stored = CollectionGallery().updating(emptyList(), pin, songs).encode()
        assertFalse(stored.contains("Private title"))
        val cached = CollectionGallery.decode(stored)
        assertEquals(listOf("album:a","album:b","album:c","album:d"), cached.art(pin.key).parts)
        assertTrue(cached.art(Pin(Kind.Smart, "abc", "DN").key).parts.isEmpty())
        assertTrue(cached.updating(emptyList(), pin, emptyList()).art(pin.key).parts.isEmpty())
    }

    @Test fun albumCopiesArePlayableAndCatalogEditionsRemainReadOnly() = runBlocking {
        val release = "b0a0f052-8b32-43c8-9c19-f753f8fab001"
        val session = fixture("""{"items":[{"id":"current","track_count":1},{"id":"empty","track_count":0},
            {"id":"bad/path","track_count":1},{"id":"alt","track_count":1,"edition_label":" Deluxe ","format":"flac",
            "release_mbid":"$release","sample_track_title":"Birds"},{"id":"alt","track_count":2}]}""",
            """{"items":[{"release_mbid":"bad/path"},{"release_mbid":"$release","title":"Alternate",
            "date":"2010","country":"GB","media_formats":["CD","DVD"],"track_count":2,"is_owned":true,"is_pinned":false}]}""",
            """{"selected_release_mbid":"$release","tracks":[{"title":"Birds","position":1,"disc_number":1,"length":125001},
            {"title":"Live","position":2,"disc_number":2,"length":null}]}""").Session("test", "TV")
        val pin = Pin(Kind.Album, "current", "LP", "Artist")
        val copy = session.albumCopies(pin).single()
        assertEquals("alt", copy.pin.id)
        assertEquals("LP", copy.pin.title)
        assertEquals("Deluxe · FLAC · 1 track · Birds", copy.description)
        val edition = session.albumEditions(pin).single()
        assertEquals(copy.release, edition.release)
        assertTrue(edition.owned && !edition.pinned)
        assertEquals("Alternate · 2010 · GB · CD / DVD · 2 tracks", edition.description)
        val songs = session.editionSongs(pin, edition)
        assertEquals(listOf("1", "2.2"), songs.map { it.number })
        assertEquals(listOf("2:05", ""), songs.map { it.duration })
        assertTrue(calls.all { it.method == "GET" })
        assertEquals(listOf("library/albums/current/copies", "albums/current/editions",
            "albums/current/editions/$release/tracks"), calls.map { it.url.encodedPath.removePrefix("/dn/api/v3/") })
    }

    @Test fun editionMismatchDoesNotPresentAnotherTrackList() = runBlocking {
        val session = fixture("""{"selected_release_mbid":"another","tracks":[]}""").Session("test", "TV")
        val pin = Pin(Kind.Album, "current", "LP")
        val edition = AlbumEdition("b0a0f052-8b32-43c8-9c19-f753f8fab001", "CD", false, false)
        assertTrue(runCatching { session.albumCopies(pin.copy(id = "..")) }.isFailure)
        assertTrue(runCatching { session.editionSongs(pin, edition.copy(release = "../other")) }.isFailure)
        assertTrue(calls.isEmpty())
        assertTrue(runCatching { session.editionSongs(pin, edition) }.isFailure)
        assertEquals(1, calls.size)
    }

    private fun document(vararg ids: String): String {
        val rows = ids.mapIndexed { i, id ->
            val source = if (id == "remote") "spotify" else "local"
            """{"id":"$id","position":$i,"track_name":"Song","artist_name":"Band","album_name":"Album",
                "track_source_id":"file","source_type":"$source","duration":35.25,"track_number":7,"disc_number":2}"""
        }
        return """{"id":"p","name":"Mix","is_owner":true,"can_edit":true,"can_delete":true,
            "is_redacted":false,"kind":"own","updated_at":99,"track_count":${rows.size},"tracks":[${rows.joinToString(",")}]}"""
    }

    @Test fun bulkRemovalKeepsOtherCopiesAndUnavailableRows() = runBlocking {
        val before = document("r1", "remote", "r2", "r3")
        val session = fixture(before, before, """{"status":"ok","removed":2}""", document("remote", "r2")).Session("test", "Phone")
        val doc = session.playlistDetail("p")
        val page = playlistPage(org.json.JSONObject(before))
        val entries = doc.visibleEntries(page.playlistOrder, page.tracks, page.tracks)!!
        assertEquals(listOf("r1", "r2", "r3"), entries)
        assertNull(doc.visibleEntries(null, page.tracks, page.tracks))
        assertNull(doc.visibleEntries(page.playlistOrder, page.tracks, page.tracks.take(1)))
        val after = session.changePlaylist(doc, PlaylistChange.RemoveRows(listOf(entries[0], entries[2])))!!
        assertEquals(listOf("remote", "r2"), after.entries.map { it.id })
        assertEquals("/dn/api/v3/playlists/p/tracks/remove", calls[2].url.encodedPath)
        assertEquals("POST", calls[2].method)
        val body = org.json.JSONObject(okio.Buffer().also { calls[2].body!!.writeTo(it) }.readUtf8())
        assertEquals("""["r1","r3"]""", body.getJSONArray("track_ids").toString())
    }

    @Test fun editPlaylistByEntryIncludingInaccessibleSongsAndDuplicates() = runBlocking {
        val before = document("r1", "remote", "r3")
        val after = document("r3", "r1", "remote")
        val session = fixture(before, before, """{"status":"ok","actual_position":0}""", after,
            after, """{"status":"ok"}""", document("r3", "remote")).Session("test", "TV")
        val doc = session.playlistDetail("p")
        val row = doc.entries.last()
        val choices = doc.moves(row)!!
        assertEquals(1, choices.index("2"))
        assertNull(choices.index("3"))
        val moved = session.changePlaylist(doc, PlaylistChange.Move(row.id, choices.index("1")!!))!!
        assertEquals(listOf("r3", "r1", "remote"), moved.entries.map { it.id })
        assertEquals("/dn/api/v3/playlists/p/tracks/reorder", calls[2].url.encodedPath)
        assertEquals("PATCH", calls[2].method)
        val body = org.json.JSONObject(okio.Buffer().also { calls[2].body!!.writeTo(it) }.readUtf8())
        assertEquals("r3", body.getString("track_id"))
        assertEquals(0, body.getInt("new_position"))
        val removed = session.changePlaylist(moved, PlaylistChange.Remove("r1"))!!
        assertEquals(listOf("r3", "remote"), removed.entries.map { it.id })
        assertEquals("DELETE", calls[5].method)
        assertEquals("/dn/api/v3/playlists/p/tracks/r1", calls[5].url.encodedPath)
    }

    @Test fun playlistPreflightRejectsSameSecondChangesAndGeneratedOrPartialLists() = runBlocking {
        val before = document("r1", "r2")
        val generated = before.replace("own\"", "weekly_mix\"")
        val session = fixture(before, document("r2", "r1"), generated, generated,
            document("r1", "r1"), """{"playlists":[$generated,$before]}""").Session("test", "TV")
        val doc = session.playlistDetail("p")
        assertTrue(runCatching { session.changePlaylist(doc, PlaylistChange.Delete) }.exceptionOrNull() is PlaylistChanged)
        val mix = session.playlistDetail("p")
        assertFalse(mix.canEdit || mix.canDelete || mix.canRename)
        assertTrue(runCatching { session.changePlaylist(mix, PlaylistChange.Remove("r1")) }.isFailure)
        assertTrue(runCatching { session.playlistDetail("p") }.isFailure)
        assertEquals(listOf(doc.pin), session.editablePlaylists())
        assertTrue(calls.all { it.method == "GET" })
    }

    @Test fun createAppendRenameAndDeleteConfirmEachReceiptAndKeepDurationAndPinOrder() = runBlocking {
        val empty = document()
        val full = document("r1", "r2")
        val renamed = full.replace("Mix", "Saved")
        val session = fixture(empty, empty, full, full, full, renamed, renamed, """{"status":"ok"}""").Session("test", "TV")
        val doc = session.createPlaylist(" Mix ")
        val songs = playlistTracks(org.json.JSONObject(full))
        assertEquals(listOf(35.25, 35.25), songs.map { it.durationSeconds })
        val added = session.changePlaylist(doc, PlaylistChange.Append(songs))!!
        val rows = org.json.JSONObject(okio.Buffer().also { calls[2].body!!.writeTo(it) }.readUtf8()).getJSONArray("tracks")
        assertEquals(2, rows.length())
        assertEquals("file", rows.getJSONObject(1).getString("track_source_id"))
        assertEquals(7, rows.getJSONObject(0).getInt("track_number"))
        assertEquals(2, rows.getJSONObject(0).getInt("disc_number"))
        assertEquals(35.25, rows.getJSONObject(0).getDouble("duration"), 0.001)
        val saved = session.changePlaylist(added, PlaylistChange.Rename("Saved"))!!
        val album = Pin(Kind.Album, "p", "Album")
        val layout = HomeLayout.restore().toggle(doc.pin).toggle(album).reconcilePlaylist(saved.pin, false)
        assertEquals(listOf("Saved", "Album"), layout.pins.map { it.title })
        assertNull(session.changePlaylist(saved, PlaylistChange.Delete))
        assertEquals(listOf(album), layout.reconcilePlaylist(saved.pin, true).pins)
        assertEquals(listOf("POST","GET","POST","GET","GET","PUT","GET","DELETE"), calls.map { it.method })
    }

    @Test fun weeklyDiscoverOnlyPlaysLibraryAlbumsAndSavesByGroup() = runBlocking {
        val group = "11111111-1111-4111-8111-111111111111"
        val album = """{"title":"New","artist_name":"Band","musicbrainz_id":"$group","local_id":"wrong","in_library":false}"""
        val session = fixture("""{"status":"kept_last_week","set":{"picks":[
            {"album":$album,"reason":{"line":"Near X"},"state":"open"},
            {"album":{"title":"Mine","in_library":true,"local_id":"local"},"state":"arrived"},
            {"album":{"title":"Bad","musicbrainz_id":"../bad","local_id":"../x","in_library":true},"state":"open"}]}}""",
            """{"release_group_mbid":"$group","seeds":[{"name":"X"}],"found_by":"sound"}""",
            "logout", """{"items":[{"album":$album}],"next_cursor":"c+1"}""", "logout",
            """{"items":[],"next_cursor":"c+1"}""").Session("test", "TV")
        val week = session.weekly(WeeklyTab.Week)
        assertTrue(week.note.contains("previous"))
        assertEquals(1, week.answered(emptySet()))
        assertEquals(2, week.answered(setOf(group)))
        val savedWeek = week.afterLater(WeeklyTab.Week, group, true)
        assertEquals(2, savedWeek.answered(setOf(group)))
        assertEquals(1, savedWeek.afterLater(WeeklyTab.Week, group, false).answered(emptySet()))
        assertEquals(listOf("local"), week.albums.mapNotNull { it.local?.id })
        val pick = week.albums.single { it.canSave }
        assertEquals("Near X", pick.reason)
        assertEquals("Similar sound · X", session.pickReason(pick).text)
        session.setLater(pick, true)
        assertTrue(week.afterLater(WeeklyTab.Week, group, true).albums.first().saved)
        assertEquals("PUT", calls[2].method)
        assertEquals("/dn/api/v3/discover/later/$group", calls[2].url.encodedPath)
        val body = org.json.JSONObject(okio.Buffer().also { calls[2].body!!.writeTo(it) }.readUtf8())
        assertEquals("Band", body.getString("artist_name"))
        val later = session.weekly(WeeklyTab.Later)
        session.setLater(later.albums.single(), false)
        assertEquals("DELETE", calls[4].method)
        assertTrue(later.afterLater(WeeklyTab.Later, group, false).albums.isEmpty())
        val end = session.weekly(WeeklyTab.Later, later.next)
        assertNull(end.next)
        assertEquals("c+1", calls[5].url.queryParameter("cursor"))
    }

    @Test fun pastPicksPreserveDatesAndWrongEvidenceOrMissingReceiptFails() = runBlocking {
        val id = "11111111-1111-4111-8111-111111111111"
        val album = """{"title":"New","musicbrainz_id":"$id","requested":false}"""
        val session = fixture("""{"items":[{"week_start_at":1700000000,"picks":[{"album":$album,"state":"asked"}]}]}""",
            """{"items":[{"album":$album}]}""", """{"release_group_mbid":"x"}""", "{}").Session("test", "TV")
        val old = session.weekly(WeeklyTab.Past).albums.single()
        assertEquals("Requested", old.status)
        assertTrue(old.heading.isNotBlank())
        assertFalse(old.canSave)
        val pick = session.weekly(WeeklyTab.Further).albums.single()
        assertTrue(runCatching { session.pickReason(pick).text }.isFailure)
        assertTrue(runCatching { session.setLater(pick, true) }.isFailure)
        assertEquals(listOf("GET","GET","GET","PUT"), calls.map { it.method })
    }

    @Test fun allSearchOnlyOffersLocalMusicAndPreservesTrackMetadata() = runBlocking {
        val api = fixture("""{"artists":[{"kind":"artist","title":"R+B","id":"first","in_library":true,"disambiguation":"Band"},
        {"kind":"artist","title":"Other","id":"second","in_library":false}],
        "albums":[{"kind":"album","title":"Album","artist":"R+B","id":"a","in_library":true}],
        "tracks":[{"kind":"track","title":"One","id":"song","artist":"R+B","in_library":true,
        "track":{"album_id":"a","album_title":"Album","duration_seconds":12.75,"track_number":2,"disc_number":3}},
        {"kind":"track","title":"Duplicate","id":"song","in_library":true,"track":{"album_id":"a"}},
        {"kind":"track","title":"Remote","id":"remote","in_library":false,"track":{"album_id":"a"}},
        {"kind":"track","title":"Broken","id":"../song","in_library":true,"track":{"album_id":"a"}},
        {"kind":"track","title":"Missing details","in_library":true,"id":"other"}]}""")
        val session = api.Session("test", "TV")
        val source = BrowseSource(Destination.All)
        assertTrue(source.load(session, HomeLayout.restore()).picks.isEmpty())
        assertTrue(calls.isEmpty())
        val page = source.copy(query = "  R+B & Friends ").load(session, HomeLayout.restore())
        val url = calls.single().url
        assertEquals("/dn/api/v3/search", url.encodedPath)
        assertEquals("R+B & Friends", url.queryParameter("q"))
        assertEquals("library", url.queryParameter("scope"))
        assertEquals(listOf("Artist:first", "Album:a"), page.picks.map { it.pin.key })
        val song = page.page!!.tracks.single()
        assertEquals("song", song.id)
        assertEquals("Album", song.album)
        assertEquals(12.75, song.durationSeconds)
        assertEquals(2, song.trackNumber)
        assertEquals(3, song.discNumber)
    }

    @Test fun byEarSeedsUseTrimmedLibrarySearchAndKeepTheFirstMatch() = runBlocking {
        val session = fixture("""{"items":[
            {"id":"1","title":"First","artist_name":"Band","album_id":"album","album_title":"Album"},
            {"id":"1","title":"Duplicate","artist_name":"Band","album_id":"album","album_title":"Album"}
        ]}""").Session("test", "Phone")
        assertTrue(session.soundSeeds(" r ").isEmpty())
        assertTrue(calls.isEmpty())
        assertEquals(listOf("First"), session.soundSeeds(" Rivers ").map { it.title })
        val url = calls.single().url
        assertEquals("/dn/api/v3/library/tracks", url.encodedPath)
        assertEquals("Rivers", url.queryParameter("q"))
        assertEquals("12", url.queryParameter("limit"))
    }

    @Test fun byEarUsesDiscoverSeedAndKeepsSharedTagsOnSimilarTracks() = runBlocking {
        val session = fixture("""{"sections":[{"content":{"shape":"sound_bench","sound_bench":{
            "seed":{"track_id":"seed","title":"First","artist_name":"A"}}}}]}""",
            """{"tracks":[{"track_id":"seed"},{"track_id":"../invalid"},{"track_id":"match","title":"Next",
                "artist_name":"B","shared_tags":["blue"," blue ","soul"],"closeness":"very_close","duration_seconds":44},
                {"track_id":"match"}]}""", "missing", """{"error":"SOUND_ANALYSIS_OFF"}""").Session("test","TV")
        val page = BrowseSource(Destination.Discover).load(session, HomeLayout.restore())
        assertEquals("seed", page.soundSeed?.id)
        val match = session.soundMatches("seed").single()
        assertEquals("match", match.track.id)
        assertEquals(44.0, match.track.durationSeconds)
        assertEquals(listOf("blue", "soul"), match.tags)
        assertEquals("Very close", match.closeness)
        assertEquals("とても近い", match.closeness(AppLanguage.ja))
        assertEquals("Très similaire", match.closeness(AppLanguage.fr))
        assertEquals("$server/api/v3/library/tracks/seed/similar?limit=10", calls[1].url.toString())
        assertTrue(runCatching { session.soundMatches("seed") }.exceptionOrNull() is SoundUnavailable)
        assertTrue(runCatching { session.soundMatches("seed") }.exceptionOrNull()?.message.orEmpty().contains("off"))
    }

    @Test fun soundComparisonNeedsTwoFiniteSeriesAndOneScale() = runBlocking {
        val values = List(200) { 2.0 }
        val session = fixture("""{"measures":$values}""", """{"measures":${List(200) { 5 }}}""").Session("test","TV")
        val result = session.compareSound("a","b")
        assertEquals(0f, result.seed.last())
        assertEquals(1f, result.match.last())
        assertEquals(.5f, SoundComparison(values, values).seed.first())
        assertTrue(runCatching { SoundComparison(values, values.drop(1)) }.isFailure)
        assertTrue(runCatching { SoundComparison(values, List(200) { Double.NaN }) }.isFailure)
    }

    @Test fun stationFollowsQueueWithoutReplayingExcludedAndExternalTracks() = runBlocking {
        val session = fixture("""{"tracks":[{"in_library":true,"local_file_id":"skip"},
            {"in_library":true,"local_file_id":"owned"},{"in_library":false,"local_file_id":"remote"},
            {"in_library":true,"local_file_id":"new"}]}""", """{"tracks":[{"track_id":"a"}]}""", "missing").Session("test","TV")
        val seed = Track("seed", "Song", "A", "Record", "id")
        val station = Station(requireNotNull(seed.soundRadio)).voting("skip", StationVote.Less)
        val queued = listOf(seed.copy(id = "owned"))
        assertEquals("new", station.next(session, queued).single().id)
        val request = org.json.JSONObject(okio.Buffer().also { calls.last().body!!.writeTo(it) }.readUtf8())
        assertTrue(request.getBoolean("sound_only"))
        assertEquals("skip", request.getJSONArray("not_this").getString(0))
        assertEquals(15, request.getInt("count"))
        assertEquals("a", Station(SoundPattern.Trail, seed).next(session, queued).single().id)
        assertEquals("$server/api/v3/library/tracks/owned/similar?limit=50", calls[1].url.toString())
        assertEquals("$server/api/v3/library/tracks/a/similar?limit=50", calls[2].url.toString())
    }

    @Test fun stationsUseMusicBrainzForCollectionsAndLocalKeysForSongsAndPlaylists() = runBlocking {
        val group = "11111111-1111-4111-8111-111111111111"
        val artist = "22222222-2222-4222-8222-222222222222"
        val api = fixture("""{"items":[{"id":"a","title":"Album","artist_name":"Band","release_group_mbid":"$group","artist_mbid":"$artist"}]}""",
            """{"items":[{"id":"b","name":"Band","artist_mbid":"$artist"}]}""", """{"tracks":[]}""")
        val session = api.Session("test", "TV")
        val album = BrowseSource(Destination.Albums).load(session, HomeLayout.restore()).picks.single().pin
        val band = BrowseSource(Destination.Artists).load(session, HomeLayout.restore()).picks.single().pin
        assertEquals("album:$group", Pins.decode(Pins.encode(listOf(album))).single().libraryRadio?.id)
        assertEquals("artist:$artist", band.libraryRadio?.id)
        assertNull(Pin(Kind.Artist, "b", "Band").libraryRadio)
        assertEquals("playlist:p:1", Pin(Kind.Playlist, "p:1", "Favorites").libraryRadio?.id)
        val track = Track("song:1", "Song", "Band", "Album", "a")
        assertEquals("track:song:1", track.pin().libraryRadio?.id)
        val station = requireNotNull(track.soundRadio)
        session.open(Pins.decode(Pins.encode(listOf(station))).single())
        val body = org.json.JSONObject(okio.Buffer().also { calls.last().body!!.writeTo(it) }.readUtf8())
        assertEquals("track", body.getString("seed_type"))
        assertEquals("song:1", body.getString("seed_id"))
        assertTrue(body.getBoolean("sound_only"))
    }

    @Test fun radioPinsUseLibraryPlansAndNeverQueueExternalRows() = runBlocking {
        val api = fixture("""{"sections":[{"content":{"shape":"shelves","shelves":[
            {"title":"Radio: R&B","radio_seed_type":"genre","radio_seed_id":"R&B: UK/US","items":[]},
            {"title":"Items","radio_seed_type":"items","radio_seed_id":"unsupported","items":[]}
        ]}}]}""", """{"tracks":[{"track_name":"First","artist_name":"Band","in_library":true,"local_file_id":"id:1","duration_s":62.5,"file_format":"aac","release_group_mbid":"22222222-2222-4222-8222-222222222222"},
            {"in_library":true,"local_file_id":"id:1"},{"in_library":false,"local_file_id":"id:2"},
            {"in_library":true,"local_file_id":"../id"},{"in_library":true}]}""")
        val session = api.Session("test", "TV")
        val pick = session.discover().single()
        assertEquals("Radio stations", pick.shelf)
        assertEquals("R&B", pick.pin.title)
        val station = Pins.decode(Pins.encode(listOf(pick.pin))).single()
        assertEquals(station, Pin(Kind.Genre, "R&B: UK/US", "R&B").libraryRadio)
        val track = session.open(station).tracks.single()
        assertEquals("id:1", track.id)
        assertEquals(62.5, track.durationSeconds!!, 0.01)
        assertEquals("aac", track.format)
        assertEquals("/art/group:22222222-2222-4222-8222-222222222222", track.artworkId)
        val call = calls.last()
        assertEquals("POST", call.method)
        assertEquals("$server/api/v3/discover/radio/plan", call.url.toString())
        assertEquals("Bearer test", call.header("Authorization"))
        val body = org.json.JSONObject(okio.Buffer().also { call.body!!.writeTo(it) }.readUtf8())
        assertEquals("genre", body.getString("seed_type"))
        assertEquals("R&B: UK/US", body.getString("seed_id"))
        assertEquals("library", body.getString("mode"))
        assertEquals(25, body.getInt("count"))
        assertTrue(runCatching { session.open(Pin(Kind.Radio, "items:oops", "")) }.isFailure)
        assertEquals(2, calls.size)
    }

    @Test fun partialHomeRefreshKeepsShuffledRowsAndClearsRemovedFavorite() = runBlocking {
        val page = """{"items":[{"id":"song","title":"One","album_id":"a","artist_name":"Artist","album_title":"Album"}]}"""
        val session = fixture(page, "missing", page, """{"playlists":[{"id":"p","name":"Mix"}]}""",
            """{"items":[]}""").Session("test", "TV")
        val shelves = listOf(HomeShelf.Shuffle, HomeShelf.Playlists, HomeShelf.Favorites)
        val first = session.homePicks(shelves)
        assertEquals(listOf(HomeShelf.Playlists), first.unavailable)
        val retried = first.replacing(session.homePicks(first.unavailable))
        assertEquals(listOf("song", "p", "song"), retried.picks.map { it.pin.id })
        assertTrue(retried.unavailable.isEmpty())
        val updated = retried.replacing(session.homePicks(listOf(HomeShelf.Favorites)))
        assertEquals(listOf("song", "p"), updated.picks.map { it.pin.id })
        assertEquals(HomeShelf.Shuffle.title, updated.picks.first().shelf)
        assertEquals(5, calls.size)
        assertEquals(1, calls.count { it.url.queryParameter("sort") == "random" })
    }

    @Test fun homeSkipsDisabledSourcesAndKeepsOrderOnPartialFailure() = runBlocking {
        val api = fixture("""{"sections":[{"key":"radio_sections","content":{"shape":"shelves","shelves":[{"title":"Radio: Rock","radio_seed_type":"genre","radio_seed_id":"Rock","items":[{"kind":"album","local_id":"dup","title":"duplicate"}]}]}},{"key":"daily_mixes","content":{"shape":"mixes","mixes":[{"id":"m","name":"Today","tracks":[{"local_track_id":"s","title":"Song"}]}]}}]}""", """{"error":"unavailable"}""", """{"playlists":[{"id":"p","name":"Pinned"}]}""")
        val session = api.Session("test", "TV")
        assertTrue(session.homePicks(emptyList()).picks.isEmpty())
        val result = session.homePicks(listOf(HomeShelf.Mixes, HomeShelf.Top, HomeShelf.Playlists, HomeShelf.Stations))
        assertEquals(listOf("Today", "Pinned", "Rock"), result.picks.map { it.pin.title })
        assertEquals(listOf(HomeShelf.Top), result.unavailable)
        assertEquals(listOf("discover", "home", "playlists"), calls.map { it.url.pathSegments.last() })
    }

    @Test fun approvalAndPlayback() = runBlocking {
        val client = fixture(supported, grant, """{"error":"slow_down"}""", """{"error":"authorization_pending"}""", ok,
            """{"items":[{"id":"track:1","title":"Title","artist_name":"Artist","album_id":"a","album_title":"Album"}],"next":"more"}""")
        val session = client.link("TV") {
            assertEquals("$server/connect/device#code=ABC-234", it.qr)
        }
        assertEquals(listOf(2000L, 7000L, 7000L), delays)
        assertEquals("$server/api/v3/auth/providers?client_id=otohari-tv", calls.first().url.toString())
        assertTrue(calls.all { it.header("Authorization") == null })
        val page = session.tracks(true, "a&b")
        assertEquals("a&b", calls.last().url.queryParameter("after"))
        assertEquals("true", calls.last().url.queryParameter("favorites"))
        assertEquals("more", page.next)
        val stream = session.stream(page.tracks.single())
        assertEquals("$server/api/v3/stream/local/track:1", stream.url.toString())
        assertEquals("Bearer test", stream.header("Authorization"))
    }

    @Test fun hiddenRecentSkipsFetchingTracks() = runBlocking {
        val account = fixture(supported, grant, ok, """{"items":[]}""").link("TV") {}
        val home = BrowseSource(Destination.Home)
        assertNull(home.load(account, HomeLayout.restore(recent = false)).page)
        assertEquals(3, calls.size)
        home.load(account, HomeLayout.restore())
        assertEquals("date_added", calls.last().url.queryParameter("sort"))
    }

    @Test fun oldServer() {
        assertThrows(LinkFailure::class.java) { runBlocking { fixture("{}").link("TV") {} } }
        assertEquals(1, calls.size)
    }

    @Test fun noForeignApproval() {
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { fixture(supported, grant.replace("music.example", "evil.example")).link("TV") { fail() } }
        }
    }

    @Test fun noPollAfterExpiry() {
        assertThrows(LinkFailure::class.java) {
            runBlocking { fixture(supported, grant.replace(":60", ":1")).link("TV") {} }
        }
        assertEquals(2, calls.size)
    }

    @Test fun declineStopsPolling() {
        assertThrows(LinkFailure::class.java) {
            runBlocking { fixture(supported, grant, """{"error":"access_denied"}""").link("TV") {} }
        }
        assertEquals(3, calls.size)
    }

    @Test fun qrMustUseReturnedCode() {
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { fixture(supported, grant.replace("#code=ABC-234", "#code=BAD-444")).link("TV") { fail() } }
        }
    }

    @Test fun invalidServers() {
        listOf("http://example.org", "https://name:password@example.org", "https://example.org/dn?key=x").forEach {
            assertThrows(IllegalArgumentException::class.java) { DroppedNeedle(it, "otohari-tv") }
        }
    }

    @Test fun rejectAppPassword() {
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { fixture(supported, grant, ok.replace("device_session", "app_password")).link("TV") {} }
        }
    }
    @Test fun dailyMixWithOnlyRecommendationsCanBeOpenedWithoutPlaying() = runBlocking {
        val daily = """{"sections":[{"key":"daily_mixes","content":{"shape":"mixes","mixes":[
            {"id":"slot","name":"Fresh","tracks":[
            {"title":"Away","artist_name":"A & B","local_track_id":"../unsafe","album":{"title":"New album","artist_name":"Band","musicbrainz_id":"22222222-2222-4222-8222-222222222222","local_id":"x","in_library":false,"requested":true}},
            {"title":"Deep cut","artist_name":"Artist","recording_mbid":"33333333-3333-4333-8333-333333333333","album":{"title":"Owned","local_id":"disc","in_library":true}},
            {"title":"Unknown","local_track_id":42}]},
            {"id":"empty","name":"Empty","tracks":[]}]}}]}"""
        val session = fixture(supported, grant, ok, daily, daily, "{}").link("TV") {}
        val pick = session.homePicks(listOf(HomeShelf.Mixes)).picks.single()
        assertTrue(pick.tracks.isEmpty())
        assertEquals("0 in library · 3 new", pick.mix?.summary)
        assertEquals(listOf("group:22222222-2222-4222-8222-222222222222", "album:disc"), pick.art.parts)
        val page = session.open(pick.pin)
        assertTrue(page.tracks.isEmpty())
        val gallery = CollectionGallery().updating(emptyList(), pick.pin, page.tracks, page.mix)
        assertEquals(pick.art.parts, gallery.art(pick.pin.key).parts)
        val rows = page.mix!!.entries
        assertEquals(listOf("Away", "Deep cut", "Unknown"), rows.map { it.title })
        assertTrue(rows.all { it.queueIndex == null })
        assertNull(rows[0].localAlbum)
        assertTrue(rows[0].details!!.requested)
        assertEquals("Band", rows[0].details!!.artist)
        assertEquals("disc", rows[1].localAlbum!!.id)
        assertNull(rows[2].sample)
        assertFalse(Pins.encode(listOf(pick.pin)).contains("Deep cut"))
        assertEquals(5, calls.size)
        assertTrue(session.previews(rows[0].sample!!).isEmpty())
        assertEquals("/dn/api/v3/discover/track-preview", calls.last().url.encodedPath)
        assertEquals("A & B", calls.last().url.queryParameter("artist"))
        assertEquals("Away", calls.last().url.queryParameter("track"))
    }

    @Test fun dailyMixSurvivesPinReloadAndRotatesWithoutRewritingTheQueue() = runBlocking {
        val group = "22222222-2222-4222-8222-222222222222"
        val daily = """{"sections":[{"key":"daily_mixes","content":{"shape":"mixes","mixes":[
            {"id":"slot","name":"First day","tracks":[
            {"kind":"artist","local_track_id":"one","title":"First","artist_name":"Band","file_format":"FLAC",
             "duration_seconds":197,"album":{"title":"Record","local_id":"a","musicbrainz_id":"$group"}},
            {"kind":"new","title":"Not owned","album":{"title":"Other"}},
            {"kind":"sound","local_track_id":"two","title":"Second","duration_seconds":210,"format":"opus"}]}]}}]}"""
        val fresh = daily.replace("First day", "Next day").replace("\"one\"", "\"new\"")
        val session = fixture(supported, grant, ok, daily, fresh, """{"sections":[]}""").link("TV") {}
        val board = BrowseSource(Destination.Discover).load(session, HomeLayout.restore())
        val pick = DiscoverLayout().rows(board.picks, board.guides).single { it.block == DiscoverBlock.Mixes }.rows.single()
        val other = Pin(Kind.Playlist, "slot", "My playlist")
        val pinned = HomeLayout.restore(listOf(other)).toggle(pick.pin)
        val saved = Pins.encode(pinned.pins)
        val restored = HomeLayout.restore(Pins.decode(saved))
        assertEquals(listOf("one", "two"), pick.tracks.map { it.id })
        val queue = QueueSnapshot(pick.tracks, 1, 17500, 0, null).recoveryBytes()
        val source = BrowseSource(Destination.Home, restored.pins.last())
        val opened = source.load(session, restored).page!!
        assertEquals(listOf("new", "two"), opened.tracks.map { it.id })
        assertEquals(listOf(0, null, 1), opened.mix!!.entries.map { it.queueIndex })
        assertEquals("First", opened.mix!!.entries.first().sample!!.title)
        assertEquals(listOf("flac", "opus"), opened.tracks.map { it.format })
        val song = opened.tracks.first()
        assertEquals("album:$group", song.albumPin?.libraryRadio?.id)
        assertEquals(197.0, song.durationSeconds!!, 0.0)
        val stream = session.stream(song, StreamQuality(Codec.MP3, 320))
        assertEquals("$server/api/v3/stream/local/new?format=mp3&max_bitrate=320", stream.url.toString())
        val updated = restored.refreshDailyMixes(emptyList(), opened.dailyMix)
        assertEquals(listOf("My playlist", "Next day"), Pins.decode(Pins.encode(updated.pins)).map { it.title })
        assertEquals(updated.pins, restored.refreshDailyMixes(listOf(Pick(opened.dailyMix!!, ""))).pins)
        val missing = source.load(session, updated).page!!
        assertTrue(missing.tracks.isEmpty())
        assertSame(updated, updated.refreshDailyMixes(emptyList(), missing.dailyMix))
        val resumed = QueueSnapshot.decode(queue)!!
        assertEquals(pick.tracks, resumed.tracks)
        assertEquals(1, resumed.index)
        assertEquals(17500L, resumed.offsetMs)
        assertEquals(List(3) { "/dn/api/v3/discover" }, calls.drop(3).map { it.url.encodedPath })
    }

    @Test fun mixAdvanceReportsOneEligibleStopBeforeTheNextStart() = runBlocking {
        val accepted = """{"accepted":true}"""
        val account = fixture(supported, grant, ok, accepted, accepted, accepted, accepted).link("TV") {}
        val first = Listen("one")
        val second = Listen("two")
        listOfNotNull(
            first.sample(0, 0, 12000, true),
            first.sample(5000, 5500, 12000, true),
            first.sample(11500, 0, 0, false, stop = true, ended = true),
            first.sample(11500, 0, 0, false, stop = true, ended = true),
            second.sample(11500, 0, 12000, true)
        ).forEach { account.report(it) }
        val reports = calls.drop(3)
        assertEquals(listOf("start", "progress", "stop", "start").map { "/dn/api/v3/playback/" + it },
            reports.map { it.url.encodedPath })
        val bodies = reports.map {
            val buffer = okio.Buffer()
            it.body!!.writeTo(buffer)
            org.json.JSONObject(buffer.readUtf8())
        }
        assertEquals(listOf("one", "one", "one", "two"), bodies.map { it.getString("track_id") })
        assertTrue(bodies.all { it.getString("device") == "TV" && it.getString("source") == "local" })
        val stop = bodies.single { it.has("ignore_scrobble") }
        assertFalse(stop.getBoolean("ignore_scrobble"))
        assertEquals(12000L, stop.getLong("position_ms"))
    }

    @Test fun onlyConfirmedHistoryRefreshesListeningFilters() = runBlocking {
        val counted = """{"accepted":true,"scrobbled":true}"""
        val session = fixture(counted, counted, "{}", """{"accepted":true,"scrobbled":false}""",
            """{"accepted":true,"scrobbled":1}""", """{"accepted":false,"scrobbled":true}""", "", counted).Session("test", "TV")
        for (kind in listOf(Listen.Kind.Start, Listen.Kind.Progress) + List(6) { Listen.Kind.Stop }) {
            val recorded = session.report(Listen.Event(kind, org.json.JSONObject()))
            assertEquals(calls.size == 8, recorded)
        }
        assertEquals(8, calls.size)
        val tracks = BrowseSource(Destination.Tracks, account = AccountRules())
        assertFalse(tracks.usesPlayHistory)
        for (field in listOf(RuleField.Last, RuleField.Plays)) {
            val filtered = tracks.copy(account = AccountRules(listOf(RuleField.Favorite.rule(), field.rule()), any = true))
            assertTrue(filtered.usesPlayHistory)
            assertFalse(filtered.copy(destination = Destination.Artists).usesPlayHistory)
        }
    }

    @Test fun rejectedReportIsNotTreatedAsSuccessOrAutomaticallyRetried() = runBlocking {
        val account = fixture("missing").Session("test", "TV")
        val error = runCatching { account.report(Listen("one").sample(0, 0, 12000, true)!!) }.exceptionOrNull()
        assertTrue(error is java.io.IOException)
        assertEquals(1, calls.size)
    }

    @Test fun isolatePinsAndRefreshDailyMix() = runBlocking {
        val response = """{"sections":[{"content":{"shape":"mixes","mixes":[
            {"id":"slot","name":"Today","tracks":[{"local_track_id":"new","title":"New track"}]}]}}]}"""
        val account = fixture(supported, grant, ok, """{"id":"first"}""", """{"id":"second"}""", response, "{}")
            .link("Living room") {}
        assertNotEquals(account.homeKey(), account.homeKey())
        val current = account.open(Pin(Kind.Mix, "slot", "Yesterday")).tracks.single()
        assertEquals("new", current.id)
        account.report(Listen(current.id).sample(0, 0, 1000, true)!!)
        assertEquals("$server/api/v3/playback/start", calls.last().url.toString())
        assertEquals("Bearer test", calls.last().header("Authorization"))
        assertEquals("POST", calls.last().method)
    }

    @Test fun continuationKeepsSourceAndRejectsDuplicates() = runBlocking {
        val content = """{"items":[{"id":"a","title":"One","album_id":"A","artist_name":"Artist","album_title":"Test"},
            {"id":"b","title":"Two","album_id":"A","artist_name":"Artist","album_title":"Test"}]}"""
        val account = fixture(supported, grant, ok, content).link("TV") {}
        val next = Continuation("x+y", false, false, Pin(Kind.Album, "A", "Test"))
        val page = next.load(account)
        assertEquals("A", calls.last().url.queryParameter("album_id"))
        assertEquals("x+y", calls.last().url.queryParameter("after"))
        assertEquals(listOf("b"), extendQueue(page.tracks.take(1), page).map { it.id })
        assertTrue(extendQueue(page.tracks, page).isEmpty())
    }

    @Test fun librarySearchKeepsParentAndQueueSeparate() = runBlocking {
        val albums = """{"items":[{"id":"a","title":"Blue","artist_name":"One"}],"next":"x+y"}"""
        val account = fixture(supported, grant, ok, albums, """{"items":[]}""", """{"items":[]}""", """{"items":[]}""")
            .link("TV") {}
        val layout = HomeLayout.restore()
        val list = BrowseSource(Destination.Albums, query = " A+B & C ")
        val page = list.load(account, layout)
        assertEquals("A+B & C", calls.last().url.queryParameter("q"))
        assertNull(list.continuation(page.next))
        list.load(account, layout, page.next)
        assertEquals("x+y", calls.last().url.queryParameter("after"))
        val opened = list.copy(detail = page.picks.single().pin)
        opened.load(account, layout)
        assertNull(calls.last().url.queryParameter("q"))
        assertEquals("a", calls.last().url.queryParameter("album_id"))
        val queue = BrowseSource(Destination.Favorites, query = "Rock + Pop").continuation("a+b")!!
        queue.load(account)
        assertEquals("Rock + Pop", calls.last().url.queryParameter("q"))
        assertEquals("true", calls.last().url.queryParameter("favorites"))
    }

    @Test fun genresAndLyrics() = runBlocking {
        val account = fixture(supported, grant, ok,
            """{"items":[{"name":"R&B/Soul","track_count":7},{"name":"Rock","track_count":3}]}""",
            """{"items":[]}""", """{"lines":[{"text":"A"},{"text":"B"}]}""").link("TV") {}
        val genre = BrowseSource(Destination.Genres, query = "soul").load(account, HomeLayout.restore()).picks.single().pin
        assertEquals("7 tracks", genre.detail)
        account.open(genre)
        assertEquals("R&B/Soul", calls.last().url.queryParameter("genre"))
        assertEquals("A\nB", account.lyrics(Track("1", "Title", "Artist", "", "")).joinToString("\n") { it.text })
        assertEquals("$server/api/v3/library/tracks/1/lyrics", calls.last().url.toString())
    }

    @Test fun sessionRoundTripAndSignOut() = runBlocking {
        val account = fixture(supported, grant, ok, "logout").link("TV") {}
        account.saveToVault {
            val restored = DroppedNeedle.restore(it, "otohari-tv")
            val stream = restored.stream(Track("1", "", "", "", ""))
            assertEquals("$server/api/v3/stream/local/1", stream.url.toString())
            assertEquals("Bearer test", stream.header("Authorization"))
            assertThrows(IllegalArgumentException::class.java) { DroppedNeedle.restore(it, "otohari") }
        }
        account.revoke()
        assertEquals("$server/api/v3/auth/logout", calls.last().url.toString())
        assertEquals("POST", calls.last().method)
        assertEquals("Bearer test", calls.last().header("Authorization"))
    }

    @Test fun queuePositionsKeepDuplicateTracks() {
        assertEquals(2, queueInsertion(5, 1, true))
        assertEquals(5, queueInsertion(5, 1, false))
        assertEquals(5, queueInsertion(5, 4, true))
        assertThrows(IllegalArgumentException::class.java) { queueInsertion(1, 2, true) }
    }

    @Test fun favoriteStatusRecoversStalePlaylistMetadataByFileId() = runBlocking {
        val song = Track("x", "Imported title", "", "", "old")
        val empty = """{"items":[]}"""
        val session = fixture(empty, """{"items":[{"id":"x","favorite":true}]}""",
            empty, empty, """{"items":[{"id":"y","favorite":true},{"id":"x","favorite":false}]}"""
        ).Session("test", "Phone")
        assertEquals(true, session.favoriteStatus(song))
        assertNull(calls[1].url.queryParameter("q"))
        assertEquals("old", calls[1].url.queryParameter("album_id"))
        assertEquals(false, session.favoriteStatus(song))
        assertNull(calls[4].url.queryParameter("album_id"))
        assertEquals(song.title, calls[4].url.queryParameter("q"))
    }

    @Test fun favoriteStatusRequiresOneExactLocalMatch() = runBlocking {
        val song = Track("a_b", "Live + Demo", "", "", "copy")
        val account = fixture(
            """{"items":[{"id":"other","favorite":false},{"id":"a_b","favorite":true}]}""",
            """{"items":[{"id":"a_b","favorite":false}]}""",
            """{"items":[{"id":"other","favorite":true}]}""",
            """{"items":[]}""", """{"items":[]}""",
            """{"items":[{"id":"a_b","favorite":1}]}""",
            """{"items":[{"id":"a_b","favorite":false},{"id":"a_b","favorite":true}]}"""
        ).Session("test", "TV")
        assertEquals(true, account.favoriteStatus(song))
        assertEquals("copy", calls.single().url.queryParameter("album_id"))
        assertEquals(song.title, calls.single().url.queryParameter("q"))
        assertEquals(false, account.favoriteStatus(song))
        repeat(3) { assertNull(account.favoriteStatus(song)) }
        assertNull(account.favoriteStatus(song.copy(albumId = "", title = "")))
        assertEquals(7, calls.size)
        assertTrue(calls.all { it.method == "GET" && it.url.encodedPath == "/dn/api/v3/library/tracks" })
    }

    @Test fun preferencesAreScopedAndFollowMergedIds() = runBlocking {
        val track = Track("a_b", "Song", "Artist", "Album", "a")
        val account = fixture(supported, grant, ok, """{"tracks":{"a_b":2}}""",
            """{"kind":"track","item_id":"merged","rating":5}""",
            """{"kind":"track","item_id":"merged","favorited":false}""",
            """{"kind":"track","item_id":"merged","rating":0}""").link("Phone") {}
        assertEquals(2, account.rating(track))
        assertEquals("$server/api/v3/ratings/lookup", calls.last().url.toString())
        assertEquals(5, account.rate(track, 5))
        assertEquals("$server/api/v3/ratings/track/a_b", calls.last().url.toString())
        assertEquals("PUT", calls.last().method)
        assertFalse(account.favorite(track, false))
        assertEquals("$server/api/v3/favorites/track/a_b", calls.last().url.toString())
        assertEquals("Bearer test", calls.last().header("Authorization"))
        assertEquals(0, account.rate(track, 0))
        assertThrows(IllegalArgumentException::class.java) { runBlocking { account.rate(track, 6) } }
        assertEquals(7, calls.size)
    }

    @Test fun similarPinsUseFreshLocalMatchesAndTimedLyrics() = runBlocking {
        val matches = """{"tracks":[{"track_id":"seed"},{"track_id":"bad/id"},
            {"track_id":"local","title":"One","album_id":"A"},{"track_id":"local"}]}"""
        val account = fixture(supported, grant, ok, matches,
            """{"lines":[{"text":"A","start_seconds":2.75},{"text":"B","start_seconds":-1}]}""").link("TV") {}
        val pin = Track("seed", "Song", "Artist", "Album", "a").similarPin
        val match = account.open(pin).tracks.single()
        assertEquals("local", match.id)
        assertEquals("$server/api/v3/library/tracks/seed/similar?limit=30", calls.last().url.toString())
        val lines = account.lyrics(match)
        assertEquals(2750L, lines.first().startMs)
        assertNull(lines.last().startMs)
    }


    @Test fun trackFilterSurvivesShufflePagingAndQueueRestore() = runBlocking {
        val page = """{"items":[{"id":"song","title":"One","album_id":"a","artist_name":"Artist","album_title":"Album"}],"next":"random+x"}"""
        val account = fixture(supported, grant, ok, page, page, """{"items":[]}""", page).link("TV") {}
        val filter = TrackFilter(true, 3, true, Encoding.Lossless, TrackSort.Plays, true)
        val source = BrowseSource(Destination.Tracks, query = "group", filter = filter)
        source.load(account, HomeLayout.restore())
        assertEquals("server_plays", calls.last().url.queryParameter("sort"))
        assertEquals("desc", calls.last().url.queryParameter("order"))
        val (songs, next) = source.shuffled(account)
        val state = QueueSnapshot(songs, 0, 75, 0, next)
        val resumed = requireNotNull(QueueSnapshot.decode(state.encode())?.next)
        assertEquals(filter, resumed.filter)
        resumed.load(account)
        val url = calls.last().url
        assertEquals(listOf("random"), url.queryParameterValues("sort"))
        assertNull(url.queryParameter("order"))
        assertEquals("group", url.queryParameter("q"))
        assertEquals("random+x", url.queryParameter("after"))
        assertEquals("3", url.queryParameter("rating"))
        assertEquals("at_most", url.queryParameter("rating_mode"))
        assertEquals("flac,alac,wav,ape,wv", url.queryParameter("formats"))
        assertEquals("with", url.queryParameter("format_mode"))
        assertEquals(listOf("true"), url.queryParameterValues("favorites"))
        val old = org.json.JSONObject(String(state.encode()))
        old.getJSONObject("next").remove("filter")
        assertEquals(TrackFilter(), QueueSnapshot.decode(old.toString().toByteArray())?.next?.filter)
        source.copy(detail = Pin(Kind.Album, "a", "A")).load(account, HomeLayout.restore())
        assertNull(calls.last().url.queryParameter("formats"))
        assertNull(calls.last().url.queryParameter("rating"))
    }

    @Test fun homeTrackFiltersUseSeparateQueriesAndRespectOrder() = runBlocking {
        val page = """{"items":[{"id":"song","title":"One","album_id":"a","artist_name":"Artist","album_title":"Album"}]}"""
        val account = fixture(supported, grant, ok, page, page).link("TV") {}
        val shelves = account.homePicks(listOf(HomeShelf.Rated, HomeShelf.Shuffle, HomeShelf.Rated))
        assertEquals(listOf("Four stars and up", "Library shuffle"), shelves.picks.map { it.shelf })
        assertEquals("4", calls[3].url.queryParameter("rating"))
        assertEquals("at_least", calls[3].url.queryParameter("rating_mode"))
        assertEquals("date_added", calls[3].url.queryParameter("sort"))
        assertEquals("random", calls[4].url.queryParameter("sort"))
        assertNull(calls[4].url.queryParameter("rating"))
    }

    @Test fun libraryMixFiltersSeedsAndReplansFromThePinnedDefinition() = runBlocking {
        val band = "ab000000-1111-4444-aaaa-111111111111"
        val album = "ab000000-1111-4444-aaaa-222222222222"
        val api = fixture("""{"items":[{"name":"No ID"},{"name":"Various Artists","artist_mbid":"89ad4ac3-39f7-470e-963a-56509c546377"},
            {"name":"Band","artist_mbid":"$band"},{"name":"Other","artist_mbid":"$band"}],"next":"p+2"}""",
            """{"items":[{"title":"Record","artist_mbid":"$band","artist_name":"Band","release_group_mbid":"$album"}]}""",
            """{"tracks":[{"track_name":"Local","in_library":true,"local_file_id":"1"},
              {"in_library":false,"local_file_id":"2"},{"in_library":true,"local_file_id":"1"}]}""")
        val session = api.Session("test", "TV")
        val artists = session.mixSeeds(MixMode.Artists, " A & B ", "p+1")
        assertEquals("A & B", calls.first().url.queryParameter("q"))
        assertEquals("p+1", calls.first().url.queryParameter("after"))
        assertEquals("p+2", artists.next)
        assertEquals(band, artists.seeds.single().id)
        val records = session.mixSeeds(MixMode.Albums, "Record")
        val mix = LibraryMix("Road", MixMode.Albums, records.seeds)
        val layout = HomeLayout.restore().saveMix(mix).toggle(mix.pin)
        val source = BrowseSource(Destination.Home, mix.pin)
        assertEquals("1", source.load(session, layout).page!!.tracks.single().id)
        val body = org.json.JSONObject(okio.Buffer().also { calls.last().body!!.writeTo(it) }.readUtf8())
        assertEquals("library", body.getString("mode"))
        assertEquals(25, body.getInt("count"))
        assertEquals("items", body.getString("seed_type"))
        val item = body.getJSONArray("items").getJSONObject(0)
        assertEquals(band, item.getString("artist_mbid"))
        assertEquals(album, item.getString("album_mbid"))
        assertEquals("Record", item.getString("album_name"))
        assertTrue(runCatching { source.load(session, layout.removeMix(mix)) }.isFailure)
        assertEquals(3, calls.size)
    }

    @Test fun mixStorageAndPinLifecycle() {
        val seeds = (1..9).map {
            val id = java.util.UUID.randomUUID().toString()
            MixSeed(id, "Band", "Band", id)
        }
        val mix = LibraryMix("Daily", MixMode.Artists, seeds.take(8))
        assertTrue(runCatching { mix.copy(seeds = seeds) }.isFailure)
        assertTrue(runCatching { mix.copy(seeds = seeds + seeds) }.isFailure)
        assertTrue(runCatching { mix.copy(seeds = listOf(seeds.first(), seeds.first())) }.isFailure)
        assertTrue(runCatching { mix.copy(seeds = emptyList()) }.isFailure)
        assertTrue(runCatching { mix.copy(title = "a".repeat(121)) }.isFailure)
        val daily = Pin(Kind.Mix, mix.id, mix.title)
        val original = HomeLayout.restore(listOf(daily)).saveMix(mix)
        assertEquals(listOf(daily), original.pins)
        val renamed = mix.copy(title = "Trip")
        val next = original.toggle(mix.pin).saveMix(renamed)
        assertEquals(listOf(daily, renamed.pin), Pins.decode(Pins.encode(next.pins)))
        assertEquals(listOf(renamed), LibraryMix.decode(LibraryMix.encode(next.mixes)))
        assertEquals(listOf(daily), next.removeMix(renamed).pins)
        assertEquals(next, next.removeMix(mix))
        assertTrue(runCatching { LibraryMix.decode(LibraryMix.encode(listOf(mix, renamed))) }.isFailure)
    }

    @Test fun lastMixPlanKeepsLocalOrderAndExpiresOnSeedChange() {
        val seeds = (1..2).map {
            val id = java.util.UUID.randomUUID().toString()
            MixSeed(id, "Band", "Band", id)
        }
        val mix = LibraryMix("Trip", MixMode.Artists, seeds)
        val songs = listOf("c", "b", "a").map { Track(it, it, "", "", "") }
        val local = songs.filter { it.id != "b" }.associateBy { it.id }
        val layout = HomeLayout.restore().saveMix(mix).rememberMix(mix, songs)
            .saveMix(mix.copy(title = "Travel"))
        val restored = LibraryMix.decode(LibraryMix.encode(layout.mixes)).single()
        assertEquals(listOf("c", "a"), restored.downloaded(local).map { it.id })
        val changed = layout.saveMix(restored.copy(seeds = seeds.take(1))).rememberMix(mix, songs)
        assertTrue(changed.mixes.single().downloaded(local).isEmpty())
    }

    @Test fun artistProfileAndLibraryReleasesAreSeparateFromPlayablePages() = runBlocking {
        val id = "ab000000-1111-4444-aaaa-111111111111"
        val album = """{"items":[{"id":"1","artist_name":"Others","title":"Collection"}],"next":"p2"}"""
        val api = fixture("""{"id":"a","artist_mbid":"$id","track_count":3,"album_count":0}""",
            """{"tags":["pop"," pop ","soul"],"country":"US"}""", """{"description":" Biography "}""",
            album, """{"items":[{"id":"guest","album_id":"1","title":"Song","album_title":"Collection","artist_name":"Singer"},
                {"id":"other","album_id":"wrong","title":"Wrong","album_title":"Elsewhere","artist_name":"Singer"}],"next":"t2"}""",
            """{"items":[{"id":"guest","album_id":"1","title":"Song","album_title":"Collection","artist_name":"Singer"}]}""",
            album, """{"similar_artists":[{"name":"Remote"},{"name":"Self","local_id":"a"},
                {"name":"Local","local_id":"b"},{"name":"Local copy","local_id":"b"}]}""")
        val session = api.Session("test", "TV")
        val artist = Pin(Kind.Artist, "a", "Singer", seed = RadioSeed(id, null, null, null))
        val profile = session.artistProfile(artist)
        assertEquals("US · 0 albums · 3 tracks", profile.summary)
        assertEquals("Biography", profile.biography)
        assertEquals(listOf("pop", "soul"), profile.tags)
        assertEquals("artist:$id", profile.radio?.id)
        val source = BrowseSource(Destination.Home, artist, artistSection = ArtistSection.Appearances)
        val layout = HomeLayout.restore()
        val page = source.load(session, layout)
        assertEquals("Collection", page.picks.single().pin.title)
        assertTrue(calls[3].url.encodedPath.endsWith("/library/artists/a/appearances"))
        assertEquals("6", calls[3].url.queryParameter("limit"))
        assertEquals("p2", page.next)
        assertEquals("guest", page.page!!.tracks.single().id)
        assertEquals("t2", calls.last().url.queryParameter("after"))
        assertEquals("a", calls.last().url.queryParameter("artist_id"))
        assertEquals("1", calls.last().url.queryParameter("album_id"))
        assertNull(source.continuation(page.next))
        assertTrue(runCatching { source.shuffled(session) }.isFailure)
        source.copy(artistSection = ArtistSection.Albums).load(session, layout, "p1")
        assertTrue(calls.last().url.encodedPath.endsWith("/library/artists/a/albums"))
        assertEquals("p1", calls.last().url.queryParameter("after"))
        val related = source.copy(artistSection = ArtistSection.Related).load(session, layout)
        assertEquals("b", related.picks.single().pin.id)
    }

    @Test fun artistPersonalTracksStayScopedWhenShuffledAndPaged() = runBlocking {
        val rows = """{"items":[{"id":"song","title":"Song","album_id":"r","artist_name":"Artist","album_title":"Record"}],"next":"order"}"""
        val session = fixture(rows, rows, """{"items":[]}""").Session("test", "TV")
        val source = BrowseSource(Destination.All, Pin(Kind.Artist, "a", "Artist"), "other", artistSection = ArtistSection.Favorites)
        source.load(session, HomeLayout.restore())
        assertEquals("true", calls.last().url.queryParameter("favorites"))
        val (_, more) = source.copy(artistSection = ArtistSection.Rated).shuffled(session)
        more!!.load(session)
        val url = calls.last().url
        assertEquals("order", url.queryParameter("after"))
        assertEquals("a", url.queryParameter("artist_id"))
        assertEquals("random", url.queryParameter("sort"))
        assertEquals("1", url.queryParameter("rating"))
        assertEquals("at_least", url.queryParameter("rating_mode"))
        assertNull(url.queryParameter("favorites"))
        assertNull(url.queryParameter("q"))
    }

    @Test fun profileCopyIsAnExplicitReadWithNoHistoryOrWrite() = runBlocking {
        val api = fixture("""{"theme":"dark","custom_css":{"enabled":true,"text":":root{--color-primary:#ace}"}}""",
            """{"theme":"light","custom_css":{"enabled":false,"text":":root{--color-primary:#000}"}}""",
            """{"theme":"system"}""","missing")
        val session = api.Session("test", "TV")
        assertEquals(0xaaccee, session.profileTheme(false)?.profile?.accent)
        assertEquals(DeviceTheme(ThemePreset.Light), session.profileTheme(false))
        assertEquals(DeviceTheme(ThemePreset.System), session.profileTheme(true))
        assertTrue(runCatching { session.profileTheme(true) }.isFailure)
        assertEquals(4, calls.size)
        assertTrue(calls.all { it.method == "GET" && it.url.encodedPath.endsWith("/me/appearance") })
    }

    @Test fun albumMetadataFeedbackAndFlamesUseIndependentIdentifiers() = runBlocking {
        val group = "ab000000-1111-4444-aaaa-111111111111"
        val a = "ab000000-1111-4444-aaaa-222222222222"
        val b = "ab000000-1111-4444-aaaa-333333333333"
        val api = fixture("""{"id":"album","artist_id":"band","artist_name":"Band","release_group_mbid":"$group","track_count":2,"year":2000,"place":"waiting"}""",
            "missing", """{"summary":" Notes ","tags":[{"name":"pop"},"Pop"," rock "]}""",
            """{"items":[{"id":"tr_a","title":"Song","album_id":"album","album_title":"LP","artist_name":"Band",
                "disc_number":2,"track_number":3,"recording_mbid":"$a"},
                {"id":"tr_b","title":"Song B","album_id":"album","album_title":"LP","artist_name":"Band","recording_mbid":"$b"}]}""",
            """{"tracks":{"tr_a":4}}""", """{"track_popularity_flames":"off"}""", """{"track_popularity_flames":"all"}""",
            """{"recordings":{"$a":{"listens":90,"listeners":11},"$b":{"listens":400,"listeners":1}}}""")
        val session = api.Session("test", "TV")
        val pin = Pin(Kind.Album, "album", "LP")
        val profile = session.albumProfile(pin)
        assertEquals("band", profile.artist?.id)
        assertEquals("2000 · 2 tracks", profile.stats)
        assertEquals(AlbumPlace.Waiting, profile.place)
        val notes = session.albumNotes(profile.group!!)
        assertTrue(calls.last().url.encodedPath.endsWith("/albums/$group/lastfm"))
        assertEquals("Notes", notes.summary)
        assertEquals(listOf("pop", "rock"), notes.tags)
        val rows = session.open(pin).tracks
        assertEquals(2, rows.first().discNumber)
        assertEquals(3, rows.first().trackNumber)
        assertEquals(mapOf("tr_a" to 4, "tr_b" to 0), session.ratings(rows))
        assertTrue(session.albumFlames(rows).isEmpty())
        assertTrue(calls.last().url.encodedPath.endsWith("/me/appearance"))
        val popularity = session.albumPopularity(rows, includeListens = true)
        assertEquals(mapOf("tr_a" to Flame.Standout), popularity.flames)
        assertEquals(mapOf("tr_a" to 90L, "tr_b" to 400L), popularity.listens)
        assertEquals(rows.reversed(), AlbumTrackOrder.Most.ordered(rows, popularity.listens))
        assertEquals(rows, AlbumTrackOrder.Fewest.ordered(rows, popularity.listens))
        assertEquals(rows, AlbumTrackOrder.Most.ordered(rows, mapOf("tr_a" to 2L, "tr_b" to 2L)))
        assertEquals(rows.reversed(), AlbumTrackOrder.Fewest.ordered(rows, mapOf("tr_b" to 0L)))
        assertTrue(calls.last().url.encodedPath.endsWith("/albums/track-popularity"))
    }

    @Test fun albumCountAvailabilityDistinguishesPendingAndUnreportedTracks() {
        val tracks = listOf("a", "b", "c").map { Track(it, it, "Artist", "Album", "record01", 60.0) }
        val partial = mapOf("a" to 0L, "c" to 4L)
        fun status(offline: Boolean = false, paged: Boolean = false, loading: Boolean = false,
                   counts: Map<String, Long> = partial) =
            AlbumListenStatus.resolve(offline, paged, loading, tracks, counts)
        assertEquals(AlbumListenStatus.Offline, status(offline = true, paged = true))
        assertEquals(AlbumListenStatus.Paged, status(paged = true, loading = true))
        assertEquals(AlbumListenStatus.Loading, status(loading = true))
        assertEquals(AlbumListenStatus.Missing, status(counts = mapOf("other" to 45L)))
        assertEquals(AlbumListenStatus.Partial, status())
        assertEquals(AlbumListenStatus.Ready, status(counts = partial + ("b" to 5L)))
        assertEquals(listOf("c", "a", "b"), AlbumTrackOrder.Most.ordered(tracks, partial).map { it.id })
        assertEquals(listOf("a", "c", "b"), AlbumTrackOrder.Fewest.ordered(tracks, partial).map { it.id })
        assertEquals(listOf(AlbumListenStatus.Partial, AlbumListenStatus.Ready), AlbumListenStatus.entries.filter { it.canSort })
        for (language in AppLanguage.entries) {
            assertEquals(6, AlbumListenStatus.entries.map { language[it.label] }.toSet().size)
            assertEquals(4, AlbumTrackOrder.entries.map { language[it.title] }.toSet().size)
        }
    }

    @Test fun albumTiersDistinguishStandoutsFromListenerOutliers() {
        val counts = org.json.JSONObject("""{"a":{"listens":80000,"listeners":12000},
            "b":{"listens":90000,"listeners":100},"c":{"listens":12,"listeners":10},
            "d":{"listens":-1,"listeners":50000}}""")
        assertEquals(emptyMap<String, Flame>(), popularity(listOf("a"), counts, "all"))
        val ids = listOf("a", "b", "c", "d")
        assertEquals(mapOf("b" to Flame.Standout), popularity(ids, counts, "standouts"))
        assertEquals(mapOf("b" to Flame.Standout, "a" to Flame.WidelyPlayed), popularity(ids, counts, "all"))
    }

    @Test fun trackRatingLookupsRespectBatchBoundaries() = runBlocking {
        val session = fixture("""{"tracks":{"track_1":2}}""", """{"tracks":{"track_1001":5}}""").Session("test", "TV")
        val ratings = session.ratings((1..1001).map { Track("track_$it", "", "", "", "") })
        assertEquals(2, calls.size)
        assertEquals(2, ratings["track_1"])
        assertEquals(0, ratings["track_1000"])
        assertEquals(5, ratings["track_1001"])
    }

    @Test fun artistPhotosFallbackToLibraryArtworkOnMissingCover() = runBlocking {
        val id = "ab000000-1111-4444-aaaa-111111111111"
        val session = fixture("missing", "mosaic", "image").Session("test", "TV")
        val pin = Pin(Kind.Artist, "local", "Artist", seed = RadioSeed(id, null, null, null))
        assertEquals("mosaic", session.artistImage(pin)?.decodeToString())
        assertTrue(calls.first().url.encodedPath.endsWith("/covers/artist/$id"))
        assertTrue(calls.last().url.encodedPath.endsWith("/library/artists/local/artwork"))
        assertEquals("image", session.artistImage(pin)?.decodeToString())
        assertEquals(3, calls.size)
    }

    private val smart = """{"id":"s","name":"Stars","min_rating":3,"track_count":2,"cover_urls":[]}"""
    @Test fun matchAnyStaysInsideFavoritesAndSearchWhenSaved() = runBlocking {
        fun page(vararg ids: String) = ids.joinToString(",", """{"items":[""", "]}") { smartSong(it) }
        val rows = listOf(page("a"), page("a", "b"), page("c"))
        val api = fixture(*(rows + rows).toTypedArray()).Session("test", "TV")
        val source = BrowseSource(Destination.Favorites, query = " A + B ", filter = TrackFilter(rating = 4),
            matchAny = true, conditions = mapOf(Condition.Genre to "R&B", Condition.From to "1995"))
        val page = source.load(api, HomeLayout.restore())
        assertEquals(listOf("a", "b", "c"), page.page!!.tracks.map { it.id })
        assertNull(page.next)
        assertNull(source.continuation("unrelated"))
        assertTrue(runCatching { source.shuffled(api) }.isFailure)
        val saved = DeviceList("Test", source.playlistRules)
        assertNull(saved.rules.accountRating)
        assertEquals(SearchScope(true, "A + B"), saved.rules.scope)
        val restored = DeviceList.decode(DeviceList.encode(listOf(saved))).single()
        assertEquals(saved, restored)
        assertEquals(page.page!!.tracks.map { it.id }, api.resolveSmart(rules = restored.rules).map { it.id })
        for (call in calls) {
            assertEquals("true", call.url.queryParameter("favorites"))
            assertEquals("A + B", call.url.queryParameter("q"))
        }
        assertEquals("4", calls[0].url.queryParameter("rating"))
        assertEquals("R&B", calls[1].url.queryParameter("genre"))
        assertNull(calls[2].url.queryParameter("rating"))
    }

    @Test fun combinedFilterPreservesSortHistoryAndSimplePaging() = runBlocking {
        val rows = """{"items":[{"id":"a","title":"Song","artist_name":"Band","album_title":"Album","album_id":"a","year":2001},
            {"id":"b","title":"Song","artist_name":"Band","album_title":"Album","album_id":"a","year":1990}],
            "play_stats":{"a":{"play_count":3},"b":{"play_count":2}}}"""
        val api = fixture(rows).Session("test", "TV")
        val source = BrowseSource(Destination.Tracks, filter = TrackFilter(sort = TrackSort.Plays, descending = true),
            conditions = mapOf(Condition.Min to "2", Condition.From to "2000", Condition.Without to "mp3"))
        assertEquals(listOf("a"), source.load(api, HomeLayout.restore()).page!!.tracks.map { it.id })
        val url = calls.single().url
        assertEquals("server_plays", url.queryParameter("sort"))
        assertEquals("desc", url.queryParameter("order"))
        assertEquals("true", url.queryParameter("include_play_stats"))
        assertEquals("without", url.queryParameter("format_mode"))
        assertEquals("mp3", url.queryParameter("formats"))
        val simple = BrowseSource(Destination.Tracks, filter = TrackFilter(rating = 4), matchAny = true)
        assertNotNull(simple.continuation("more"))
        assertEquals(4, simple.playlistRules.accountRating)
        val invalid = simple.copy(conditions = mapOf(Condition.Genre to ""))
        assertTrue(runCatching { invalid.load(api, HomeLayout.restore()) }.isFailure)
        assertEquals(1, calls.size)
    }

    private fun smartSong(id: String, year: Int = 1998) =
        """{"id":"$id","title":"Song","artist_name":"Band","album_title":"Album","album_id":"a","year":$year,"duration_seconds":13.8}"""

    @Test fun groupedPreviewUsesLibraryOrderAndSeparateGenreCursorsInsideFavorites() = runBlocking {
        val first = """{"items":[${smartSong("a")},${smartSong("b")}],"next":"main"}"""
        val rock = """{"items":[${smartSong("b")}],"next":"rock"}"""
        val punk = """{"items":[${smartSong("b")},${smartSong("c")}]}"""
        val second = """{"items":[${smartSong("c")},${smartSong("d")}],"next":"unused"}"""
        val api = fixture(first, rock, punk, second, """{"items":[${smartSong("d")}]}""").Session("test", "TV")
        val alternative = SmartRules(any = true, extras = mapOf(Condition.Genre to "Rock"),
            groups = listOf(SmartRules(extras = mapOf(Condition.Genre to "Punk"))))
        val source = BrowseSource(Destination.Favorites, query = " Band ", filter = TrackFilter(rating = 5,
            sort = TrackSort.Added, descending = true), groups = listOf(alternative))
        assertNull(source.continuation("x"))
        val list = DeviceList("Both", source.playlistRules.copy(limit = 2))
        assertNull(list.rules.accountRating)
        val saved = DeviceList.decode(DeviceList.encode(listOf(list))).single()
        assertEquals(list, saved)
        assertEquals(listOf("b", "c"), api.previewSmart(saved.rules).map { it.id })
        assertEquals(5, calls.size)
        calls.forEach {
            assertEquals("GET", it.method)
            for ((key, value) in mapOf("q" to "Band", "favorites" to "true", "rating" to "5",
                "sort" to "date_added", "order" to "desc")) assertEquals(value, it.url.queryParameter(key))
        }
        assertEquals("Rock", calls[1].url.queryParameter("genre"))
        assertEquals("Punk", calls[2].url.queryParameter("genre"))
        assertEquals("main", calls[3].url.queryParameter("after"))
        assertEquals("rock", calls[4].url.queryParameter("after"))
    }

    @Test fun sortedAnyAndNestedHistoryKeepTheCorrectBooleanOperator() = runBlocking {
        val rows = """{"items":[${smartSong("a")},${smartSong("b",1990)},${smartSong("c")}],
            "play_stats":{"a":{"play_count":2},"b":{"play_count":2}}}"""
        val favorites = """{"items":[${smartSong("c")}]}"""
        val api = fixture(rows, favorites, rows, favorites).Session("test", "TV")
        val top = SmartRules(TrackFilter(favorites = true, sort = TrackSort.Artist), any = true,
            extras = mapOf(Condition.Min to "2", Condition.From to "1995"))
        assertEquals(listOf("a","b","c"), api.resolveSmart(rules = top).map { it.id })
        val grouped = top.copy(extras = emptyMap(), groups = listOf(SmartRules(extras = top.extras)))
        assertEquals(listOf("a","c"), api.resolveSmart(rules = grouped).map { it.id })
        assertEquals("true", calls[0].url.queryParameter("include_play_stats"))
        assertNull(calls[1].url.queryParameter("include_play_stats"))
    }

    @Test fun losslessAndFormatExclusionCannotOverwriteOneAnother() = runBlocking {
        val rows = """{"items":[${smartSong("a")},${smartSong("b")}]}"""
        val api = fixture(rows, rows, """{"items":[${smartSong("b")}]}""").Session("test", "TV")
        val rules = SmartRules(TrackFilter(encoding = Encoding.Lossless), extras = mapOf(Condition.Without to "wav"))
        assertEquals("b", api.resolveSmart(rules = rules).single().id)
        assertEquals("with", calls[1].url.queryParameter("format_mode"))
        assertEquals("without", calls[2].url.queryParameter("format_mode"))
    }

    @Test fun divergentGroupSnapshotFailsInsteadOfReplacingDownloads() = runBlocking {
        fun page(id: String, total: Int) = """{"items":[${smartSong(id)}],"total":$total}"""
        val api = fixture(page("a",1), page("x",1), page("a",1), page("a",1), page("a",2)).Session("test", "TV")
        val rules = SmartRules(any = true, groups = listOf("Rock","Punk").map { SmartRules(extras = mapOf(Condition.Genre to it)) })
        assertTrue(runCatching { api.resolveSmart(rules = rules, automatic = true) }.exceptionOrNull() is PlaylistChanged)
        assertTrue(runCatching { api.resolveSmart(rules = rules, automatic = true) }.isFailure)
        assertEquals(5, calls.size)
    }

    @Test fun groupValidationAndAccountCopyProtectLegacyRules() {
        val minimum = SmartRules(TrackFilter(rating = 4))
        assertEquals(4, minimum.accountRating)
        assertEquals(1, minimum.version)
        assertNull(minimum.copy(limit = 5).accountRating)
        assertFalse(minimum.copy(limit = 0).valid)
        assertFalse(minimum.copy(limit = 10001).valid)
        assertFalse(minimum.copy(groups = listOf(minimum.copy(limit = 3))).valid)
        assertFalse(minimum.copy(groups = listOf(SmartRules())).valid)
        assertFalse(minimum.copy(groups = List(128) { minimum }).valid)
        var deep = minimum
        repeat(7) { deep = SmartRules(groups = listOf(deep)) }
        assertTrue(deep.valid)
        assertFalse(SmartRules(groups = listOf(deep)).valid)
        val data = DeviceList.encode(listOf(DeviceList("Deep", deep)))
        assertTrue(runCatching { DeviceList.decode(data.replace("\"version\":3", "\"version\":1")) }.isFailure)
    }

    @Test fun previewStopsAtTenAndNeverEditsTheSource() = runBlocking {
        val rows = (1..12).joinToString(",") { smartSong("t$it") }
        val api = fixture("""{"items":[$rows],"next":"more"}""").Session("test", "TV")
        val list = DeviceList("Stars", SmartRules(TrackFilter(rating = 4)))
        assertEquals(10, api.previewSmart(list.rules).size)
        assertNull(list.rules.limit)
        assertEquals("GET", calls.single().method)
    }

    @Test fun negativeMembershipAndExactStarsUsePositiveDnQueries() = runBlocking {
        fun page(vararg ids: String) = ids.joinToString(",", """{"items":[""", "]}") { smartSong(it) }
        val api = fixture(page("a","b","c","d"), page("a","b"), page("c"),
            page("a","b","c","d"), page("a","b"), page("b","c")).Session("test", "TV")
        val excluded = SmartRules(extras = mapOf(Condition.NotGenre to "Pop", Condition.NotFavorite to "true"))
        assertEquals("d", api.resolveSmart(rules = excluded).single().id)
        assertEquals("Pop", calls[1].url.queryParameter("genre"))
        assertEquals("true", calls[2].url.queryParameter("favorites"))
        val exact = SmartRules(any = true, extras = mapOf(Condition.ExactRating to "4", Condition.Year to "2000"))
        assertEquals("b", api.resolveSmart(rules = exact).single().id)
        assertEquals("at_least", calls[4].url.queryParameter("rating_mode"))
        assertEquals("at_most", calls[5].url.queryParameter("rating_mode"))
        assertNull(exact.accountRating)
        assertNull(calls[3].url.queryParameter("include_play_stats"))
    }

    @Test fun exactPlayCountRequiresHistoryAndIncludesNeverPlayed() = runBlocking {
        val rows = """{"items":[${smartSong("a")},${smartSong("b")}],"play_stats":{"a":{"play_count":2}}}"""
        val api = fixture(rows).Session("test", "TV")
        assertEquals("b", api.resolveSmart(rules = SmartRules(extras = mapOf(Condition.Plays to "0"))).single().id)
        assertEquals("true", calls.single().url.queryParameter("include_play_stats"))
    }

    @Test fun filtersKeepBothLayoutsAndRejectIncompatibleEdits() {
        val section = FilteredSection(name = "On repeat", home = SectionSlot(2, ShelfDisplay(true, 4)),
            library = SectionSlot(5, ShelfDisplay(false, preview = false)))
        val saved = FilteredSection.encode(listOf(section))
        assertEquals(section, FilteredSection.decode(saved).single())
        assertEquals(section.library, section.placed(true, null).library)
        assertEquals(5, SectionSlot().style(SectionKind.Songs, true).capacity)
        assertFalse(section.copy(kind = SectionKind.Artists, order = SectionOrder.Year).valid)
        assertFalse(section.copy(rules = SmartRules(limit = 1)).valid)
        assertTrue(runCatching { FilteredSection.encode(listOf(section, section)) }.isFailure)
        assertTrue(runCatching { FilteredSection.decode("""{"version":2,"sections":[]}""") }.isFailure)
    }

    @Test fun sectionSearchCarriesFavoriteSortAcrossQueuePages() = runBlocking {
        val api = fixture("""{"items":[${smartSong("a")}],"next":"more"}""",
            """{"items":[${smartSong("b")}]}""").Session("test", "TV")
        val filter = TrackFilter(rating = 3, sort = TrackSort.Title, descending = true)
        val section = FilteredSection.from(BrowseSource(Destination.Favorites, query = " Band ", filter = filter))!!
            .copy(name = "Songs", library = SectionSlot(display = ShelfDisplay(false, preview = false)))
        assertNull(api.filterSample(section, true, true))
        assertNull(api.filterSample(section, false, false))
        assertTrue(calls.isEmpty())
        val sample = api.filterSample(section.copy(home = SectionSlot()), true, true)!!
        val next = sample.playback(api, 0).next!!
        assertEquals("b", next.load(api).tracks.single().id)
        for (call in calls) {
            assertEquals("true", call.url.queryParameter("favorites"))
            assertEquals("Band", call.url.queryParameter("q"))
            assertEquals("desc", call.url.queryParameter("order"))
            assertEquals("3", call.url.queryParameter("rating"))
        }
        assertEquals("more", calls.last().url.queryParameter("after"))
    }

    @Test fun collectionSectionsCarryScopeAndPageFilters() = runBlocking {
        val artist = FilteredSection(name = "Guests", kind = SectionKind.Artists, scope = ArtistScope.Contributors,
            order = SectionOrder.Albums, query = "Band")
        val album = FilteredSection(name = "Stars", kind = SectionKind.Albums, order = SectionOrder.Year,
            rules = SmartRules(filter = TrackFilter(favorites = true, rating = 4), extras = mapOf(Condition.Without to "mp3")))
        val api = fixture("""{"items":[{"id":"a","name":"Band","track_count":2}]}""",
            """{"items":[],"next":"second"}""", """{"items":[{"id":"b","title":"A","artist_name":"Band"}]}""").Session("test", "TV")
        assertEquals(1, api.filterSample(artist, false, false)!!.picks.size)
        assertEquals("contributors", calls.first().url.queryParameter("scope"))
        assertEquals("album_count", calls.first().url.queryParameter("sort"))
        val source = album.source(false)
        val page = source.load(api, HomeLayout.restore())
        assertEquals(1, source.load(api, HomeLayout.restore(), page.next).picks.size)
        assertEquals("second", calls.last().url.queryParameter("after"))
        for (call in calls.drop(1)) {
            assertEquals("true", call.url.queryParameter("favorites"))
            assertEquals("4", call.url.queryParameter("rating"))
            assertEquals("mp3", call.url.queryParameter("formats"))
            assertEquals("without", call.url.queryParameter("format_mode"))
            assertEquals("year", call.url.queryParameter("sort"))
        }
    }

    @Test fun sectionResolvesSelectedSongByIdentityAfterLibraryChanges() = runBlocking {
        fun page(vararg ids: String) = ids.joinToString(",", """{"items":[""", "]}") { smartSong(it) }
        val api = fixture(page("a","b"), page("b","a","c"), page("b")).Session("test", "TV")
        val section = FilteredSection(name = "Nineties", rules = SmartRules(extras = mapOf(Condition.From to "1995")),
            library = SectionSlot(display = ShelfDisplay(false, rows = 1)))
        val sample = api.filterSample(section, false, false)!!
        assertEquals(1, sample.picks.size)
        assertEquals(1, calls.size)
        val queue = sample.playback(api, 0)
        assertEquals(1, queue.index)
        assertEquals(3, queue.songs.size)
        assertTrue(runCatching { sample.playback(api, 0) }.exceptionOrNull() is PlaylistChanged)
    }

    @Test fun sectionDownloadsFollowRenamesAndKeepFilesForUnavailableFilters() = runBlocking {
        val filter = FilteredSection(name = "Old", query = "Band", favoritesOnly = true)
        val source = DownloadCollection.from(filter)
        val old = DownloadIndex(DownloadPolicy(listOf(source)), setOf("b"), mapOf(source.key to listOf("local")))
        val disk = DownloadIndex.decode(old.encode())
        val api = fixture("""{"items":[${smartSong("a")},${smartSong("b")}],"total":2}""").Session("test", "TV")
        val missing = api.downloadPlan(disk, emptyList())
        assertTrue(missing.incomplete)
        assertEquals(old.members, missing.index.members)
        assertTrue(calls.isEmpty())
        val edited = filter.copy(name = "My stars", rules = SmartRules(filter = TrackFilter(rating = 4)))
        val plan = api.downloadPlan(disk, emptyList(), listOf(edited))
        assertEquals("My stars", plan.index.policy.sources.single().name)
        assertEquals(listOf("a","b"), plan.index.members[source.key])
        assertEquals(listOf("a"), plan.wanted.map { it.id })
        assertEquals("Band", calls.single().url.queryParameter("q"))
        assertEquals("true", calls.single().url.queryParameter("favorites"))
        assertEquals("4", calls.single().url.queryParameter("rating"))
    }

    @Test fun artistFilterDownloadsExpandAllPagesAndDeduplicateSharedSongs() = runBlocking {
        val row = FilteredSection(name = "Guests", kind = SectionKind.Artists, scope = ArtistScope.Contributors)
        val source = DownloadCollection.from(row)
        val api = fixture("""{"items":[{"id":"x","name":"First"}],"total":2,"next":"second"}""",
            """{"items":[{"id":"y","name":"Second"}],"total":2}""",
            """{"items":[${smartSong("a")}],"total":1}""",
            """{"items":[${smartSong("a")},${smartSong("b")}],"total":2}""").Session("test","TV")
        val plan = api.downloadPlan(DownloadIndex(DownloadPolicy(listOf(source))), emptyList(), listOf(row))
        assertEquals(listOf("a","b"), plan.index.members[source.key])
        val restored = DownloadIndex.decode(plan.index.encode())
        fun result(index: DownloadIndex) = DownloadedLibrary(plan.wanted, index, FeedbackLedger()).filtered(row)!!
        val files = result(restored)
        assertEquals(listOf("a", "b"), files.songs().map { it.id })
        assertEquals(listOf("First", "Second"), files.preview(5).map { it.pin.title })
        assertEquals(listOf(listOf("a"), listOf("a", "b")), files.grouped!!.picks.map { pick -> pick.tracks.map { it.id } })
        val remaining = result(restored.copy(excluded = setOf("a"))).preview(1).single()
        assertEquals("y", remaining.pin.id)
        assertEquals("b", remaining.tracks.single().id)
        val flat = restored.copy(groups = emptyMap())
        val compact = DownloadIndex.decode(restored.encode(limit = flat.encode().size))
        assertEquals(flat, compact)
        assertNull(result(compact).grouped)
        assertTrue(runCatching { restored.encode(limit = 1) }.isFailure)
        assertNull(result(restored.copy(members = mapOf(source.key to listOf("a")))).grouped)
        assertTrue(restored.editing(DownloadPolicy()).groups.isEmpty())
        assertEquals("contributors", calls.first().url.queryParameter("scope"))
        assertEquals("second", calls[1].url.queryParameter("after"))
        assertEquals(listOf("x","y"), calls.drop(2).map { it.url.queryParameter("artist_id") })
    }

    @Test fun albumFilterKeepsOnlyTheDownloadedMembersInServerOrder() = runBlocking {
        val row = FilteredSection(name = "Records", kind = SectionKind.Albums)
        val source = DownloadCollection.from(row)
        val api = fixture("""{"items":[{"id":"a","title":"A","artist_name":"Band"}],"total":1}""",
            """{"items":[${smartSong("two")},${smartSong("one")}],"total":2}""").Session("test","TV")
        val plan = api.downloadPlan(DownloadIndex(DownloadPolicy(listOf(source))), emptyList(), listOf(row))
        val disk = DownloadedLibrary(plan.wanted.reversed(), plan.index, FeedbackLedger())
        val album = disk.filtered(row)!!.preview(1).single()
        assertEquals(Kind.Album, album.pin.kind)
        assertEquals(listOf("two", "one"), album.tracks.map { it.id })
        assertNull(disk.filtered(row.copy(kind = SectionKind.Artists))!!.grouped)
        val partial = DownloadedLibrary(plan.wanted.take(1), plan.index, FeedbackLedger())
        assertEquals("two", partial.filtered(row)!!.preview(1).single().tracks.single().id)
    }

    @Test fun incompleteOrUnboundedAlbumExpansionCannotPruneFiles() = runBlocking {
        val row = FilteredSection(name = "Albums", kind = SectionKind.Albums)
        val source = DownloadCollection.from(row)
        val old = DownloadIndex(DownloadPolicy(listOf(source)), members = mapOf(source.key to listOf("local")))
        val api = fixture("""{"items":[],"total":101}""", """{"items":[],"total":1}""",
            """{"items":[{"id":"b","title":"A","artist_name":"Band"}],"total":1}""",
            """{"items":[${smartSong("a")}],"total":1}""").Session("test","TV")
        suspend fun plan() = api.downloadPlan(old, emptyList(), listOf(row))
        assertTrue(runCatching { plan() }.exceptionOrNull() is SmartLimit)
        assertTrue(runCatching { plan() }.exceptionOrNull() is PlaylistChanged)
        assertTrue(runCatching { plan() }.isFailure)
        assertEquals("b", calls.last().url.queryParameter("album_id"))
        assertEquals(listOf("local"), old.members[source.key])
    }

    private val pickSet = """{"status":"ready","set":{"picks":[{"album":{"title":"New","artist_name":"Artist","musicbrainz_id":"11111111-1111-4111-8111-111111111111","in_library":false}},{"album":{"title":"Other","musicbrainz_id":"22222222-2222-4222-8222-222222222222"}}]}}"""

    @Test fun weeklyPickEventsAreScopedAndRetriedOnlyOnFreshView() = runBlocking {
        val api = fixture(pickSet, "conflict", "logout", "logout", "logout", "logout", "logout").Session("test", "TV")
        val pick = api.weekly(WeeklyTab.Week).albums.first()
        assertEquals(pick.group, pick.detailsItem()?.group)
        assertFalse(pick.detailsItem()!!.requestable)
        api.reportOpened(pick.copy(weekly = false))
        api.reportShown(pick.copy(group = null))
        repeat(3) { api.reportPick(pick, PickEvent.Shown, 123) }
        repeat(2) { api.reportOpened(pick) }
        api.reportSample(pick)
        api.reportPick(pick, PickEvent.Shown, 124)
        val events = calls.drop(1).map { call ->
            assertEquals("/dn/api/v3/discover/picks/events", call.url.encodedPath)
            assertEquals("POST", call.method)
            val body = org.json.JSONObject(okio.Buffer().also { call.body!!.writeTo(it) }.readUtf8())
            assertEquals(pick.group, body.getString("release_group_mbid"))
            body.getString("event")
        }
        assertEquals(listOf("shown", "shown", "opened", "opened", "sampled", "shown"), events)
    }

    @Test fun weeklyVisibilityAndForgetReset() = runBlocking {
        val api = fixture(pickSet, "logout", modern, currentHistory, modern, currentHistory, "logout",
            modern, forgotten, linkedHistory, "logout").Session("test","TV")
        val album = api.weekly(WeeklyTab.Week).albums.first()
        assertFalse(album.isShown(false, 100f, 100f))
        assertFalse(album.isShown(true, 100f, 49f))
        assertFalse(album.isShown(true, 0f, 0f))
        assertTrue(album.isShown(true, 100f, 50f))
        api.reportShown(album)
        api.forgetDiscoverHistory(api.discoverHistory()!!)
        api.reportShown(album)
        assertEquals(2, calls.count { it.url.encodedPath.endsWith("/picks/events") })
    }

    @Test fun unsupportedObservationsStopAfterOneRealEvent() = runBlocking {
        val api = fixture(pickSet, "missing").Session("test", "TV")
        val rows = api.weekly(WeeklyTab.Week).albums
        rows.forEach { api.reportShown(it) }
        api.reportOpened(rows.last())
        assertEquals(2, calls.size)
    }

    private val modern = """{"version":"v3.4.0+release.1"}"""
    private val legacy = """{"version":"3.2.1"}"""
    private val linkedHistory = """{"listenbrainz":true}"""
    private val freshHistory = """{"state":null,"plays":12,"imported_listens":0}"""
    private val currentHistory = """{"state":"current","plays":12,"imported_listens":140,"source":"export","account":"tester","last_synced_at":123}"""
    private val forgotten = """{"state":"forgotten","plays":12,"imported_listens":0}"""

    @Test fun historyOfferNeverStartsAnExportOnLegacyOrUnlinkedServers() = runBlocking {
        for (version in listOf("3.2.10","3.3.0-beta.4","unknown","3.3","3.3.0foo")) assertFalse(supportsHistoryOptIn(version))
        assertTrue(supportsHistoryOptIn("3.3.0"))
        val api = fixture(legacy, "missing", modern, """{"listenbrainz":false}""", legacy, legacy, currentHistory).Session("test","TV")
        repeat(3) { assertFalse(api.offerHistoryImport()) }
        assertTrue(runCatching { api.discoverHistory() }.exceptionOrNull() is HistoryConsentRequired)
        assertTrue(calls.none { it.url.encodedPath.endsWith("listening-history") })
        assertEquals(140L, api.discoverHistory(allowLegacy = true)!!.history.importedListens)
        assertEquals("https://music.example/dn/profile#scrobbling", api.historyUploadPage)
        assertTrue(calls.all { it.method == "GET" })
    }

    @Test fun discoverShowsOnlyLiveImportsOrTheResultOfThisVisit() = runBlocking {
        val failed = freshHistory.replace("null", "\"failed\"")
        val active = freshHistory.replace("null", "\"exporting\"")
        val api = fixture(modern, linkedHistory, active, modern, linkedHistory, currentHistory,
            modern, linkedHistory, currentHistory, modern, linkedHistory, failed,
            modern, linkedHistory, failed, modern, linkedHistory, forgotten).Session("test","TV")
        assertEquals(ImportStage.Exporting, api.discoverImportStage(false))
        assertEquals(ImportStage.Current, api.discoverImportStage(true))
        assertNull(api.discoverImportStage(false))
        assertEquals(ImportStage.Failed, api.discoverImportStage(true))
        assertNull(api.discoverImportStage(false))
        assertNull(api.discoverImportStage(true))
        assertTrue(calls.all { it.method == "GET" })
    }

    @Test fun historyImportRequiresOptInAndRechecksTheCurrentListener() = runBlocking {
        val api = fixture(modern, linkedHistory, freshHistory, modern, freshHistory, linkedHistory,
            modern, freshHistory, linkedHistory, """{"state":"pending","plays":12,"imported_listens":0}""",
            modern, currentHistory).Session("test","TV")
        assertTrue(api.offerHistoryImport())
        val snapshot = api.discoverHistory()!!
        assertTrue(snapshot.canImport)
        assertTrue(calls.all { it.method == "GET" })
        assertTrue(api.startHistoryImport(snapshot).history.stage.active)
        assertEquals("POST", calls.last().method)
        assertEquals("/dn/api/v3/me/listening-history/import", calls.last().url.encodedPath)
        assertTrue(runCatching { api.startHistoryImport(snapshot) }.exceptionOrNull() is AnswerChanged)
        assertEquals(1, calls.count { it.method != "GET" })
    }

    @Test fun historyForgetChecksForWebChangesAndVerifiesRemoval() = runBlocking {
        val api = fixture(modern, currentHistory, modern, currentHistory.replace("140","141"),
            modern, currentHistory, "logout", modern, forgotten, linkedHistory,
            modern, forgotten, linkedHistory, modern, forgotten, linkedHistory, "conflict").Session("test","TV")
        val original = api.discoverHistory()!!
        assertFalse(original.canImport)
        assertTrue(runCatching { api.forgetDiscoverHistory(original) }.exceptionOrNull() is AnswerChanged)
        assertTrue(calls.all { it.method == "GET" })
        val saved = api.forgetDiscoverHistory(original)
        assertEquals(ImportStage.Forgotten, saved.history.stage)
        assertEquals(0L, saved.history.importedListens)
        assertEquals(12L, saved.history.plays)
        assertEquals("/dn/api/v3/discover/history", calls.single { it.method == "DELETE" }.url.encodedPath)
        assertFalse(api.discoverHistory()!!.history.stage.active)
        assertTrue(runCatching { api.startHistoryImport(saved) }.exceptionOrNull() is AnswerChanged)
    }

    @Test fun invalidHistoryAndUnverifiedDeleteNeverReportSuccess() = runBlocking {
        val api = fixture(modern, "missing", modern, """{"plays":0,"imported_listens":0}""",
            modern, currentHistory, modern, currentHistory, "logout", modern, currentHistory).Session("test","TV")
        assertNull(api.discoverHistory())
        assertTrue(runCatching { api.discoverHistory() }.isFailure)
        val original = api.discoverHistory()!!
        assertTrue(runCatching { api.forgetDiscoverHistory(original) }.isFailure)
        assertEquals(1, calls.count { it.method == "DELETE" })
    }

    @Test fun favoritesKeepTheirDateOrderAcrossPlaybackPages() = runBlocking {
        val empty = """{"items":[]}"""
        val api = fixture(empty, empty, empty, empty).Session("test", "Phone")
        val layout = HomeLayout.restore()
        val newest = BrowseSource(Destination.Favorites, query = "Air")
        fun param(name: String) = calls.last().url.queryParameter(name)
        assertEquals(LibrarySort(LibraryField.Favorited), newest.librarySort)
        newest.load(api, layout)
        assertNull(param("sort"))
        assertNull(param("order"))
        val oldest = newest.withSort(newest.librarySort.reversed)
        oldest.load(api, layout)
        assertNull(param("sort"))
        assertEquals("asc", param("order"))
        val next = requireNotNull(oldest.continuation("next"))
        next.copy(filter = TrackFilter.decode(next.filter.encode())).load(api)
        assertEquals("next", param("after"))
        assertNull(param("sort"))
        assertEquals("asc", param("order"))
        oldest.withSort(LibrarySort(LibraryField.TrackTitle)).load(api, layout)
        assertEquals("title", param("sort"))
        assertTrue(calls.all { it.url.queryParameter("favorites") == "true" && it.url.queryParameter("q") == "Air" })
        assertFalse(LibraryField.Favorited in BrowseSource(Destination.Tracks).sortChoices(false))
        assertFalse(LibraryField.Favorited in newest.copy(account = AccountRules()).sortChoices(false))
    }

    @Test fun librarySortFollowsCursorAndClearsServerRanking() = runBlocking {
        val first = """{"items":[{"id":"z","title":"Zen","artist_name":"Duo"}],"next":"page+/"}"""
        val second = """{"items":[{"id":"a","title":"Air","artist_name":"Band"}]}"""
        val empty = """{"items":[]}"""
        val genres = """{"items":[{"name":"Soul","track_count":1},{"name":"R&B","track_count":8}]}"""
        val api = fixture(first, second, empty, empty, genres).Session("test", "Phone")
        val layout = HomeLayout.restore()
        fun param(name: String) = calls.last().url.queryParameter(name)
        val start = BrowseSource(Destination.Albums, query = "Music", account = AccountRules())
        assertFalse(LibraryField.Plays in start.sortChoices(false))
        val albums = start.withSort(LibrarySort(LibraryField.Plays)).withSort(start.librarySort.reversed)
        val page = albums.load(api, layout)
        assertNull(param("after"))
        val joined = page.append(albums.load(api, layout, page.next))
        assertEquals(listOf("Zen", "Air"), joined.picks.map { it.pin.title })
        assertEquals("page+/", param("after"))
        for (call in calls) {
            assertEquals("name", call.url.queryParameter("sort"))
            assertEquals("desc", call.url.queryParameter("order"))
            assertEquals("Music", call.url.queryParameter("q"))
            assertNotNull(call.url.queryParameter("rule_group"))
            assertNull(call.url.queryParameter("include_server_plays"))
        }
        val artists = BrowseSource(Destination.Artists, artistScope = ArtistScope.Contributors)
            .withSort(LibrarySort(LibraryField.AlbumCount))
        artists.load(api, layout)
        assertEquals("album_count", param("sort"))
        assertEquals("desc", param("order"))
        assertEquals("contributors", param("scope"))
        assertEquals(SectionOrder.Albums, FilteredSection.from(artists)?.order)
        val tracks = BrowseSource(Destination.Tracks).withSort(LibrarySort(LibraryField.TrackTitle, true))
        assertFalse(tracks.hasLibraryFilters)
        tracks.load(api, layout)
        assertEquals("title", param("sort"))
        assertEquals("desc", param("order"))
        assertEquals(TrackSort.Title, tracks.continuation("second")?.filter?.sort)
        val bySize = BrowseSource(Destination.Genres).withSort(LibrarySort(LibraryField.TrackCount))
        assertEquals(listOf("R&B", "Soul"), bySize.load(api, layout).picks.map { it.pin.title })
        assertNull(param("sort"))
    }

    @Test fun serverTotalsAreAdminOnlyAndFollowTheDNFilterAndCursor() = runBlocking {
        val user = """{"id":"u","role":"trusted"}"""
        val admin = """{"id":"u","role":"admin"}"""
        val old = """{"items":[]}"""
        val ranked = """{"items":[{"id":"a","title":"Album","artist_name":"Band"},{"id":"b","title":"Second","artist_name":"B"}],
            "next":"c+/","server_plays":{"a":4294967296}}"""
        val artists = """{"items":[{"id":"x","name":"Guest","track_count":2}],"server_plays":{"x":1}}"""
        val api = fixture(user, admin, old, admin, ranked, ranked, old, artists, artists).Session("test", "TV")
        assertFalse(api.supportsServerPlays())
        assertEquals(1, calls.size)
        assertFalse(api.supportsServerPlays())
        assertTrue(api.supportsServerPlays())
        val layout = HomeLayout.restore()
        val source = BrowseSource(Destination.Albums, account = AccountRules(), serverOrder = ServerOrder.Most)
        val first = source.load(api, layout)
        assertEquals(listOf(4294967296L, 0L), first.picks.map { it.serverPlays })
        assertTrue(first.picks.first().subtitle.startsWith("4294967296 server plays"))
        assertFalse(Pins.encode(first.picks.map { it.pin }).contains("4294967296"))
        assertTrue(runCatching { source.load(api, layout, first.next) }.isFailure)
        assertEquals("c+/", calls.last().url.queryParameter("after"))
        assertEquals("desc", calls.last().url.queryParameter("order"))
        assertEquals("true", calls.last().url.queryParameter("include_server_plays"))
        assertEquals(AccountRules().query(), calls.last().url.queryParameter("rule_group"))
        val people = BrowseSource(Destination.Artists, artistScope = ArtistScope.Contributors, serverOrder = ServerOrder.Least)
        assertEquals("1 server play · 2 tracks", people.load(api, layout).picks.single().subtitle)
        assertEquals("asc", calls.last().url.queryParameter("order"))
        assertEquals("contributors", calls.last().url.queryParameter("scope"))
        assertEquals("server_plays", calls.last().url.queryParameter("sort"))
        assertNull(people.copy(serverOrder = null).load(api, layout).picks.single().serverPlays)
        assertNull(calls.last().url.queryParameter("include_server_plays"))
    }

    @Test fun serverTrackTotalsStayInBrowseWhileOrderFollowsQueue() = runBlocking {
        val a = smartSong("a")
        val b = smartSong("b")
        val first = """{"items":[$a],"next":"c+/","server_plays":{"a":4294967296,"other":3}}"""
        val overlap = """{"items":[$a],"next":"second","server_plays":{"a":7}}"""
        val last = """{"items":[$a,$b],"server_plays":{"a":5}}"""
        val empty = """{"items":[]}"""
        val bad = """{"items":[$a],"server_plays":{"a":-1}}"""
        val session = fixture(first, overlap, last, last, first, empty, last, empty, bad).Session("test", "TV")
        val group = AccountRules(listOf(AccountRule(RuleField.Genre, "is", "R+B")), sort = TrackSort.Added)
        val source = BrowseSource(Destination.Tracks, query = "Mix", account = group, serverOrder = ServerOrder.Most)
        val layout = HomeLayout.restore()
        val start = source.load(session, layout)
        val songs = start.page!!.tracks
        val more = source.load(session, layout, start.next, visibleTracks = songs)
        assertEquals(mapOf("a" to 4294967296L, "b" to 0L), start.append(more).page!!.serverPlays)
        val saved = QueueSnapshot(songs, 0, 0L, 0, source.continuation(start.next)).encode()
        assertTrue(!saved.decodeToString().contains("4294967296"))
        QueueSnapshot.decode(saved)!!.next!!.load(session)
        source.shuffled(session).second!!.load(session)
        calls.forEachIndexed { i, call ->
            val url = call.url
            assertEquals(group.query(), url.queryParameter("rule_group"))
            assertEquals("Mix", url.queryParameter("q"))
            assertEquals(listOf(if (i < 4) "server_plays" else "random"), url.queryParameterValues("sort"))
            assertEquals(if (i < 4) listOf("desc") else emptyList<String>(), url.queryParameterValues("order"))
            assertEquals(if (i < 4) "true" else null, url.queryParameter("include_server_plays"))
        }
        assertEquals("second", calls[2].url.queryParameter("after"))
        assertEquals("c+/", calls[3].url.queryParameter("after"))
        val favorites = BrowseSource(Destination.Favorites, serverOrder = ServerOrder.Least)
        favorites.load(session, layout)
        assertEquals("true", calls.last().url.queryParameter("favorites"))
        assertEquals(listOf("asc"), calls.last().url.queryParameterValues("order"))
        repeat(2) { assertTrue(runCatching { favorites.load(session, layout) }.isFailure) }
        assertEquals(9, calls.size)
    }

    @Test fun genreRulesMatchAccentsLocallyAndKeepTheOriginalName() = runBlocking {
        val rows = """{"items":[{"name":"Café","track_count":3,"album_count":1},
            {"name":"Jazz","track_count":0,"album_count":5},{"name":"Soul","track_count":1,"album_count":0},
            {"name":"Retro","track_count":4}]}"""
        val session = fixture(rows, rows).Session("test", "TV")
        val albums = session.ruleGenres(true)
        assertEquals(listOf("Jazz", "Café", "Retro"), albums.matching("").map { it.title })
        assertEquals("1 album", albums.matching(" CAFE ").single().detail)
        assertEquals("Café", albums.matching("cafe").single().id)
        assertTrue(albums.matching("retro").single().detail.isEmpty())
        val tracks = session.ruleGenres(false)
        assertEquals(listOf("3 tracks", "1 track", "4 tracks"), tracks.matching("").map { it.detail })
        assertTrue(tracks.matching("jazz").isEmpty())
        assertEquals(2, calls.size)
    }

    @Test fun removeOneActiveRulePreservesRepeatedFieldsAndOrdering() {
        val genre = AccountRule(RuleField.Genre, "is_not", "R+B")
        val year = AccountRule(RuleField.Year, "between", "1980", "1999")
        val group = AccountRules(listOf(genre, year, genre), any = true, sort = TrackSort.Added, descending = true)
        assertEquals("Release year 1980–1999", year.label(albums = true))
        assertEquals("Not played in the last 1 day", AccountRule(RuleField.Last, "not_in_last", "1").label())
        val next = group.removing(0)!!
        assertEquals(group.copy(rules = listOf(year, genre)), next)
        assertEquals(next, next.removing(2))
        assertNull(next.removing(1)!!.removing(0))
        assertEquals(3, group.rules.size)
    }

    @Test fun deviceFiltersTrackNestedListeningHistoryOnlyOnSongLists() {
        for (field in listOf(Condition.Plays, Condition.Within, Condition.Older, Condition.Min, Condition.Max)) {
            val nested = SmartRules(groups = listOf(SmartRules(extras = mapOf(field to "2"))))
            val source = BrowseSource(Destination.Favorites, groups = listOf(nested))
            assertTrue(source.usesPlayHistory)
            assertFalse(source.copy(detail = Pin(Kind.Smart, "1", "Mix")).usesPlayHistory)
            assertFalse(source.copy(destination = Destination.Artists).usesPlayHistory)
        }
        assertFalse(BrowseSource(Destination.Tracks, conditions = mapOf(Condition.Year to "2020")).usesPlayHistory)
    }

    @Test fun favoritesScopeSurvivesDnRulesAndQueueRestore() = runBlocking {
        val page = """{"items":[${smartSong("song")}],"next":"next"}"""
        val session = fixture(page, """{"items":[]}""", page, """{"items":[]}""").Session("test", "TV")
        val never = RuleField.Last.rule("never")
        val group = AccountRules(listOf(never), any = true, sort = TrackSort.Added, descending = true)
        val source = BrowseSource(Destination.Favorites, account = group)
        assertTrue(source.usesPlayHistory)
        val result = source.load(session, HomeLayout.restore()).page!!
        val queue = QueueSnapshot(result.tracks, 0, 0L, 0, source.continuation(result.next))
        QueueSnapshot.decode(queue.encode())!!.next!!.load(session)
        source.shuffled(session).second!!.load(session)
        assertEquals(4, calls.size)
        assertTrue(calls.all { it.url.queryParameterValues("favorites") == listOf("true") && it.url.queryParameter("rule_group") == group.query() })
        assertEquals("random", calls.last().url.queryParameter("sort"))
        val expected = group.copy(any = false, rules = listOf(never, RuleField.Favorite.rule()))
        assertEquals(expected, source.accountPlaylist)
        assertEquals(expected, source.copy(account = expected).accountPlaylist)
        assertNull(source.copy(query = "rock").accountPlaylist)
        val alternatives = listOf(never, RuleField.Rating.rule())
        val wrapped = source.copy(account = group.copy(rules = alternatives)).accountPlaylist
        assertEquals(listOf(RuleField.Favorite.rule()), wrapped?.rules)
        assertEquals(listOf(RuleGroup(alternatives, true)), wrapped?.groups)
        assertNull(source.copy(account = group.copy(any = false, rules = List(16) { never })).accountPlaylist)
    }

    @Test fun dnSmartBrowseCarryThroughQueueAndShuffle() = runBlocking {
        val page = """{"items":[${smartSong("song")}],"next":"a+b/="}"""
        val session = fixture(page, """{"items":[]}""", page, """{"items":[]}""", """{"items":[]}""", """{"items":[]}""").Session("test", "TV")
        val group = AccountRules(listOf(AccountRule(RuleField.Genre, "is", "R+B")), sort = TrackSort.Added, descending = true)
        val source = BrowseSource(Destination.Tracks, query = "Mix", account = group)
        val result = source.load(session, HomeLayout.restore()).page!!
        val queue = QueueSnapshot(result.tracks, 0, 0L, 0, source.continuation(result.next))
        val restored = QueueSnapshot.decode(queue.encode())!!.next!!
        restored.load(session)
        val shuffle = source.shuffled(session).second!!
        shuffle.load(session)
        assertTrue(calls.all { it.url.queryParameter("rule_group") == group.query() && it.url.queryParameter("q") == "Mix" })
        assertEquals("a+b/=", calls[1].url.queryParameter("after"))
        assertEquals("desc", calls[1].url.queryParameter("order"))
        assertEquals("random", calls[3].url.queryParameter("sort"))
        BrowseSource(Destination.Albums, account = group).load(session, HomeLayout.restore())
        assertEquals(group.query(), calls.last().url.queryParameter("rule_group"))
        val artists = BrowseSource(Destination.Artists, account = AccountRules())
        artists.load(session, HomeLayout.restore())
        assertEquals("album_artists", calls.last().url.queryParameter("scope"))
        assertTrue(runCatching { artists.copy(account = group).load(session, HomeLayout.restore()) }.isFailure)
        assertEquals(6, calls.size)
    }

    @Test fun homeCoversUseOnlyMissingSummariesAndKeepPinnedArtInLargeLibraries() = runBlocking {
        val regular = Pin(Kind.Playlist, "s", "Regular")
        val smart = Pin(Kind.Smart, "s", "Stars")
        val layout = HomeLayout.restore(listOf(regular, smart), shelves = listOf(HomeShelf.Playlists))
        val request = checkNotNull(PinnedCovers.needed(layout, emptySet()))
        assertEquals(listOf(HomeShelf.Smart), request.shelves)
        assertEquals(listOf(HomeShelf.Playlists, HomeShelf.Smart),
            PinnedCovers.needed(layout, setOf(HomeShelf.Playlists))!!.shelves)
        assertNull(PinnedCovers.needed(HomeLayout.restore(layout.pins, shelves = request.shelves + HomeShelf.Playlists), emptySet()))
        assertNull(PinnedCovers.needed(HomeLayout.restore(listOf(Pin(Kind.LocalSmart, "s", "Local"))), emptySet()))

        val session = fixture("""[{"id":"s","name":"Stars","min_rating":3,"track_count":2,
            "cover_urls":["/api/v3/covers/album/first","/api/v3/covers/album/second"]},
            {"id":"other","name":"Not pinned","min_rating":3,"track_count":1}]""", "missing").Session("test", "TV")
        val result = request.load(session)
        assertEquals(listOf("album:first", "album:second"), result.single().art.parts)
        assertEquals(smart.key, result.single().pin.key)
        assertEquals("/dn/api/v3/smart-playlists", calls.single().url.encodedPath)
        assertTrue(request.load(session).isEmpty())
        val pins = setOf(smart.key, regular.key)
        val many = (1..80).map { Pick(Pin(Kind.Playlist, "p$it", "List"), "", art = CollectionArt(listOf("album:a$it"))) }
        val pinned = Pick(regular, "", art = CollectionArt(listOf("playlist:s")))
        val cached = CollectionGallery().updating(result).updating(many + pinned, pinned = pins)
        assertEquals(listOf("playlist:s"), cached.art(regular.key).parts)
        assertEquals(result.single().art, cached.art(smart.key))
        assertTrue(cached.art(many.last().pin.key).parts.isEmpty())
    }

    @Test fun readsCurrentServerSampleWithArtAndNullableTrackFields() = runBlocking {
        val session = fixture("""[{"artist_names":{"art-new":"Merged Band"},"cover_urls":["/api/v3/covers/album/rg-alb-4?size=250&v=1","/api/v3/covers/album/rg-alb-3?size=250&v=1","/api/v3/covers/album/rg-alb-2?size=250&v=1","/api/v3/covers/album/rg-alb-1?size=250&v=1"],"id":"781f2c95-d409-4e57-9f52-25945da0fcc5","limit":9,"name":"Stars","order":"desc","revision":1,"rule_group":{"match":"any","rules":[{"field":"favorite","value":false},{"artist_id":"art-new","field":"artist","op":"is"},{"field":"rating","op":"is_unrated"},{"field":"genre","op":"is_not","value":"R+B"},{"field":"year","max":2000,"min":1990,"op":"between"},{"field":"play_count","op":"at_most","value":0},{"field":"last_played","op":"never"},{"days":90,"field":"last_played","op":"in_last"}]},"sort":"date_added","track_count":9}]""", """{"items":[{"album_artist_id":"art-new","album_artist_mbid":null,"album_artist_name":"","album_id":"rg-alb-4","album_title":"Fourth","art_missing":false,"artist_id":"art-new","artist_mbid":null,"artist_name":"","bit_depth":null,"bit_rate":null,"channels":null,"cover_available":true,"date_added":0.202,"disc_number":1,"duration_seconds":null,"favorite":false,"file_size_bytes":1,"format":"flac","genre":"Shoegaze","id":"rg-t4","recording_mbid":null,"release_group_mbid":null,"row_revision":1,"sample_rate":null,"title":"Zzz Four","track_number":0,"year":null}],"next_cursor":null,"total":1}""").Session("test","TV")
        val (list, art) = session.smartSummaries()!!.single()
        assertEquals(4, art.parts.size)
        assertTrue(list.editable)
        assertEquals("DN · Match any · Not a favorite · Artist is Merged Band · Unrated · Genre is not R+B · " +
            "Track year 1990–2000 · Play count up to 0 · Never played · Played in the last 90 days", list.pin.detail)
        assertEquals("rg-t4", session.open(list.pin).tracks.single().id)
    }

    private val grouped = """{"id":"s","name":"Stars","revision":4294967297,"artist_names":{"a":"Band"},"track_count":4,"cover_urls":[],"sort":"date_added","order":"desc","limit":9,"rule_group":{"match":"any","rules":[{"field":"favorite","value":false},{"field":"artist","op":"is","artist_id":"a"},{"field":"rating","op":"is_unrated"},{"field":"genre","op":"is_not","value":"R+B"},{"field":"year","op":"between","min":1990,"max":2000},{"field":"play_count","op":"at_most","value":0},{"field":"last_played","op":"never"},{"field":"last_played","op":"in_last","days":90}]}}"""

    @Test fun groupedListsPreviewCreateUpdateAndConflict() = runBlocking {
        val session = fixture("[$grouped]", """{"items":[]}""", grouped, grouped, "conflict", "conflict").Session("test", "TV")
        val original = session.accountLists()!!.single()
        assertTrue(original.editable)
        assertEquals("Band", original.artistNames["a"])
        val rules = original.definition!!
        assertEquals(8, rules.rules.size)
        assertTrue(rules.any && rules.descending)
        assertTrue(session.previewAccount(rules).isEmpty())
        val expected = org.json.JSONObject(grouped).getJSONObject("rule_group")
        assertTrue(expected.similar(org.json.JSONObject(calls[1].url.queryParameter("rule_group")!!)))
        assertEquals("9", calls[1].url.queryParameter("limit"))
        val key = java.util.UUID.randomUUID()
        session.saveAccountList("Stars", rules, createKey = key)
        session.saveAccountList("Stars", rules, original, key)
        fun body(i: Int) = org.json.JSONObject(okio.Buffer().also { calls[i].body!!.writeTo(it) }.readUtf8())
        assertEquals(key.toString(), body(2).getString("idempotency_key"))
        assertFalse(body(3).has("idempotency_key"))
        assertTrue(expected.similar(body(3).getJSONObject("rule_group")))
        assertEquals("date_added", body(3).getString("sort"))
        assertEquals("desc", body(3).getString("order"))
        assertEquals(9, body(3).getInt("limit"))
        assertTrue(runCatching { session.saveAccountList("Another", rules, original, key) }.exceptionOrNull() is PlaylistChanged)
        assertTrue(runCatching { session.deleteAccountList(original) }.exceptionOrNull() is PlaylistChanged)
        assertEquals(listOf("PUT","PUT","DELETE"), calls.drop(3).map { it.method })
        assertTrue(calls.drop(3).all { it.url.queryParameter("expected_revision") == "4294967297" })
    }

    @Test fun futureRulesStayVisibleAndCannotBeReplaced() = runBlocking {
        val rows = listOf(grouped.replace("never","future"), grouped.replace("4294967297","0"),
            grouped.replace("false","1"), grouped.replace("1990","2010"), grouped.replace("90}","90,\"extra\":1}"))
        val session = fixture(*rows.map { "[$it]" }.toTypedArray()).Session("test", "TV")
        repeat(rows.size) {
            val item = session.accountLists()!!.single()
            assertFalse(item.editable)
            assertTrue(item.usesRuleGroup)
            assertEquals("s", item.pin.id)
            assertTrue(runCatching { session.saveAccountList("Fail", 5, item) }.isFailure)
            assertTrue(runCatching { session.deleteAccountList(item) }.isFailure)
        }
        assertTrue(calls.all { it.method == "GET" })
    }

    @Test fun temporaryFilterFailureDoesNotImplyAnOlderServer() = runBlocking {
        val statuses = listOf(408, 429, 503, 400).iterator()
        val session = DroppedNeedle(server, "otohari-tv", { request, _ ->
            assertEquals("GET", request.method)
            Reply(statuses.next(), """{"error":{"message":"rule_group must include at least 1 rule"}}""".toByteArray())
        }, { 0L }, {}).Session("test", "TV")
        repeat(3) { assertTrue(runCatching { session.supportsRuleGroups() }.exceptionOrNull() is java.io.IOException) }
        assertTrue(session.supportsRuleGroups())
    }

    @Test fun dn35DeviceCopiesKeepEncodingGroupsAndOuterFavorites() {
        val options = SmartRules(TrackFilter(encoding = Encoding.Lossy), any = true,
            extras = mapOf(Condition.Year to "1998"))
        val source = SmartRules(TrackFilter(encoding = Encoding.Lossless, sort = TrackSort.Added, descending = true),
            groups = listOf(options), limit = 20)
        assertNull(source.accountRules())
        val copy = requireNotNull(source.accountRules(extended = true))
        assertEquals(listOf(RuleField.Lossless.rule()), copy.rules)
        assertEquals(listOf(RuleGroup(listOf(RuleField.Lossless.rule("no"), AccountRule(RuleField.Year, "is", "1998")), true)), copy.groups)
        assertEquals(TrackSort.Added, copy.sort)
        assertTrue(copy.descending)
        assertEquals(20, copy.limit)
        val scoped = options.within(true, "")
        val favorites = requireNotNull(scoped.accountRules(extended = true))
        assertFalse(favorites.any)
        assertEquals(listOf(RuleField.Favorite.rule()), favorites.rules)
        assertEquals(copy.groups, favorites.groups)
        assertNull(options.within(true, "rock").accountRules(extended = true))
        assertNull(source.copy(groups = listOf(options.copy(extras = mapOf(Condition.Query to "rock")))).accountRules(extended = true))
        assertNull(SmartRules(groups = listOf(source.copy(filter = TrackFilter(), limit = null))).accountRules(extended = true))
        val sixteen = SmartRules(groups = List(8) { options })
        assertEquals(16, sixteen.accountRules(extended = true)?.count)
        assertNull(sixteen.within(true, "").accountRules(extended = true))
    }

    @Test fun onlyRepresentableRulesCanBeCopiedToDN() = runBlocking {
        val rules = SmartRules(TrackFilter(true, 3), true, mapOf(Condition.Year to "1980", Condition.Older to "30"), limit = 50)
        assertEquals(4, rules.accountRules()!!.rules.size)
        assertTrue(rules.accountRules()!!.any)
        assertNull(rules.within(true, "text").accountRules())
        assertNull(rules.copy(groups = listOf(rules)).accountRules())
        assertNull(rules.copy(extras = mapOf(Condition.Formats to "flac")).accountRules())
        val session = fixture("""{"items":[]}""", """{"error":{"message":"rule_group must include at least 1 rule"}}""").Session("test", "TV")
        assertFalse(session.supportsRuleGroups())
        assertTrue(session.supportsRuleGroups())
    }

    @Test fun accountSmartEditsRetainConcurrentWebChanges() = runBlocking {
        val changed = smart.replace("Stars", "Web")
        val saved = changed.replace("rating\":3", "rating\":4")
        val session = fixture("[$smart]", changed, saved, saved, "logout").Session("test", "TV")
        val old = session.accountLists()!!.single()
        assertFalse(old.usesRuleGroup)
        val result = session.saveAccountList(old.title, 4, old)
        val body = org.json.JSONObject(okio.Buffer().also { calls[2].body!!.writeTo(it) }.readUtf8())
        assertEquals(2, body.length())
        assertEquals("Web", body.getString("name"))
        assertEquals(4, body.getInt("min_rating"))
        assertEquals(4, result.minimum)
        session.deleteAccountList(result)
        assertEquals(listOf("GET", "GET", "PUT", "GET", "DELETE"), calls.map { it.method })
        assertEquals("/dn/api/v3/smart-playlists/s", calls.last().url.encodedPath)
    }

    @Test fun accountSmartConflictsAndNewFieldsNeverWrite() = runBlocking {
        val future = smart.dropLast(1) + ""","rules":[]}"""
        val session = fixture("[$smart,$future]".replaceFirst("\"s\"", "\"x\""), smart, smart, "missing").Session("test", "TV")
        val (first, newer) = session.accountLists()!!
        assertFalse(newer.editable)
        val old = first.copy(id = "s", title = "Web")
        assertTrue(runCatching { session.saveAccountList("Mobile", 3, old) }.exceptionOrNull() is PlaylistChanged)
        assertTrue(runCatching { session.deleteAccountList(old) }.exceptionOrNull() is PlaylistChanged)
        assertTrue(runCatching { session.saveAccountList("Mobile", 3, newer) }.exceptionOrNull() is PlaylistChanged)
        assertNull(session.accountLists())
        assertEquals(4, calls.size)
        assertTrue(calls.all { it.method == "GET" })
    }

    @Test fun createAndOpenAccountSmartPinUsesCorrectCursor() = runBlocking {
        val session = fixture(smart, """{"items":[${smartSong("a")}],"next_cursor":"x+y/="}""",
            """{"items":[${smartSong("b")}]}""").Session("test", "TV")
        val pin = session.saveAccountList(" Stars ", 3).pin
        assertEquals("POST", calls.first().method)
        val previews = mutableListOf<Pair<Int, List<String>>>()
        val page = BrowseSource(Destination.Home, pin).load(session, HomeLayout.restore(listOf(pin)),
            smartPreview = { count, tracks -> previews.add(count to tracks.map { it.id }) }).page!!
        assertEquals(listOf(1 to listOf("a")), previews)
        assertEquals(listOf("a", "b"), page.tracks.map { it.id })
        assertEquals(13.8, page.tracks[1].durationSeconds)
        assertNull(page.next)
        assertEquals("/dn/api/v3/smart-playlists/s/tracks", calls.last().url.encodedPath)
        assertEquals("x+y/=", calls.last().url.queryParameter("cursor"))
        assertNull(calls.last().url.queryParameter("after"))
    }

    @Test fun smartSnapshotRejectsCursorLoopDuplicatesAndEmptyPage() = runBlocking {
        val a = """{"items":[${smartSong("a")}],"next_cursor":"x"}"""
        val b = """{"items":[${smartSong("b")}],"next_cursor":"x"}"""
        val session = fixture(a, b, a, a, """{"items":[],"next_cursor":"x"}""").Session("test", "TV")
        repeat(3) { assertTrue(runCatching { session.resolveSmart(id = "s") }.exceptionOrNull() is PlaylistChanged) }
        assertEquals(5, calls.size)
    }

    @Test fun onlyRelativeLastPlayedRulesPinThePageClock() {
        val absolute = listOf(RuleField.Plays.rule(), RuleField.Last.rule("never"))
        assertFalse(AccountRules(absolute).usesClock)
        for (op in listOf("in_last", "not_in_last")) {
            assertTrue(AccountRules(absolute + RuleField.Last.rule(op), any = true).usesClock)
        }
    }

    @Test fun lastPlayedCutoffMatchesDnExactly() {
        val now = 3_000_000.0
        val cutoff = now - 30 * 86400
        val row = org.json.JSONObject().put("id", "t")
        val recent = SmartPlan(tests = mapOf(Condition.Within to 30))
        val older = SmartPlan(tests = mapOf(Condition.Older to 30))
        for (last in listOf(null, cutoff - 0.001, cutoff, cutoff + 0.001)) {
            val stats = last?.let { org.json.JSONObject().put("t",
                org.json.JSONObject().put("play_count", 1).put("last_played", it)) }
            val inWindow = last != null && last >= cutoff
            assertEquals(inWindow, recent.matches(row, stats, now))
            assertEquals(!inWindow, older.matches(row, stats, now))
        }
    }

    @Test fun deviceSmartHistoryAndLibraryFiltersStayScoped() = runBlocking {
        val one = """{"items":[${smartSong("a")},${smartSong("b",1990)}],"next":"next","play_stats":{}}"""
        val two = """{"items":[${smartSong("c")},${smartSong("d")}],"play_stats":{"c":{"play_count":2,"last_played":99000},"d":{"play_count":2,"last_played":1000}}}"""
        val session = fixture(one, two, """{"items":[]}""").Session("test", "TV")
        val rules = SmartRules(TrackFilter(true, 4, sort = TrackSort.Title),
            extras = mapOf(Condition.Genre to "R&B", Condition.Older to "1", Condition.From to "1995"))
        val songs = session.resolveSmart(rules = rules, now = 100000.0)
        assertEquals(listOf("a", "d"), songs.map { it.id })
        val url = calls[1].url
        assertEquals("true", url.queryParameter("include_play_stats"))
        assertEquals("true", url.queryParameter("favorites"))
        assertEquals("R&B", url.queryParameter("genre"))
        assertEquals("next", url.queryParameter("after"))
        assertEquals("4", url.queryParameter("rating"))
        assertEquals("title", url.queryParameter("sort"))
        assertTrue(runCatching { session.resolveSmart(rules = rules) }.isFailure)
    }

    @Test fun anyRuleUnionsStreamsAndDoesNotLeakBetweenHomePins() = runBlocking {
        val session = fixture("""{"items":[${smartSong("a")}]}""",
            """{"items":[${smartSong("a")},${smartSong("b")}]}""").Session("test", "TV")
        val rules = SmartRules(TrackFilter(true, 4), any = true)
        assertNull(rules.accountRating)
        assertEquals(4, SmartRules(TrackFilter(rating = 4)).accountRating)
        val list = DeviceList("Test", rules)
        val other = Pin(Kind.Smart, list.id, "Different")
        val layout = HomeLayout.restore(listOf(other, list.pin)).saveSmart(list).toggleRecent()
        val restored = HomeLayout.restore(Pins.decode(Pins.encode(layout.pins)), smart = DeviceList.decode(DeviceList.encode(layout.smart)))
        val page = BrowseSource(Destination.Home, list.pin).load(session, restored).page!!
        assertEquals(listOf("a", "b"), page.tracks.map { it.id })
        assertNull(calls.first().url.queryParameter("rating"))
        assertNull(calls.last().url.queryParameter("favorites"))
        val updated = list.copy(title = "New")
        val next = restored.saveSmart(updated)
        assertEquals(listOf(other, updated.pin), next.pins)
        assertEquals(listOf(other), next.removeSmart(updated).pins)
        assertTrue(runCatching { BrowseSource(Destination.Home, list.pin).load(session, HomeLayout.restore()) }.isFailure)
        assertEquals(2, calls.size)
    }

    @Test fun smartShelfKeepsDeviceRowsOnPartialFailure() = runBlocking {
        val list = DeviceList("Local", SmartRules(extras = mapOf(Condition.Formats to "flac,mp3")))
        val layout = HomeLayout.restore(smart = listOf(list))
        val session = fixture("[$smart]", """{"error":"unavailable"}""", "missing").Session("test", "TV")
        val rows = listOf(HomeShelf.SavedMixes, HomeShelf.Smart, HomeShelf.Smart)
        val items = session.homePicks(rows, layout)
        assertEquals(listOf(Kind.LocalSmart, Kind.Smart), items.picks.map { it.pin.kind })
        assertEquals(1, calls.size)
        val failure = session.homePicks(rows, layout)
        assertEquals(list.pin, failure.picks.single().pin)
        assertEquals(listOf(HomeShelf.Smart), failure.unavailable)
        val legacy = session.homePicks(rows, layout)
        assertTrue(legacy.unavailable.isEmpty())
        assertEquals(list.pin, legacy.picks.single().pin)
        assertFalse(SmartRules(extras = mapOf(Condition.Formats to "flac,,mp3")).valid)
        assertFalse(SmartRules(extras = mapOf(Condition.From to "0")).valid)
        assertEquals(listOf(list), DeviceList.decode(DeviceList.encode(listOf(list))))
    }

    @Test fun homeShuffleKeepsFiltersButStartsWithAFreshCursor() = runBlocking {
        val page = """{"items":[{"id":"song","title":"One","album_id":"a","artist_name":"Artist","album_title":"Album"}],"next":"ordered"}"""
        val random = page.replace("ordered", "random+x")
        val end = """{"items":[]}"""
        val shelves = listOf(HomeShelf.Favorites, HomeShelf.Rated, HomeShelf.Tracks, HomeShelf.Shuffle)
        val session = fixture(*shelves.flatMap { listOf(page, random, end) }.toTypedArray()).Session("test", "TV")
        for (shelf in shelves) {
            val board = session.homePicks(listOf(shelf))
            assertEquals("ordered", board.continuation(shelf)?.cursor)
            val query = requireNotNull(board.shuffleSource(shelf))
            val (_, continuation) = query.shuffled(session)
            assertNull(calls.last().url.queryParameter("after"))
            requireNotNull(continuation).load(session)
            assertEquals("random+x", calls.last().url.queryParameter("after"))
            for (request in calls.takeLast(2)) {
                assertEquals(listOf("random"), request.url.queryParameterValues("sort"))
                assertNull(request.url.queryParameter("order"))
                assertEquals(if (shelf == HomeShelf.Favorites) "true" else null, request.url.queryParameter("favorites"))
                assertEquals(if (shelf == HomeShelf.Rated) "4" else null, request.url.queryParameter("rating"))
                if (shelf == HomeShelf.Rated) assertEquals("at_least", request.url.queryParameter("rating_mode"))
            }
            assertEquals("ordered", board.continuation(shelf)?.cursor)
            assertNull(board.shuffleSource(HomeShelf.Listens))
        }
    }

    @Test fun shuffleAcrossPagesKeepsSearchAndScope() = runBlocking {
        val content = """{"items":[{"id":"song","title":"One","album_id":"a","artist_name":"Artist","album_title":"Album"}],"next":"random+x"}"""
        val account = fixture(supported, grant, ok, content, """{"items":[]}""", content).link("TV") {}
        val (_, next) = BrowseSource(Destination.Favorites, query = "bar").shuffled(account)
        assertNull(calls.last().url.queryParameter("after"))
        next!!.load(account)
        val url = calls.last().url
        assertEquals("random+x", url.queryParameter("after"))
        assertEquals("random", url.queryParameter("sort"))
        assertEquals("true", url.queryParameter("favorites"))
        assertEquals("bar", url.queryParameter("q"))
        assertNull(url.queryParameter("seed"))
        BrowseSource(Destination.Albums, Pin(Kind.Album, "a", "A")).shuffled(account)
        assertEquals(listOf("random"), calls.last().url.queryParameterValues("sort"))
        assertEquals("a", calls.last().url.queryParameter("album_id"))
    }

    @Test fun downloadsUseRoleCheckAndOriginalFile() = runBlocking {
        val sample = Track("song:2", "Name", "", "", "")
        val session = fixture(supported, grant, ok, """{"allowed":true}""", """{"allowed":false}""").link("Phone") {}
        val request = session.downloadRequest(sample)
        assertEquals("$server/api/v3/download/access", calls.last().url.toString())
        assertEquals("$server/api/v3/download/local/track/song:2", request.url.toString())
        assertEquals("Bearer test", request.header("Authorization"))
        assertEquals("identity", request.header("Accept-Encoding"))
        assertTrue(runCatching { session.downloadRequest(sample) }.exceptionOrNull() is DownloadDenied)
        assertTrue(session.offlineScope.matches(Regex("[a-f0-9]{64}")))
        session.saveToVault { assertEquals(session.offlineScope, DroppedNeedle.restore(it, "otohari-tv").offlineScope) }
        assertNotEquals(session.offlineScope, DroppedNeedle(server, "otohari-tv").Session("other", "Phone").offlineScope)
    }

    @Test fun homeUsesLocalAlbumsAndGroupsOptionalRequests() = runBlocking {
        val session = fixture("""{"sections":[{"key":"recently_played","content":{"shape":"shelf","shelf":{"source":"local","type":"tracks","items":[
{"kind":"track","local_album_id":"a","album_name":"One"},{"kind":"track","local_album_id":"a","album_name":"One"},
{"kind":"track","musicbrainz_id":"mb","album_name":"Missing"}]}}},
{"key":"library_albums","content":{"shape":"shelf","shelf":{"items":[{"kind":"album","local_id":"b","title":"Two"}]}}}]}""", """{"sections":[{"key":"from_your_shelves","content":{"shape":"own_shelves","own_shelves":{
"played_a_lot":[{"album":{"local_id":"c","title":"Three"}}],"never_played":[{"album":{"local_id":"d","title":"Four"}}]}}},
{"key":"fresh_releases","content":{"shape":"new_releases","new_releases":{"releases":[
{"album":{"local_id":"e","title":"Five"}},{"album":{"in_library":false,"title":"Missing"}}]}}}]}""", """{"items":[{"id":"f","title":"Six","artist_name":"Band","album_title":"Sixth","album_id":"sixth"}]}""").Session("test", "TV")
        val rows = session.homePicks(listOf(HomeShelf.Played, HomeShelf.NeverPlayed, HomeShelf.LibraryAlbums,
            HomeShelf.Rediscover, HomeShelf.NewReleases, HomeShelf.Favorites))
        assertTrue(rows.unavailable.isEmpty())
        assertEquals(listOf("a", "d", "b", "c", "e", "f"), rows.picks.map { it.pin.id })
        assertEquals("sixth", rows.picks.last().pin.directTrack?.albumId)
        assertEquals(3, calls.size)
        assertEquals("true", calls.last().url.queryParameter("favorites"))
    }

    @Test fun contributorsKeepSearchAndCursorAndDefaultToAlbumArtists() = runBlocking {
        val page = """{"items":[]}"""
        val session = fixture(page, page).Session("test", "TV")
        val source = BrowseSource(Destination.Artists, query = "A+B")
        source.load(session, HomeLayout.restore())
        assertEquals("album_artists", calls.last().url.queryParameter("scope"))
        source.copy(artistScope = ArtistScope.Contributors).load(session, HomeLayout.restore(), "second")
        assertEquals("contributors", calls.last().url.queryParameter("scope"))
        assertEquals("second", calls.last().url.queryParameter("after"))
        assertEquals("A+B", calls.last().url.queryParameter("q"))
    }
}
