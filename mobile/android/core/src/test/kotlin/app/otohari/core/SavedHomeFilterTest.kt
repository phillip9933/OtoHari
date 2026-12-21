package app.otohari.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SavedHomeFilterTest {
    private val empty = HomeSetup(HomeArrangement(HomeLayout.restore()), emptyMap())
    private val store = """{"layouts":{"home":[{"id":"library-filter-ccc00001-a312-4fec-91c3-234560000000","display":{"rows":4,"density":"compact"}},
{"id":"library-playlists"},
{"id":"library-filter-ccc00002-a312-4fec-91c3-234560000000","preview":false},
{"id":"library-filter-ccc00003-a312-4fec-91c3-234560000000"},
{"id":"library-filter-ccc00004-a312-4fec-91c3-234560000000"},
{"id":"library-filter-ccc00005-a312-4fec-91c3-234560000000","hidden":true}],"library":[{"id":"library-filter-ccc00005-a312-4fec-91c3-234560000000"}]},"filters":[{"id":"library-filter-ccc00001-a312-4fec-91c3-234560000000","name":"Low stars","kind":"songs","query":"Band","favorites":true,"sort":"date_added","rating":3,"ratingMode":"at_most","formats":["FLAC","mp3","flac"],"formatMode":"without"},
{"id":"library-filter-ccc00002-a312-4fec-91c3-234560000000","name":"Guest artists","kind":"artists","artistScope":"contributors","sort":"album_count","favorites":true},
{"id":"library-filter-ccc00003-a312-4fec-91c3-234560000000","name":"On CD","kind":"albums","rating":4,"sort":"year","formats":["flac"]},
{"id":"library-filter-ccc00004-a312-4fec-91c3-234560000000","name":"All credits","kind":"artists"},
{"id":"library-filter-ccc00005-a312-4fec-91c3-234560000000","name":"Library only","kind":"songs"}]}"""
    private val one = """{"layouts":{"home":[{"id":"library-filter-ccc00001-a312-4fec-91c3-234560000000"}]},"filters":[{"id":"library-filter-ccc00001-a312-4fec-91c3-234560000000","name":"Low stars","kind":"songs","query":"Band","favorites":true,"sort":"date_added","rating":3,"ratingMode":"at_most","formats":["FLAC","mp3","flac"],"formatMode":"without"}]}"""

    @Test fun editAdjacentFiltersAndBuiltinWithoutMovingTheOtherBoard() {
        val first = FilteredSection(name = "First", home = SectionSlot(display = ShelfDisplay(false)))
        val second = FilteredSection(name = "Second", home = SectionSlot())
        val rows = listOf(first, second)
        val builtins = listOf("albums", "artists")
        assertEquals(listOf(first.key, second.key, "albums", "artists"), rows.sectionKeys(builtins, true))
        val swapped = rows.inBoardOrder(listOf(second.key, first.key, "albums", "artists"), true)
        val moved = swapped.inBoardOrder(listOf(second.key, "albums", first.key, "artists"), true)
        val restored = FilteredSection.decode(FilteredSection.encode(moved))
        assertEquals(listOf(second.key, "albums", first.key, "artists"), restored.sectionKeys(builtins, true))
        assertEquals(first.home?.display, restored.first().home?.display)
        assertEquals(rows.map { it.library }, restored.map { it.library })
        val removed = restored.inBoardOrder(listOf(second.key, first.key, "artists"), true)
        assertEquals(listOf(second.key, first.key, "artists"), removed.sectionKeys(listOf("artists"), true))
        val hidden = removed.inBoardOrder(listOf(first.key, "artists"), true)
        assertNull(hidden.last().home)
        assertEquals(listOf(first.key, second.key), hidden.sectionKeys(emptyList(), false))
    }

    @Test fun sharedFiltersRetainSeparateOrderAfterReload() {
        val extra = """{"id":"library-filter-ccc00003-a312-4fec-91c3-234560000000"},{"id":"library-filter-ccc00002-a312-4fec-91c3-234560000000"},"""
        val raw = store.replace("\"library\":[", "\"library\":[" + extra)
        val combined = requireNotNull(SavedHome.read(raw, empty)?.withLibrary)
        val rows = FilteredSection.decode(FilteredSection.encode(requireNotNull(combined.filters)))
        assertEquals(listOf("Low stars", "Guest artists", "On CD", "All credits"), rows.onBoard(true).map { it.name })
        assertEquals(listOf("On CD", "Guest artists", "Library only"), rows.onBoard(false).map { it.name })
        assertEquals(combined, SavedHome.read(raw, combined)?.withLibrary)
    }

    @Test fun libraryFiltersNeedOptInAndPreserveBothSlots() {
        val extra = """{"id":"library-artists"},{"id":"library-filter-ccc00001-a312-4fec-91c3-234560000000","preview":false},"""
        val raw = store.replace("\"library\":[", "\"library\":[" + extra)
        val blocks = listOf(LibraryBlock.Tracks, LibraryBlock.Artists)
        val preview = requireNotNull(SavedHome.read(raw, empty, blocks))
        assertTrue(preview.setup.filters!!.all { it.library == null })
        assertEquals(listOf("Low stars", "Library only"), preview.libraryNames)
        val combined = requireNotNull(preview.withLibrary)
        val entries = requireNotNull(combined.filters)
        assertEquals(5, entries.size)
        assertEquals(2, entries.first().library!!.after)
        assertFalse(entries.first().library!!.display!!.preview)
        assertEquals(0, entries.first().home!!.after)
        assertTrue(entries.first().home!!.display!!.preview)
        assertNull(entries.last().home)
        assertEquals(combined, SavedHome.read(raw, combined, blocks)?.withLibrary)
        val conflict = requireNotNull(SavedHome.read(raw, combined, blocks.reversed()))
        assertEquals(2, conflict.librarySkipped)
        assertNull(conflict.withLibrary)
        assertEquals(combined, conflict.setup)
        assertEquals(combined.code, preview.setup.code)
    }

    @Test fun invalidLibraryListCannotSilentlyDropFilters() {
        fun board(library: String) = """{"layouts":{"home":[{"id":"library-albums"}],"library":$library},"filters":[]}"""
        val limit = List(192) { """{"id":"library-artists"}""" }
        assertNotNull(SavedHome.read(board(limit.joinToString(",", "[", "]")), empty))
        assertNull(SavedHome.read(board((limit + limit.first()).joinToString(",", "[", "]")), empty))
        assertNull(SavedHome.read(board("{}"), empty))
    }

    @Test fun libraryOnlyBoardLeavesCurrentHomeUntouched() {
        val raw = one.replace("\"home\"", "\"library\"")
        val preview = requireNotNull(SavedHome.read(raw, empty))
        assertEquals(empty, preview.setup)
        assertEquals(empty.order, preview.withLibrary?.order)
        assertNull(preview.withLibrary!!.filters!!.single().home)
        assertNull(SavedHome.read(raw.replace("layouts", "unknown"), empty))
        assertNull(SavedHome.read(raw.replace("\"id\":", "\"hidden\":true,\"id\":"), empty))
        assertNull(SavedHome.read(raw.replace("\"query\":", "\"unsupported\":1,\"query\":"), empty))
    }

    @Test fun customHeadingHasAStableRouteAfterReordering() {
        val start = HomeLayout.restore(shelves = listOf(HomeShelf.Playlists, HomeShelf.Listens))
            .renamed(HomeShelf.Playlists, "  Road trips  ")
        val changed = start.toggleRecent().move(HomeShelf.Playlists, 1).move(HomeShelf.Playlists, -1)
        assertEquals("Road trips", QuickMusic.shortcuts(changed).first().title)
        assertEquals("Playlists", changed.renamed(HomeShelf.Playlists, "").title(HomeShelf.Playlists))
        assertNull(HomeLayout.cleanTitle("Bad\nheading"))
        assertEquals("a".repeat(63), HomeLayout.cleanTitle("a".repeat(63) + "🎶"))
    }

    @Test fun remoteBrowserPreservesFiltersFromTheShippingBoard() = runBlocking {
        val saved = requireNotNull(SavedHome.read(store, empty))
        val next = saved.setup
        val filters = requireNotNull(next.filters)
        assertEquals(4, saved.filterCount)
        assertEquals(0, saved.skipped)
        assertEquals(filters, FilteredSection.decode(FilteredSection.encode(filters)))
        assertTrue(filters.all { it.library == null })
        assertEquals(listOf(0, 1, 1, 1), filters.map { it.home!!.after })
        assertEquals("list/2/1/4/compact/show", filters.first().home!!.display!!.encode())
        assertFalse(filters[1].home!!.display!!.preview)
        assertTrue(filters[2].home!!.display!!.grid)
        val titles = listOf("Low stars", "Playlists", "Guest artists", "On CD", "All credits")
        assertEquals(titles.joinToString(" · "), next.summary)
        val layout = next.order.applyTo(HomeLayout.restore())
        val choices = QuickMusic.shortcuts(layout, filters).take(5)
        assertEquals(titles, choices.map { it.title })
        val calls = mutableListOf<okhttp3.HttpUrl>()
        val api = DroppedNeedle("https://example.test/dn", "client", { call, _ ->
            calls.add(call.url)
            Reply(200, """{"items":[]}""".toByteArray())
        }, { 0 }, {}).Session("test", "TV")
        for (i in listOf(0, 2, 3, 4)) choices[i].folder!!.load(api, layout)
        assertEquals(4, calls.size)
        fun checkQuery(index: Int, vararg expected: Pair<String, String>) {
            for ((key, value) in expected) assertEquals(key, value, calls[index].queryParameter(key))
        }
        checkQuery(0, "q" to "Band", "favorites" to "true", "rating" to "3", "rating_mode" to "at_most",
            "formats" to "flac,mp3", "format_mode" to "without", "sort" to "date_added", "order" to "desc")
        checkQuery(1, "scope" to "contributors", "favorites" to "true", "sort" to "album_count", "order" to "desc")
        checkQuery(2, "rating" to "4", "rating_mode" to "at_least", "formats" to "flac", "format_mode" to "with",
            "sort" to "year", "order" to "desc")
        checkQuery(3, "scope" to "all", "sort" to "name", "order" to "asc")
    }

    @Test fun mergesOnlyCompatibleRowsAndKeepsFiltersOutOfCodes() {
        val imported = requireNotNull(SavedHome.read(one, empty)).setup
        val item = imported.filters!!.single()
        val existing = item.copy(library = SectionSlot(3), home = null)
        val start = empty.copy(filters = listOf(existing))
        val merged = requireNotNull(SavedHome.read(one, start)).setup
        assertEquals(listOf(item.copy(library = existing.library)), merged.filters)
        assertEquals(merged, SavedHome.read(one, merged)?.setup)
        assertEquals(merged.copy(filters = emptyList()).code, merged.code)
        assertEquals(start.filters, start.preview(merged.code)?.filters)
        assertEquals(merged.filters, merged.preview("AAWB-XY3")?.filters)
        for (conflict in listOf(existing.copy(query = "Changed"), existing.copy(home = SectionSlot(6)))) {
            assertNull(SavedHome.read(one, empty.copy(filters = listOf(conflict))))
            val other = requireNotNull(SavedHome.read(store, empty.copy(filters = listOf(conflict))))
            assertEquals(1, other.skipped)
            assertEquals(conflict, other.setup.filters!!.first())
        }
        assertNull(SavedHome.read(one, empty.copy(filters = null)))
        assertNull(SavedHome.read(one, empty.copy(filters = List(64) { FilteredSection(name = "Local") })))
    }

    @Test fun invalidOrAmbiguousRulesCannotBroadenResults() {
        val row = one.substringAfter("\"filters\":[").dropLast(2)
        for (bad in listOf(one.replace("at_most", "future"), one.replace("date_added", "unknown"),
            one.replace("true", "1"), one.replace("FLAC", "flac,aac"), one.replace("3,", "6,"),
            one.replace("\"rating\":", "\"extra\":true,\"rating\":"), one.replace(row, row + "," + row))) {
            assertNull(bad, SavedHome.read(bad, empty))
        }
    }
}
