package app.otohari.core

import kotlinx.coroutines.runBlocking
import okhttp3.*
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DownloadQualityTest {
    @get:Rule val temp = TemporaryFolder()
    private val song = Track("id:2", "Song", "Artist", "Album", "album")
    private val audio = "ID3".toByteArray() + ByteArray(90000)
    private val mp3 = StreamQuality(Codec.MP3, 256)
    private var checks = 0
    private val requests = mutableListOf<Request>()
    private fun session(grants: Int = 1) = DroppedNeedle("https://example.org/music", "otohari", { request, _ ->
        assertTrue(request.url.encodedPath.endsWith("/download/access"))
        val allowed = ++checks <= grants
        Reply(200, """{"allowed":$allowed}""".toByteArray())
    }, { 0L }, {}).Session("test", "Phone")

    private fun client(vararg responses: Pair<Int, Long>) = OkHttpClient.Builder().addInterceptor { chain ->
        val (code, length) = responses[requests.size]
        val request = chain.request()
        requests += request
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("test")
            .header("Content-Type", "audio/mpeg")
            .body(Buffer().write(audio).asResponseBody(null, length)).build()
    }.build()

    @Test fun unknownSizeConversionsKeepExactBytesAndSourceTrack() = runBlocking {
        val disk = OfflineLibrary(temp.root)
        val progress = mutableListOf<Float>()
        val saved = disk.downloadWith(client(200 to -1L), session(), song, audio.size.toLong(), mp3) { progress.add(it) }
        val request = requests.single()
        assertEquals("/music/api/v3/stream/local/id:2", request.url.encodedPath)
        assertEquals("format=mp3&max_bitrate=256", request.url.query)
        assertEquals("identity", request.header("Accept-Encoding"))
        assertEquals("Bearer test", request.header("Authorization"))
        assertEquals(listOf(-1f), progress)
        assertEquals(saved, disk.scan().single())
        assertTrue(saved.automatic)
        assertEquals(audio.size.toLong(), saved.bytes)
        assertArrayEquals(audio, saved.file.readBytes())
    }

    @Test fun onlyConversionRefusalRetriesAndRechecksAccess() = runBlocking {
        val disk = OfflineLibrary(temp.root)
        val opus = StreamQuality(Codec.Opus, 128)
        disk.downloadWith(client(409 to -1L, 200 to audio.size.toLong()), session(2), song, null, opus) {}
        assertEquals(2, checks)
        assertEquals("opus", requests.first().url.queryParameter("format"))
        assertEquals("https://example.org/music/api/v3/download/local/track/id:2", requests.last().url.toString())
        assertFalse(disk.scan().single().automatic)
    }

    @Test fun deniedRetryAndBadResponsesDoNotLeavePlayableFiles() = runBlocking {
        val disk = OfflineLibrary(temp.root)
        for (code in listOf(409, 403, 401, 206, 500, 200)) {
            checks = 0
            requests.clear()
            val failure = runCatching {
                disk.downloadWith(client(code to -1L), session(), song, 32L, mp3) {}
            }.exceptionOrNull()
            when (code) {
                409, 403 -> assertTrue(failure is DownloadDenied)
                401 -> assertTrue(failure is SessionExpired)
                200 -> assertTrue(failure is DownloadLimit)
                else -> assertNotNull(failure)
            }
            assertEquals(1, requests.size)
            assertEquals(if (code == 409) 2 else 1, checks)
            assertTrue(temp.root.listFiles().orEmpty().isEmpty())
        }
    }

    @Test fun conversionPolicySurvivesRestartAndImport() {
        val original = DownloadIndex()
        val old = org.json.JSONObject(String(original.encode())).apply { remove("quality") }
        assertEquals(StreamQuality(), DownloadIndex.decode(old.toString().toByteArray()).policy.quality)
        val review = EarlierDownloadRules.read("owner", mapOf("downloadQuality" to """{"format":"mp3","rate":256}"""), emptyList())!!
        val updated = original.editing(review.merged(original.policy)!!)
        assertEquals(mp3, DownloadIndex.decode(updated.encode()).policy.quality)
        assertTrue(runCatching { EarlierDownloadRules.read("owner", mapOf(
            "downloadQuality" to """{"format":"mp3","rate":999}"""), emptyList()) }.isFailure)
    }
}
