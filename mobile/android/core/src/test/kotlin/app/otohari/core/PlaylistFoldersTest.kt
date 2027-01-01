package app.otohari.core

import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PlaylistFoldersTest {
    private val empty = """{"folders":[],"placements":[]}"""
    private val tree = """
        {"folders":[
            {"id":"child","name":"Deep","parent_id":"second","sort_order":1},
            {"id":"lower","name":"Deep","parent_id":"child","sort_order":2},
            {"id":"second","name":"Music","parent_id":null,"sort_order":4},
            {"id":"first","name":"Music","parent_id":null,"sort_order":8}],
         "placements":[
            {"playlist_id":"shared","folder_id":"child","sort_order":2},
            {"playlist_id":"hidden","folder_id":"child","sort_order":3},
            {"playlist_id":"own","folder_id":"child","sort_order":4},
            {"playlist_id":"no-place","folder_id":null,"sort_order":null}]}
    """.trimIndent()
    private val calls = mutableListOf<Request>()
    private var response = tree
    private var writeResponse = tree
    private var readStatus = 200
    private var writeStatus = 200
    private fun listener() = DroppedNeedle("https://music.example/dn", "otohari", { req, _ ->
        calls.add(req)
        if (req.method == "GET") Reply(readStatus, response.toByteArray())
        else Reply(writeStatus, writeResponse.toByteArray())
    }, { 0L }, {}).Session("fake", "Phone")
    private fun Request.json() = JSONObject(Buffer().also { body!!.writeTo(it) }.readUtf8())

    @Test fun nestedFoldersRespectDnOrderAndOnlyFileReadableRegularPlaylists() = runBlocking {
        val snapshot = listener().playlistFolders()
        assertEquals(listOf("second", "child", "lower", "first"), snapshot.tree.map { it.folder.id })
        assertEquals(listOf(0, 1, 2, 0), snapshot.tree.map { it.depth })
        assertEquals(listOf("second", "child", "lower"), snapshot.path("lower").map { it.id })
        assertEquals(listOf("first"), snapshot.destinations("second").map { it.folder.id })
        val regular = listOf("not-placed", "own", "shared", "no-place").map { Pick(Pin(Kind.Playlist, it, it), "Playlists") }
        val all = regular + listOf(Kind.Smart, Kind.LocalSmart).map { Pick(Pin(it, "shared", "Duplicate ID"), "Smart") }
        assertEquals(listOf("shared", "own"), snapshot.scoped(all, "child").map { it.pin.id })
        assertEquals(listOf("not-placed", "no-place"), snapshot.scoped(all, null).map { it.pin.id })
        assertTrue(snapshot.scoped(all, "second").isEmpty())
        assertEquals("/dn/api/v3/playlist-folders", calls.single().url.encodedPath)
        response = empty
        assertEquals(regular, listener().playlistFolders().scoped(all, null))
    }

    @Test fun bodiesDistinguishRenameFromExplicitUnfilingAndUseOnlyFolderRoutes() = runBlocking {
        val session = listener()
        val before = session.playlistFolders()
        suspend fun send(change: PlaylistFolderChange, method: String, route: String): Request {
            calls.clear()
            val after = session.changePlaylistFolders(before, change)
            assertTrue(after.sameAs(before))
            assertEquals(listOf("GET", method), calls.map { it.method })
            assertEquals("/dn/api/v3/$route", calls.last().url.encodedPath)
            return calls.last()
        }
        val create = send(PlaylistFolderChange.Create("  Tests  ", "child"), "POST", "playlist-folders").json()
        assertEquals("Tests", create.getString("name"))
        assertEquals("child", create.getString("parent_id"))
        val rename = send(PlaylistFolderChange.Rename("child", "Renamed"), "PATCH", "playlist-folders/child").json()
        assertEquals("Renamed", rename.getString("name"))
        assertFalse(rename.has("parent_id"))
        val move = send(PlaylistFolderChange.Move("child", null), "PATCH", "playlist-folders/child").json()
        assertFalse(move.has("name"))
        assertTrue(move.has("parent_id") && move.isNull("parent_id"))
        val pin = Pin(Kind.Playlist, "shared", "Shared by friend")
        val unfile = send(PlaylistFolderChange.File(pin, null), "PUT", "playlists/shared/folder").json()
        assertTrue(unfile.has("folder_id") && unfile.isNull("folder_id"))
        assertEquals("first", send(PlaylistFolderChange.File(pin, "first"), "PUT",
            "playlists/shared/folder").json().getString("folder_id"))
        writeResponse = empty
        val after = session.changePlaylistFolders(before, PlaylistFolderChange.Delete("child"))
        assertEquals("DELETE", calls.last().method)
        assertEquals("/dn/api/v3/playlist-folders/child", calls.last().url.encodedPath)
        assertNull(calls.last().body)
        assertTrue(after.folders.isEmpty() && after.placements.isEmpty())
    }

    @Test fun oldServerOfflineAndInvalidTreesDoNotCauseWrites() = runBlocking {
        val session = listener()
        readStatus = 404
        assertTrue(runCatching { session.playlistFolders() }.exceptionOrNull() is PlaylistFoldersUnavailable)
        readStatus = 200
        for (broken in listOf(
            tree.replace("\"parent_id\":\"second\"", "\"parent_id\":\"lower\""),
            tree.replace("\"parent_id\":\"second\"", "\"parent_id\":\"missing\""),
            tree.replace("\"id\":\"second\"", "\"id\":\"first\""),
            tree.replace("\"folder_id\":\"child\"", "\"folder_id\":\"missing\""),
            tree.replace("\"playlist_id\":\"shared\"", "\"playlist_id\":\"own\""),
            tree.replace("\"id\":\"first\"", "\"id\":\"..\""), "{}", """{"folders":[],"placements":[null]}"""
        )) {
            response = broken
            assertTrue(runCatching { session.playlistFolders() }.isFailure)
        }
        assertTrue(calls.all { it.method == "GET" })
        calls.clear()
        session.offlineOnly = true
        assertTrue(runCatching { session.playlistFolders() }.isFailure)
        assertTrue(calls.isEmpty())
    }

    @Test fun rejectCyclesUnsafeNamesWrongListenerAndUnfileableListsBeforeTransport() = runBlocking {
        val session = listener()
        val before = session.playlistFolders()
        calls.clear()
        assertTrue(PlaylistFolders.validName("🎵".repeat(200)))
        for (change in listOf(PlaylistFolderChange.Move("second", "lower"), PlaylistFolderChange.Move("second", "second"),
            PlaylistFolderChange.Create("   ", null), PlaylistFolderChange.Create("🎵".repeat(201), "second"),
            PlaylistFolderChange.Rename("missing", "Title"), PlaylistFolderChange.Delete("missing"),
            PlaylistFolderChange.File(Pin(Kind.Smart, "shared", "Smart"), null),
            PlaylistFolderChange.File(Pin(Kind.LocalSmart, "shared", "Local"), null))) {
            assertTrue(runCatching { session.changePlaylistFolders(before, change) }.isFailure)
        }
        assertTrue(runCatching { listener().changePlaylistFolders(before, PlaylistFolderChange.Delete("child")) }.isFailure)
        assertTrue(calls.isEmpty())
    }

    @Test fun webChangeRefusesStaleEditAndConflictingWriteNeverRetries() = runBlocking {
        val session = listener()
        val before = session.playlistFolders()
        calls.clear()
        response = tree.replace("Deep", "Changed")
        val change = PlaylistFolderChange.Rename("child", "Name")
        val stale = runCatching { session.changePlaylistFolders(before, change) }.exceptionOrNull()
        assertEquals("Changed", (stale as PlaylistFoldersChanged).latest!!["child"]!!.name)
        assertEquals("GET", calls.single().method)
        calls.clear()
        writeStatus = 409
        val conflict = runCatching { session.changePlaylistFolders(stale.latest!!, change) }.exceptionOrNull()
        assertTrue(conflict is PlaylistFoldersChanged)
        assertEquals(listOf("GET", "PATCH"), calls.map { it.method })
    }
}
