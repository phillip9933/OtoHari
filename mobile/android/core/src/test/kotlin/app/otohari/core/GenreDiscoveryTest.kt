package app.otohari.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class GenreDiscoveryTest {
    @Test fun discoverShowsFourServerChoicesAndSearchesTheWholeDirectory() {
        fun genre(name: String) = Pick(Pin(Kind.Genre, name, name), "Genres")
        val rows = listOf(Pick(Pin(Kind.Artist, "a", "Artist"), "Artists")) +
            listOf("Rock", "rock", "../bad", "Acid Jazz", "Soul", "Folk", "Café", "Jazz").map(::genre) +
            (1..500).map { genre("Genre $it") } + genre("Nu Jazz")
        assertEquals(listOf("Rock", "Acid Jazz", "Soul", "Folk"), GenreDirectory.preview(rows))
        val directory = GenreDirectory(rows)
        assertEquals(507, directory.search("").names.size)
        assertEquals("Acid Jazz", directory.search("  ").names.first())
        assertEquals(listOf("Jazz", "Acid Jazz", "Nu Jazz"), directory.search(" jaZZ ").names)
        assertEquals("Jazz", directory.search(" jaZZ ").exact)
        assertNull(directory.search("jaz").exact)
        assertEquals("Café", directory.search("cafe").exact)
        assertTrue(directory.search("Ambient").names.isEmpty())
        assertEquals("Ambient", genreGuide(" Ambient ")?.genre?.id)
    }

    @Test fun genreSearchOffersOnlySafeUnmatchedOnlineTerms() {
        val source = BrowseSource(Destination.Genres, query = "  R&B / Soul  ")
        val related = Pick(Pin(Kind.Genre, "R&B / Soul mix", "R&B / Soul mix"), "Genres")
        val exact = Pick(Pin(Kind.Genre, "r&b / SOUL", "r&b / SOUL"), "Genres")
        val target = requireNotNull(source.genreSearchGuide(listOf(related), libraryOnly = false, offline = false))
        assertEquals("R&B / Soul", target.genre?.id)
        assertEquals("Browse “R&B / Soul” as a genre", AppLanguage.en[InterfaceLabel.GenreSearchAction].replace("{term}", target.title))
        assertNull(source.genreSearchGuide(listOf(related, exact), false, false))
        assertNull(source.genreSearchGuide(emptyList(), true, false))
        assertNull(source.genreSearchGuide(emptyList(), false, true))
        assertNull(source.copy(destination = Destination.Playlists).genreSearchGuide(emptyList(), false, false))
        assertNull(source.copy(detail = exact.pin).genreSearchGuide(emptyList(), false, false))
        for (term in listOf("  ", "../bad", "https://music.example/test", "猫".repeat(67))) {
            assertNull(source.copy(query = term).genreSearchGuide(emptyList(), false, false))
        }
    }

    @Test fun localizedChartAndGenreLabelsKeepCustomNames() {
        for (section in ExploreSection.entries) assertEquals(section.title, section.label(AppLanguage.en))
        for (period in ChartPeriod.entries) assertEquals(period.title, period.label(AppLanguage.en))
        assertEquals("今月", ChartPeriod.Month.label(AppLanguage.ja))
        val original = DiscoverLayout()
        val custom = original.renamed(DiscoverBlock.Mixes, "Daily mixes")
        assertEquals("デイリーミックス", original.label(DiscoverBlock.Mixes, AppLanguage.ja))
        assertEquals("Daily mixes", custom.label(DiscoverBlock.Mixes, AppLanguage.ja))
        assertEquals(original.order, custom.order)
    }

    @Test fun libraryOnlyOnFirstPageAndPopularRowsKeepOwnership() = runBlocking {
        val calls = mutableListOf<okhttp3.Request>()
        val session = DroppedNeedle("https://example.test/dn", "client", { call, _ ->
            calls.add(call)
            Reply(200, """{"genre":"R&B / Soul","genre_artwork":{"albums":[{"album_id":"L"},{"album_id":"L"},{"album_id":"https://invalid/unsafe"},{"album_id":"two"},{"album_id":"three"},{"album_id":"four"},{"album_id":"five"}]},"library":{"albums":[{"title":"Local","local_id":"L","in_library":true}],
                "artists":[{"name":"Band","in_library":true,"local_id":"A"}]},
                "popular":{"albums":[{"title":"New","artist_name":"Singer","in_library":false,"local_id":"bad","release_date":"1998"}],
                "artists":[{"name":"Popular artist","musicbrainz_id":"11111111-1111-4111-8111-111111111111"}],
                "has_more_albums":false,"has_more_artists":${calls.size == 1}}}""".toByteArray())
        }, { 0L }, {}).Session("token", "TV")
        val pin = genreGuide(" R&B / Soul ")!!.genre!!
        val first = session.genrePage(pin)
        assertEquals(listOf("album:L", "album:two", "album:three", "album:four"), first.genreCovers)
        assertEquals(listOf("Local", "Band", "New", "Popular artist"), first.items.map { it.title })
        assertEquals("In your library", first.heading(0))
        assertEquals("Popular", first.heading(2))
        assertEquals("ライブラリ内", first.heading(0, AppLanguage.ja))
        assertEquals("人気", first.heading(2, AppLanguage.ja))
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
