package app.otohari.core

import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PersonalLibraryTest {
    private val calls = mutableListOf<Request>()
    private val me = """{"id":"listener","role":"user","library_mode":"own","adds_need_approval":true}"""
    private val album = """{"id":"album","place":"on_server"}"""
    private val admin = me.replace("user", "admin")
    private val cards = """{"cards":[],"library_adds":[{"id":"adds:b","user_id":"b","created_at":"now",
        "requester_name":"B","waiting":2,"items":[{"album_id":"one","title":"First","artist_name":"A","asked_at":"now"},
        {"album_id":"two","title":"Second","artist_name":"A","asked_at":"later"}]}]}"""
    private val copies = """{"recording_mbid":"de305d54-75b4-431b-adb2-eb6b9e546014","sharing":false,
        "copies":[{"this_copy":true,"track":{"id":"t","title":"T","album_id":"a","artist_name":"A","album_title":"First"}},
        {"this_copy":false,"track":{"id":"s","title":"T","album_id":"b","artist_name":"A","album_title":"Second"}}]}"""
    private val song = Track("t", "T", "A", "First", "a")
    private fun session(vararg replies: String) = DroppedNeedle("https://example.org/music", "otohari", { request, _ ->
        calls += request
        val body = replies[calls.lastIndex]
        Reply(if (body.isEmpty()) 204 else 200, body.toByteArray())
    }, { 0 }, {}).Session("test", "Phone")
    private fun body() = JSONObject(Buffer().also { calls.last().body!!.writeTo(it) }.readUtf8())

    @Test fun partialAlbumKeepsServerSongsVisibleButOutOfPlayback() = runBlocking {
        val rows = """{"items":[{"id":"t","album_id":"a","title":"T","artist_name":"A","album_title":"First","place":"yours"},
            {"id":"s","album_id":"a","title":"S","artist_name":"A","album_title":"First","place":"on_server"}]}"""
        val api = session(admin, """{"id":"a","track_count":2,"mine_track_count":1,"place":"yours"}""", rows)
        api.refreshAccess()
        val pin = Pin(Kind.Album, "a", "First")
        assertEquals(1, api.albumProfile(pin).mineTrackCount)
        val tracks = api.tracks(false, source = pin).tracks
        assertEquals(listOf("t", "s"), tracks.map { it.id })
        assertEquals(tracks, tracks.albumPlayback(partial = true, serverView = true))
        assertEquals(listOf("t"), tracks.albumPlayback(true).map { it.id })
        assertEquals(listOf("t"), tracks.albumPlayback(false).map { it.id })
        assertTrue(tracks.drop(1).albumPlayback(true).isEmpty())
        assertEquals(listOf(song), listOf(song).albumPlayback(false))
    }

    @Test fun restrictedAlbumRowsKeepOnlyPermittedSongsAndNeverAskForServerView() = runBlocking {
        val rows = """{"items":[{"id":"t","album_id":"a","title":"T","artist_name":"A","album_title":"First","place":"yours"},
            {"id":"s","album_id":"a","title":"S","artist_name":"A","album_title":"First","place":"on_server"},
            {"id":"u","album_id":"a","title":"U","artist_name":"A","album_title":"First","place":"waiting"}]}"""
        val api = session(me, rows)
        api.refreshAccess()
        val tracks = api.tracks(false, source = Pin(Kind.Album, "a", "First")).tracks
        assertEquals(listOf("t"), tracks.map { it.id })
        assertNull(calls.last().url.queryParameter("view"))
    }

    @Test fun cancelWithoutHoldingsAndCompleteAnAlbumWithoutDeletingAnythingElse() = runBlocking {
        val waiting = album.replace("on_server", "waiting")
        val part = """{"id":"album","place":"yours","mine_track_count":2}"""
        val api = session(admin, admin, waiting, """{"removed":[]}""", admin, part,
            """{"albums":[$part]}""", admin, part)
        val access = requireNotNull(api.refreshAccess())
        assertNull(api.updateAlbum("album", AlbumPlace.Waiting, access).second)
        val result = api.updateAlbum("album", AlbumPlace.Yours, access, completingPart = 2)
        assertEquals(AlbumPlace.Yours, result.first)
        assertEquals("POST", calls.last().method)
        assertTrue(runCatching { api.updateAlbum("album", AlbumPlace.Yours, access, completingPart = 1) }
            .exceptionOrNull() is RequestChanged)
        assertEquals(1, calls.count { it.method == "DELETE" })
    }

    @Test fun albumContinuationKeepsScopeAcrossAnEmptyPageAndQueueRestore() = runBlocking {
        val empty = """{"items":[{"id":"s","album_id":"a","title":"S","artist_name":"A","album_title":"First","place":"on_server"}],"next":"p3"}"""
        val mixed = """{"items":[{"id":"t","album_id":"a","title":"T","artist_name":"A","album_title":"First","place":"yours"},
            {"id":"u","album_id":"a","title":"U","artist_name":"A","album_title":"First","place":"on_server"}]}"""
        val api = session(admin, empty, mixed, mixed)
        api.refreshAccess()
        val original = Continuation("p2", false, false, Pin(Kind.Album, "a", "First"))
        val snapshot = QueueSnapshot(listOf(song.copy(membership = AlbumPlace.Yours)), 0, 0, 0, original.forAlbum(true))
        val restored = requireNotNull(QueueSnapshot.decode(snapshot.encode()))
        assertEquals(snapshot, restored)
        val page = requireNotNull(restored.next).upcomingPage({ emptyList() }) { it.load(api) }
        assertEquals(listOf("t"), page.additions.map { it.id })
        assertNull(page.next)
        assertEquals("p3", calls.last().url.queryParameter("after"))
        assertEquals(listOf("t", "u"), original.load(api).tracks.map { it.id })
    }

    @Test fun songChangesAreScopedAndRecheckPlace() = runBlocking {
        val yours = """{"id":"t","place":"yours"}"""
        val server = """{"id":"t","place":"on_server"}"""
        val api = session(admin, admin, server, """{"tracks":[$yours]}""",
            admin, yours, """{"tracks":[$server]}""", admin, server)
        val access = requireNotNull(api.refreshAccess())
        assertEquals(AlbumPlace.Yours, api.changeTrack("t", AlbumPlace.Server, access))
        assertEquals("POST", calls.last().method)
        assertEquals("t", body().getJSONArray("track_ids").getString(0))
        assertEquals(AlbumPlace.Server, api.changeTrack("t", AlbumPlace.Yours, access))
        assertEquals("DELETE", calls.last().method)
        assertTrue(calls.last().url.encodedPath.endsWith("/me/library/tracks"))
        assertTrue(runCatching { api.changeTrack("t", AlbumPlace.Yours, access) }.exceptionOrNull() is RequestChanged)
        assertEquals("GET", calls.last().method)
    }

    @Test fun restoreUsesExactRemovedPartAndLegacyDeleteStillWorks() = runBlocking {
        val yours = album.replace("on_server", "yours")
        val receipt = """{"removed":[{"album_id":"album","whole":false,"track_ids":["t"]}]}"""
        val api = session(admin, admin, yours, receipt, admin, """{"id":"album","title":"First","place":"on_server"}""",
            """{"albums":[$yours]}""", admin, yours, "")
        val access = requireNotNull(api.refreshAccess())
        val undo = requireNotNull(api.updateAlbum("album", AlbumPlace.Yours, access).second)
        api.restoreAlbums(undo)
        assertTrue(calls.last().url.encodedPath.endsWith("/me/library/restore"))
        val item = body().getJSONArray("albums").getJSONObject(0)
        assertFalse(item.getBoolean("whole"))
        assertEquals("t", item.getJSONArray("track_ids").getString(0))
        assertNull(api.updateAlbum("album", AlbumPlace.Yours, access).second)
    }

    @Test fun metadataUsesServerScopeForExactIdsOnlyOnPersonalLibraryServers() = runBlocking {
        val hit = """{"items":[{"id":"t","favorite":true}]}"""
        val miss = """{"items":[{"id":"other","favorite":false}]}"""
        val api = session(hit, me, miss, miss, hit)
        assertEquals(true, api.favoriteStatus(song))
        assertNull(calls.last().url.queryParameter("view"))
        api.refreshAccess()
        assertEquals(true, api.favoriteStatus(song))
        assertEquals(listOf("server", "server", "server"), calls.drop(2).map { it.url.queryParameter("view") })
        assertNull(api.favoriteStatus(song.copy(albumId = "", title = "")))
        assertEquals(5, calls.size)
    }

    @Test fun pendingSearchHitCannotPlayWithMissingOrOutdatedProfile() = runBlocking {
        val result = """{"artists":[],"albums":[],"tracks":[{"kind":"track","title":"T","id":"t",
            "in_library":true,"place":"waiting","local_album_id":"a","track":{"album_id":"a"}}]}"""
        val api = session(result, admin, result)
        assertEquals("a", api.librarySearch("T").picks.single().pin.id)
        api.refreshAccess()
        assertTrue(api.librarySearch("T").page!!.tracks.isEmpty())
    }

    @Test fun serverViewIsScopedAndOldServersKeepTheirQuery() = runBlocking {
        val empty = """{"items":[]}"""
        val api = session("""{"id":"old","role":"user"}""", empty, me, empty)
        assertNull(api.refreshAccess())
        assertNull(api.otherCopies("p", listOf(song), null))
        val albums = BrowseSource(Destination.Albums)
        albums.load(api, HomeLayout.restore())
        assertNull(calls.last().url.queryParameter("view"))
        api.refreshAccess()
        albums.copy(albumView = AlbumView.Others).load(api, HomeLayout.restore(), cursor = "page2")
        assertEquals("not_mine", calls.last().url.queryParameter("view"))
        assertEquals("page2", calls.last().url.queryParameter("after"))
        assertTrue(runCatching { albums.copy(albumView = AlbumView.Nobody).load(api, HomeLayout.restore()) }.isFailure)
        assertEquals(4, calls.size)
    }

    @Test fun scopedTracksKeepViewAndSeparateApprovalAlbumsWhenPaging() = runBlocking {
        val page = """{"items":[{"id":"a","album_id":"one","title":"Play","artist_name":"A","album_title":"First","place":"yours"},
            {"id":"b","album_id":"two","title":"Ask","artist_name":"A","album_title":"Second","place":"waiting"}],"next":"after1"}"""
        val api = session(me, """{"items":[]}""", page, """{"items":[]}""")
        api.refreshAccess()
        BrowseSource(Destination.Artists, albumView = AlbumView.Others).load(api, HomeLayout.restore())
        assertEquals("not_mine", calls.last().url.queryParameter("view"))
        val source = BrowseSource(Destination.Tracks, account = AccountRules(), albumView = AlbumView.Server)
            .withSort(LibrarySort(LibraryField.Album))
        val rows = source.load(api, HomeLayout.restore(), cursor = "before", visibleTracks = emptyList())
        assertEquals(listOf("a"), rows.page!!.tracks.map { it.id })
        assertEquals("two", rows.picks.single().pin.id)
        assertNull(source.accountPlaylist)
        source.continuation(rows.next)!!.load(api)
        assertEquals("after1", calls.last().url.queryParameter("after"))
        for (call in calls.takeLast(2)) {
            assertEquals("server", call.url.queryParameter("view"))
            assertEquals("album", call.url.queryParameter("sort"))
            assertNotNull(call.url.queryParameter("rule_group"))
        }
    }

    @Test fun advancedScopeFollowsPagesAndExclusionsBeforeApprovals() = runBlocking {
        val first = """{"items":[
            {"id":"a","album_id":"one","title":"A","artist_name":"A","album_title":"First","place":"yours"},
            {"id":"b","album_id":"skip","title":"B","artist_name":"A","album_title":"Skip","place":"waiting"}],"next":"page2"}"""
        val favorites = """{"items":[{"id":"b"}]}"""
        val last = """{"items":[
            {"id":"c","album_id":"two","title":"C","artist_name":"A","album_title":"Second","place":"waiting"},
            {"id":"d","album_id":"two","title":"D","artist_name":"A","album_title":"Second","place":"waiting"},
            {"id":"e","album_id":"three","title":"E","artist_name":"A","album_title":"Third","place":"on_server"}]}"""
        val api = session(me, first, favorites, last)
        val source = BrowseSource(Destination.Tracks, conditions = mapOf(Condition.NotFavorite to "true"), albumView = AlbumView.Server)
        assertTrue(source.supportsCollection)
        assertTrue(runCatching { source.load(api, HomeLayout.restore()) }.isFailure)
        api.refreshAccess()
        assertTrue(runCatching { source.copy(albumView = AlbumView.Nobody).load(api, HomeLayout.restore()) }.isFailure)
        assertEquals(1, calls.size)
        val rows = source.load(api, HomeLayout.restore())
        assertEquals(listOf("a"), rows.page!!.tracks.map { it.id })
        assertEquals(listOf("two", "three"), rows.picks.map { it.pin.id })
        assertEquals(listOf("server", "server", "server"), calls.drop(1).map { it.url.queryParameter("view") })
        assertEquals("true", calls[2].url.queryParameter("favorites"))
        assertEquals("page2", calls.last().url.queryParameter("after"))
    }

    @Test fun deviceSavesCannotDropCollectionOrAccountRules() {
        val mine = BrowseSource(Destination.Tracks, query = "music")
        assertNotNull(mine.devicePlaylist)
        assertNotNull(FilteredSection.from(mine))
        for (source in listOf(mine.copy(albumView = AlbumView.Server), mine.copy(account = AccountRules()),
            BrowseSource(Destination.Albums, query = "music", albumView = AlbumView.Others),
            BrowseSource(Destination.Artists, query = "music", albumView = AlbumView.Nobody))) {
            assertNull(source.devicePlaylist)
            assertNull(FilteredSection.from(source))
        }
    }

    @Test fun weeklyPicksSeparateOpeningFromPlayingAndRespectProfileChanges() = runBlocking {
        val picks = """{"status":"ready","set":{"picks":[
            {"album":{"title":"One","local_id":"one","in_library":true,"place":"yours"}},
            {"album":{"title":"Two","local_id":"two","in_library":true,"place":"waiting"}},
            {"album":{"title":"Three","local_id":"three","in_library":true,"place":"on_server"}},
            {"state":"arrived","album":{"title":"Gone","local_id":"old","in_library":true,"place":"not_held",
            "musicbrainz_id":"de305d54-75b4-431b-adb2-eb6b9e546014"}}]}}"""
        val api = session(admin, picks, me, picks)
        api.refreshAccess()
        val first = api.weekly(WeeklyTab.Week).albums
        assertEquals(listOf(true, false, true, false), first.map { it.playable })
        api.refreshAccess()
        assertTrue(runCatching { api.weeklyTracks(first[2]) }.isFailure)
        val current = api.weekly(WeeklyTab.Week).albums
        assertEquals(listOf(true, false, false, false), current.map { it.playable })
        assertEquals("Waiting for approval", current[1].status)
        assertEquals("On the server", current[2].status)
        assertEquals("two", api.weeklyPin(current[1], forPlayback = false).id)
        assertTrue(runCatching { api.weeklyTracks(current[1]) }.isFailure)
        assertFalse(current.last().canOpen)
        assertEquals(4, calls.size)
    }

    @Test fun sharingNeedsNewReviewIfWebChangesConflictCount() = runBlocking {
        val disabled = """{"enabled":false}"""
        val api = session(me, disabled, """{"conflicts":1}""", disabled, """{"conflicts":2}""")
        api.refreshAccess()
        val review = api.reviewSharing()
        assertEquals(1, review.conflicts)
        assertTrue(runCatching { api.changeSharing(review) }.exceptionOrNull() is RequestChanged)
        assertTrue(calls.all { it.method == "GET" })
    }

    @Test fun legacyAndPermissions() {
        val profile = AccountProfile(Any(), JSONObject(me).put("display_name", "Test"))
        assertTrue(profile.libraryAccess?.restricted == true)
        assertNull(AccountProfile(Any(), JSONObject().put("id", "old").put("display_name", "Test")).libraryAccess)
        assertNull(LibraryAccess.from(JSONObject("""{"id":"u","role":"admin"}""")))
        val access = LibraryAccess.from(JSONObject(me))!!
        assertFalse(access.direct(AlbumPlace.Waiting))
        assertFalse(access.direct(AlbumPlace.Server))
        assertTrue(access.direct(AlbumPlace.Yours))
        assertFalse(AlbumView.Nobody in access.views())
        for (other in listOf(admin, me.replace("user", "trusted"), me.replace("own", "whole"), me.replace("true", "false"))) {
            val current = requireNotNull(LibraryAccess.from(JSONObject(other)))
            assertTrue(current.direct(AlbumPlace.Server))
            assertFalse(current.direct(AlbumPlace.Waiting))
        }
        assertEquals("Waiting for approval", requestReceipt(AlbumPlace.Waiting, "Imported"))
    }

    @Test fun askThenCancelAndGuardAgainstWebApproval() = runBlocking {
        val waiting = album.replace("on_server", "waiting")
        val api = session(me, me, album, """{"albums":[$waiting]}""", me, waiting, "", me, album.replace("on_server","yours"))
        val access = api.refreshAccess()!!
        assertEquals(AlbumPlace.Waiting, api.changeAlbum("album", AlbumPlace.Server, access))
        assertEquals("POST", calls.last().method)
        assertEquals("/music/api/v3/me/library/albums", calls.last().url.encodedPath)
        assertEquals("album", body().getJSONArray("album_ids").getString(0))
        assertEquals(AlbumPlace.Server, api.changeAlbum("album", AlbumPlace.Waiting, access))
        assertEquals("DELETE", calls.last().method)
        assertEquals("album", body().getJSONArray("album_ids").getString(0))
        assertTrue(runCatching { api.changeAlbum("album", AlbumPlace.Waiting, access) }.exceptionOrNull() is RequestChanged)
        assertEquals(1, calls.count { it.method == "DELETE" })
    }

    @Test fun approvalsUseLocalIdsAndExplicitDeclines() = runBlocking {
        val api = session(admin, "{}", cards, admin, "{}", cards, """{"approved":1,"rejected":1,"skipped":0}""")
        api.decidePlaylist(api.playlistApprovals().single(), setOf("one"))
        assertTrue(calls.last().url.encodedPath.endsWith("/library-adds/b/decide"))
        assertEquals("one", body().getJSONArray("approve_ids").getString(0))
        assertEquals("two", body().getJSONArray("reject_ids").getString(0))
    }

    @Test fun randomPreviewAsksDNToShuffleFilteredSongsBeforeApplyingTheLimit() = runBlocking {
        val api = session("""{"items":[]}""")
        val draft = AccountRules(listOf(RuleField.Lossless.rule()), limit = 3, playlistOrder = PlaylistOrder.Random)
        api.previewAccount(draft)
        val url = calls.single().url
        assertEquals("random", url.queryParameter("sort"))
        assertEquals("3", url.queryParameter("limit"))
        assertEquals(draft.query(), url.queryParameter("rule_group"))
    }

    @Test fun savedRuleGroupUsesDNNormalizationWithoutSendingPersonalOrderToBrowse() = runBlocking {
        val normalized = """{"id":"mix","name":"Quiet","revision":2,"sort":"play_count","order":"desc","limit":5,
            "rule_group":{"match":"any","rules":[{"field":"duration","op":"at_most","value":240},{"field":"lossless","value":true}]}}"""
        val api = session("""{"items":[]}""", normalized)
        val leaves = listOf(AccountRule(RuleField.Duration, "at_most", "240"), RuleField.Lossless.rule())
        val draft = AccountRules(emptyList(), groups = listOf(RuleGroup(leaves, true)), descending = true,
            limit = 5, playlistOrder = PlaylistOrder.Plays)
        api.previewAccount(draft)
        assertEquals("title", calls.last().url.queryParameter("sort"))
        val key = java.util.UUID.randomUUID()
        val result = api.saveAccountList("Quiet", draft, createKey = key)
        assertEquals("play_count", body().getString("sort"))
        assertEquals(key.toString(), body().getString("idempotency_key"))
        assertEquals(1, body().getJSONObject("rule_group").getJSONArray("groups").length())
        assertEquals(draft.copy(rules = leaves, any = true, groups = emptyList()), result.definition)
    }

    @Test fun mixedMatchesAcrossBatchesStayScopedToTheDestination() = runBlocking {
        val api = session(me, """{"membership":{"0":["p"],"1":["other"]},"other_copies":{"0":[{"playlist_id":"p"}],"99":[{"playlist_id":"p"}]}}""",
            """{"membership":{"0":["p"],"1":["other"]}}""")
        api.refreshAccess()
        val tracks = List(102) { song.copy(id = "s" + it) }
        val warning = api.otherCopies("p", tracks, null)!!
        assertEquals(setOf(0, 99, 100), warning.indexes)
        assertTrue(runCatching { copyWarning(JSONObject(), 1, "p", JSONObject("""{"1":["p"]}""")) }.isFailure)
    }

    @Test fun scopedSearchAndDuplicateCheck() = runBlocking {
        val result = """{"artists":[],"albums":[{"kind":"album","id":"a","title":"First","in_library":true,"place":"on_server"}],
            "tracks":[{"kind":"track","title":"T","id":"t","in_library":true,"place":"waiting","track":{"album_id":"a"}}]}"""
        val api = session(me, result, """{"membership":{},"other_copies":{"0":[{"playlist_id":"other"}],
            "1":[{"playlist_id":"p","album_title":"Second"}]}}""")
        api.refreshAccess()
        val page = api.librarySearch("T")
        assertTrue(page.page!!.tracks.isEmpty())
        assertEquals("On the server", page.picks.single().pin.detail)
        val warning = api.otherCopies("p", listOf(song, song.copy(id = "s")), null)!!
        assertEquals(setOf(1), warning.indexes)
        assertEquals("s", body().getJSONArray("tracks").getJSONObject(1).getString("local_track_id"))
    }

    @Test fun rateVerifiedCopiesOnlyAfterRecheck() = runBlocking {
        val ratings = """{"tracks":{"t":3,"s":2}}"""
        val api = session(copies, ratings, copies, ratings,
            """{"kind":"track","item_id":"t","rating":4,"recording_copy_ids":["t","s"]}""")
        val review = api.recordingCopies(song)!!
        api.rateCopies(review, 4)
        assertTrue(body().getBoolean("include_recording_copies"))
        assertEquals("PUT", calls.last().method)
    }

    @Test fun libraryAndJamEventsStaySeparate() {
        var received = 0
        readEvents(Buffer().writeUtf8("event: jam_notice\n\nevent: library_changed\ndata: {}\n\nevent: library_changed\n"),
            { true }, true) { received++ }
        assertEquals(1, received)
    }
}
