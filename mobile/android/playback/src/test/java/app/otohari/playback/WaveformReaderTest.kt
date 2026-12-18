package app.otohari.playback

import app.otohari.core.*
import kotlinx.coroutines.*
import okhttp3.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class WaveformReaderTest {
    @get:Rule val directory = TemporaryFolder()
    private val one = Track("1", "Test", "Sample", "Collection", "a")
    private val two = one.copy(id = "2")

    @Test fun preparedTimelineBypassesDecoderAndNetwork() = runBlocking {
        val saved = directory.newFile("audio")
        val peaks = List(112) { it / 112f }
        val input = WaveformAudio(directory.root, OkHttpClient(), { saved }, { error("No connection required") },
            { if (it == one.id) peaks else null }) { _, _ -> error("No stream expected") }
        assertEquals(peaks, WaveformReader(input::read).read(one, 60000))
    }

    @Test fun oldResultsCannotReplaceANewerTrackAndDoNotEnterCache() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val resume = CountDownLatch(1)
        var reads = 0
        val reader = WaveformReader { track, _, job ->
            if (++reads == 1) {
                started.complete(Unit)
                check(resume.await(5, TimeUnit.SECONDS))
                assertThrows(IOException::class.java) { job.check() }
            }
            listOf(track.id.toFloat())
        }
        val previous = async { reader.read(one, 60000) }
        withTimeout(5000) { started.await() }
        val next = async(start = CoroutineStart.UNDISPATCHED) { reader.read(two, 60000) }
        resume.countDown()
        assertTrue(previous.await().isEmpty())
        assertEquals(listOf(2f), next.await())
        assertEquals(listOf(2f), reader.read(two, 60000))
        assertEquals(listOf(1f), reader.read(one, 60000))
        assertEquals(3, reads)
        reader.close()
        assertTrue(reader.read(two, 60000).isEmpty())
    }

    @Test fun cancellingTheViewStopsBlockedAnalysis() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val reader = WaveformReader { _, _, job ->
            started.complete(Unit)
            try {
                repeat(1000) {
                    job.check()
                    Thread.sleep(5)
                }
                error("Cancellation timed out")
            } catch (e: IOException) { stopped.complete(Unit); throw e }
        }
        val view = launch { reader.read(one, 60000) }
        withTimeout(5000) {
            started.await()
            view.cancelAndJoin()
            stopped.await()
        }
    }

    @Test fun refusesOversizedResponsesAndRemovesTempFilesOnConversionFallback() = runBlocking {
        val requests = mutableListOf<StreamQuality>()
        val selected = StreamQuality(Codec.MP3, 320)
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val body = object : ResponseBody() {
                override fun contentType(): MediaType? = null
                override fun contentLength() = 128L * 1024 * 1024 + 1
                override fun source() = okio.Buffer()
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(if (requests.size == 1) 409 else 200).message("fixture").body(body).build()
        }.build()
        val input = WaveformAudio(directory.root, http, { null }, { selected }) { _, quality ->
            requests.add(quality)
            Request.Builder().url("https://fixture.invalid/track").build()
        }
        val reader = WaveformReader(input::read)
        assertTrue(reader.read(one, 3600001).isEmpty())
        assertTrue(requests.isEmpty())
        assertTrue(reader.read(one, 60000).isEmpty())
        assertEquals(listOf(selected, StreamQuality()), requests)
        assertTrue(directory.root.listFiles()!!.isEmpty())
    }

    @Test fun failedStreamCanRecoverFromALaterPlaybackCacheWithoutAnotherStream() = runBlocking {
        var local: java.io.File? = null
        var checks = 0
        val peaks = List(112) { it / 112f }
        val input = WaveformAudio(directory.root, OkHttpClient(), { local }, { checks++; null },
            { peaks }) { _, _ -> error("No stream expected") }
        val reader = WaveformReader(input::read)
        assertTrue(reader.read(one, 60000).isEmpty())
        // The download can disappear between a status event and the local read.
        assertTrue(reader.read(one, 60000, input::readSaved).isEmpty())
        local = directory.newFile("audio")
        assertEquals(peaks, reader.read(one, 60000, input::readSaved))
        local = null
        assertEquals(peaks, reader.read(one, 60000))
        assertEquals(1, checks)
    }

    @Test fun aSavedCopyNeverFallsThroughToTheNetwork() = runBlocking {
        val saved = directory.newFile()
        var profileRead = false
        val input = WaveformAudio(directory.root, OkHttpClient(), { saved }, { profileRead = true; StreamQuality() }) { _, _ ->
            error("No stream expected")
        }
        assertTrue(WaveformReader(input::read).read(one, 60000).isEmpty())
        assertFalse(profileRead)
    }

    @Test fun stalledCodecCannotKeepTheUiWaitingOrCacheALateResult() = runBlocking {
        val entered = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val reader = WaveformReader { _, _, _ ->
            entered.countDown()
            // Simulate a blocking platform call which does not poll AnalysisJob.
            finish.await(5, TimeUnit.SECONDS)
            listOf(.1f)
        }
        try {
            withTimeout(2000) {
                assertTrue(reader.read(one, 60000, timeoutMs = 250).isEmpty())
                assertEquals(0L, entered.count)
            }
        } finally { finish.countDown() }
        assertEquals(listOf(.8f), reader.read(one, 60000, source = { _, _, _ -> listOf(.8f) }))
    }
}
