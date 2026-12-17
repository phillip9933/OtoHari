package app.droppedneedle.mobile

import app.otohari.core.SavedTrack
import app.otohari.core.Track
import app.otohari.playback.SpeakerMedia
import java.io.IOException
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SpeakerSourceTest {
    @get:Rule val temp = TemporaryFolder()
    private val original = Request.Builder().url("https://dn.example/sub/api/v3/stream/local/song")
        .header("Authorization", "Bearer fixture").build()
    private val selected = original.newBuilder().url(original.url.newBuilder()
        .addQueryParameter("format", "mp3").build()).build()
    private val track = Track("1", "Test", "", "", "")
    private val quality = app.otohari.core.StreamQuality(app.otohari.core.Codec.MP3, 320)
    private val requests = mutableListOf<Request>()
    private fun client(rejection: Int = 0) = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        requests.add(request)
        val conversion = request.url == selected.url
        val code = when {
            conversion && rejection != 0 -> rejection
            request.header("Range") != null -> 206
            else -> 200
        }
        Response.Builder().protocol(Protocol.HTTP_1_1).request(request).code(code).message("Fixture")
            .header("Content-Type", if (conversion) "audio/mpeg" else "audio/flac")
            .header("Accept-Ranges", if (conversion) "none" else "bytes")
            .header("Content-Length", "10").header("Content-Range", "bytes 1-3/10")
            .body("123".toResponseBody()).build()
    }.build()

    @Test fun rendererGetsOnlyThePublishedTrackAndNeverTheSession() {
        val source = SpeakerSource(client(), SpeakerMedia(selected, original, quality, true) { null })
        SyntheticSpeaker().use { speaker ->
            CastRelay(speaker.loopback, speaker.loopback, false).use { relay ->
                val target = speaker.describe()
                val publication = relay.publish(source)
                val url = relay.url(publication)
                assertEquals("audio/mpeg", publication.mime)
                assertNull(source.report)
                target.load(url, publication.mime, "Song", "Artist", "Album")
                assertFalse(speaker.lastBody.contains("fixture"))
                assertFalse(speaker.lastBody.contains("dn.example"))
                target.play()
                assertEquals("123", speaker.sample)
                assertEquals("audio/mpeg", source.report?.format)
                assertEquals("Wi-Fi", source.report?.delivery?.profile)
                assertEquals("MP3 · 320 kbps", source.report?.delivery?.requested)
                assertEquals("Live conversion", source.report?.delivery?.response)
                assertEquals(listOf("HEAD", "GET"), requests.map { it.method })
                assertTrue(requests.all { it.url == selected.url && it.header("Authorization") == "Bearer fixture" })
                assertEquals("bytes=1-3", requests.last().header("Range"))
                relay.revoke()
                val request = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                try { assertEquals(404, request.responseCode) } finally { request.disconnect() }
            }
        }
    }

    @Test fun proxyValuesStayUpstreamThroughConversionFallbackAndRangeReads() {
        fun gated(request: Request) = request.newBuilder().header("CF-Access-Client-Id", "fixture-id")
            .header("CF-Access-Client-Secret", "fixture-secret").build()
        val source = SpeakerSource(client(409), SpeakerMedia(gated(selected), gated(original), quality, true) { null })
        SyntheticSpeaker().use { speaker ->
            CastRelay(speaker.loopback, speaker.loopback, false).use { relay ->
                val target = speaker.describe()
                val publication = relay.publish(source)
                target.load(relay.url(publication), publication.mime, "Song", "Artist", "Album")
                target.play()
                assertEquals("123", speaker.sample)
                assertFalse(speaker.lastBody.contains("fixture"))
                assertEquals(listOf(selected.url, original.url, original.url), requests.map { it.url })
                assertTrue(requests.all { it.header("CF-Access-Client-Id") == "fixture-id" &&
                    it.header("CF-Access-Client-Secret") == "fixture-secret" })
            }
        }
    }

    @Test fun unavailableConversionBindsToOriginalEvenIfADownloadFinishesLater() {
        var file: java.io.File? = null
        val source = SpeakerSource(client(409), SpeakerMedia(selected, original, quality, true) { file?.let { SavedTrack(track, it, it.length()) } })
        source.open(null, true).use { assertEquals("audio/flac", it.mime) }
        file = temp.newFile().apply { writeText("ID3012345678") }
        source.open("bytes=1-3", false).use { assertEquals(206, it.status) }
        assertEquals("audio/flac", source.report?.format)
        assertEquals("Original after conversion declined", source.report?.delivery?.response)
        assertEquals(listOf(selected.url, original.url, original.url), requests.map { it.url })
    }

    @Test fun downloadedAudioUsesItsActualFormatAndNeverOpensTheNetwork() {
        val file = temp.newFile().apply { writeText("fLaC0123456789") }
        var saved = SavedTrack(track, file, file.length(), cached = true)
        val source = SpeakerSource(client(), SpeakerMedia(selected, original, quality, true) { saved })
        source.open(null, true).use { assertEquals("audio/flac", it.mime) }
        assertNull(source.report)
        saved = saved.copy(cached = false) // Promotion between the receiver's probe and first range.
        source.open("bytes=4-6", false).use {
            assertEquals(206, it.status)
            assertEquals("bytes 4-6/14", it.contentRange)
            assertEquals('0'.code, it.input.read())
        }
        assertEquals("audio/flac", source.report?.format)
        assertEquals("Playback cache", source.report?.source)
        assertNull(source.report?.delivery)
        assertTrue(requests.isEmpty())
    }

    @Test fun authenticationFailuresNeverRetryOriginalAndUnknownItemsFailClosed() {
        val source = SpeakerSource(client(401), SpeakerMedia(selected, original, quality, true) { null })
        source.open(null, true).use { assertEquals(401, it.status) }
        assertThrows(IOException::class.java) { source.open(null, false) }
        assertThrows(IOException::class.java) { SpeakerSource(client(), null).open(null, true) }
        assertNull(source.report)
        assertEquals(listOf(selected.url), requests.map { it.url })
    }
}
