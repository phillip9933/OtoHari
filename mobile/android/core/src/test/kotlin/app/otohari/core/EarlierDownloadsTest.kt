package app.otohari.core

import java.io.File
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancel
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EarlierDownloadsTest {
    @get:Rule val temp = TemporaryFolder()
    private val owner = "4ca6ed6db14c98fde01897ce711b7817c69544d172b214ace85839602da1c58e"
    private val audio = "fLaC".toByteArray() + ByteArray(65536)
    private val entries = mutableMapOf<String, String>()
    private fun fixture(id: String, origin: String = "downloaded"): File {
        val folder = File(temp.root, "dn-offline/$owner").apply { mkdirs() }
        val file = File(folder, UUID.randomUUID().toString() + ".audio").apply { writeBytes(audio) }
        val json = JSONObject().put("track", JSONObject().put("id", id).put("title", "Example")
            .put("artist", "Band").put("album", "One").put("albumId", "album").put("duration", 224.5)
            .put("replayGainTrackDb", -4.2).put("discNumber", 2).put("trackNumber", 7).put("format", "FLAC")
            .put("sourceBitDepth", 24).put("sourceSampleRate", 96000).put("sourceBitrate", 2200)
            .put("streamUrl", "https://old.example/unused"))
            .put("origin", origin).put("file", file.name).put("bytes", audio.size)
        entries["track." + EarlierDownloads.digest(id)] = json.toString()
        return file
    }
    private suspend fun review(excluded: Set<String> = emptySet()) =
        EarlierDownloads.inspect(temp.root, owner, excluded) { assertEquals("dn.offline.$owner", it); entries }

    @Test fun extrasUseVerifiedTrackKeysAndBadSidecarsCannotBlockAudio() = runBlocking {
        fixture("a")
        fixture("b")
        val disk = OfflineLibrary(File(temp.root, "new"))
        val peaks = List(112) { 0.5 }.joinToString(",", "[", "]")
        val lyrics = """{"is_synced":true,"lines":[{"text":"Hello","start_seconds":1.25}]}"""
        val art = byteArrayOf(1,2,3)
        val result = review().copyInto(disk, extras = { key ->
            if (key == EarlierDownloads.digest("a")) EarlierDownloads.Extras(lyrics, peaks, art)
            else EarlierDownloads.Extras("null", "[1.5]", null)
        }) { _, _, _ -> }
        assertEquals(2, result)
        val good = disk.scan().single { it.track.id == "a" }
        assertEquals("FLAC · 24-bit · 96000 Hz · 2200 kbps", TrackReport(good.track).audio)
        assertEquals(listOf(LyricLine("Hello", 1250)), disk.savedLyrics(good))
        assertEquals(112, disk.savedWaveform(good)!!.size)
        assertArrayEquals(art, disk.savedCover(good))
        val bad = disk.scan().single { it.track.id == "b" }
        assertNull(disk.savedLyrics(bad))
        assertNull(disk.savedWaveform(bad))
    }

    @Test fun pendingOnlyReviewIsOptInOrderedAndDoesNotReplayStoredUrls() = runBlocking {
        val disk = OfflineLibrary(File(temp.root, "new"))
        val first = Track("existing", "Song", "", "", "")
        disk.manualQueue(emptySet(), listOf(first))
        val ids = mutableListOf("existing", "excluded", "removed", "a", "a", "b")
        suspend fun plan() = EarlierDownloads.inspect(temp.root, owner, setOf("excluded"),
            setOf(EarlierDownloads.digest("removed")), setOf("existing"), { account, visit ->
                assertEquals(owner, account)
                for (id in ids) visit(id, JSONObject().put("id",id).put("title",id)
                    .put("streamUrl","https://old.example/private").toString())
                visit("wrong", """{"id":"other","title":"Other"}""")
            }) { entries }
        val review = plan()
        assertEquals(0, review.count)
        assertEquals(2, review.pending)
        assertEquals(1, review.skipped)
        assertFalse(review.queueUnavailable)
        review.copyInto(disk) { _,_,_ -> fail() }
        assertEquals(listOf("existing"), disk.manualQueue(emptySet()).map { it.id })
        review.copyInto(disk, includePending = true) { _,_,_ -> fail() }
        assertEquals(listOf("existing","a","b"), disk.manualQueue(emptySet()).map { it.id })
        assertFalse(File(temp.root, "new/manual-v1.json").readText().contains("old.example"))
        ids.add("later")
        assertFalse(review.matches(plan()))
    }

    @Test fun brokenQueueNeverImportsAPartialBatchOrLosesAudio() = runBlocking {
        fixture("done")
        val review = EarlierDownloads.inspect(temp.root, owner, emptySet(), pendingJobs = { _, visit ->
            visit("x", """{"id":"x","title":"X"}""")
            error("unreadable database")
        }) { entries }
        assertTrue(review.queueUnavailable)
        assertEquals(0, review.pending)
        assertEquals(1, review.count)
    }

    @Test fun verifiedServerOwnerAndPermissionAreRequired() = runBlocking {
        val paths = mutableListOf<String>()
        var allowed = true
        val session = DroppedNeedle("https://music.example/dn/", "client", { req, _ ->
            paths += req.url.encodedPath
            val body = if (paths.last().endsWith("/me")) """{"id":"listener"}""" else """{"allowed":$allowed}"""
            Reply(200, body.toByteArray())
        }, { 0L }, {}).Session("token", "phone")
        assertEquals(owner, session.earlierDownloadScope())
        allowed = false
        assertTrue(runCatching { session.earlierDownloadScope() }.exceptionOrNull() is DownloadDenied)
        assertEquals(List(2) { listOf("/dn/api/v3/me", "/dn/api/v3/download/access") }.flatten(), paths)
    }

    @Test fun copiesVerifiedRowsWithoutMovingOriginalsOrRestoringExclusions() = runBlocking {
        val first = fixture("a")
        fixture("b", "automatic")
        fixture("c", "cached")
        fixture("removed")
        val disk = OfflineLibrary(File(temp.root, "new"))
        val plan = review(setOf("removed"))
        assertEquals(2, plan.count)
        assertEquals(1, plan.automatic)
        assertEquals(2L * audio.size, plan.bytes)
        assertEquals(0, plan.skipped)
        assertTrue(plan.matches(review(setOf("removed"))))
        assertFalse(plan.matches(review()))
        assertEquals(2, plan.copyInto(disk) { _, _, _ -> })
        val saved = disk.scan()
        val track = saved.first().track
        assertEquals(setOf("a", "b"), saved.map { it.track.id }.toSet())
        assertEquals(224.5, track.durationSeconds!!, 0.0)
        assertEquals(-4.2, track.loudness.trackGain!!, 0.0)
        assertEquals(7, track.trackNumber)
        assertEquals("flac", track.format)
        assertTrue(saved.none { it.automatic })
        assertArrayEquals(audio, first.readBytes())
        assertEquals(0, review(setOf("a", "b", "removed")).count)
        assertEquals(0, EarlierDownloads.inspect(temp.root, "a".repeat(64), emptySet()) { error("Wrong listener") }.count)
    }

    @Test fun cancellationLeavesOnlyCompleteFilesAndRetryContinues() = runBlocking {
        val first = fixture("a")
        val second = fixture("b")
        val plan = review()
        val root = File(temp.root, "new")
        val disk = OfflineLibrary(root)
        val task = launch {
            plan.copyInto(disk) { track, _, _ -> if (track.id == "b") cancel() }
        }
        task.join()
        assertTrue(task.isCancelled)
        assertEquals("a", disk.scan().single().track.id)
        assertTrue(root.listFiles()!!.none { it.name.startsWith(".saving-") })
        val retry = review(disk.scan().map { it.track.id }.toSet())
        assertEquals(1, retry.copyInto(disk) { _, _, _ -> })
        assertEquals(2, disk.scan().size)
        assertArrayEquals(audio, first.readBytes())
        assertArrayEquals(audio, second.readBytes())
    }

    @Test fun invalidAndReplacedFilesAreRejected() = runBlocking {
        val file = fixture("a")
        val plan = review()
        fixture("b").writeBytes(ByteArray(audio.size))
        fixture("c").writeBytes(byteArrayOf(1))
        val foreign = temp.newFile().apply { writeBytes(audio) }
        file.delete()
        Files.createSymbolicLink(file.toPath(), foreign.toPath())
        assertEquals(3, review().skipped)
        val disk = OfflineLibrary(File(temp.root, "new"))
        assertTrue(runCatching { plan.copyInto(disk) { _, _, _ -> } }.isFailure)
        assertTrue(disk.scan().isEmpty())
        assertArrayEquals(audio, foreign.readBytes())
    }
}
