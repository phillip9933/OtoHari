package app.otohari.core

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BoardDefaultsTest {
    @Test fun discoverUsesLiveLanguageAndPreservesListenerTitles() {
        val original = DiscoverLayout()
        assertEquals("À l’oreille", original.label(DiscoverBlock.ByEar, AppLanguage.fr))
        assertEquals("Cette semaine (aperçu)", original.label(DiscoverBlock.WeekPreview, AppLanguage.fr, editor = true))
        for (block in DiscoverBlock.entries.filterNot { it.section }) {
            assertEquals(block.title, original.label(block, AppLanguage.en))
            assertNotEquals(block.title, original.label(block, AppLanguage.ja))
            val renamed = original.renamed(block, "My title")
            assertEquals("My title", renamed.label(block, AppLanguage.ja, editor = true))
            assertEquals(original.order, renamed.order)
        }
    }

    private val modern = """{"pages":{"discover":[{"key":"weekly_set","enabled":true},{"key":"sound_bench","enabled":true},
        {"key":"daily_mixes","enabled":true},{"key":"radio_sections","enabled":true,"available":false},
        {"key":"genre_list","enabled":true,"turned_off":true},{"key":"top_picks","enabled":true}]}}"""
    private val older = """{"pages":{"home":[{"key":"recently_added","enabled":false}],"discover":[
        {"key":"top_picks","enabled":true},{"key":"fresh_releases","enabled":false},{"key":"new_from_followed","enabled":true}]}}"""

    @Test fun registryOnlySeedsNewProfilesAndRespectsWeeklyVisibility() {
        val first = requireNotNull(BoardDefaults.from(JSONObject(modern)))
        assertEquals(listOf(HomeShelf.Added, HomeShelf.Listens, HomeShelf.Week), first.home)
        assertEquals(listOf(DiscoverBlock.Later, DiscoverBlock.ByEar, DiscoverBlock.Taste, DiscoverBlock.Charts,
            DiscoverBlock.Year, DiscoverBlock.Requests, DiscoverBlock.Settings, DiscoverBlock.WeekPreview,
            DiscoverBlock.Mixes), first.discover.visible)
        assertEquals(first.encoded, BoardDefaults.decode(first.encoded)?.encoded)
        val disabled = requireNotNull(BoardDefaults.from(JSONObject(modern.replaceFirst("true", "false"))))
        assertEquals(listOf(HomeShelf.Added, HomeShelf.Listens), disabled.home)
        assertFalse(DiscoverBlock.Later in disabled.discover.visible)
        assertFalse(DiscoverBlock.TopPicks in disabled.discover.visible)
        assertNull(BoardDefaults.from(JSONObject(modern.replace("sound_bench", "weekly_set"))))
        assertNull(BoardDefaults.decode("1|recently_added,recently_added|charts"))
        assertNull(BoardDefaults.decode("2|recently_added|charts"))
        for (key in listOf("a", "a.shelves", "a.boardDefaults", "a.discover.order", "a.display." + ShelfDisplay.keys.first())) {
            assertFalse(BoardDefaults.newProfile("a") { it == key })
            assertTrue(BoardDefaults.newProfile("b") { it == key })
        }
    }

    @Test fun registryIsOptionalAndNeverUsedOffline() = runBlocking {
        val calls = mutableListOf<okhttp3.Request>()
        val session = DroppedNeedle("https://example.test/dn", "client", { call, _ ->
            calls.add(call)
            Reply(if (calls.size == 1) 404 else 200, older.toByteArray())
        }, { 0L }, {}).Session("token", "phone")
        session.offlineOnly = true
        assertNull(session.boardDefaults())
        assertTrue(calls.isEmpty())
        session.offlineOnly = false
        assertNull(session.boardDefaults())
        val legacy = requireNotNull(session.boardDefaults())
        assertEquals(listOf(HomeShelf.Listens, HomeShelf.TopPicks), legacy.home)
        assertEquals(listOf(DiscoverBlock.TopPicks, DiscoverBlock.NewFollowed), legacy.discover.sections)
        assertTrue(calls.all { it.method == "GET" && it.url.encodedPath == "/dn/api/v3/me/section-prefs" })
    }

    @Test fun deckNeedsBothLocalSelectionAndServerSupport() = runBlocking {
        val legacy = """{"sections":[],"discover_queue_enabled":true}"""
        val modern = """{"sections":[],"weekly_set_enabled":true,"discover_queue_enabled":true}"""
        val deck = """{"queue_id":"set","items":[
            {"title":"Missing","artist_name":"Band","in_library":true,"musicbrainz_id":"wrong"},
            {"title":"Mine","artist_name":"A","in_library":true,"musicbrainz_id":"11111111-1111-4111-8111-111111111111",
             "recommendation_reason":"Like your picks","local_id":"wrong","cover_url":"https://unrelated.example/file"},
            {"title":"Again","artist_name":"A","in_library":true,"musicbrainz_id":"11111111-1111-4111-8111-111111111111"},
            {"title":"New","artist_name":"B","in_library":false,"musicbrainz_id":"22222222-2222-4222-8222-222222222222"}]}"""
        val data = listOf(legacy, modern, legacy, deck, legacy, deck, legacy, "{}")
        val calls = mutableListOf<okhttp3.Request>()
        val session = DroppedNeedle("https://example.test/dn", "client", { call, _ ->
            calls.add(call)
            Reply(200, data[calls.lastIndex].toByteArray())
        }, { 0L }, {}).Session("token", "TV")
        val layout = HomeLayout.restore()
        val source = BrowseSource(Destination.Discover)
        assertTrue(source.load(session, layout).guides.isEmpty())
        assertTrue(source.load(session, layout, includeDeck = true).guides.single().notice.contains("This week"))
        assertEquals(2, calls.size)
        val chart = session.homeBoard(listOf(HomeShelf.Deck)).guides(HomeShelf.Deck).single()
        assertEquals(listOf("Mine", "New"), chart.items.map { it.title })
        assertEquals("Like your picks", chart.items.first().note)
        assertNull(chart.items.first().album?.albumID)
        assertTrue(DiscoverLayout.restore("suggestions").rows(emptyList(), listOf(chart)).isEmpty())
        val order = DiscoverLayout.restore("discover_queue")
        val route = QuickMusic.Discover.load(session, layout, discover = order).first().folder!!
        val playable = route.load(session, layout).single().folder!!.load(session, layout)
        assertEquals(listOf("Mine"), playable.map { it.title })
        assertTrue(source.load(session, layout, includeDeck = true).guides.single().notice.contains("retry"))
        assertEquals(3, calls.count { it.url.encodedPath == "/dn/api/v3/discover/queue" })
        assertTrue(calls.all { it.method == "GET" && it.url.host == "example.test" })
    }

    @Test fun legacyReleaseRowsShareOneRequestAndRespectSelectionOrder() = runBlocking {
        val document = """{"sections":[
        {"key":"fresh_releases","content":{"shape":"shelf","shelf":{"title":"New","items":[
        {"kind":"album","title":"One","in_library":true,"local_id":"owned","artist_name":"A"}]}}},
        {"key":"new_from_followed","content":{"shape":"shelf","shelf":{"title":"Followed","items":[
        {"kind":"album","title":"Two","in_library":false,"local_id":"stale","artist_name":"B","musicbrainz_id":"11111111-1111-4111-8111-111111111111"}]}}}]}"""
        var count = 0
        val session = DroppedNeedle("https://example.test/dn", "client", { _, _ ->
            count++
            Reply(200, document.toByteArray())
        }, { 0L }, {}).Session("token", "TV")
        val order = listOf(HomeShelf.NewFollowed, HomeShelf.Fresh)
        val board = session.homeBoard(order)
        assertEquals(1, count)
        assertEquals(order, board.visible)
        val guides = order.map { board.guides(it).single() }
        assertEquals(listOf("Two", "One"), guides.map { it.items.single().title })
        assertNull(guides.first().items.single().local)
        val layout = DiscoverLayout.restore("fresh_releases,new_from_followed,suggestions")
        assertEquals(listOf(DiscoverBlock.Fresh, DiscoverBlock.NewFollowed), layout.rows(emptyList(), guides).map { it.block })
    }
}
