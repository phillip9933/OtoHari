package app.otohari.core

import java.io.File
import java.nio.file.Files
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EarlierQueueTest {
    @get:Rule val temp = TemporaryFolder()
    private val server = "https://music.example/dn"
    private val directory get() = temp.root
    private val file get() = File(directory, "playback-queue.v1")
    private val cursor get() = File(directory, "playback-cursor.v1")
    private val revision = UUID.randomUUID().toString()
    private var listener = "listener"
    private val calls = mutableListOf<String>()

    private fun session(token: String = "fixture", address: String = server) =
        DroppedNeedle(address, "client", { request, _ ->
            calls += request.url.encodedPath
            Reply(200, JSONObject().put("id", listener).toString().toByteArray())
        }, { 0L }, {}).Session(token, "phone")

    @Test fun earlierNamedQueuePreservesOccurrenceAndDoesNotOverwriteOnRetry() = runBlocking {
        val client = session()
        val store = SavedQueues(directory, client.homeKey())
        val original = """{"item":{"id":"18a1bb01-cf4b-495f-b769-feb143131e16","name":"Night drive","count":5},"ids":["a","b","c","a","d"],"cursor":3,"position":45321,"repeat":"one","order":[0,4,3,1,2],"priority":[0,1],"songs":[{"id":"a","title":"First","duration":221.5,"replayGainTrackDb":-3},{"id":"b","title":"Second"},{"id":"c","title":"Third"},{"id":"d","title":"Fourth"}]}"""
        var source = original
        var reads = 0
        val reader = EarlierNamedReader { owner, id ->
            reads++
            assertEquals(server, owner.server.trimEnd('/'))
            assertEquals("listener", owner.user)
            val header = JSONObject(original).getJSONObject("item")
            if (id.isEmpty()) JSONArray().put(header).toString()
            else { assertEquals(header.getString("id"), id); source }
        }
        val name = store.earlierNames(client, reader).single()
        val review = store.reviewNamed(client, reader, name)
        val queue = review.snapshot
        assertEquals(listOf("a", "d", "a", "b", "c"), queue.tracks.map { it.id })
        assertEquals(2, queue.index)
        assertEquals(45321L, queue.offsetMs)
        assertEquals(1, queue.repeatMode)
        assertEquals(221.5, queue.tracks[2].durationSeconds)
        assertEquals(listOf(1, 5, 4, -1, 3), queue.order!!.ranks)
        assertTrue(store.list().isEmpty())
        source = original.replace("45321", "1234")
        assertTrue(runCatching { store.importNamed(client, reader, review) }.isFailure)
        assertTrue(store.list().isEmpty())
        source = original
        val saved = store.importNamed(client, reader, review)
        assertEquals(name, saved)
        assertEquals(queue, store.load(saved.id))
        store.rename(saved.id, "Still mine")
        assertTrue(store.earlierNames(client, reader).isEmpty())
        assertTrue(runCatching { store.importNamed(client, reader, review) }.isFailure)
        assertEquals("Still mine", store.list().single().name)
        listener = "another"
        assertTrue(runCatching { store.earlierNames(client, reader) }.isFailure)
        assertEquals(6, reads)
        assertTrue(calls.all { it == "/dn/api/v3/me" })

        for (bad in listOf(original.replace("[0,4,3,1,2]", "[0,0,3,1,2]"),
            original.replace("[0,1]", "[7]"), original.replace("45321", "-1"),
            original.replace("\"id\":\"d\"", "\"id\":\"e\""))) {
            assertTrue(runCatching { EarlierNamedQueue.decode(bad, name) }.isFailure)
        }
        val plain = EarlierNamedQueue.decode(original.replace("[0,4,3,1,2]", "null"), name).snapshot
        assertEquals(3, plain.index)
        assertNull(plain.order)
    }

    private fun checkpoint(index: Int = 1) = JSONObject().put("revision", revision).put("userId", "listener")
        .put("index", index).put("position", 12345).put("repeat", 2).put("playing", true)
        .put("upNext", JSONArray(listOf(2)))

    private fun record() = checkpoint(0).put("position", 50).put("repeat", 0)
        .put("shuffleOrder", JSONArray(listOf(0, 4, 1, 3, 2)))
        .put("tracks", JSONArray(listOf("a", "a", "b", "c", "d").map { id ->
            JSONObject().put("id", id).put("title", "Song " + id).put("artist", "Artist")
                .put("duration", 215.5).put("replayGainTrackDb", -3.0).put("trackNumber", 9)
                .put("streamUrl", server + "/api/v3/stream/local/" + id + "?format=mp3&unused=test")
        }))

    // Match SavedQueue.write including the target filename as authenticated data.
    private fun write(target: File, row: JSONObject) {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec("fixture".toByteArray(), "HmacSHA256"))
        val key = SecretKeySpec(mac.doFinal(("DroppedNeedle Android playback v1\u0000" + server).toByteArray()), "AES")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(target.name.toByteArray())
        target.writeBytes(cipher.iv + cipher.doFinal(row.toString().toByteArray()))
    }

    @Test fun transferredSessionOpensTheExistingEncryptedQueue() = runBlocking {
        val active = JSONObject().put("userId", listener).put("serverUrl", server)
            .put("token", "fixture").put("displayName", "Mara")
        val storage = mapOf(EarlierSignIn.KEY to JSONObject.quote(active.toString()))
        val dn = DroppedNeedle(server, "otohari", { call, _ ->
            check(call.url.encodedPath == "/dn/api/v3/me" && call.header("Authorization") == "Bearer fixture")
            Reply(200, """{"id":"listener","display_name":"Mara"}""".toByteArray())
        }, { 0L }, {})
        write(file, record())
        write(cursor, checkpoint())
        val session = EarlierSignIn.review(storage::get)!!.verify("phone", storage::get, dn)
        val store = SavedQueues(directory, session.homeKey())
        val entry = store.earlierQueues(session).single()
        val paused = store.recheckEarlier(session, entry)
        assertEquals(1, paused.index)
        assertEquals(12345L, paused.offsetMs)
        assertEquals(2, paused.repeatMode)
        assertNull(paused.savedID)
        assertTrue(store.list().isEmpty())
        val copy = store.importEarlier(session, entry)
        assertEquals(12345L, store.load(copy.id).offsetMs)
    }

    @Test fun readsEncryptedRecordsAsIndependentLocalCopies() = runBlocking {
        val session = session()
        val store = SavedQueues(directory, session.homeKey())
        write(file, record().put("continuation", JSONObject().put("secret", "do-not-copy"))
            .put("previousQueue", record().put("revision", UUID.randomUUID().toString())))
        write(cursor, checkpoint())
        val original = file.readBytes()
        val (active, previous) = store.earlierQueues(session)
        assertTrue(active.window)
        assertFalse(active.previous)
        assertTrue(previous.previous)
        assertEquals(50L, previous.snapshot.offsetMs)
        val header = store.importEarlier(session, active)
        val saved = store.load(header.id)
        assertEquals(active.snapshot, saved)
        assertEquals(listOf("a", "a", "b", "c", "d"), saved.tracks.map { it.id })
        assertEquals(1, saved.index)
        assertEquals(2, saved.repeatMode)
        assertEquals(12345L, saved.offsetMs)
        assertEquals(215.5, saved.tracks[1].durationSeconds)
        assertEquals(9, saved.tracks[1].trackNumber)
        val order = saved.order!!
        assertTrue(order.picked(2))
        assertEquals(listOf(0, 1, 2, 4, 3), order.toggle(1)!!.second)
        assertFalse(saved.encode().decodeToString().contains("do-not-copy"))
        assertFalse(saved.encode().decodeToString().contains("unused"))
        assertArrayEquals(original, file.readBytes())
        assertTrue(calls.all { it == "/dn/api/v3/me" })
    }

    @Test fun staleCorruptOrMismatchedCursorCannotMoveTheSavedOccurrence() = runBlocking {
        val client = session()
        val store = SavedQueues(directory, client.homeKey())
        write(file, record())
        val reviewed = store.earlierQueues(client).single()
        for (bad in listOf(checkpoint(20), checkpoint().put("revision", UUID.randomUUID().toString()),
            checkpoint().put("userId", "other"), checkpoint().put("position", -1))) {
            write(cursor, bad)
            assertEquals(reviewed, store.earlierQueues(client).single())
        }
        cursor.writeBytes(file.readBytes())
        assertEquals(reviewed, store.earlierQueues(client).single())
        write(cursor, checkpoint())
        assertTrue(runCatching { store.recheckEarlier(client, reviewed) }.exceptionOrNull() is AccountQueueChanged)
        assertTrue(runCatching { store.importEarlier(client, reviewed) }.isFailure)
        assertTrue(store.list().isEmpty())
    }

    @Test fun rejectsWrongOwnerKeyPathAndModifiedArchiveWithoutDeletingFiles() = runBlocking {
        val client = session()
        val store = SavedQueues(directory, client.homeKey())
        write(file, record())
        assertTrue(store.earlierQueues(session("another")).isEmpty())
        val other = session(address = server + "/other")
        assertTrue(SavedQueues(directory, other.homeKey()).earlierQueues(other).isEmpty())
        listener = "other"
        assertTrue(runCatching { store.earlierQueues(client) }.isFailure)
        assertTrue(SavedQueues(directory, client.homeKey()).earlierQueues(client).isEmpty())
        listener = "listener"
        val row = record()
        row.getJSONArray("tracks").getJSONObject(2).put("streamUrl", "https://wrong.example/api/v3/stream/local/b")
        write(file, row)
        assertTrue(store.earlierQueues(client).isEmpty())
        write(file, record().put("shuffleOrder", JSONArray(listOf(0, 0, 1, 3, 2))))
        assertTrue(store.earlierQueues(client).isEmpty())
        write(file, record())
        val real = File(directory, "copy")
        Files.move(file.toPath(), real.toPath())
        Files.createSymbolicLink(file.toPath(), real.toPath())
        assertTrue(store.earlierQueues(client).isEmpty())
        Files.delete(file.toPath())
        Files.move(real.toPath(), file.toPath())
        val bytes = file.readBytes()
        bytes[20] = (bytes[20].toInt() xor 1).toByte()
        file.writeBytes(bytes)
        assertTrue(store.earlierQueues(client).isEmpty())
        assertArrayEquals(bytes, file.readBytes())
    }
}
