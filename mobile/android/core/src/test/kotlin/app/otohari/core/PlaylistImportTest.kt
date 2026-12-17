package app.otohari.core

import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException

class PlaylistImportTest {
    private val requests = mutableListOf<Request>()
    private val receipt = """{"playlist_id":"created","name":"Road","matched":2,"over_limit":0,"unmatched":[]}"""
    private fun session(body: String = receipt, status: Int = 201) =
        DroppedNeedle("https://music.example/dn", "client", { request, _ ->
            requests += request
            Reply(status, body.toByteArray())
        }, { 0 }, {}).Session("test", "Phone")

    @Test fun exactByteLimitIsAcceptedAndOversizeStopsAfterOneExtraByte() {
        val max = PlaylistImportFile.MAX_BYTES
        val text = "é".repeat(max / 2)
        val file = PlaylistImportFile.read("mix.m3u8") { text.byteInputStream() }
        assertEquals(text, file.body("Mix", false).getString("content"))
        val stream = object : ByteArrayInputStream(ByteArray(max + 55)) {
            var closed = false
            override fun available() = 0
            override fun close() { closed = true }
            fun consumed() = pos
        }
        assertThrows(PlaylistFileError::class.java) { PlaylistImportFile.read("mix.csv") { stream } }
        assertTrue(stream.closed)
        assertEquals(max + 1, stream.consumed())
    }

    @Test fun untrustedFilenameOrTextDoesNotReachTransport() {
        for (bad in listOf("notm3u", "sample.m3u.bak", "../path.csv", "path\\file.m3u", "x\n.m3u8", "list.csv ")) {
            assertThrows(PlaylistFileError::class.java) { PlaylistImportFile.read(bad) { error("Should not open file") } }
        }
        for (bytes in listOf(byteArrayOf(), byteArrayOf(0), byteArrayOf(-1))) {
            assertThrows(PlaylistFileError::class.java) { PlaylistImportFile.read("file.m3u") { bytes.inputStream() } }
        }
        assertFalse(PlaylistImportFile.validName("   "))
        assertFalse(PlaylistImportFile.validName("line\nbreak"))
        assertTrue(PlaylistImportFile.validName("é".repeat(100)))
        assertFalse(PlaylistImportFile.validName("é".repeat(101)))
        assertTrue(requests.isEmpty())
    }

    @Test fun authenticatedOneShotImportPreservesContentAndOlderServerDefaults() = runBlocking {
        val source = "#EXTM3U\r\n#EXTINF:37,Artist - Song\r\nMusic/Song.flac\r\n"
        for (extension in listOf("M3U", "m3u8", "CSV")) {
            val file = PlaylistImportFile.read(" Road .$extension") { ("\uFEFF" + source).byteInputStream() }
            assertEquals("Road", file.suggestedName)
            val result = session().importPlaylist(file, " Road ", false)
            assertEquals(0, result.kept)
            assertEquals(2, result.matched)
            assertEquals("created", result.playlistId)
            val request = requests.last()
            assertEquals("POST", request.method)
            assertEquals("https://music.example/dn/api/v3/playlists/import", request.url.toString())
            assertNotNull(request.header("Authorization"))
            assertTrue(request.body!!.isOneShot())
            val data = JSONObject(Buffer().also { request.body!!.writeTo(it) }.readUtf8())
            assertEquals("Road", data.getString("name"))
            assertEquals(if (extension == "CSV") "csv" else "m3u8", data.getString("format"))
            assertEquals(source, data.getString("content"))
            assertFalse(data.has("library_only"))
        }
        assertEquals(3, requests.size)
    }

    @Test fun libraryOnlyIsExplicitAndReportKeepsTotalWhileBoundingTheVisibleRows() = runBlocking {
        val rows = (1..201).joinToString { """{"title":"Track $it","artist":"Artist","reason":"no_match"}""" }
        val body = """{"playlist_id":"p","name":"CSV","matched":1,"kept":0,"over_limit":12,"unmatched":[$rows]}"""
        val file = PlaylistImportFile.read(".csv") { "title,artist\nSong,Band".byteInputStream() }
        assertEquals("Imported playlist", file.suggestedName)
        val report = session(body).importPlaylist(file, "CSV", true)
        val request = requests.single()
        assertTrue(JSONObject(Buffer().also { request.body!!.writeTo(it) }.readUtf8()).getBoolean("library_only"))
        assertEquals(12, report.overLimit)
        assertEquals(201, report.unmatchedCount)
        assertEquals(200, report.unmatched.size)
        assertEquals(UnmatchedEntry("Track 200", "Artist", "no_match"), report.unmatched.last())
        assertEquals(5, session(body.replace("\"kept\":0", "\"kept\":5")).importPlaylist(file, "CSV", false).kept)
    }

    @Test fun offlineInvalidOrUnconfirmedImportNeverTriggersAutomaticRetry() = runBlocking {
        val file = PlaylistImportFile.read("Songs.csv") { "title,artist".byteInputStream() }
        assertTrue(runCatching { session().importPlaylist(file, " ", false) }.isFailure)
        assertTrue(runCatching { session().apply { offlineOnly = true }.importPlaylist(file, "Name", true) }.isFailure)
        assertTrue(requests.isEmpty())
        val missing = runCatching { session("{}", 404).importPlaylist(file, "Name", true) }.exceptionOrNull()
        assertTrue(missing is IOException)
        assertEquals(1, requests.size)
        assertTrue(runCatching { session("{}").importPlaylist(file, "Name", false) }.isFailure)
        assertEquals(2, requests.size)
    }
}
