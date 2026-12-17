package app.otohari.playback

import app.otohari.core.*
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AheadTransferTest {
    @get:Rule val temp = TemporaryFolder()
    private val song = Track("1", "Title", "Artist", "Album", "disc")
    private val profile = AheadProfile(false, StreamQuality(), ReadAhead(2, 64))
    private val data = ByteArray(65536)
    private val requested = mutableListOf<Codec>()
    private var time = 0L
    private fun transfer(vararg codes: Int, wait: suspend (Long) -> Unit = { time += it }): AheadTransfer {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(codes[requested.lastIndex]).message("Fixture").header("Content-Type", "audio/flac")
                .body(data.toResponseBody()).build()
        }.build()
        return AheadTransfer(client, OfflineLibrary(temp.root), { _, quality ->
            requested.add(quality.codec)
            Request.Builder().url("https://music.example/fixture").build()
        }, { time }, wait)
    }

    @Test fun conversionRefusalRechecksGrantAndPacesOriginal() = runBlocking {
        var saved = false
        transfer(409, 200).fetch(song, profile.copy(quality = StreamQuality(Codec.MP3)), 65536, { true }) { file, size ->
            assertEquals(65536L, size)
            assertArrayEquals(data, file.readBytes())
            saved = true
        }
        assertTrue(saved)
        assertEquals(listOf(Codec.MP3, Codec.Original), requested)
        assertEquals(1000L, time)
        assertTrue(temp.root.listFiles()!!.isEmpty())
    }

    @Test fun permissionPartialAndOversizeFailuresDoNotRetryOrInstall() = runBlocking {
        for (code in listOf(403, 401, 206, 200)) {
            requested.clear()
            val result = runCatching {
                transfer(code).fetch(song, profile, if (code == 200) 1024 else 65536, { true }) { _, _ -> fail() }
            }
            assertTrue(result.exceptionOrNull() is Exception)
            assertEquals(listOf(Codec.Original), requested)
            assertTrue(temp.root.listFiles()!!.isEmpty())
        }
    }

    @Test fun changedNetworkStopsDuringThrottledRead() = runBlocking {
        transfer(200).fetch(song, profile, 65536, { time == 0L }) { _, _ -> fail() }
        // Okio may supply smaller segments than the requested 32 KiB buffer.
        assertTrue(time in 250L..500L)
        assertTrue(temp.root.listFiles()!!.isEmpty())
    }

    @Test fun cancelledReadCleansTemporaryFile() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val job = launch {
            transfer(200) { started.complete(Unit); awaitCancellation() }
                .fetch(song, profile, 65536, { true }) { _, _ -> fail() }
        }
        withTimeout(5000) { started.await() }
        job.cancelAndJoin()
        assertTrue(temp.root.listFiles()!!.isEmpty())
    }
}
