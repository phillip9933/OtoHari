package app.otohari.core

import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PlaylistExchangeTest {
    private val pin = Pin(Kind.Playlist, "p", "CON")
    private val own = """{"id":"p","is_public":false,"is_redacted":false,"is_owner":true,"can_delete":true}"""
    private val other = own.replace("true", "false")
    private val visible = own.replace("\"is_public\":false", "\"is_public\":true")
    private val members = """{"members":[{"user_id":"b","display_name":"Bea","can_edit":false}]}"""
    private val editor = members.replace("false", "true")
    private val me = """{"id":"a"}"""
    private val directory = """{"users":[{"id":"a","display_name":"Al"},{"id":"b","display_name":"Bea"},{"id":"c","display_name":"Cat"}]}"""
    private val calls = mutableListOf<Request>()
    private fun session(vararg values: String) = DroppedNeedle("https://music.example/dn", "client", { req, _ ->
        val body = values[calls.size]
        calls.add(req)
        Reply(200, body.toByteArray())
    }, { 0 }, {}).Session("test", "Phone")

    @Test fun exportBoundedTypedAndScoped() = runBlocking {
        val api = DroppedNeedle("https://music.example/dn", "client", { req, limit ->
            assertEquals(64L * 1024 * 1024, limit)
            assertEquals("/dn/api/v3/playlists/p/export", req.url.encodedPath)
            assertEquals("Bearer test", req.header("Authorization"))
            assertEquals("m3u8", req.url.queryParameter("format"))
            assertEquals("Music + Jazz/", req.url.queryParameter("prefix"))
            Reply(200, "#EXTM3U".toByteArray(), "audio/x-mpegurl", 5)
        }, { 0 }, {}).Session("test", "Phone")
        val file = api.exportPlaylist(pin, PlaylistFormat.M3U8, " Music + Jazz/ ")
        assertEquals("_CON.m3u8", file.filename)
        assertEquals(5, file.skipped)
        api.offlineOnly = true
        assertTrue(runCatching { api.exportPlaylist(pin, PlaylistFormat.M3U8, "") }.isFailure)
    }

    @Test fun filenameAndContentSafety() {
        val csv = PlaylistFormat.CSV
        assertEquals("playlist.csv", csv.filename("..."))
        assertEquals("_bad_.csv", csv.filename("../bad\u202e"))
        assertTrue(csv.filename("🎵".repeat(150)).toByteArray().size <= 224)
        assertEquals("Music.csv", csv.file("Music", Reply(200, "test".toByteArray(), "text/csv; charset=utf-8")).filename)
        assertTrue(runCatching { csv.prefix("a\nb") }.isFailure)
        assertTrue(runCatching { csv.prefix("a".repeat(201)) }.isFailure)
        listOf(Reply(302, "links".toByteArray(), "text/csv"), Reply(200, "a".toByteArray(), "text/html"),
            Reply(200, "\uFEFF <html>".toByteArray(), "text/csv"), Reply(200, byteArrayOf(), "text/csv")).forEach {
            assertTrue(runCatching { csv.file("Music", it) }.isFailure)
        }
    }

    @Test fun sharingUpdatesOnlyIntendedFields() = runBlocking {
        val api = session(own, members, me, directory, members, editor, own, visible)
        val initial = api.playlistSharing(pin)
        assertEquals(listOf("c"), initial.matches("a").map { it.id })
        val updated = api.setPlaylistListeners(initial, initial.members.map { it.copy(editor = true) })
        assertTrue(updated.members.single().editor)
        assertTrue(api.setPlaylistVisibility(updated, true).everyone)
        assertEquals(listOf("PUT", "PATCH"), calls.filter { it.method != "GET" }.map { it.method })
        assertEquals("/dn/api/v3/playlists/p/members", calls[5].url.encodedPath)
        val body = JSONObject(Buffer().also { calls[5].body!!.writeTo(it) }.readUtf8())
        assertEquals("b", body.getJSONArray("editor_ids").getString(0))
        assertEquals("b", body.getJSONArray("user_ids").getString(0))
        assertEquals("/dn/api/v3/playlists/p/visibility", calls[7].url.encodedPath)
    }

    @Test fun staleAndCrossSessionChangesNeverOverwrite() = runBlocking {
        val api = session(own, members, me, directory, editor, visible)
        val before = api.playlistSharing(pin)
        assertTrue(runCatching { session().setPlaylistListeners(before, emptyList()) }.isFailure)
        assertTrue(runCatching { api.setPlaylistListeners(before, emptyList()) }.exceptionOrNull() is PlaylistChanged)
        assertTrue(runCatching { api.setPlaylistVisibility(before, true) }.exceptionOrNull() is PlaylistChanged)
        assertTrue(calls.all { it.method == "GET" })
    }

    @Test fun leaveOnlyPrivateSharedMembership() = runBlocking {
        val api = session(own, other, """{"status":"ok"}""")
        assertTrue(runCatching { api.leavePlaylist(pin) }.exceptionOrNull() is PlaylistChanged)
        api.leavePlaylist(pin)
        assertEquals("DELETE", calls.last().method)
        assertEquals("/dn/api/v3/playlists/p/members/me", calls.last().url.encodedPath)
    }
}
