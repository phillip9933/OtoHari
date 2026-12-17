package app.otohari.playback

import app.otohari.core.Track
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class QueueRadioTest {
    @Test fun pauseAndQueueReplacementPreventLateAutoplay() = runBlocking {
        val pending = CompletableDeferred<List<Track>>()
        val queue = listOf(Track("a", "", "", "", ""))
        var calls = 0
        val radio = QueueRadio(this) { calls++; pending.await() }
        fun request(current: Boolean) = radio.start(queue, { current }, { fail() }, { fail() })
        request(true)
        request(true)
        yield()
        assertEquals(1, calls)
        radio.cancel()
        assertNull(radio.status.value)
        request(false)
        pending.complete(queue)
        yield()
        assertFalse(radio.waiting)
        assertEquals(2, calls)
    }

    @Test fun emptyPlanStopsAndCanRetry() = runBlocking {
        val song = Track("a", "", "", "", "")
        var results = emptyList<Track>()
        val radio = QueueRadio(this) { results }
        radio.start(listOf(song), { true }, { fail() }, {})
        yield()
        assertEquals(RadioStatus.Empty, radio.status.value)
        results = listOf(song)
        var appended = false
        radio.start(listOf(song), { true }, { appended = true }, { fail() })
        yield()
        assertTrue(appended)
        assertNull(radio.status.value)
    }
}
