package app.otohari.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SearchHintTest {
    @Test fun historyKeepsCategoryAndArtistScopeAcrossReopen() {
        var saved = RecentSearches()
        repeat(15) { saved = saved.adding(SearchHint.create("Track $it", Destination.Tracks)!!) }
        saved = saved.adding(SearchHint.create("Café", Destination.Artists, ArtistScope.Contributors)!!)
            .adding(SearchHint.create("CAFE", Destination.Albums)!!)
            .adding(SearchHint.create("Cafe", Destination.Artists, ArtistScope.Albums)!!)
            .adding(SearchHint.create(" café ", Destination.Artists, ArtistScope.Contributors)!!)
        val list = RecentSearches.decode(saved.encode())
        assertEquals(12, list.rows.size)
        assertEquals("café", list.rows.first().term)
        assertEquals(3, list.matching("Cafe", Destination.All, ArtistScope.Albums).size)
        assertEquals(listOf("café"), list.matching("ca", Destination.Artists, ArtistScope.Contributors).map { it.term })
        assertEquals(LibraryBlock.Artists, list.rows.first().downloadCategory)
        assertEquals("Track 6", list.rows.last().term)
    }

    @Test fun ignoresLinksUnsupportedScopesAndCorruption() {
        for (value in listOf("x", "  ", "art\nist", "listen https://music.apple.com/us/song/1?share=private",
            "spotify:track:private", "OTOHARI1:secret", "x".repeat(257))) assertNull(SearchHint.create(value, Destination.All))
        val list = RecentSearches.decode("""[["https://private","all","all"],["Band","home","all"],["OK","albums","all"],{},[0]]""")
        assertEquals(listOf("OK"), list.rows.map { it.term })
        assertFalse(list.showHints(BrowseSource(Destination.All, query = "Same"), "Same"))
        assertFalse(list.showHints(BrowseSource(Destination.Downloads), "Band"))
        assertTrue(list.showHints(BrowseSource(Destination.All), ""))
        assertTrue(RecentSearches.decode("invalid").rows.isEmpty())
    }

    @Test fun suggestionsRespectScopeAndSkipRemoteHits() = runBlocking {
        val hits = """
        {"artists":[{"id":"a","kind":"artist","in_library":true,"title":"A + B"},
        {"id":"b","kind":"artist","in_library":true,"title":"a + b"},
        {"id":"c","kind":"artist","in_library":false,"title":"Outside"}],
        "albums":[{"id":"d","kind":"album","in_library":true,"title":"Record"}],
        "tracks":[{"id":"s","kind":"track","in_library":true,"title":"Song","track":{"album_id":"d"}}]}
        """
        var calls = 0
        val session = DroppedNeedle("https://music.example/dn", "client", { request, _ ->
            calls++
            assertEquals("/dn/api/v3/search", request.url.encodedPath)
            assertEquals("A +", request.url.queryParameter("q"))
            assertEquals("library", request.url.queryParameter("scope"))
            assertEquals("5", request.url.queryParameter("limit_tracks"))
            Reply(200, hits.toByteArray())
        }, { 0L }, {}).Session("token", "TV")
        val all = SearchHint.create("A +", Destination.All)!!
        assertEquals(listOf("A + B","Record","Song"), session.libraryHints(all).map { it.term })
        val artist = SearchHint.create("A +", Destination.Artists, ArtistScope.Contributors)!!
        assertEquals(listOf(ArtistScope.Contributors), session.libraryHints(artist).map { it.scope })
        assertTrue(session.libraryHints(SearchHint.create("Band", Destination.Playlists)!!).isEmpty())
        session.offlineOnly = true
        assertTrue(session.libraryHints(all).isEmpty())
        assertEquals(2, calls)
    }
}
