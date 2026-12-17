package app.otohari.core

import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test

class CatalogPreviewsTest {
    @Test fun weeklyActionsLocalizeWithoutChangingNavigationKeys() {
        assertEquals(listOf("This week", "Dig further", "Later", "Past weeks", "Kept picks"), WeeklyTab.entries.map { it.label })
        for (language in AppLanguage.entries) {
            assertEquals(WeeklyTab.entries.size, WeeklyTab.entries.map { language[it.title] }.distinct().size)
            assertNotEquals(language[InterfaceLabel.ResumeQueue], language[InterfaceLabel.Play])
            assertNotEquals(language[InterfaceLabel.SampleMissing], language[InterfaceLabel.SampleFailed])
        }
    }

    private val calls = mutableListOf<Request>()
    private val lengths = mutableListOf<Long>()
    private fun session(vararg responses: String) = DroppedNeedle("https://music.example/dn", "otohari-tv",
        { request, limit ->
            lengths += limit
            val text = responses[calls.size]
            calls += request
            if (text == "clip") Reply(206, byteArrayOf(1, 2), "audio/mp4; charset=binary")
            else if (text == "bad-query") Reply(422, byteArrayOf())
            else if (text == "denied") Reply(403, byteArrayOf())
            else Reply(200, text.toByteArray())
        }, { 0 }, {}).Session("test", "TV")

    @Test fun categoryPagesUseRawOffsetAndRejectStaleReplies() = runBlocking {
        val local = """{"kind":"track","in_library":true,"id":"song01","title":"Live","artist":"River","track":{"album_id":"album01","album_title":"Disc","duration_seconds":162}}"""
        val preview = """{"kind":"track","in_library":false,"title":"Unreleased","artist":"River"}"""
        val rows = (List(23) { local } + preview).joinToString(",")
        val first = """{"bucket":"tracks","offset":0,"limit":24,"status":"partial","results":[$rows]}"""
        val api = session(first, """{"bucket":"tracks","offset":0,"limit":24,"results":[]}""", """{"bucket":"tracks","offset":24,"limit":24,"status":"ok","results":[]}""", """{"bucket":"artists","offset":0,"limit":24,"status":"ok","results":[{"kind":"artist","title":"No catalog ID","id":"artist01","in_library":true},{"kind":"artist","title":"Band","id":"artist02","in_library":true,"musicbrainz_id":"11111111-1111-4111-8111-111111111111"}]}""", """{"bucket":"albums","offset":0,"limit":24,"status":"ok","results":[{"kind":"album","title":"Local","artist":"Band","id":"album01","in_library":true},{"kind":"album","title":"Preview","artist":"Band","in_library":false}]}""")
        val page = CatalogPage(CatalogBucket.Tracks)
        val result = api.catalogSearch(" R+B ", page)
        assertTrue(result.incomplete)
        assertEquals(listOf("song01"), result.local.map { it.id })
        assertEquals(162.0, result.local.single().durationSeconds!!, 0.01)
        assertEquals(listOf("Unreleased"), result.items.map { it.title })
        val next = result.next!!
        assertEquals(24, next.offset)
        assertEquals(page, next.previous)
        assertEquals(2, next.number)
        assertTrue(runCatching { api.catalogSearch("R+B", next) }.exceptionOrNull() is IllegalArgumentException)
        val last = api.catalogSearch("R+B", next)
        assertEquals(next, last.page)
        assertNull(last.next)
        assertEquals("/dn/api/v3/search/tracks", calls.last().url.encodedPath)
        assertEquals("24", calls.last().url.queryParameter("offset"))
        assertEquals("R+B", calls.last().url.queryParameter("q"))
        val artists = api.catalogSearch("River", CatalogPage(CatalogBucket.Artists))
        assertEquals(listOf("artist01"), artists.collections.map { it.id })
        assertEquals("artist02", artists.artists.single().local!!.id)
        val albums = api.catalogSearch("River", CatalogPage(CatalogBucket.Albums))
        assertEquals(listOf("album01"), albums.collections.map { it.id })
        assertEquals(listOf("Preview"), albums.items.map { it.title })
        assertTrue(runCatching { api.catalogSearch("https://song.link/i/7", page) }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(5, calls.size)
        assertTrue(calls.all { it.method == "GET" })
    }

    @Test fun explicitCatalogSearchKeepsExternalRowsSeparateAndEscapesAllPreviewFields() = runBlocking {
        val session = session("""{"albums":[{"kind":"album","title":"A+B & C","artist":"R+B","in_library":false,"requested":true},
            {"kind":"album","title":"Local","artist":"Band","in_library":true},{"kind":"album","title":"Unknown","artist":"Band"}],
            "tracks":[{"kind":"track","title":"Song?","artist":"R+B","in_library":false,"remote_track":{"album_title":"Disc"}}],
            "album_status":"ok","track_status":"partial"}""",
            """{"tracks":[{"title":"One","preview_url":"https://p.dzcdn.net/a"},
             {"title":"Repeat","preview_url":"https://p.dzcdn.net/a"},
             {"title":"Two","preview_url":"https://audio-ssl.itunes.apple.com/b"}]}""",
            """{"preview_url":"https://s.mzstatic.com/c"}""", "clip")
        assertTrue(session.catalogSearch("  ").items.isEmpty())
        val hits = session.catalogSearch("  R+B  ")
        assertTrue(hits.incomplete)
        assertEquals(listOf("A+B & C", "Song?"), hits.items.map { it.title })
        assertTrue(hits.items.first().requested)
        assertEquals("Disc", hits.items.last().context)
        assertEquals("all", calls.first().url.queryParameter("scope"))
        assertEquals("R+B", calls.first().url.queryParameter("q"))
        val clips = session.previews(hits.items.first())
        assertEquals(listOf("One", "Two"), clips.map { it.title })
        val song = session.previews(hits.items.last()).single()
        assertEquals("Song?", song.title)
        assertEquals("R+B", calls[1].url.queryParameter("artist"))
        assertEquals("A+B & C", calls[1].url.queryParameter("album"))
        assertEquals("Song?", calls[2].url.queryParameter("track"))
        assertEquals("/dn/api/v3/discover/track-preview", calls[2].url.encodedPath)
        assertTrue(calls.all { it.header("Authorization") == "Bearer test" })
        assertArrayEquals(byteArrayOf(1, 2), session.previewBytes(song))
        assertEquals(2_097_152L, lengths.last())
        val provider = calls.last()
        assertEquals("s.mzstatic.com", provider.url.host)
        for (header in listOf("Authorization", "Cookie", "Referer")) assertNull(provider.header(header))
    }

    @Test fun rejectUnapprovedProvidersAndInvalidResponsesBeforePlayback() = runBlocking {
        val addresses = listOf("http://a.dzcdn.net/1", "https://a.dzcdn.net.other.example/1", "https://foo@a.mzstatic.com/1",
            "https://a.mzstatic.com:8443/1", "https://unlisted.example/audio", "file:///tmp/audio")
        for (address in addresses) {
            val clip = PreviewClip("Song", "Artist", address)
            assertTrue(runCatching { clip.load { _, _ -> fail("Unexpected download"); error("fetch") } }.exceptionOrNull() is IllegalArgumentException)
        }
        val clip = PreviewClip("Song", "Artist", "https://a.dzcdn.net/song")
        for (reply in listOf(Reply(302, byteArrayOf(1), "audio/mp4"), Reply(200, ByteArray(0), "audio/mpeg"),
            Reply(200, byteArrayOf(1), "text/html"), Reply(200, ByteArray(2_097_153), "application/octet-stream"))) {
            assertTrue(runCatching { clip.load { _, _ -> reply } }.isFailure)
        }
    }

    @Test fun albumSamplesKeepServerOrderAndOnlyUseValidPositionsAndRoles() = runBlocking {
        val rows = (1..10).joinToString(",") { n ->
            val position = when (n) { 1 -> "7"; 2 -> "false"; else -> "-1" }
            val role = when (n) { 1 -> "best_known"; 2 -> "opener"; 3 -> "deep_cut"; else -> "other" }
            """{"title":"Song $n","artist_name":"Guest","position":$position,"role":"$role","preview_url":"https://p.dzcdn.net/$n"}"""
        }
        val api = session("""{"tracks":[$rows]}""")
        val clips = api.previews(CatalogItem(CatalogKind.Album, "Album", "Band", "", false))
        assertEquals("8", calls.single().url.queryParameter("count"))
        assertNull(calls.single().url.queryParameter("mode"))
        assertEquals(8, clips.size)
        assertEquals("7 · Song 1", clips.first().rowTitle(0))
        assertEquals("Guest", clips.first().artist)
        assertEquals("2 · Song 2", clips[1].rowTitle(1))
        assertNull(clips[2].position)
        assertEquals(listOf(InterfaceLabel.PreviewBestKnown, InterfaceLabel.PreviewOpener, InterfaceLabel.PreviewDeepCut, null),
            clips.take(4).map { it.role })
    }

    @Test fun weeklySamplesRetryAnUnsupportedModeOnly() = runBlocking {
        val item = CatalogItem(CatalogKind.Album, "Album", "A+B", "", false, highlights = true)
        val api = session("bad-query", """{"tracks":[{"title":"Old","preview_url":"https://p.dzcdn.net/old"}]}""", "denied")
        assertEquals("Old", api.previews(item).single().title)
        assertEquals("audition", calls.first().url.queryParameter("mode"))
        assertEquals(calls[0].url.newBuilder().removeAllQueryParameters("mode").build(), calls[1].url)
        assertEquals("A+B", calls[1].url.queryParameter("artist"))
        assertTrue(runCatching { api.previews(item) }.exceptionOrNull() is java.io.IOException)
        assertEquals(3, calls.size)
    }

    @Test fun arrivedSamplesResolveByGroupOnDemandAndRejectAnUnrelatedMatch() = runBlocking {
        val group = "11111111-1111-4111-8111-111111111111"
        val album = """{"title":"Mine","artist_name":"Artist","in_library":true,"musicbrainz_id":"$group"}"""
        val api = session("""{"status":"ready","set":{"picks":[{"state":"arrived","album":$album}]}}""",
            """{"items":[{"album_id":"owned","release_group_mbid":"$group"}]}""",
            """{"items":[{"id":"song","title":"Two","artist_name":"Guest","album_id":"owned","album_title":"Mine"}]}""",
            """{"items":[{"album_id":"other","release_group_mbid":"22222222-2222-4222-8222-222222222222"}]}""")
        val pick = api.weekly(WeeklyTab.Week).albums.single()
        assertNull(pick.sampleItem())
        val sample = requireNotNull(pick.expandedSample())
        assertEquals(1, calls.size)
        assertEquals("Two", api.previews(sample).single().title)
        assertEquals("/dn/api/v3/library/albums/match/$group", calls[1].url.encodedPath)
        assertEquals("owned", calls[2].url.queryParameter("album_id"))
        val row = org.json.JSONObject(album).exploreItem(ExploreSection.Popular, origin = RecommendationOrigin.Deck)
        val deck = requireNotNull(row?.libraryPreview)
        assertTrue(runCatching { api.previews(deck) }.isFailure)
        assertEquals(4, calls.size)
        assertEquals(calls[1].url, calls.last().url)
    }

    @Test fun dailyMixPreviewKeepsTheDisplayedRecordingWhenTheSlotChanges() = runBlocking {
        val board = """{"sections":[{"key":"daily_mixes","content":{"shape":"mixes","mixes":[{"id":"slot","name":"Morning","tracks":[
            {"title":"Same","artist_name":"Guest","local_track_id":"take1","reason":{"line":"ignore"}},
            {"title":"Same","artist_name":"Guest","kind":"new","reason":{"line":"Near Sunset"}},
            {"title":"Same","artist_name":"Guest","local_track_id":"take2","album":{"title":"Live"}}]}]}}]}"""
        val api = session(board, board.replace("take2", "take3"), "clip", "{}")
        val mix = requireNotNull(api.discover().single().mix)
        assertEquals(listOf(0, null, 1), mix.entries.map { it.queueIndex })
        assertEquals(listOf(null, "Near Sunset", null), mix.entries.map { it.reason })
        assertEquals("ライブラリ内2曲 · 新規1曲", mix.summary(AppLanguage.ja))
        assertEquals("新規 · Guest", mix.entries[1].subtitle(AppLanguage.ja))
        assertEquals("take3", api.discover().single().tracks.last().id)
        val sample = requireNotNull(mix.entries.last().sample)
        assertTrue(runCatching { session().previews(sample) }.exceptionOrNull() is IllegalArgumentException)
        val clip = api.previews(sample).single()
        assertArrayEquals(byteArrayOf(1, 2), api.previewBytes(clip))
        assertEquals("/dn/api/v3/stream/local/take2", calls.last().url.encodedPath)
        assertEquals("bytes=0-2097151", calls.last().header("Range"))
        assertTrue(api.previews(requireNotNull(mix.entries[1].sample)).isEmpty())
        assertEquals("/dn/api/v3/discover/track-preview", calls.last().url.encodedPath)
        assertEquals(4, calls.size)
    }

    @Test fun suggestionUsesOnlyTheExactTrackAndOriginalOnlineSession() = runBlocking {
        val api = session("clip")
        val item = api.suggestionPreview(Track("song02", "Version", "Guest", "Live", "record"))
        assertEquals(InterfaceLabel.LibraryPreview, item.previewLabel)
        val clip = api.previews(item).single()
        assertEquals("Version", clip.title)
        assertTrue(runCatching { session().previews(item) }.exceptionOrNull() is IllegalArgumentException)
        api.offlineOnly = true
        assertTrue(runCatching { api.previews(item) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { api.previewBytes(clip) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(calls.isEmpty())
        api.offlineOnly = false
        assertArrayEquals(byteArrayOf(1, 2), api.previewBytes(clip))
        assertEquals("/dn/api/v3/stream/local/song02", calls.single().url.encodedPath)
        assertEquals("bytes=0-2097151", calls.single().header("Range"))
    }

    @Test fun expandedWeeklyPickPlaysOnlyBoundedAudioFromThisLibrary() = runBlocking {
        val picks = """{"status":"ready","set":{"picks":[{"album":{"title":"Mine","artist_name":"Artist","in_library":true,"local_id":"owned"}}]}}"""
        val page = """{"items":[{"id":"second","title":"Two","artist_name":"Guest","album_id":"owned","album_title":"Mine","track_number":2},
            {"id":"fourth","title":"Four","artist_name":"Artist","album_id":"owned","album_title":"Mine","track_number":4}]}"""
        val api = session(picks, page, "clip", "unbounded", page.replace("owned","other"), """{"items":[]}""")
        val pick = api.weekly(WeeklyTab.Week).albums.single()
        assertNull(pick.sampleItem())
        val item = requireNotNull(pick.expandedSample())
        val clips = api.previews(item)
        assertEquals(listOf("2 · Two", "4 · Four"), clips.mapIndexed { i, clip -> clip.rowTitle(i) })
        assertEquals("Guest", clips.first().artist)
        val list = calls.last().url
        assertEquals("/dn/api/v3/library/tracks", list.encodedPath)
        assertEquals("owned", list.queryParameter("album_id"))
        assertEquals("album", list.queryParameter("sort"))
        assertEquals("8", list.queryParameter("limit"))
        assertTrue(runCatching { session().previewBytes(clips.last()) }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(2, calls.size)
        assertArrayEquals(byteArrayOf(1, 2), api.previewBytes(clips.last()))
        val call = calls.last()
        assertEquals("/dn/api/v3/stream/local/fourth", call.url.encodedPath)
        assertEquals("bytes=0-2097151", call.header("Range"))
        assertEquals("Bearer test", call.header("Authorization"))
        assertEquals(2_097_152L, lengths.last())
        assertTrue(runCatching { api.previewBytes(clips.first()) }.isFailure)
        assertTrue(runCatching { api.previews(item) }.isFailure)
        assertTrue(api.previews(item).isEmpty())
        assertEquals(6, calls.size)
        assertTrue(calls.all { it.method == "GET" && it.url.host == "music.example" })
    }

    @Test fun discoverObservationOnlyTargetsGroupAndNeverScrobbles() = runBlocking {
        val group = "11111111-1111-4111-8111-111111111111"
        val session = session("""{"status":"ready","set":{"picks":[
            {"album":{"title":"New","artist_name":"Artist","musicbrainz_id":"$group","in_library":false}},
            {"album":{"title":"Mine","artist_name":"Artist","in_library":true,"local_id":"album"}}]}}""",
            """{"tracks":null}""", "")
        val picks = session.weekly(WeeklyTab.Week).albums
        assertNull(picks.last().sampleItem())
        assertTrue(session.previews(picks.first().sampleItem()!!).isEmpty())
        assertEquals("audition", calls[1].url.queryParameter("mode"))
        assertEquals(2, calls.size)
        session.reportSample(picks.first())
        assertEquals("/dn/api/v3/discover/picks/events", calls.last().url.encodedPath)
        val body = org.json.JSONObject(okio.Buffer().also { calls.last().body!!.writeTo(it) }.readUtf8())
        assertEquals(group, body.getString("release_group_mbid"))
        assertEquals("sampled", body.getString("event"))
    }
}
