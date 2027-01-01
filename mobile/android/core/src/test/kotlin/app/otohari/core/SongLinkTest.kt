package app.otohari.core

import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SongLinkTest {
    @Test fun spotifyShortCodeIsPassedToDNWithoutTracking() {
        val link = "https://spotify.link/hRkBrwub9xb"
        assertEquals(link, SongLink.extract("Track $link?si=private#ref"))
        for (bad in listOf("$link/other", "$link%2F", "https://spotify.link.evil/abc",
            "https://spotify.link/../abc", "https://spotify.link/" + "x".repeat(41))) assertNull(SongLink.extract(bad))
    }

    private val link = "https://music.apple.com/jp/song/407"
    private val caption = "Private caption https://music.apple.com/JP/album/a/201?i=407&share=secret#test"
    private val hits = """{"link":"read","tracks":[{"kind":"track","in_library":true,"id":"track01","title":"Here","artist":"Band","track":{"album_id":"album01","album_title":"Disc","duration_seconds":162}},{"kind":"track","in_library":true,"id":"other","title":"Here","artist":"Band","remote_track":{},"track":{"album_id":"album01","album_title":"Disc","duration_seconds":162}},{"kind":"track","in_library":false,"requested":false,"title":"Missing","artist":"Band","musicbrainz_id":"12345678-1234-4234-8234-123456789012","remote_track":{"album_title":"Disc","duration_seconds":129}}]}"""
    private val empty = """{"id":"p","name":"Mix","is_owner":true,"can_edit":true,"is_redacted":false,"kind":"own","updated_at":99,"track_count":0,"tracks":[]}"""
    private val full = """{"id":"p","name":"Mix","is_owner":true,"can_edit":true,"is_redacted":false,"kind":"own","updated_at":99,"track_count":1,"tracks":[{"id":"r","position":0,"track_name":"Missing","artist_name":"Band","album_name":"Disc","source_type":"","recording_mbid":"12345678-1234-4234-8234-123456789012"}]}"""
    private val calls = mutableListOf<Request>()
    private fun session(vararg responses: String) = DroppedNeedle("https://music.example/dn", "otohari", { call, _ ->
        val body = responses[calls.size]
        calls.add(call)
        Reply(if (call.url.encodedPath.endsWith("/requests/tracks")) 202 else 200, body.toByteArray())
    }, { 0L }, {}).Session("test", "Phone")

    @Test fun onlyExactNewDailyMixRecordingsCanBeRequestedByTheOriginalSession() = runBlocking {
        val daily = """{"sections":[{"key":"daily_mixes","content":{"shape":"mixes","mixes":[{"name":"Morning","id":"slot","tracks":[
            {"kind":"new","title":"Away","artist_name":"Band","recording_mbid":"11111111-1111-4111-8111-111111111111","artist_mbid":"33333333-3333-4333-8333-333333333333","album":{"musicbrainz_id":"22222222-2222-4222-8222-222222222222","title":"Rare"}},
            {"kind":"new","title":"Alias","artist_name":"Band","recording_mbid":"44444444-4444-4444-8444-444444444444"},
            {"kind":"artist","title":"Owned","artist_name":"Band","local_track_id":"track1","recording_mbid":"44444444-4444-4444-8444-444444444444"},
            {"kind":"new","title":"Invalid","artist_name":"Band","recording_mbid":"invalid"},
            {"title":"Old","artist_name":"Band","recording_mbid":"12345678-1234-4234-8234-123456789012"},
            {"kind":"new","title":"Pending","artist_name":"Band","recording_mbid":"12345678-1234-4234-8234-123456789012","album":{"requested":true}},
            {"kind":"new","title":"Bad file","artist_name":"Band","recording_mbid":"12345678-1234-4234-8234-123456789012","local_track_id":42}
        ]}]}}]}"""
        val account = session(daily, daily, """{"status":"awaiting_approval"}""")
        val home = account.homePicks(listOf(HomeShelf.Mixes)).picks.single().mix!!
        val mix = account.discover().single().mix!!
        val board = account.discoverPage(JSONObject(daily), false).picks.single().mix!!
        for (page in listOf(home, mix, board)) {
            assertEquals(listOf("track1"), page.tracks.map { it.id })
            assertEquals(listOf("Away"), page.entries.mapNotNull { it.request?.title })
        }
        assertTrue(discoverRows(JSONObject(daily)).single().mix!!.entries.none { it.request != null })
        val song = mix.entries.first().request!!
        assertTrue(runCatching { session().requestRecording(song) }.exceptionOrNull() is IllegalArgumentException)
        assertEquals("Awaiting approval", account.requestRecording(song))
        assertEquals(3, calls.size)
        val body = JSONObject(okio.Buffer().also { calls.last().body!!.writeTo(it) }.readUtf8())
        assertEquals("11111111-1111-4111-8111-111111111111", body.getString("recording_mbid"))
        assertEquals("22222222-2222-4222-8222-222222222222", body.getString("release_group_mbid"))
        assertEquals("33333333-3333-4333-8333-333333333333", body.getString("artist_mbid"))
        assertFalse(body.has("release_mbid") || body.has("duration_seconds"))
    }

    @Test fun canonicalSongAddressesOnly() {
        val spotify = "1a2B3c4D5e6F7g8H9i0JkL"
        assertEquals(link, SongLink.extract(caption))
        assertEquals("spotify:track:$spotify", SongLink.extract("spotify:track:$spotify"))
        assertEquals("https://open.spotify.com/track/$spotify", SongLink.extract("https://open.spotify.com/intl-de/track/$spotify?si=secret"))
        assertEquals("https://youtu.be/hTWKbfoikeg", SongLink.extract("https://music.youtube.com/watch?v=hTWKbfoikeg&list=secret"))
        assertEquals("https://www.deezer.com/track/42", SongLink.extract("https://deezer.com/us/track/42"))
        assertEquals("https://song.link/i/7", SongLink.extract("https://song.link/i/7#secret"))
        listOf("http://song.link/i/7", "https://song.link.evil/i/7", "https://u@song.link/i/7",
            "https://song.link:444/i/7", "https://song.link/s/7", "https://music.apple.com/us/album/42",
            "x".repeat(8192) + " " + link).forEach { assertNull(SongLink.extract(it)) }
        assertNull(QuickMusic.searchTerm(caption))
    }

    @Test fun onlyResolvedLibraryMatchesCanPlay() = runBlocking {
        val account = session(hits, hits.replace("read", "no_match"), hits.replace("read", "unknown"))
        assertNull(account.librarySearch(caption).page)
        assertNotNull(account.catalogSearch("https://example.invalid/").notice)
        assertTrue(calls.isEmpty())
        val found = account.catalogSearch(caption)
        assertEquals(listOf("track01"), found.local.map { it.id })
        assertEquals(listOf("Missing"), found.items.map { it.title })
        val url = calls.single().url
        assertEquals("/dn/api/v3/search", url.encodedPath)
        assertEquals(link, url.queryParameter("q"))
        assertEquals("tracks", url.queryParameter("buckets"))
        repeat(2) {
            val ignored = account.catalogSearch(link)
            assertNotNull(ignored.notice)
            assertTrue(ignored.items.isEmpty() && ignored.local.isEmpty())
        }
    }

    @Test fun songRequestIsSessionBoundAndOfflineSafe() = runBlocking {
        val account = session(hits, """{"status":"awaiting_approval"}""")
        val song = account.catalogSearch(link).items.single().recording!!
        assertTrue(runCatching { session().requestRecording(song) }.exceptionOrNull() is IllegalArgumentException)
        account.offlineOnly = true
        assertTrue(runCatching { account.requestRecording(song) }.isFailure)
        account.offlineOnly = false
        assertEquals("Awaiting approval", account.requestRecording(song))
        assertEquals(2, calls.size)
        val body = JSONObject(okio.Buffer().also { calls.last().body!!.writeTo(it) }.readUtf8())
        assertEquals("12345678-1234-4234-8234-123456789012", body.getString("recording_mbid"))
        assertEquals(129, body.getInt("duration_seconds"))
        assertFalse(body.toString().contains("https"))
    }

    @Test fun unresolvedEntryNeverClaimsAFileOrRequestsMusic() = runBlocking {
        val account = session(hits, empty, empty, full, full, full)
        val song = account.catalogSearch(link).items.single().recording!!
        val before = account.playlistDetail("p")
        val change = PlaylistChange.AddRecording(song)
        val after = account.changePlaylist(before, change)!!
        assertEquals("r", after.entries.single().id)
        assertTrue(runCatching { account.changePlaylist(before, change) }.exceptionOrNull() is PlaylistChanged)
        val write = calls.single { it.method == "POST" }
        assertEquals("/dn/api/v3/playlists/p/tracks", write.url.encodedPath)
        val row = JSONObject(okio.Buffer().also { write.body!!.writeTo(it) }.readUtf8()).getJSONArray("tracks").getJSONObject(0)
        assertFalse(row.has("track_source_id"))
        assertEquals(song.id, row.getString("recording_mbid"))
    }
}
