package app.otohari.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class GenreDiscoveryTest {
    @Test fun libraryOnlyOnFirstPageAndPopularRowsKeepOwnership() = runBlocking {
        val calls = mutableListOf<okhttp3.Request>()
        val session = DroppedNeedle("https://example.test/dn", "client", { call, _ ->
            calls.add(call)
            Reply(200, """{"genre":"R&B / Soul","library":{"albums":[{"title":"Local","local_id":"L","in_library":true}],
                "artists":[{"name":"Band","in_library":true,"local_id":"A"}]},
                "popular":{"albums":[{"title":"New","artist_name":"Singer","in_library":false,"local_id":"bad","release_date":"1998"}],
                "artists":[{"name":"Popular artist","musicbrainz_id":"11111111-1111-4111-8111-111111111111"}],
                "has_more_albums":false,"has_more_artists":${calls.size == 1}}}""".toByteArray())
        }, { 0L }, {}).Session("token", "TV")
        val pin = genreGuide(" R&B / Soul ")!!.genre!!
        val first = session.genrePage(pin)
        assertEquals(listOf("Local", "Band", "New", "Popular artist"), first.items.map { it.title })
        assertEquals("In your library", first.heading(0))
        assertEquals("Popular", first.heading(2))
        assertNull(first.heading(1))
        assertEquals("L", first.items[0].album?.albumID)
        assertEquals("A", first.items[1].local?.id)
        assertFalse(first.items[2].album!!.owned)
        assertNull(first.items[2].album?.albumID)
        assertEquals("1998", first.items[2].note)
        assertNotNull(first.items[3].artist)
        assertEquals(24, first.next)
        val more = session.genrePage(pin, first.next!!)
        assertEquals(2, more.items.size)
        assertEquals("Popular", more.heading(0))
        assertNull(more.next)
        val url = calls.last().url
        assertEquals(listOf("dn", "api", "v3", "home", "genre", "R&B / Soul"), url.pathSegments)
        assertEquals("24", url.queryParameter("artist_offset"))
        assertEquals("24", url.queryParameter("album_offset"))
        assertEquals("24", url.queryParameter("limit"))
    }

    @Test fun rejectInvalidGenreAndWrongResponse() = runBlocking {
        for (input in listOf("", "  ", ".", "..", "../test", "a/../b", "夜".repeat(67))) assertNull(genreGuide(input))
        var count = 0
        val session = DroppedNeedle("https://example.test/dn", "client", { _, _ ->
            count++
            Reply(200, """{"genre":"wrong"}""".toByteArray())
        }, { 0L }, {}).Session("token", "TV")
        val pin = genreGuide("Jazz")!!.genre!!
        for (offset in listOf(-1, Int.MAX_VALUE, 0)) assertTrue(runCatching { session.genrePage(pin, offset) }.isFailure)
        assertEquals(1, count)
    }
}
