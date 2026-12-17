package app.otohari.playback

import app.otohari.core.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class StationFeedTest {
    private val song = Track("seed", "", "", "", "")
    private val radio = Station(requireNotNull(song.soundRadio))

    @Test fun staleVoteAndDetachedQueueCannotApply() = runBlocking {
        val result = CompletableDeferred<List<Track>>()
        var calls = 0
        val feed = StationFeed(this) { _, _ -> calls++; withContext(NonCancellable) { result.await() } }
        feed.attach(radio)
        var index = 0
        var deliveries = 0
        fun start(n: Int, vote: StationVote? = null) = feed.request(List(n) { song }, index, vote, false, { index }) { rows, _ ->
            assertNull(rows)
            deliveries++
        }
        start(7)
        assertFalse(feed.waiting)
        start(6)
        start(6)
        yield()
        assertEquals(1, calls)
        start(6, StationVote.Less)
        yield()
        index = 1
        result.complete(listOf(song))
        yield()
        assertEquals(1, deliveries)
        assertSame(radio, feed.status.value?.station)
        start(6)
        feed.attach(null)
        yield()
        assertNull(feed.status.value)
        assertEquals(1, deliveries)
    }

    @Test fun failureAndEmptyResultsDoNotSpin() = runBlocking {
        var calls = 0
        val feed = StationFeed(this) { _, _ -> if (++calls == 1) error("offline") else emptyList() }
        feed.attach(radio)
        fun request(retry: Boolean) = feed.request(listOf(song), 0, null, retry, { 0 }) { _, _ -> }
        request(false)
        yield()
        assertEquals(StationPhase.Failed, feed.status.value?.phase)
        request(false)
        assertFalse(feed.waiting)
        request(true)
        yield()
        assertEquals(StationPhase.Exhausted, feed.status.value?.phase)
        request(false)
        assertFalse(feed.waiting)
        assertEquals(2, calls)
    }

    @Test fun restartRestoresCommittedChoicesOnlyAndExhaustionWaitsForRetry() = runBlocking {
        val pending = CompletableDeferred<List<Track>>()
        var calls = 0
        val feed = StationFeed(this) { _, _ ->
            if (++calls == 1) withContext(NonCancellable) { pending.await() } else listOf(song)
        }
        val exhausted = StationResume(radio.voting("old", StationVote.More), true)
        feed.restore(exhausted)
        var delivered = 0
        fun request(vote: StationVote? = null) = feed.request(listOf(song), 0, vote, false, { 0 }) { _, _ -> delivered++ }
        request()
        assertFalse(feed.waiting)
        request(StationVote.Less)
        yield()
        assertEquals(exhausted, feed.snapshot)
        feed.restore(feed.snapshot)
        pending.complete(listOf(song))
        yield()
        assertEquals(0, delivered)
        assertEquals(StationPhase.Exhausted, feed.status.value?.phase)
        request(StationVote.More)
        yield()
        assertEquals(1, delivered)
        assertEquals(StationResume(exhausted.station.voting(song.id, StationVote.More), false), feed.snapshot)
        feed.restore(null)
        assertNull(feed.snapshot)
    }

    @Test fun expiredFailureRetriesOnResumingNearTail() = runBlocking {
        var now = 0L
        var calls = 0
        val feed = StationFeed(this, { now }) { _, _ ->
            if (++calls == 1) throw CancellationException("network timeout")
            listOf(song)
        }
        feed.restore(StationResume(radio, false))
        fun checkTail(n: Int) = feed.request(List(n) { song }, 0, null, false, { 0 }) { _, _ -> }
        checkTail(1)
        yield()
        assertEquals(StationPhase.Failed, feed.status.value?.phase)
        now = 59999
        checkTail(1)
        assertFalse(feed.waiting)
        now = 70000
        checkTail(7)
        assertFalse(feed.waiting)
        checkTail(6)
        yield()
        assertEquals(StationPhase.Ready, feed.status.value?.phase)
        assertEquals(2, calls)
    }
}
