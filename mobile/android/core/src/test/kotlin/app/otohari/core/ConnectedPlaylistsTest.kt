package app.otohari.core

import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ConnectedPlaylistsTest {
    private val calls = mutableListOf<Request>()
    private val legacy = """{"include_public_playlists":true}"""
    private val before = """{"include_public_playlists":true,"include_smart_playlists":true}"""
    private val after = """{"include_public_playlists":true,"include_smart_playlists":false}"""

    private fun session(vararg responses: String) =
        DroppedNeedle("https://example.test/music", "otohari", { request, _ ->
            assertEquals("/music/api/v3/me/connect-apps", request.url.encodedPath)
            val body = responses[calls.size]
            calls += request
            Reply(if (body == "missing") 404 else 200, body.toByteArray())
        }, { 0L }, {}).Session("fixture", "phone")

    private fun body() = JSONObject(Buffer().also { calls.last().body!!.writeTo(it) }.readUtf8())

    @Test fun smartChangeKeepsPublicAndNoOpDoesNotWrite() = runBlocking {
        val dn = session(before, before, after)
        val current = requireNotNull(dn.connectedPlaylists())
        val saved = dn.setConnectedPlaylist(current, ConnectedPlaylist.Smart, false)
        assertEquals(false, saved[ConnectedPlaylist.Smart])
        assertEquals(true, saved[ConnectedPlaylist.Public])
        dn.setConnectedPlaylist(saved, ConnectedPlaylist.Smart, false)
        assertEquals(listOf("GET", "GET", "PUT"), calls.map { it.method })
        assertEquals(2, body().length())
        assertFalse(body().getBoolean("include_smart_playlists"))
        assertTrue(body().getBoolean("include_public_playlists"))
    }

    @Test fun legacyAndAbsentCapabilitiesStayUnavailable() = runBlocking {
        val dn = session("missing", legacy, legacy, """{"include_public_playlists":false}""")
        assertNull(dn.connectedPlaylists())
        val current = requireNotNull(dn.connectedPlaylists())
        assertNull(current[ConnectedPlaylist.Smart])
        assertTrue(runCatching { dn.setConnectedPlaylist(current, ConnectedPlaylist.Smart, true) }.isFailure)
        dn.setConnectedPlaylist(current, ConnectedPlaylist.Public, false)
        assertEquals(1, body().length())
        assertFalse(body().getBoolean("include_public_playlists"))
    }

    @Test fun webChangesAndDifferentSessionBlockReplacement() = runBlocking {
        val dn = session(before, after)
        val current = requireNotNull(dn.connectedPlaylists())
        assertTrue(runCatching { session().setConnectedPlaylist(current, ConnectedPlaylist.Public, false) }
            .exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { dn.setConnectedPlaylist(current, ConnectedPlaylist.Public, false) }
            .exceptionOrNull() is ProfileProblem)
        assertEquals(listOf("GET", "GET"), calls.map { it.method })
    }

    @Test fun unexpectedFieldsAndUnconfirmedWritesFailClosed() = runBlocking {
        val dn = session("""{"include_public_playlists":false,"future_option":true}""",
            """{"include_public_playlists":"true"}""", before, before, before)
        repeat(2) { assertTrue(runCatching { dn.connectedPlaylists() }.isFailure) }
        val current = requireNotNull(dn.connectedPlaylists())
        assertTrue(runCatching { dn.setConnectedPlaylist(current, ConnectedPlaylist.Public, false) }
            .exceptionOrNull() is ProfileProblem)
        assertEquals(1, calls.count { it.method == "PUT" })
    }
}
