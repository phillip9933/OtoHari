package app.otohari.core

import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test

class ListeningYearTest {
    @Test fun homeTicketUsesTheLocalSeason() {
        assertEquals(null, homeTicketYear(2026, 11, 30))
        assertEquals(2026, homeTicketYear(2026, 12, 1))
        assertEquals(2026, homeTicketYear(2026, 12, 31))
        assertNull(homeTicketYear(2027, 1, 1))
        for (month in 1..11) assertNull(homeTicketYear(2027, month, 15))
        assertEquals(2027, homeTicketYear(2027, 12, 1))
    }

    private val calls = mutableListOf<Request>()
    private fun fixture(vararg docs: String) = DroppedNeedle("https://music.example/dn", "client", { request, _ ->
        val doc = docs[calls.size]
        calls += request
        Reply(if (doc == "missing") 404 else 200, doc.toByteArray())
    }, { 0L }, {}).Session("token", "TV")
    private val review = """{"year":2025,"state":"complete","plays":45,"plays_without_length":1,
        "listened_ms":91000,"artists":3,"days_played":5,"last_day":"2025-12-31",
        "months":[2,4,7,1,1,1,1,1,1,1,1,24],"top_artists":[{"id":"band","name":"Band","plays":5}],
        "top_songs":[{"name":"Lost","id":"other","copy":"missing","plays":6},
        {"name":"Song","id":"file","copy":"plays","artist_name":"Band","album_id":"album","plays":5},
        {"name":"Repeat","id":"file","plays":4},{"name":"Remote","plays":3},
        {"name":"Invalid","id":"bad?id","plays":1}]}"""
    private val draft = "Your Year 2025 [OH-12345678-abcd]"
    private val list = """{"id":"p","name":"$draft","is_owner":true,"can_edit":true,"is_redacted":false,
        "is_public":false,"is_shared":false,"kind":"own","source_ref":"otohari-year:2025","track_count":1,
        "tracks":[{"id":"r","position":0,"track_name":"Song","artist_name":"Band","album_name":"Album",
        "source_type":"local","track_source_id":"file"}]}"""

    @Test fun indexIsScopedOrderedAndToleratesOlderServers() = runBlocking {
        val api = fixture("missing", """{"years":[{"year":2023,"plays":0,"state":"too_few_plays"},
            {"year":2025,"plays":7,"state":"in_progress"},{"year":2024,"plays":true,"state":"complete"},
            {"year":2025,"plays":1,"state":"complete"}]}""")
        assertNull(api.listeningYears())
        val rows = api.listeningYears("Asia/Tokyo")!!
        assertEquals(listOf(2025, 2023), rows.map { it.year })
        assertTrue(rows.first().partial)
        assertFalse(rows.last().available)
        assertEquals("/dn/api/v3/me/year-in-review", calls.last().url.encodedPath)
        assertEquals("Asia/Tokyo", calls.last().url.queryParameter("zone"))
    }

    @Test fun partialComparisonDoesNotCountFutureOrIncompleteMonths() = runBlocking {
        val partial = review.replace("2025", "2026").replace("complete","in_progress").replace("12-31","03-10")
            .replace("[2,4", "[4,5").replace("length\":1", "length\":45")
        val api = fixture(review, partial, review.replace("complete", "too_few_plays"), partial.replace("03-10","02-30"), review)
        val full = api.listeningYear(2025)
        assertEquals(2L, full.minutes)
        val current = api.listeningYear(2026)
        assertNull(current.minutes)
        assertEquals(3, current.months.size)
        assertTrue(current.months.last().partial)
        assertEquals(YearMetric("Plays through February", 9, 6), current.compare(full).last())
        val sparse = api.listeningYear(2025)
        assertTrue(sparse.tracks.isEmpty())
        assertEquals(1, sparse.compare(full).size)
        assertTrue(api.listeningYear(2026).months.isEmpty())
        assertTrue(runCatching { api.listeningYear(2024) }.isFailure)
    }

    @Test fun estimatesRequireExactAlbumAndFileAndNeverReplaceExplicitEmptyRankings() = runBlocking {
        val page = """{"items":[{"id":"file","artist_id":"band","album_id":"album","genre":"Art   Pop","duration_seconds":120}]}"""
        val api = fixture(review, page, page.replace("album\"", "other\""), review.dropLast(1) + ""","top_genres":[]}""")
        val year = api.listeningYear(2025)
        assertEquals(listOf("file"), year.tracks.map { it.id })
        val value = api.yearEstimates(year)
        assertEquals(YearRank("Art Pop", 5), value.genres.single())
        assertEquals(10L, value.topArtists.single().minutes)
        assertTrue(api.yearEstimates(year).genres.isEmpty())
        assertTrue(api.yearEstimates(api.listeningYear(2025)).genres.isEmpty())
        assertEquals(4, calls.size)
    }

    @Test fun saveRechecksContentsAfterLostResponseAndReusesFinishedPlaylist() = runBlocking {
        val blank = list.substringBefore("\"track_count\"") + """"track_count":0,"tracks":[]}"""
        val done = list.replace(draft,"Your Year 2025")
        val api = fixture(review, """{"playlists":[]}""", blank, blank, "missing",
            """{"playlists":[$list]}""", list, done, """{"playlists":[$done]}""")
        val year = api.listeningYear(2025)
        assertTrue(runCatching { api.saveYear(year,draft) }.isFailure)
        assertEquals("p", api.saveYear(year,draft).id)
        assertEquals("Your Year 2025", api.saveYear(year,draft).title)
        assertEquals(listOf("POST","POST","PUT"), calls.map { it.method }.filter { it != "GET" })
        assertEquals("/dn/api/v3/playlists/p/tracks", calls[4].url.encodedPath)
        val body = okio.Buffer().also { calls[4].body!!.writeTo(it) }.readUtf8()
        assertEquals("file", org.json.JSONObject(body).getJSONArray("tracks").getJSONObject(0).getString("track_source_id"))
    }

    @Test fun otherDraftAndSharedOrChangedPlaylistsCannotBeOverwritten() = runBlocking {
        val row = """{"playlists":[$list]}"""
        val api = fixture(review, row.replace("abcd","dcba"), row, list.replace("shared\":false","shared\":true"),
            row, list.replace("\"file\"", "\"other\""))
        val year = api.listeningYear(2025)
        repeat(3) { assertTrue(runCatching { api.saveYear(year,draft) }.exceptionOrNull() is PlaylistChanged) }
        assertTrue(calls.all { it.method == "GET" })
    }
}
