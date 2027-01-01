package app.otohari.wear

import app.otohari.core.*
import org.junit.Assert.*
import org.junit.Test

class WearBrowseTest {
    @Test fun browseSurvivesHeartbeatsAndSendsOnlyOnePlayCommand() {
        val client = LocalWearWatchClient()
        val sent = mutableListOf<Pair<String, String>>()
        val phone = WearLibrary { 120L }
        val pin = Pin(Kind.Album, "private-id", "Test album")
        val response = phone.snapshot(this, listOf(pin), emptyList())
        client.sendLibrary = { id, command -> sent += id to command }
        client.browse()
        assertTrue(sent.isEmpty())
        client.setConnected(true)
        client.browse()
        assertEquals(WearLibrary.OPEN, sent.single().second)
        client.onLibraryResponse("stale", response)
        assertEquals(WatchLibrary.Loading, client.state.value.library)
        client.onLibraryResponse(sent.first().first, response)
        client.onSnapshotJson(WearCodec.encodeSnapshot(WearPlaybackSnapshot(updatedAtMs = 120L)))
        assertEquals("Test album", (client.state.value.library as WatchLibrary.Loaded).page.rows.single().title)
        client.select(0)
        client.select(0)
        assertEquals(2, sent.size)
        assertSame(pin, phone.resolve(this, sent.last().second))
        client.onLibraryResponse(sent.last().first, WearLibrary.PLAYING)
        assertEquals(WatchLibrary.Started, client.state.value.library)
    }

    @Test fun disconnectOrLeavingBrowserDropsPrivateReplies() {
        val client = LocalWearWatchClient()
        val phone = WearLibrary { 120L }
        val response = phone.snapshot(this, listOf(Pin(Kind.Album, "id", "Album")), emptyList())
        var id = ""
        client.sendLibrary = { next, _ -> id = next }
        client.setConnected(true)
        client.browse()
        client.closeLibrary()
        client.onLibraryResponse(id, response)
        assertEquals(WatchLibrary.Closed, client.state.value.library)
        client.browse()
        client.setConnected(false)
        client.onLibraryResponse(id, response)
        assertEquals(WatchLibrary.Closed, client.state.value.library)
        client.setConnected(true)
        client.browse()
        client.onLibraryResponse(id, WearLibrary.OFFLINE)
        assertTrue(client.state.value.library is WatchLibrary.Error)
        client.browse()
        client.onLibraryResponse(id, response)
        client.onSnapshotJson(WearCodec.encodeSnapshot(WearPlaybackSnapshot.Empty))
        assertEquals(WatchLibrary.Closed, client.state.value.library)
    }
}
