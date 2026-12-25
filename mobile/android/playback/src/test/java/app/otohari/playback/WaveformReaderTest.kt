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

    @Test fun twoVisibleBarsShareOneReadEvenWhenFirstViewLeaves() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        var reads = 0
        val reader = WaveformReader { _, _, job ->
            reads++
            job.report?.invoke(WaveformProgress.Reading(20))
            started.complete(Unit)
            check(release.await(5, TimeUnit.SECONDS))
            job.check()
            listOf(.7f)
        }
        val first = launch { reader.read(one, 60000) }
        withTimeout(5000) {
            started.await()
            val progress = CompletableDeferred<WaveformProgress>()
            val second = async { reader.read(one, 60000, report = { progress.complete(it) }) }
            assertEquals(WaveformProgress.Reading(20), progress.await())
            first.cancelAndJoin()
            release.countDown()
            assertEquals(listOf(.7f), second.await())
            assertEquals(1, reads)
        }
    }

    @Test fun replacingAudioUnderTheSameIDInvalidatesMemoryAndPendingScans() = runBlocking {
        var scans = 0
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val reader = WaveformReader { track, _, job ->
            scans++
            if (track.format == "aac") {
                started.complete(Unit)
                check(release.await(5, TimeUnit.SECONDS))
                job.check()
            }
            listOf(scans / 10f)
        }
        val original = one.copy(durationSeconds = 60.0, format = "flac")
        assertEquals(listOf(.1f), reader.read(original, 60000))
        assertEquals(listOf(.1f), reader.read(original.copy(title = "Renamed"), 60025))
        assertEquals(listOf(.2f), reader.read(original.copy(durationSeconds = 75.0), 75000))
        assertEquals(listOf(.3f), reader.read(original, 66000))
        val pending = async { reader.read(original.copy(format = "aac"), 60000) }
        withTimeout(5000) { started.await() }
        val replacement = async(start = CoroutineStart.UNDISPATCHED) {
            reader.read(original.copy(format = "mp3"), 60000)
        }
        release.countDown()
        assertTrue(pending.await().isEmpty())
        assertEquals(listOf(.5f), replacement.await())
        assertEquals(5, scans)
    }

    @Test fun fullCacheTrimsOldestInBatchesAndKeepsTheNewGraph() {
        val disk = WaveformDiskCache(directory.root, "listener", 64)
        val peaks = List(112) { 1f }
        repeat(3) { disk.put("old$it", peaks) }
        directory.root.listFiles()!!.forEach { assertTrue(it.setLastModified(1000)) }
        val other = directory.newFile("unrelated")
        repeat(62) { disk.put("recent$it", peaks) }
        assertEquals(63, directory.root.listFiles()!!.size)
        repeat(3) { assertNull(disk.get("old$it")) }
        repeat(62) { assertEquals(peaks, disk.get("recent$it")) }
        assertTrue(other.isFile)
        disk.put("recent61", List(112) { 0f })
        assertEquals(List(112) { 0f }, disk.get("recent61"))
    }

    @Test fun diskLookupRejectsLegacyAndReplacedAudioBeforeOfflinePrefetch() {
        val original = one.copy(durationSeconds = 60.0, format = "flac")
        val disk = WaveformDiskCache(directory.root, "owner")
        val peaks = List(WaveformProgress.BINS) { if (it % 2 == 0) 0f else 1f }
        val audio = WaveformAudio(directory.root, OkHttpClient(), { null }, { error("No profile lookup") },
            diskCache = disk) { _, _ -> error("No network") }
        disk.put(original.id, peaks)
        assertTrue(audio.readSaved(original, 60000, AnalysisJob()).isEmpty())
        disk.put(original.waveformKey(60000), peaks)
        assertEquals(peaks, audio.readSaved(original, 60025, AnalysisJob()))
        assertTrue(audio.readSaved(original.copy(format = "mp3"), 60000, AnalysisJob()).isEmpty())
        assertTrue(audio.readSaved(original.copy(durationSeconds = 75.0), 75000, AnalysisJob()).isEmpty())
        assertTrue(audio.readSaved(original, 75000, AnalysisJob()).isEmpty())
        assertNull(WaveformDiskCache(directory.root, "other").get(original.waveformKey(60000)))
    }

    @Test fun lookaheadCanWarmAStreamedWaveformWithoutTheAudioFile() = runBlocking {
        val disk = WaveformDiskCache(directory.root, "owner")
        val peaks = List(WaveformProgress.BINS) { if (it % 2 == 0) 0f else 1f }
        disk.put(one.waveformKey(60000), peaks)
        val audio = WaveformAudio(directory.root, OkHttpClient(), { null }, { error("No profile lookup") },
            diskCache = disk) { _, _ -> error("No speculative audio request") }
        val reader = WaveformReader { _, _, _ -> error("Expected an in-memory result") }
        reader.prefetch(one, 60000, audio::readSaved)
        assertTrue(reader.hasCached(one, 60000))
        assertEquals(peaks, reader.read(one, 60000))
        reader.prefetch(two, 60000, audio::readSaved)
        assertFalse(reader.hasCached(two, 60000))
    }

    @Test fun speculativeWaveformCannotStartAStreamWhenDownloadDisappears() = runBlocking {
        val audio = WaveformAudio(directory.root, OkHttpClient(), { null }, { error("No profile lookup") }) { _, _ ->
            error("Not a foreground request")
        }
        val reader = WaveformReader { _, _, _ -> error("No background transfer") }
        reader.prefetch(one, 60000, audio::readSaved)
        assertFalse(reader.hasCached(one, 60000))
    }

    @Test fun initialReadUsesCompletedPlaybackEvenAfterGoingOffline() {
        val input = byteArrayOf(3, 2, 1).inputStream()
        val buffer = requireNotNull(SongSpool.create(directory.root, 3, input::read))
        buffer.use {
            assertEquals(3, buffer.read(0, ByteArray(3), 0, 3))
            val peaks = List(112) { it / 112f }
            val audio = WaveformAudio(directory.root, OkHttpClient(), { null }, { error("No profile lookup") },
                playing = { buffer }, decodePlaying = { file, _, _ ->
                    assertSame(buffer, file)
                    peaks
                }) { _, _ -> error("No network") }
            assertEquals(peaks, audio.read(one, 60000, AnalysisJob()))
        }
    }

    @Test fun earlyDecoderEndWaitsForTheActiveTransferWithoutRedownloading() = runBlocking {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val decoded = CompletableDeferred<Unit>()
        val stream = ByteArray(70000).inputStream()
        val buffer = requireNotNull(SongSpool.create(directory.root, 70000) { data, offset, size ->
            if (stream.available() < 70000) {
                started.countDown()
                check(release.await(5, TimeUnit.SECONDS))
            }
            stream.read(data, offset, size)
        })
        buffer.use {
            buffer.fill(this) { true }
            try {
                assertTrue(started.await(5, TimeUnit.SECONDS))
                val peaks = List(112) { 0.5f }
                val audio = WaveformAudio(directory.root, OkHttpClient(), { null }, { StreamQuality() },
                    playing = { buffer }, decodePlaying = { _, _, _ ->
                        decoded.complete(Unit)
                        peaks
                    }) { _, _ -> error("Second download") }
                assertTrue(audio.readSaved(one, 60000, AnalysisJob()).isEmpty())
                assertFalse(decoded.isCompleted)
                val result = async(Dispatchers.IO) { audio.read(one, 60000, AnalysisJob()) }
                withTimeout(3000) { decoded.await() }
                assertFalse(buffer.complete)
                assertEquals(65536, buffer.read(0, ByteArray(65536), 0, 65536))
                release.countDown()
                assertEquals(peaks, withTimeout(3000) { result.await() })
                assertTrue(buffer.complete)
            } finally { release.countDown() }
        }
    }

    @Test fun incompletePlaybackCannotPublishOrStorePartialPeaks() {
        val input = byteArrayOf(3, 2, 1).inputStream()
        val buffer = requireNotNull(SongSpool.create(directory.root, 4, input::read))
        buffer.use {
            assertEquals(3, buffer.read(0, ByteArray(3), 0, 3))
            val disk = WaveformDiskCache(directory.root, "listener")
            var online = true
            val audio = WaveformAudio(directory.root, OkHttpClient(), { null }, { if (online) StreamQuality() else null },
                diskCache = disk, playing = { buffer }, decodePlaying = { _, _, _ ->
                    online = false
                    List(112) { 0.5f }
                }) { _, _ -> error("No network") }
            assertTrue(audio.read(one, 60000, AnalysisJob()).isEmpty())
            assertFalse(online)
            assertNull(disk.get(one.waveformKey(60000)))
        }
    }

    @Test fun changedProfileDuringPlaybackScanCannotStartAnotherTransfer() {
        val input = byteArrayOf(3, 2, 1).inputStream()
        val buffer = requireNotNull(SongSpool.create(directory.root, 4, input::read))
        buffer.use {
            assertEquals(3, buffer.read(0, ByteArray(3), 0, 3))
            var profile = StreamQuality()
            val cellular = StreamQuality(Codec.MP3, 128)
            val audio = WaveformAudio(directory.root, OkHttpClient(), { null }, { profile },
                playing = { buffer }, decodePlaying = { _, _, _ ->
                    profile = cellular
                    emptyList()
                }) { _, _ -> error("Profile changed") }
            assertTrue(audio.read(one, 60000, AnalysisJob()).isEmpty())
            assertEquals(cellular, profile)
        }
    }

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

    @Test fun cancelledSlowTrackScanDoesNotWedgeSubsequentForwardOrBackwardReads() = runBlocking {
        val blocked = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val three = one.copy(id = "3")
        val reader = WaveformReader { track, _, _ ->
            if (track.id == one.id) {
                blocked.complete(Unit)
                // Simulate a cancelled decode/HTTP stream still unwinding on its worker thread.
                release.await(5, TimeUnit.SECONDS)
                emptyList()
            } else {
                listOf(track.id.toFloat() / 10f)
            }
        }
        try {
            val first = async { reader.read(one, 60000) }
            withTimeout(5000) { blocked.await() }
            // Track transitions (cancel + skip forward to two, then three, then back to two)
            // must complete promptly even while track one's cancelled worker is still blocked.
            reader.cancel()
            assertTrue(withTimeout(2000) { first.await().isEmpty() })
            assertEquals(listOf(.2f), withTimeout(2000) { reader.read(two, 60000, timeoutMs = 1500) })
            assertEquals(listOf(.3f), withTimeout(2000) { reader.read(three, 60000, timeoutMs = 1500) })
            assertEquals(listOf(.2f), withTimeout(2000) { reader.read(two, 60000, timeoutMs = 1500) })
        } finally {
            release.countDown()
        }
    }
}
