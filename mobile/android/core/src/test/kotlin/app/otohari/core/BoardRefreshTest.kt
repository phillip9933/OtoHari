package app.otohari.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class BoardRefreshTest {
    private val legacy = """{"pages":{"discover":[{"key":"top_picks","enabled":false}]}}"""
    private val modern = """{"pages":{"discover":[{"key":"top_picks","enabled":true},{"key":"weekly_set","enabled":false}]}}"""
    private val first = """{"items":[{"id":"1","title":"First","album_id":"a","artist_name":"Band","album_title":"A"}],"next":"part2"}"""
    private val empty = """{"items":[]}"""
    private val calls = mutableListOf<okhttp3.Request>()
    private fun session(vararg responses: Pair<Int, String>) = DroppedNeedle("https://example.org/dn", "otohari-tv", { request, _ ->
        calls.add(request)
        val (status, body) = responses[calls.size - 1]
        if (status == 401) throw SessionExpired()
        Reply(status, body.toByteArray())
    }, { 0L }, {}).Session("fixture", "TV")

    @Test fun onlyLiveLegacyRegistryTriggersBackgroundRebuild() = runBlocking {
        val api = session(200 to legacy, 202 to """{"status":"ok"}""", 200 to modern, 404 to "", 200 to "{}")
        assertTrue(api.requestDiscoverRefresh())
        repeat(3) { assertFalse(api.requestDiscoverRefresh()) }
        assertEquals(listOf("GET", "POST", "GET", "GET", "GET"), calls.map { it.method })
        assertEquals("/dn/api/v3/discover/refresh", calls[1].url.encodedPath)
        assertTrue(calls[1].body!!.isOneShot())
        assertEquals(0L, calls[1].body!!.contentLength())
        assertTrue(calls.all { it.header("Authorization") == "Bearer fixture" })
    }

    @Test fun offlineOrExpiredSessionCannotTriggerRebuild() = runBlocking {
        val api = session(401 to "")
        api.offlineOnly = true
        assertFalse(api.requestDiscoverRefresh())
        assertTrue(calls.isEmpty())
        api.offlineOnly = false
        try {
            api.requestDiscoverRefresh()
            fail("Expired session was ignored")
        } catch (_: SessionExpired) {}
        assertEquals("GET", calls.single().method)
    }

    @Test fun rebuildFailureIsNotAcceptedOrRetried() = runBlocking {
        val api = session(200 to legacy, 503 to "", 200 to legacy, 202 to """{"status":"failed"}""")
        repeat(2) {
            try {
                api.requestDiscoverRefresh()
                fail("Unconfirmed rebuild")
            } catch (_: java.io.IOException) {}
        }
        assertEquals(4, calls.size)
    }

    @Test fun failedRowKeepsSongsAndCursorWhileSuccessfulEmptyRowClears() = runBlocking {
        val api = session(200 to first, 200 to first, 503 to "", 200 to empty, 503 to "", 200 to empty)
        val shelves = listOf(HomeShelf.Favorites, HomeShelf.Rated)
        val old = api.homePicks(shelves)
        val result = api.homePicks(shelves)
        assertTrue(old.replacing(result).visible.isEmpty())
        val refreshed = old.replacing(result, keepUnavailable = true)
        assertEquals(listOf(HomeShelf.Favorites), refreshed.visible)
        assertEquals(listOf(HomeShelf.Favorites), refreshed.unavailable)
        assertEquals(listOf("1"), refreshed.songs(HomeShelf.Favorites).map { it.id })
        assertEquals("part2", refreshed.continuation(HomeShelf.Favorites)?.cursor)
        assertNull(refreshed.continuation(HomeShelf.Rated))
        val retry = refreshed.replacing(api.homePicks(refreshed.unavailable), keepUnavailable = true)
        assertEquals(listOf(HomeShelf.Favorites), retry.visible)
        val cleared = retry.replacing(api.homePicks(retry.unavailable), keepUnavailable = true)
        assertTrue(cleared.visible.isEmpty())
        assertTrue(cleared.unavailable.isEmpty())
        assertNull(cleared.continuation(HomeShelf.Favorites))
    }
}
