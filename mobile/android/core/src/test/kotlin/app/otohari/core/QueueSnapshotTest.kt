package app.otohari.core

import org.junit.Assert.*
import org.junit.Test

class QueueSnapshotTest {
    private val song = Track("123", "Title", "Artist", "", "")
    private val state = QueueSnapshot(listOf(song, song), 1, 42700, 2,
        Continuation("random", false, false, Pin(Kind.Artist, "band", "Band"), "mix", true))

    @Test fun largePagesPreservePickedRowsAndShuffleRanks() {
        val order = UpcomingOrder(1999).inserted(1998, 1, true)
        val shuffled = order.toggle(1996) { it.reversed() }!!.first
        assertEquals(0, shuffled.removableHistory(1996, 0, 0, false))
        assertEquals(0, shuffled.removableHistory(1996, 100, 0, true))
        assertEquals(0, UpcomingOrder(1900).removableHistory(1899, 100, 0, false))
        val trim = shuffled.removableHistory(1996, 100, 0, false)
        assertEquals(1946, trim)
        val kept = shuffled.dropHistory(trim)
        assertTrue(kept.shuffled && kept.picked(52))
        assertEquals(shuffled.ranks.drop(trim), kept.ranks)
        assertEquals(3, kept.removableHistory(53, 1, trim, false))
        assertEquals(listOf(53, 52, 51), kept.toggle(50)!!.second.takeLast(3))
    }

    @Test fun windowNumbersSurviveRecoveryButNewCopiesStartAtOne() = kotlinx.coroutines.runBlocking {
        val live = state.copy(next = null, windowStart = 13000)
        assertEquals(live, QueueSnapshot.decode(live.recoveryBytes()))
        assertFalse(live.canShareOnDN)
        assertEquals(0, QueueSnapshot.decode(state.encode())!!.windowStart)
        assertEquals(0, live.loadedCopy()!!.windowStart)
        assertEquals(0, live.downloaded(setOf(song.id))!!.windowStart)
        assertTrue(runCatching { live.copy(windowStart = -1).encode() }.isFailure)
        assertTrue(runCatching { live.encode(true) }.isFailure)
        assertEquals(1, searchQueue(live.tracks, "#13002", live.windowStart).single().position)
        assertTrue(searchQueue(live.tracks, "#1", live.windowStart).isEmpty())
        val moves = MoveRange(3, 2, 4).shifted(13000)
        assertTrue(moves.startsAfterCurrent)
        val all = MoveRange(3, 1, 4).shifted(13000)
        assertFalse(all.startsAfterCurrent)
        assertEquals(0, all.index("13001"))
        assertEquals(1, moves.index("13002"))
        assertEquals(13002, moves.displayedPosition(1))
        assertEquals("13004", moves.step("13002", 2))
        assertNull(moves.index("13003"))
    }

    @Test fun onlyAnOfflineFailureCanReuseTheSameSavedProfile() = kotlinx.coroutines.runBlocking {
        val key = "pins.v1." + "f".repeat(64)
        assertEquals(ListenerProfile(key, true), resolveProfile({ throw java.net.UnknownHostException() }, { key }))
        assertEquals(ListenerProfile("server", false), resolveProfile({ "server" }, { error("Unexpected cache") }))
        assertTrue(runCatching { resolveProfile({ throw java.net.SocketTimeoutException() }, { null }) }.isFailure)
        assertTrue(runCatching { resolveProfile({ throw java.io.IOException() }, { key }) }.isFailure)
        assertTrue(runCatching { resolveProfile({ throw SessionExpired() }, { key }) }.exceptionOrNull() is SessionExpired)
        assertTrue(runCatching { resolveProfile({ throw java.net.ConnectException() }, { "../files" }) }.isFailure)
    }

    @Test fun offlineQueueReviewKeepsOccurrenceAndLatestPausePoint() {
        val missing = song.copy(id = "other")
        val ids = setOf(song.id)
        val source = state.copy(tracks = listOf(song, missing, song, song), index = 2, next = null,
            order = UpcomingOrder(3).inserted(3, 1, true), savedID = java.util.UUID.randomUUID())
        val review = OfflineQueueReview.create(source, 7, 4, ids)!!
        val kept = review.confirm(source.copy(offsetMs = 49007), 7, 4, ids + "unrelated")!!
        assertEquals(4, review.total)
        assertEquals(3, kept.tracks.size)
        assertEquals(1, kept.index)
        assertEquals(49007L, kept.offsetMs)
        assertTrue(kept.order!!.picked(2))
        assertNull(kept.savedID)
        assertEquals(source, QueueSnapshot.decode(source.recoveryBytes()))
        val skipped = OfflineQueueReview.create(source.copy(index = 1), 7, 4, ids)!!.result
        assertEquals(1, skipped.index)
        assertEquals(0L, skipped.offsetMs)
    }

    @Test fun offlineEditRefusesStaleAndIncompleteQueues() {
        val other = song.copy(id = "other")
        val ids = setOf(song.id)
        val source = state.copy(tracks = listOf(song, other, song), next = null)
        fun review(queue: QueueSnapshot, available: Set<String> = ids) = OfflineQueueReview.create(queue, 7, 4, available)
        assertNull(review(source.copy(next = state.next)))
        assertNull(review(source.copy(windowStart = 1948)))
        assertNull(review(source, emptySet()))
        assertNull(review(source, ids + other.id))
        val edit = review(source)!!
        assertNull(edit.confirm(source, 8, 4, ids))
        assertNull(edit.confirm(source, 7, 5, ids))
        assertNull(edit.confirm(source.copy(index = 2), 7, 4, ids))
        assertNull(edit.confirm(source.copy(tracks = source.tracks.drop(1)), 7, 4, ids))
        assertNull(edit.confirm(source, 7, 4, emptySet()))
        assertNull(edit.confirm(source, 7, 4, ids + other.id))
    }

    @Test fun savedQueueReviewRespectsOccurrencesAndRechecksDownloads() {
        val other = song.copy(id = "other")
        val order = UpcomingOrder(1).inserted(1, 3, true)
        val queue = state.copy(tracks = listOf(song, other, song, other), index = 0, next = null, order = order)
        val pick = QueueHit(2, song.id)
        val review = queue.savedStart(pick, setOf(song.id, other.id))!!
        assertEquals(2, review.index)
        assertEquals(0L, review.offsetMs)
        assertEquals(2, review.repeatMode)
        assertFalse(review.order!!.picked(1))
        assertFalse(review.order!!.picked(2))
        assertTrue(review.order!!.picked(3))
        assertTrue(queue.order!!.picked(1))
        assertEquals(42700L, queue.savedStart(QueueHit(0, song.id))!!.offsetMs)
        assertNull(queue.savedStart(pick, setOf(song.id)))
        assertNull(queue.savedStart(QueueHit(2, other.id)))
        assertNull(queue.savedStart(QueueHit(4, song.id)))
        assertNull(state.savedStart(QueueHit(0, song.id)))
    }

    @Test fun savedQueueWithMissingTailKeepsTheLastAvailableOccurrence() {
        val other = song.copy(id = "other")
        val entries = listOf(song, other, song, other, other)
        val order = UpcomingOrder(5).toggle(2) { it.reversed() }!!.first
        val queue = state.copy(tracks = entries, index = 3, next = null, order = order)
        val restored = requireNotNull(queue.downloaded(setOf(song.id), restoringSavedQueue = true))
        assertEquals(1, restored.index)
        assertEquals(0L, restored.offsetMs)
        assertEquals(listOf(song, song), restored.tracks)
        assertEquals(2, restored.repeatMode)
        assertTrue(restored.order!!.shuffled)
        assertEquals(0, queue.downloaded(setOf(song.id))!!.index)
        assertEquals(3, queue.index)
        assertEquals(42700L, queue.offsetMs)
    }

    @Test fun downloadedOnlyResumesTheRightRepeatOrSkipsMissingRows() {
        val other = song.copy(id = "other")
        val original = state.copy(tracks = listOf(song, other, song, other), index = 2)
        val saved = original.downloaded(setOf(song.id))!!
        assertEquals(listOf(song, song), saved.tracks)
        assertEquals(1, saved.index)
        assertEquals(42700L, saved.offsetMs)
        assertEquals(2, saved.repeatMode)
        assertNull(saved.next)
        val advanced = original.downloaded(setOf("other"))!!
        assertEquals(1, advanced.index)
        assertEquals(0L, advanced.offsetMs)
        assertEquals(0, original.copy(index = 3).downloaded(setOf(song.id))!!.index)
        assertNull(original.downloaded(emptySet()))
    }

    @Test fun repeatedEntriesAndContinuationSurvive() {
        assertEquals(state, QueueSnapshot.decode(state.encode()))
        val single = state.copy(index = 0, next = null)
        assertEquals(single, QueueSnapshot.decode(single.encode()))
    }

    @Test fun moveOnlyAffectsTheSelectedOccurrence() {
        val other = song.copy(id = "other")
        val input = listOf(song, other, song, other)
        val moved = moveUpcoming(input, 0, 2, 1)!!
        assertEquals(listOf(song, song, other, other), moved)
        assertEquals(input, moveUpcoming(moved, 0, 1, 2))
        assertNull(moveUpcoming(input, 1, 2, 1))
        assertNull(moveUpcoming(input, 1, 0, 2))
        assertNull(moveUpcoming(input, 1, 2, 4))
    }

    @Test fun malformedOrFutureStateIsIgnored() {
        val text = state.encode().decodeToString()
        assertNull(QueueSnapshot.decode(byteArrayOf(3)))
        for ((field, value) in mapOf("index" to 8, "repeatMode" to 5, "version" to 2, "offsetMs" to -1)) {
            val data = org.json.JSONObject(text).put(field, value).toString().toByteArray()
            assertNull(QueueSnapshot.decode(data))
        }
        assertNull(QueueSnapshot.decode(text.replace("123", "..").toByteArray()))
        assertNull(QueueSnapshot.decode(ByteArray(QueueSnapshot.MAX_BYTES + 1)))
    }

    @Test fun resumeRestoresStationSeedVotesAndIdentityOnlyInLiveQueue() {
        var station = Station(requireNotNull(song.soundRadio))
        repeat(60) { station = station.voting("id$it", StationVote.More) }
        station = station.voting("avoid", StationVote.Less)
        assertEquals(50, station.more.size)
        val live = state.copy(next = null, repeatMode = 0, station = StationResume(station, true), savedID = java.util.UUID.randomUUID())
        assertEquals(live, QueueSnapshot.decode(live.recoveryBytes()))
        assertFalse(live.canShareOnDN)
        assertTrue(runCatching { live.encode(named = true) }.isFailure)
        val offline = requireNotNull(live.downloaded(setOf(song.id)))
        assertNull(offline.station)
        assertNull(offline.savedID)
        for (pattern in SoundPattern.entries) {
            val mix = live.copy(station = StationResume(Station(pattern, song.copy(id = "original")), false))
            val restored = QueueSnapshot.decode(mix.recoveryBytes())
            assertEquals(mix, restored)
            val station = requireNotNull(restored?.station).station
            assertEquals(pattern, station.patternFor("original"))
            assertNull(station.patternFor(song.id))
        }
    }

    @Test fun unknownOrDamagedFeedStillLoadsOrdinaryQueue() {
        val radio = Station(requireNotNull(song.soundRadio)).voting("avoid", StationVote.Less)
        val live = state.copy(next = null, repeatMode = 0, station = StationResume(radio, false))
        for ((field, value) in listOf("version" to 2, "seed" to "[]", "more" to org.json.JSONArray(listOf("avoid")),
            "less" to org.json.JSONArray(List(51) { "id$it" }), "more" to org.json.JSONArray(listOf("..")))) {
            val raw = org.json.JSONObject(live.encode().decodeToString())
            raw.getJSONObject("station").put(field, value)
            assertEquals(live.copy(station = null), QueueSnapshot.decode(raw.toString().toByteArray()))
        }
    }

    @Test fun recoveryPreservesCreditsAndLibraryDatesWithoutChangingOldRows() {
        val credit = song.copy(artistId = "guest", albumArtistId = "main", albumArtistName = "Band", dateAdded = 1700000000.5)
        val full = state.copy(tracks = listOf(song, credit), next = null)
        val bytes = full.recoveryBytes()
        assertEquals(full, QueueSnapshot.decode(bytes))
        assertEquals(full, QueueSnapshot.decode(full.encode(named = true), named = true))
        val raw = org.json.JSONObject(bytes.decodeToString())
        val rows = raw.getJSONArray("tracks")
        assertEquals(6, rows.getJSONArray(0).length())
        val meta = rows.getJSONArray(1).getJSONObject(10)
        meta.put("artist_id", "../bad").put("date_added", -5).put("album_artist_name", "   ")
        val recovered = QueueSnapshot.decode(raw.toString().toByteArray())!!
        assertEquals(song.copy(albumArtistId = "main"), recovered.tracks.last())
        assertEquals(1, recovered.index)
        rows.getJSONArray(1).put(10, "bad")
        assertEquals(listOf(song, song), QueueSnapshot.decode(raw.toString().toByteArray())!!.tracks)
    }

    @Test fun largeOrdinaryQueueRestoresAllOccurrencesOrderOffsetAndCursor() {
        val credit = song.copy(artistId = "guest", albumArtistId = "main", albumArtistName = "Band",
            title = "x".repeat(210), discNumber = 2, trackNumber = 3)
        val id = java.util.UUID.randomUUID()
        val count = 10_000
        val order = UpcomingOrder(count - 1).inserted(count - 1, 1, true)
        val live = state.copy(tracks = List(count) { credit }, index = count - 2, order = order, savedID = id)
        val data = live.recoveryBytes()
        assertTrue(data.size > 2 * 1024 * 1024)
        assertEquals(live, QueueSnapshot.decode(data))
        val tooLong = live.copy(tracks = live.tracks + song, order = null)
        assertTrue(runCatching { tooLong.recoveryBytes() }.isFailure)
        val pending = live.copy(next = null, repeatMode = 0, order = null, index = 10,
            station = StationResume(Station(requireNotNull(song.soundRadio)), false))
        assertTrue(runCatching { pending.recoveryBytes() }.isFailure)
    }

    @Test fun optionalAudioCannotDisplaceStationHistory() {
        val station = StationResume(Station(requireNotNull(song.soundRadio)), false)
        val small = state.copy(tracks = List(1000) { song }, next = null, repeatMode = 0, index = 800, station = station)
        val padding = (2 * 1024 * 1024 - small.encode().size) / 1000 - 5
        val original = small.copy(tracks = small.tracks.map { it.copy(title = it.title + "x".repeat(padding)) })
        val tags = SourceAudio(96000, 24, 2200, 2, 3456789012L)
        val enriched = original.copy(tracks = original.tracks.map { it.copy(sourceAudio = tags) })
        val recovered = requireNotNull(QueueSnapshot.decode(enriched.recoveryBytes()))
        assertEquals(1000, recovered.tracks.size)
        assertEquals(800, recovered.index)
        assertEquals(original, recovered)
    }

    @Test fun recoveryTrimsOnlyPlayedHistory() {
        val station = StationResume(Station(requireNotNull(song.soundRadio)), false)
        val tail = listOf(song, song.copy(id = "next"), song)
        for (past in listOf(List(5100) { song }, List(1500) { song.copy(title = "x".repeat(1500)) })) {
            val live = state.copy(tracks = past + tail, index = past.size, next = null, repeatMode = 0, station = station)
            assertTrue(runCatching { live.encode() }.isFailure)
            val loaded = requireNotNull(QueueSnapshot.decode(live.recoveryBytes()))
            assertEquals(station, loaded.station)
            assertEquals(tail, loaded.tracks.drop(loaded.index))
            assertEquals(42700L, loaded.offsetMs)
            assertTrue(loaded.index in 1 until past.size)
        }
    }
}
