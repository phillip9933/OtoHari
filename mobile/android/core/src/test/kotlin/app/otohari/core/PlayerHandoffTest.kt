package app.otohari.core

import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PlayerHandoffTest {
    private val phone = "12345678-1234-4321-9876-111111111111"
    private val tv = "12345678-1234-4321-9876-222222222222"
    private val command = "12345678-1234-4321-9876-333333333333"
    private val song = Track("track_09-a", "Song", "Singer", "Album", "album", 123.75,
        Loudness(-4.2, 0.9, -5.2, 0.7), RadioSeed(tv, phone, command, null), 9, 2, "artist", format = "flac")
    private val snapshot = QueueSnapshot(listOf(song, song.copy(id = "b"), song), 2, 12345, 0, null)
    private val empty = """{"devices":[]}"""
    private val calls = mutableListOf<Request>()

    private fun session(status: Int = 200, data: String = empty) =
        DroppedNeedle("https://example.test/dn", "otohari", { request, _ ->
            assertEquals("Bearer fixture", request.header("Authorization"))
            assertEquals("POST", request.method)
            assertTrue(request.body!!.isOneShot())
            calls += request
            Reply(status, data.toByteArray())
        }, { 0L }, {}).Session("fixture", "phone")

    private fun body() = JSONObject(Buffer().also { calls.last().body!!.writeTo(it) }.readUtf8())
    private fun update(queue: Any?, action: String = "transfer"): String {
        val item = JSONObject().put("id", command).put("action", action).put("queue", queue)
        val peer = JSONObject().put("id", tv).put("playing", true).put("can_transfer", true).put("busy", false)
            .put("name", "Listener’s TV").put("title", "Song")
        return JSONObject().put("devices", JSONArray().put(peer)).put("command", item).toString()
    }

    @Test fun syncMovesTheExactOccurrenceAndOnlyTransferFields() = runBlocking {
        val local = song.copy(playlistArt = "private-cover", seed = song.seed!!.copy(genre = "private-tag"))
        val tracks = mutableListOf(local, snapshot.tracks[1], local)
        val captured = HandoffQueue.capture(snapshot.copy(tracks = tracks), true)!!
        tracks.clear()
        val receipt = HandoffReceipt(command, captured)
        session().handoffSync(phone, " Phone ", false, true, song.title, receipt)
        assertEquals("/dn/api/v3/playback/devices/sync", calls.single().url.encodedPath)
        val sent = body()
        assertFalse(sent.toString().contains("private-"))
        assertEquals("Phone", sent.getString("name"))
        assertFalse(sent.getBoolean("playing"))
        assertTrue(sent.getBoolean("can_transfer"))
        val wire = sent.getJSONObject("receipt").getJSONObject("queue")
        assertEquals(12345L, wire.getLong("position_ms"))
        assertEquals(2, wire.getInt("index"))
        val result = session(data = update(wire)).handoffSync(phone, "Phone", false, false, null)!!
        assertEquals(HandoffDevice(tv, "Listener’s TV", true, true, false, "Song", null), result.devices.single())
        val received = result.command!!
        assertFalse(received.invalid)
        assertEquals(command, received.id)
        assertEquals(HandoffAction.Transfer, received.action)
        assertTrue(received.queue!!.playing)
        assertEquals(snapshot, received.queue.snapshot)
    }

    @Test fun incompleteOversizeAndInvalidQueuesAreNeverAdvertised() {
        fun supported(queue: QueueSnapshot) = HandoffQueue.capture(queue, false)
        assertNull(supported(snapshot.copy(index = 3)))
        assertNull(supported(snapshot.copy(windowStart = 1)))
        assertNull(supported(snapshot.copy(next = Continuation("page", false, false, null))))
        assertNull(supported(snapshot.copy(offsetMs = -1)))
        assertNull(supported(snapshot.copy(offsetMs = 604800001)))
        val minimal = Track("a", "", "", "", "")
        assertNotNull(supported(snapshot.copy(tracks = List(2000) { minimal }, offsetMs = 604800000)))
        assertNull(supported(snapshot.copy(tracks = List(2001) { minimal })))
        assertNull(supported(snapshot.copy(tracks = List(700) { minimal.copy(title = "a".repeat(1024)) })))
        for (bad in listOf(song.copy(id = "../id"), song.copy(artistId = "bad/path"), song.copy(albumId = "a".repeat(129)),
            song.copy(format = "a".repeat(65)), song.copy(title = "曲".repeat(342)), song.copy(durationSeconds = -1.0),
            song.copy(durationSeconds = Double.NaN), song.copy(loudness = Loudness(Double.POSITIVE_INFINITY)))) {
            assertNull(supported(snapshot.copy(tracks = listOf(bad), index = 0)))
        }
    }

    @Test fun malformedIncomingQueueCannotBecomeARequestToReleasePlayback() = runBlocking {
        suspend fun incoming(value: Any?, action: String = "transfer") =
            session(data = update(value, action)).handoffSync(phone, "Phone", true, true, "Song")!!.command!!
        val valid = requireNotNull(HandoffQueue.capture(snapshot, false))
        fun broken(key: String, value: Any) = valid.payload().also {
            it.getJSONArray("tracks").getJSONObject(1).put(key, value)
        }
        for (queue in listOf(false, "null", JSONArray(), JSONObject(), valid.payload().put("index", 0.4),
            valid.payload().put("playing", "false"), valid.payload().put("position_ms", "99"),
            valid.payload().put("extra", "x".repeat(700000)), broken("recording_mbid", "wrong"),
            broken("id", "https://example.test/file"), broken("title", 1), broken("artist", "曲".repeat(342)),
            broken("disc_number", 1.1), broken("replaygain_track_peak", "1.0"))) {
            val item = incoming(queue)
            assertTrue(item.invalid)
            assertNull(item.queue)
            assertEquals(command, item.id)
        }
        assertTrue(incoming(valid.payload(), "play").invalid)
        for (queue in listOf(null, JSONObject.NULL)) {
            assertEquals(HandoffCommand(command, HandoffAction.Transfer, null), incoming(queue))
        }
        assertTrue(runCatching { incoming(null, "unknown") }.isFailure)
    }

    @Test fun disconnectOmitsPendingQueueAndStatusTextRespectsUtf8Limits() = runBlocking {
        val dn = session(data = update(null, "next"))
        val receipt = HandoffReceipt(command, error = "曲".repeat(70))
        val result = dn.handoffSync(phone, "🎵".repeat(16), true, true, "曲".repeat(350), receipt)
        assertEquals(HandoffAction.Next, result!!.command!!.action)
        assertEquals("🎵".repeat(15), body().getString("name"))
        assertEquals("曲".repeat(341), body().getString("title"))
        assertEquals("曲".repeat(60), body().getJSONObject("receipt").getString("error"))
        val detach = dn.handoffSync(phone, "Phone", true, true, "Song", receipt, disconnect = true)
        assertNull(detach!!.command)
        val sent = body()
        assertTrue(sent.getBoolean("disconnect"))
        assertFalse(sent.getBoolean("playing"))
        assertFalse(sent.getBoolean("can_transfer"))
        assertFalse(sent.has("title"))
        assertFalse(sent.has("receipt"))
    }

    @Test fun controlUsesDistinctCommandsAndRejectsAmbiguousTransfers() = runBlocking {
        val dn = session(204)
        val ids = mutableSetOf<UUID>()
        for (action in HandoffAction.entries) {
            val transfer = action == HandoffAction.Transfer
            dn.handoffControl(tv, action, if (transfer) phone else null)
            assertEquals("/dn/api/v3/playback/devices/control", calls.last().url.encodedPath)
            val sent = body()
            assertTrue(ids.add(UUID.fromString(sent.getString("id"))))
            assertEquals(tv, sent.getString("target"))
            assertEquals(action.name.lowercase(), sent.getString("action"))
            assertEquals(transfer, sent.has("destination"))
            if (transfer) assertEquals(phone, sent.getString("destination"))
        }
        assertTrue(runCatching { dn.handoffControl(tv, HandoffAction.Transfer) }.isFailure)
        assertTrue(runCatching { dn.handoffControl(tv, HandoffAction.Transfer, tv) }.isFailure)
        assertTrue(runCatching { dn.handoffControl(tv, HandoffAction.Next, phone) }.isFailure)
        assertTrue(runCatching { dn.handoffControl("bad", HandoffAction.Play) }.isFailure)
        assertEquals(5, calls.size)
    }

    @Test fun missingEndpointsAreDifferentFromErrorsAndOfflineNeverContactsServer() = runBlocking {
        suspend fun sync(status: Int) = session(status).handoffSync(phone, "Phone", false, false, null)
        for (status in listOf(403, 404, 405, 501)) assertNull(sync(status))
        assertTrue(runCatching { sync(401) }.exceptionOrNull() is SessionExpired)
        assertTrue(runCatching { sync(500) }.exceptionOrNull() is IOException)
        assertTrue(runCatching { session(409).handoffControl(tv, HandoffAction.Pause) }.exceptionOrNull() is IOException)
        val count = calls.size
        val offline = session().apply { offlineOnly = true }
        assertTrue(runCatching { offline.handoffSync(phone, "Phone", false, false, null) }.isFailure)
        assertEquals(count, calls.size)
    }
}
