package app.otohari.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SignalPathTest {
    @Test fun trackReportUsesVerifiedLibraryTagsAndKeepsOfflineFallbacks() = runBlocking {
        val song = Track("1", "Rivers", "Band", "", "album", 100.0)
        val stored = song.copy(album = "Stored album", albumArtistName = "Compilation", format = "wav", discNumber = 2)
        val rows = listOf(
            """{"id":"1","album_id":"album","artist_name":"Guest","album_title":"Record","genre":"Jazz",
            "year":2020,"date_added":1700000000,"track_number":7,"duration_seconds":106.5,"file_size_bytes":3456789012,
            "format":"flac","bit_rate":1068,"sample_rate":44100,"bit_depth":16,"channels":2}""",
            """{"id":"1","album_id":"other","artist_name":"Someone else"}""",
            """{"id":"1","format":"bad/path","channels":true,"bit_depth":-1,"file_size_bytes":2.5,"year":0}"""
        ).iterator()
        val api = DroppedNeedle("https://example.test/dn", "client", { request, _ ->
            assertEquals("GET", request.method)
            Reply(200, """{"items":[${rows.next()}]}""".toByteArray())
        }, { 0L }, {}).Session("token", "TV")
        val info = requireNotNull(api.trackReport(song, stored))
        assertEquals("Guest", info.artist)
        assertEquals("Record", info.album)
        assertEquals("Compilation", info.albumArtist)
        assertEquals("Jazz", info.genre)
        assertEquals(2020, info.year)
        assertEquals(2, info.disc)
        assertEquals(7, info.number)
        assertEquals(106.5, info.duration)
        assertEquals(1700000000.0, info.added)
        assertEquals(3456789012L, info.bytes)
        assertEquals("FLAC · 16-bit · 44100 Hz · Stereo · 1068 kbps", info.audio)
        assertNull(api.trackReport(song, stored))
        val partial = requireNotNull(api.trackReport(song, stored))
        assertEquals("WAV", partial.audio)
        assertNull(partial.bytes)
        assertNull(partial.year)
        api.offlineOnly = true
        assertNull(api.trackReport(song, stored))
        assertEquals("Stored album", TrackReport(song, stored).album)
        assertEquals("WAV", TrackReport(song, stored).codec)
        assertNull(TrackReport(song, stored.copy(id = "2")).codec)
        assertNull(TrackReport(song, stored.copy(albumId = "other")).codec)
        assertNull(TrackReport(song, stored.copy(id = "2")).album)
        assertNull(TrackReport(song, stored.copy(albumId = "other")).albumArtist)
    }

    @Test fun qualityRequiresOneExactMatchAndIgnoresMalformedFields() = runBlocking {
        val documents = listOf(
            """{"items":[{"id":"other","format":"mp3"},{"id":"a_b","format":"flac","sample_rate":44100,"bit_depth":16,"channels":2,"bit_rate":1068}]}""",
            """{"items":[{"id":"a_b","format":"mp3"},{"id":"a_b","format":"flac"}]}""",
            """{"items":[{"id":"a_b","format":"bad/path","bit_rate":true,"channels":-1,"sample_rate":1.5}]}"""
        ).iterator()
        val api = DroppedNeedle("https://example.test/dn", "client", { request, _ ->
            assertEquals("/dn/api/v3/library/tracks", request.url.encodedPath)
            assertEquals("copy", request.url.queryParameter("album_id"))
            Reply(200, documents.next().toByteArray())
        }, { 0L }, {}).Session("token", "TV")
        val song = Track("a_b", "Track", "", "", "copy")
        assertEquals("FLAC · 16-bit · 44100 Hz · Stereo · 1068 kbps", api.libraryAudio(song))
        assertNull(api.libraryAudio(song))
        assertNull(api.libraryAudio(song))
    }
}
