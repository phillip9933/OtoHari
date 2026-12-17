package app.otohari.core

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class OwnedReleasesTest {
    private val id = "12345678-1234-1234-1234-123456789abc"
    private val artist = Pin(Kind.Artist, "art", "Artist", seed = RadioSeed(id, null, null, null))
    private val source = BrowseSource(Destination.Artists, artist, artistSection = ArtistSection.Albums, release = LibraryRelease.EPs)
    private val metadata = """{"complete":true,"items":[{"id":"$id","primary_type":"EP","secondary_types":[]}]}"""
    private val row = """{"id":"l","title":"Record","artist_name":"Artist","release_group_mbid":"${id.uppercase()}"}"""
    private val first = """{"items":[{"id":"u","title":"Missing","artist_name":"Artist"}],"next":"a"}"""
    private val calls = mutableListOf<okhttp3.Request>()
    private fun client(vararg data: String) = DroppedNeedle("https://example.test/dn", "client", { call, _ ->
        val json = data[calls.size]
        calls.add(call)
        Reply(200, json.toByteArray())
    }, { 0L }, {}).Session("token", "TV")

    @Test fun detailCursorUsesOriginalArtistSearchAndScope() = runBlocking {
        val api = client("""{"items":[{"id":"one","name":"A"}],"next":"n+1"}""",
                         """{"items":[{"id":"two","name":"A2"}]}""")
        val search = BrowseSource(Destination.Artists, query = "R+B", artistScope = ArtistScope.Contributors)
        val page = search.load(api, HomeLayout.restore())
        val pins = page.picks.map { it.pin }
        val run = DetailSequence.start(pins.single(), pins, search, page.picks, page.next)!!
        val ticket = run.request!!
        val more = search.load(api, HomeLayout.restore(), ticket.cursor, page.owned)
        val extended = run.extending(ticket, more)!!
        assertEquals("two", extended.run.next!!.id)
        assertNull(extended.run.request)
        assertEquals("contributors", calls.last().url.queryParameter("scope"))
        assertEquals("R+B", calls.last().url.queryParameter("q"))
        assertEquals("n+1", calls.last().url.queryParameter("after"))
    }

    @Test fun skipsSparsePagesAndKeepsClassificationForLoadMore() = runBlocking {
        val api = client(metadata, first, """{"items":[$row,$row],"next":"b"}""", """{"items":[$row]}""")
        val page = source.load(api, HomeLayout.restore())
        assertEquals("l", page.picks.single().pin.id)
        assertFalse(page.owned!!.partial)
        assertEquals("/dn/api/v3/artists/$id/owned-releases", calls.first().url.encodedPath)
        assertEquals("a", calls.last().url.queryParameter("after"))
        val more = source.load(api, HomeLayout.restore(), page.next, page.owned)
        assertEquals("b", calls.last().url.queryParameter("after"))
        assertEquals(4, calls.size)
        assertNull(page.append(more).next)
        assertEquals(1, page.append(more).picks.size)
    }

    @Test fun compilationPrecedenceAndFallbacks() {
        fun classify(primary: String, tag: String = "", local: Boolean = false): LibraryRelease {
            val doc = JSONObject("""{"items":[{"id":"$id","primary_type":"$primary","secondary_types":["$tag"]}]}""")
            return OwnedReleases("art", doc).type(JSONObject(row).put("is_compilation", local))
        }
        assertEquals(LibraryRelease.Compilations, classify("EP", "Live", true))
        assertEquals(LibraryRelease.Compilations, classify("Album", "Compilation"))
        assertEquals(LibraryRelease.Other, classify("Album", "Remix"))
        assertEquals(LibraryRelease.Other, classify("Broadcast"))
        assertEquals(LibraryRelease.Albums, classify("Album"))
        assertEquals(LibraryRelease.Singles, classify("Single"))
        assertEquals(LibraryRelease.Unknown, classify(""))
    }

    @Test fun missingTypesKeepLocalAlbumsAndCursorLoopsFail() = runBlocking {
        val api = client("{}", """{"items":[$row]}""", metadata, first, first)
        val page = source.copy(release = LibraryRelease.Unknown).load(api, HomeLayout.restore())
        assertTrue(page.owned!!.partial)
        assertEquals("l", page.picks.single().pin.id)
        assertTrue(runCatching { source.load(api, HomeLayout.restore()) }.exceptionOrNull() is IllegalArgumentException)
    }
}
