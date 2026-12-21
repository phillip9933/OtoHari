package app.otohari.core

import org.junit.Assert.*
import org.junit.Test

class HomeSetupTest {
    private val local = ShelfDisplay(true, columns = 4)
    private val initial = HomeSetup(HomeArrangement(HomeLayout.restore()),
        mapOf(ShelfDisplay.PINS to local, HomeShelf.Artists.key to local, ShelfDisplay.RECENT to local))

    @Test fun appleCodesKeepHiddenStylesAndPreserveLocalContent() {
        val code = "H9C9-D9VU.BAN3-QBAA-AW"
        val next = requireNotNull(initial.preview(code.lowercase()))
        assertEquals(code, next.code)
        assertEquals(listOf(HomeShelf.PopularMonth, HomeShelf.TrendingMonth, HomeShelf.ByEar), next.order.shelves)
        assertEquals(ShelfDisplay.decode("grid/6/6/6/spacious/show/all_time"), next.displays["popular_month"])
        assertEquals(ShelfDisplay.decode("list/1/1/1/compact/hide/this_week"), next.displays["trending_month"])
        assertEquals(local, next.displays[HomeShelf.Artists.key])
        assertNull(next.displays[ShelfDisplay.PINS])
        assertNull(next.displays[ShelfDisplay.RECENT])
        assertEquals(initial.displays, initial.preview(next.order.code)?.displays)
        val pin = Pin(Kind.Mix, "local", "Private")
        assertEquals(listOf(pin), next.order.applyTo(HomeLayout.restore(listOf(pin))).pins)
        for (bad in listOf(code.dropLast(1), code + "X", code.replace('Q','M'), code.replace('.','/'),
            "AA." + code.substringAfter('.'), "AA..", "ＡＡ", "x".repeat(385))) assertNull(bad, initial.preview(bad))
    }

    @Test fun transferCoversEveryDisplayAndLongestLayout() {
        for (n in 0 until 10368) assertEquals(n, HomeSetup.pack(requireNotNull(HomeSetup.unpack(n))))
        assertNull(HomeSetup.unpack(10368))
        val all = HomeSetup(HomeArrangement(HomeLayout.restore(shelves = HomeArrangement.slots)),
            ShelfDisplay.keys.associateWith { local })
        assertTrue(all.code.length <= HomeSetup.LIMIT)
        assertEquals(all.code, initial.preview(all.code)?.code)
    }

    @Test fun explicitEmptyHomeRestoresPinsOnlyAndKeepsTheMixRecipe() {
        val id = "ab000000-0000-0000-0000-000000000001"
        val raw = """{"pins":[{"kind":"mix","id":"$id","title":"Road"}],
            "mixes":[{"id":"$id","title":"Road","mode":"artists",
            "seeds":[{"id":"$id","title":"Band","artist":"Band","artistMbid":"$id"}]}]}"""
        val before = HomeLayout.restore(shelves = listOf(HomeShelf.Added))
        val pinned = EarlierPins.review(raw, before).addingTo(before)
        val current = initial.copy(order = HomeArrangement(pinned), titles = mapOf(HomeShelf.Added to "New"))
        val board = """{"layouts":{"home":[]},"filters":[],"initialHidden":{"home":[]}}"""
        val setup = requireNotNull(SavedHome.read(board, current)).setup
        val next = setup.order.applyTo(pinned)
        assertEquals("Pins only", setup.summary)
        assertFalse(next.recent)
        assertTrue(next.shelves.isEmpty())
        assertEquals(id, next.mixes.single().id)
        assertEquals(next.mixes.single().pin, next.pins.single())
        assertEquals(current.displays, setup.displays)
        assertEquals(current.titles, setup.titles)
        assertNull(SavedHome.read("""{"layouts":{},"filters":[]}""", current))
        assertNull(SavedHome.read("""{"layouts":{"home":[{"id":"future"}]},"filters":[]}""", current))
    }

    @Test fun earlierHomeUsesTheSavedServerRegistryBeforeVisibilityAndDeduplication() {
        val raw = """{"modern":true,"layouts":{"home":[
            {"id":"discover-top_picks","title":"Old slot","preview":false},
            {"id":"discover-weekly_set","title":"Second slot"},
            {"id":"discover-fresh_releases"},{"id":"discover-lastfm_recent_scrobbles"},
            {"id":"library-albums"}]},"initialHidden":{"home":["discover-new_from_your_artists"]},"filters":[]}"""
        val home = requireNotNull(SavedHome.read(raw, initial))
        assertEquals(listOf(HomeShelf.Week, HomeShelf.LibraryAlbums), home.setup.order.shelves)
        assertEquals("Old slot", home.setup.titles[HomeShelf.Week])
        assertFalse(home.setup.displays.getValue(HomeShelf.Week.key).preview)
        assertEquals(1, home.skipped)
        val old = requireNotNull(SavedHome.read(raw.replace("true", "false"), initial))
        assertEquals(HomeShelf.TopPicks, old.setup.order.shelves.first())
        assertTrue(HomeShelf.Scrobbles in old.setup.order.shelves)
    }

    @Test fun earlierDefaultHeadingReplacesOnlyTheVisibleHeading() {
        val before = initial.copy(titles = mapOf(HomeShelf.Added to "New", HomeShelf.Listens to "History"))
        val raw = """{"modern":true,"layouts":{"home":[{"id":"library-recently-added","title":""},
            {"id":"library-recently-played","title":""},{"id":"discover-weekly_set","title":""}]},
            "initialHidden":{"home":["library-recently-played"]},"filters":[]}"""
        val draft = requireNotNull(SavedHome.read(raw, before)).setup
        assertEquals(listOf(HomeShelf.Added, HomeShelf.Week), draft.order.shelves)
        assertEquals(mapOf(HomeShelf.Listens to "History"), draft.titles)
        assertEquals("New", before.titles[HomeShelf.Added])
    }

    @Test fun savedHomeIsAnExplicitLocalPreview() {
        val source = """{"layouts":{"home":[{"id":"library-recently-played","title":"History","display":{"layout":"grid","columns":5,"listColumns":3,"rows":1,"density":"compact"}},
{"id":"library-albums","hidden":true},{"id":"library-recently-added"},{"id":"discover-weekly_set","preview":false},
{"id":"library-genres"},{"id":"discover-genre_list"},{"id":"discover-top_picks"},{"id":"library-recently-added"},
{"id":"discover-popular_albums"},{"id":"discover-from_your_shelves"},{"id":"filter-private"},{"id":"discover-sound_bench"}],
"library":[{"id":"library-artists"}]},"filters":[{"id":"filter-private","name":"Private"}],"initialHidden":{"home":["discover-top_picks"]}}"""
        val saved = requireNotNull(SavedHome.read(source, initial))
        assertEquals(1, saved.skipped)
        assertEquals(1, saved.customTitles)
        val next = saved.setup
        assertFalse(next.order.recent)
        assertEquals(listOf(HomeShelf.Listens, HomeShelf.Added, HomeShelf.Week, HomeShelf.LibraryGenres,
            HomeShelf.Genres, HomeShelf.PopularMonth, HomeShelf.Rediscover, HomeShelf.NeverPlayed, HomeShelf.ByEar),
            next.order.shelves)
        assertEquals("grid/5/3/1/compact/show", next.displays["recent_listens"]?.encode())
        assertEquals("grid/2/1/2/normal/hide", next.displays["weekly_set"]?.encode())
        assertEquals(local, next.displays[ShelfDisplay.PINS])
        assertEquals(local, next.displays[ShelfDisplay.RECENT])
        assertNull(next.displays[HomeShelf.ByEar.key])
        assertEquals("History", next.titles[HomeShelf.Listens])
        assertTrue(next.summary.startsWith("History · "))
        assertEquals(next.copy(titles = emptyMap()), initial.preview(next.code))
        assertEquals(next, next.preview(next.code))
        val legacy = SavedHome.read("""[{"id":"library-tracks","display":{"rows":99,"columns":0}}]""", initial)
        assertEquals("list/2/1/3/normal/show", legacy?.setup?.displays?.get("library_tracks")?.encode())
        for (bad in listOf("[]", """[{"id":"future"}]""", """[{"id":"library-albums","hidden":1}]""",
            """{"layouts":{"library":[]},"filters":[]}""", source + "{}", "[".repeat(600), " ".repeat(65536) + source))
            assertNull(SavedHome.read(bad, initial))
    }
}
