package app.otohari.core

import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ArtistCatalogTest {
    private val id = "aabbaabb-1111-2222-3333-444455556666"
    private val other = "bbbbbbbb-1111-2222-3333-444455556666"
    private val artist = CatalogArtist(id, "Same", "Band", null)
    private val calls = mutableListOf<Request>()
    private fun session(vararg responses: String) = DroppedNeedle("https://music.example/dn", "otohari-tv", { request, _ ->
        val body = responses[calls.size]
        calls.add(request)
        Reply(if (body == "missing") 404 else 200, body.toByteArray())
    }, { 0 }, {}).Session("test", "TV")
    private fun body() = JSONObject(Buffer().also { calls.last().body!!.writeTo(it) }.readUtf8())

    @Test fun popularityRanksOwnedRecordingsAcrossPagesAndKeepsUnmatchedSongs() = runBlocking {
        val pin = Pin(Kind.Artist, "a", "Band", seed = RadioSeed(id, null, null, null))
        val source = BrowseSource(Destination.Artists, pin, artistSection = ArtistSection.Popularity)
        val start = """{"items":[{"id":"one","artist_name":"Band","album_id":"a","album_title":"Album","title":"Extra"},{"id":"two","artist_name":"Band","album_id":"a","album_title":"Album","title":"Early","recording_mbid":"$id"}],"next":"p"}"""
        val chart = """{"source":"listenbrainz","songs":[{"recording_mbid":"$id","listen_count":10},{"recording_mbid":"${other.uppercase()}","listen_count":23}]}"""
        val end = """{"items":[{"id":"three","artist_name":"Band","album_id":"a","album_title":"Album","title":"Later","recording_mbid":"$other"},{"id":"four","artist_name":"Band","album_id":"a","album_title":"Album","title":"Copy","recording_mbid":"$id"}]}"""
        val api = session(start, chart, end, start, "missing")
        val ranked = source.load(api, HomeLayout.restore())
        assertEquals(listOf("three", "two", "four", "one"), ranked.page!!.tracks.map { it.id })
        assertEquals(mapOf("two" to 10L, "three" to 23L, "four" to 10L), ranked.page!!.listenBrainzCounts)
        assertNull(ranked.next)
        assertEquals("listenbrainz", calls[1].url.queryParameter("source"))
        assertEquals("50", calls[1].url.queryParameter("count"))
        assertEquals("p", calls[2].url.queryParameter("after"))
        val fallback = source.load(api, HomeLayout.restore())
        assertTrue(fallback.page!!.listenBrainzCounts.isEmpty())
        assertEquals("p", fallback.next)
        assertEquals(listOf("one", "two"), fallback.page!!.tracks.map { it.id })
    }

    @Test fun highlightsKeepRankAndLibraryIdentityWithoutReplacingTheFullChart() = runBlocking {
        val chart = """{"albums":[{"title":"First","musicbrainz_id":"$other","local_id":"foreign","in_library":false},
            {"title":"Duplicate","musicbrainz_id":"$other"},{"title":"Local","local_id":"copy","in_library":true},
            {"title":"Only in full chart","musicbrainz_id":"$id"}]}"""
        val api = session(chart, chart, """{"albums":[{"title":"Unknown","local_id":"not-owned"}]}""")
        val preview = api.artistHighlights(artist)
        assertEquals(listOf("First", "Local"), preview.map { it.sample.title })
        assertFalse(preview.first().owned)
        assertNull(preview.first().albumID)
        assertEquals("copy", api.libraryAlbum(preview.last()).id)
        assertEquals("/dn/api/v3/artists/$id/top-albums", calls.single().url.encodedPath)
        assertEquals("3", calls.single().url.queryParameter("count"))
        assertEquals(4, api.artistPage(artist, Discography.TopAlbums).entries.size)
        assertEquals("20", calls.last().url.queryParameter("count"))
        assertTrue(api.artistHighlights(artist).isEmpty())
    }

    @Test fun catalogSearchPreservesDistinctArtistsWithoutInventingLocalIDs() = runBlocking {
        val api = session("""{"artist_status":"partial","albums":[],"tracks":[],"artists":[
            {"kind":"artist","musicbrainz_id":"$id","title":"Same","id":"remote","disambiguation":"Band","in_library":false},
            {"kind":"artist","musicbrainz_id":"$id","title":"Duplicate"},
            {"kind":"artist","musicbrainz_id":"$other","title":"Same","id":"local","in_library":true},
            {"kind":"artist","musicbrainz_id":"../bad","title":"Other"}]}""",
            """{"country":"GB","tags":["rock","rock"]}""", """{"description":"A band"}""")
        val hits = api.catalogSearch("Same")
        assertEquals("artists,albums,tracks", calls.single().url.queryParameter("buckets"))
        assertTrue(hits.incomplete)
        assertEquals(listOf(id, other), hits.artists.map { it.id })
        assertNull(hits.artists.first().local)
        assertEquals("local", hits.artists.last().local?.id)
        val profile = api.catalogProfile(hits.artists.first())
        assertEquals("Band · GB", profile.summary)
        assertEquals("A band", profile.biography)
        assertEquals("artist:$id", profile.radio?.id)
        assertEquals("covers/artist/$id", CollectionArt.path("artist:$id"))
        assertNull(CollectionArt.path("artist:bad"))
    }

    @Test fun sparseDiscographyAndLibraryAlbumUseSeparateIDs() = runBlocking {
        val api = session("""{"eps":[],"has_more":true,"next_offset":100}""",
            """{"offset":100,"eps":[{"id":"$other","title":"Live","in_library":true}],"has_more":false}""",
            """{"items":[{"album_id":"local","release_group_mbid":"$other"}]}""",
            """{"items":[{"album_id":"wrong","release_group_mbid":"$id"}]}""")
        val entry = api.artistPage(artist, Discography.EPs).entries.single()
        assertEquals("100", calls.last().url.queryParameter("offset"))
        assertEquals("100", calls.last().url.queryParameter("limit"))
        assertEquals("local", api.libraryAlbum(entry).id)
        assertEquals("/dn/api/v3/library/albums/match/$other", calls.last().url.encodedPath)
        assertTrue(runCatching { api.libraryAlbum(entry) }.isFailure)
    }

    @Test fun sparseFetchIsBoundedAndRejectsStuckCursor() = runBlocking {
        val api = session(*(1..6).map { """{"singles":[],"has_more":true,"next_offset":$it}""" }.toTypedArray(),
            """{"singles":[],"has_more":true,"next_offset":6}""")
        val page = api.artistPage(artist, Discography.Singles)
        assertEquals(5, page.next)
        assertEquals(5, calls.size)
        assertTrue(runCatching { api.artistPage(artist, Discography.Singles, 5) }.isFailure)
    }

    @Test fun chartPlaysOnlyLocalFilesAtExactDiscAndTrackPositions() = runBlocking {
        val api = session("""{"source":"listenbrainz","songs":[{"title":"Local","listen_count":42,"release_group_mbid":"$other","track_number":3},
            {"title":"Remote","listen_count":11,"release_group_mbid":"$other","disc_number":2,"track_number":3},{"title":"Missing"}]}""",
            """{"items":[{"source":"remote","release_group_mbid":"$other","disc_number":2,"track_number":3,"track_source_id":"wrong"},
            {"source":"local","release_group_mbid":"$id","track_number":3,"track_source_id":"other"},
            {"source":"local","release_group_mbid":"$other","track_number":3,"track_source_id":"file","duration":42.5,"format":"FLAC"}]}""", "cover")
        val rows = api.artistPage(artist, Discography.TopSongs).entries
        assertEquals(listOf("file", null, null), rows.map { it.song?.id })
        assertEquals(42.5, rows.first().song?.durationSeconds)
        assertEquals(listOf(42L, 11L, null), rows.map { it.listenBrainzCount })
        val song = requireNotNull(rows.first().song)
        val snapshot = QueueSnapshot(listOf(song), 0, 2100, 0, null)
        val restored = requireNotNull(QueueSnapshot.decode(snapshot.encode())).tracks.single()
        assertEquals("flac", restored.format)
        assertEquals(1, restored.discNumber)
        assertEquals(3, restored.trackNumber)
        assertEquals("", restored.albumId)
        assertEquals("/art/group:$other", restored.artworkId)
        assertEquals(listOf("group:$other"), CollectionArt.from(listOf(restored)).parts)
        assertEquals("POST", calls.last().method)
        assertEquals(2, body().getJSONArray("items").length())
        assertEquals(1, body().getJSONArray("items").getJSONObject(0).getInt("disc_number"))
        assertEquals("cover", api.cover(restored)?.decodeToString())
        assertEquals("/dn/api/v3/covers/release-group/$other", calls.last().url.encodedPath)
        assertEquals(3, calls.size)
    }

    @Test fun chartWithAmbiguousFilesLeavesTheSongForPreview() = runBlocking {
        val api = session("""{"songs":[{"title":"Two matches","release_group_mbid":"$other","track_number":1}]}""",
            """{"items":[{"source":"local","release_group_mbid":"$other","track_number":1,"track_source_id":"a"},
                        {"source":"local","release_group_mbid":"$other","track_number":1,"track_source_id":"b"}]}""")
        val entry = api.artistPage(artist, Discography.TopSongs).entries.single()
        assertNull(entry.song)
        assertEquals("Two matches", entry.sample.title)
    }

    @Test fun partialChartsPreservePreviews() = runBlocking {
        val api = session("""{"albums":[],"needs_account":["listenbrainz"]}""",
            """{"songs":[{"title":"Song","release_group_mbid":"$other","track_number":1}]}""", "missing")
        assertTrue(api.artistPage(artist, Discography.TopAlbums).notice.contains("account"))
        val page = api.artistPage(artist, Discography.TopSongs)
        assertEquals("Song", page.entries.single().sample.title)
        assertFalse(page.entries.single().owned)
        assertTrue(page.notice.contains("Previews"))
    }

    @Test fun followChecksIdentityAndStaleAccountBeforeWriting() = runBlocking {
        val before = """{"artist_mbid":"$id","followed":false,"auto_download":false}"""
        val after = """{"artist_mbid":"$id","followed":true,"auto_download":false}"""
        val api = session(before, after, before, after, after.replace(id, other))
        val initial = api.followStatus(artist)
        assertTrue(runCatching { api.toggleFollow(artist, initial) }.isFailure)
        assertTrue(calls.all { it.method == "GET" })
        assertTrue(api.toggleFollow(artist, initial).followed)
        assertEquals("PUT", calls.last().method)
        assertEquals("/dn/api/v3/artists/$id/follow", calls.last().url.encodedPath)
        assertTrue(body().getBoolean("followed"))
        assertEquals(2, body().length())
        assertEquals(artist.name, body().getString("artist_name"))
        assertTrue(runCatching { api.followStatus(artist) }.isFailure)
    }

    @Test fun followPreservesArtistNameAndChecksApprovalBeforeUnfollowing() = runBlocking {
        val target = CatalogArtist(id, "  七 & \"Blue\"  ", "", null)
        val off = """{"artist_mbid":"$id","followed":false,"auto_download":false}"""
        val pending = """{"artist_mbid":"$id","followed":true,"auto_download":true,"auto_download_state":"pending"}"""
        val approved = pending.replace("pending", "approved")
        val api = session(off, off, pending, approved, approved, approved, off)
        val result = api.toggleFollow(target, api.followStatus(target))
        assertTrue(result.pendingDownload)
        assertTrue(runCatching { api.toggleFollow(target, result) }.isFailure)
        assertEquals(listOf("GET", "GET", "PUT", "GET"), calls.map { it.method })
        assertEquals(target.name.trim(), JSONObject(Buffer().also { calls[2].body!!.writeTo(it) }.readUtf8()).getString("artist_name"))
        assertFalse(api.toggleFollow(target, api.followStatus(target)).followed)
        assertEquals("PUT", calls.last().method)
        assertEquals(1, body().length())
        assertFalse(body().getBoolean("followed"))
    }

    @Test fun unsupportedFollowIsDistinctFromMalformedStatus() = runBlocking {
        val api = session("missing", """{"artist_mbid":"$id","followed":1,"auto_download":false}""")
        assertNull(api.availableFollowStatus(artist))
        assertTrue(runCatching { api.availableFollowStatus(artist) }.isFailure)
        assertEquals(listOf("GET", "GET"), calls.map { it.method })
    }

    @Test fun chartRetryRejectsMismatchedFinalPageAndKeepsTheRequestedPeriod() = runBlocking {
        val api = session(
            """{"items":[],"offset":0,"limit":24,"has_more":true}""",
            """{"items":[],"offset":0,"has_more":false}""",
            """{"items":[],"offset":24,"range_key":"this_month"}""",
            """{"items":[],"offset":24,"has_more":1}""",
            """{"items":[],"offset":24,"has_more":true,"limit":true}""",
            """{"items":[{"title":"Next"}],"range_key":"this_week","offset":24,"has_more":false}""")
        val first = api.explore(ExploreSection.Popular, ChartPeriod.Week)
        val next = requireNotNull(first.next)
        repeat(4) { assertTrue(runCatching { api.explore(ExploreSection.Popular, ChartPeriod.Week, next) }.isFailure) }
        val last = api.explore(ExploreSection.Popular, ChartPeriod.Week, next)
        assertEquals("Next", last.items.single().title)
        assertNull(last.next)
        assertEquals(listOf("0") + List(5) { "24" }, calls.map { it.url.queryParameter("offset") })
    }

    @Test fun exploreScopesChartsAndUsesOnlyVerifiedLocalIDs() = runBlocking {
        val api = session("""{"offset":24,"limit":24,"has_more":true,"items":[
            {"title":"Owned","artist_name":"In library","local_id":"a","in_library":true,"listen_count":3},
            {"title":"Remote","artist_name":"Band","local_id":"bad","in_library":false}]}""",
            """{"items":[{"name":"Local","local_id":"b","in_library":true},{"name":"Other","musicbrainz_id":"$id"}]}""",
            """{"offset":0,"limit":0,"has_more":true,"items":[]}""")
        val top = api.explore(ExploreSection.Top, ChartPeriod.Year, 24)
        assertEquals("this_year", calls.single().url.queryParameter("range"))
        assertEquals("/dn/api/v3/home/your-top/albums", calls.single().url.encodedPath)
        assertEquals(48, top.next)
        assertEquals("In library · 3 plays · In library", top.items.first().subtitle)
        assertEquals("In library · 3回再生 · ライブラリ内", top.items.first().caption(AppLanguage.ja))
        assertEquals("a", api.libraryAlbum(requireNotNull(top.items.first().album)).id)
        assertFalse(requireNotNull(top.items.last().album).owned)
        val trending = api.explore(ExploreSection.Trending).items
        assertEquals("b", trending.first().local?.id)
        assertEquals(id, trending.last().artist?.id)
        assertTrue(runCatching { api.explore(ExploreSection.Popular) }.isFailure)
    }

    @Test fun concertSourcesSurvivePreviewWithoutOpeningListingUrls() = runBlocking {
        val api = session("""{"items":[
            {"source":"jambase","artist_name":"Band","artist_mbid":"$id","event_name":"Tour","local_date":"2027-02-10",
             "status":"rescheduled","ticket_url":"https://outside.example/"},
            {"source":"ticketmaster","artist_name":"Band"},
            {"source":"skiddle","artist_name":"Band"},
            {"source":"unknown","artist_name":"Band"},
            {"artist_name":"Band"}]}""")
        val cards = api.discoveryPreview(HomeShelf.Concerts).cards
        assertEquals(listOf("JamBase · Rescheduled · Band · 2027-02-10", "Ticketmaster · Band",
            "Skiddle · Band", "Band", "Band"), cards.map { it.subtitle })
        assertEquals(id, cards.first().guide!!.items.single().artist!!.id)
        assertEquals("music.example", calls.single().url.host)
    }

    @Test fun concertCreditFollowsSourceAndDistanceUsesSavedCity() = runBlocking {
        val api = session("""{"items":[
            {"artist_name":"Band","source":"skiddle","city":"Kyoto","distance_km":0.5,"matched_city":"Kyoto"},
            {"artist_name":"Live","source":"jambase","city":"Oakland","region":"CA","country_code":"US",
             "distance_km":12.4,"matched_city":"San Francisco","ticket_url":"https://outside.example/"}
        ]}""", """{"items":[{"artist_name":"JamBase","matched_city":"Osaka","distance_km":true}]}""")
        val mixed = api.explore(ExploreSection.Concerts)
        assertTrue(mixed.hasJamBase)
        assertEquals(listOf("Skiddle · Band · Kyoto · <1 km",
            "JamBase · Live · Oakland · CA · US · 12.4 km from San Francisco"), mixed.items.map { it.subtitle })
        val older = api.explore(ExploreSection.Concerts)
        assertFalse(older.hasJamBase)
        assertEquals("JamBase · Osaka", older.items.single().subtitle)
        assertEquals(2, calls.size)
        assertTrue(calls.all { it.url.host == "music.example" })
    }

    @Test fun followingReleasesAndConcertsStayOnDN() = runBlocking {
        val api = session("""{"artists":[{"artist_mbid":"$id","name":"Band"}]}""",
            """{"items":[{"release_group_mbid":"$other","artist_mbid":"$id","artist_name":"Band","title":"Live","in_library":true}]}""",
            """{"configured":true,"items":[{"artist_mbid":"$id","artist_name":"Band","event_name":"Tour","status":"cancelled",
                "matched_city":"Tokyo","ticket_url":"https://example.org/"}]}""",
            """{"configured":false,"items":[]}""")
        assertEquals(id, api.explore(ExploreSection.Following).items.single().artist?.id)
        assertEquals("group:$other", api.explore(ExploreSection.Releases).items.single().tile)
        assertEquals("true", calls.last().url.queryParameter("include_owned"))
        val gig = api.explore(ExploreSection.Concerts).items.single()
        assertEquals(id, gig.artist?.id)
        assertEquals("Cancelled · Band · Tokyo", gig.subtitle)
        assertTrue(api.explore(ExploreSection.Concerts).notice.contains("configured"))
        assertTrue(calls.all { it.url.host == "music.example" })
    }
}
