package app.otohari.playback

import app.otohari.core.Listen
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ListenBufferTest {
    @Test fun stalledReportsKeepInflightStopAndNewestListenTogether() {
        val queue = ListenBuffer()
        for (index in 0..32) {
            queue.add(Listen.Event(Listen.Kind.Start, JSONObject().put("index", index)))
            if (index == 0) assertEquals(Listen.Kind.Start, queue.next()?.kind)
            queue.add(Listen.Event(Listen.Kind.Stop, JSONObject().put("index", index)
                .put("ignore_scrobble", index == 15)))
        }
        val first = requireNotNull(queue.next())
        assertEquals(Listen.Kind.Stop, first.kind)
        assertEquals(0, first.body.getInt("index"))
        for (index in 1..32) {
            if (index == 15) continue
            for (kind in listOf(Listen.Kind.Start, Listen.Kind.Stop)) {
                val event = requireNotNull(queue.next())
                assertEquals(kind, event.kind)
                assertEquals(index, event.body.getInt("index"))
            }
        }
        assertNull(queue.next())
    }

    @Test fun stalledNetworkCannotLoseStopToHeartbeats() {
        val queue = ListenBuffer()
        fun put(kind: Listen.Kind) = queue.add(Listen.Event(kind, JSONObject()))
        put(Listen.Kind.Start)
        repeat(80) { put(Listen.Kind.Progress) }
        put(Listen.Kind.Stop)
        put(Listen.Kind.Start)
        assertEquals(Listen.Kind.Start, queue.next()?.kind)
        assertEquals(Listen.Kind.Stop, queue.next()?.kind)
        assertEquals(Listen.Kind.Start, queue.next()?.kind)
        assertNull(queue.next())
    }
}
