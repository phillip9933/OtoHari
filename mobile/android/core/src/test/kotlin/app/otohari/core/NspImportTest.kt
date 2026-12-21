package app.otohari.core

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NspImportTest {
    @Test fun importOnlyPreviewsAndRejectsLargeOrUnsupportedFiles() = runBlocking {
        val requests = mutableListOf<String>()
        val api = DroppedNeedle("https://example.org/music", "otohari", { request, _ ->
            requests += request.method + " " + request.url.encodedPath
            val text = if (requests.size == 1) """{"id":"user","role":"user","library_mode":"own","adds_need_approval":true}"""
                       else """{"direction":"wider","kept":1,"total":2,"artist_names":{"abc":"Example"},"notes":[{"source":"x","reason":"unknown_field","outcome":"dropped","effect":"wider"}],"draft":{"name":"Favorites","rule_group":{"match":"all","rules":[{"field":"favorite","value":true}]},"sort":"random","order":"asc","limit":25}}"""
            Reply(200, text.toByteArray())
        }, { 0 }, {}).Session("test", "Phone")
        assertTrue(runCatching { api.previewNsp("a.nsp") { "{}".byteInputStream() } }.isFailure)
        assertTrue(requests.isEmpty())
        api.refreshAccess()
        assertTrue(runCatching { api.previewNsp("a.nsp") { "x".repeat(65537).byteInputStream() } }.isFailure)
        assertTrue(runCatching { api.previewNsp("a.m3u") { "{}".byteInputStream() } }.isFailure)
        val result = requireNotNull(api.previewNsp("a.nsp") { "{}".byteInputStream() })
        assertEquals(2, requests.size)
        assertEquals("POST /music/api/v3/smart-playlists/import", requests.last())
        assertEquals(PlaylistOrder.Random, result.rules?.playlistOrder)
        assertEquals(25, result.rules?.limit)
        assertEquals("Example", result.artists["abc"])
        assertTrue(result.notes.single().contains("unknown field"))
        assertNull(NspImport(JSONObject("""{"draft":null,"artist_names":{},"direction":"mixed","kept":0,"total":1,"notes":[]}""")).rules)
        assertTrue(runCatching { NspImport(JSONObject("""{"direction":"wider","kept":1,"total":2,"artist_names":{"abc":"Example"},"notes":[{"source":"x","reason":"unknown_field","outcome":"dropped","effect":"wider"}],"draft":{"name":"Favorites","rule_group":{"match":"all","rules":[{"field":"favorite","value":true}]},"sort":"random","order":"asc","limit":25}}""".replace("favorite", "unrecognized"))) }.isFailure)
    }
}
