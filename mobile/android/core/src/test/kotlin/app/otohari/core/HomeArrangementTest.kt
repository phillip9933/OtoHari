package app.otohari.core

import org.junit.Assert.*
import org.junit.Test

class HomeArrangementTest {
    @Test fun editorOffersEverySectionOnce() {
        val choices = ShelfCategory.entries.flatMap { it.shelves }
        assertEquals(HomeShelf.entries.size, choices.size)
        assertEquals(HomeShelf.entries.toSet(), choices.toSet())
        for (shelf in choices) {
            val layout = HomeLayout.restore(recent = false).toggle(shelf)
            assertEquals(layout.shelves, HomeArrangement.decode(HomeArrangement(layout).code)?.shelves)
        }
    }

    @Test fun homeShortcutsStayOrderedWithoutFetchingContent() = kotlinx.coroutines.runBlocking {
        val session = DroppedNeedle("https://music.example/dn", "otohari-tv", { _, _ ->
            error("unexpected request")
        }, { 0 }, {}).Session("test", "TV")
        val rows = listOf(HomeShelf.Requests, HomeShelf.ForPlaylist, HomeShelf.ByEar, HomeShelf.Taste)
        val board = session.homeBoard(rows + rows)
        assertEquals(rows, board.visible)
        assertTrue(board.unavailable.isEmpty())
        assertEquals(listOf(DiscoverBlock.Requests, DiscoverBlock.Playlist, DiscoverBlock.ByEar, DiscoverBlock.Taste),
            board.visible.map { it.shortcut })
    }

    @Test fun sameCodesAsApple() {
        assertEquals(HomeShelf.entries.toSet(), HomeArrangement.slots.toSet())
        val all = HomeArrangement(HomeLayout.restore(shelves = HomeArrangement.slots))
        assertEquals(HomeArrangement.slots.take(23), HomeArrangement.decode("BABC-DEFG-HJKM-NPQR-STUV-WXYZ-B")?.shelves)
        assertEquals(HomeArrangement.slots.take(30), HomeArrangement.decode("DABC-DEFG-HJKM-NPQR-STUV-WXYZ-2345-678C")?.shelves)
        assertEquals(HomeArrangement.slots.take(35), HomeArrangement.decode("FABC-DEFG-HJKM-NPQR-STUV-WXYZ-2345-6789-A9B9-C9D9-EY")?.shelves)
        assertEquals(HomeArrangement.slots.take(48), HomeArrangement.decode("FABC-DEFG-HJKM-NPQR-STUV-WXYZ-2345-6789-A9B9-C9D9-E9F9-G9H9-J9K9-M9N9-P9Q9-R9S9-T9UZ")?.shelves)
        assertEquals(HomeArrangement.slots.take(52), HomeArrangement.decode("HABC-DEFG-HJKM-NPQR-STUV-WXYZ-2345-6789-A9B9-C9D9-E9F9-G9H9-J9K9-M9N9-P9Q9-R9S9-T9U9-V9W9-X9YM")?.shelves)
        assertEquals(HomeArrangement.slots.take(54), HomeArrangement.decode("KABC-DEFG-HJKM-NPQR-STUV-WXYZ-2345-6789-A9B9-C9D9-E9F9-G9H9-J9K9-M9N9-P9Q9-R9S9-T9U9-V9W9-X9Y9-Z929")?.shelves)
        assertEquals(HomeArrangement.slots.take(55), HomeArrangement.decode("KABC-DEFG-HJKM-NPQR-STUV-WXYZ-2345-6789-A9B9-C9D9-E9F9-G9H9-J9K9-M9N9-P9Q9-R9S9-T9U9-V9W9-X9Y9-Z929-3E")?.shelves)
        assertEquals(HomeArrangement.slots.take(56), HomeArrangement.decode("KABC-DEFG-HJKM-NPQR-STUV-WXYZ-2345-6789-A9B9-C9D9-E9F9-G9H9-J9K9-M9N9-P9Q9-R9S9-T9U9-V9W9-X9Y9-Z929-3949")?.shelves)
        assertEquals(HomeArrangement.slots.take(57), HomeArrangement.decode("KABC-DEFG-HJKM-NPQR-STUV-WXYZ-2345-6789-A9B9-C9D9-E9F9-G9H9-J9K9-M9N9-P9Q9-R9S9-T9U9-V9W9-X9Y9-Z929-3949-5N")?.shelves)
        assertEquals(HomeArrangement.slots.take(59), HomeArrangement.decode("KABC-DEFG-HJKM-NPQR-STUV-WXYZ-2345-6789-A9B9-C9D9-E9F9-G9H9-J9K9-M9N9-P9Q9-R9S9-T9U9-V9W9-X9Y9-Z929-3949-5969-7T")?.shelves)
        assertEquals(HomeArrangement.slots.take(60), HomeArrangement.decode("KABC-DEFG-HJKM-NPQR-STUV-WXYZ-2345-6789-A9B9-C9D9-E9F9-G9H9-J9K9-M9N9-P9Q9-R9S9-T9U9-V9W9-X9Y9-Z929-3949-5969-7989")?.shelves)
        assertEquals("KABC-DEFG-HJKM-NPQR-STUV-WXYZ-2345-6789-A9B9-C9D9-E9F9-G9H9-J9K9-M9N9-P9Q9-R9S9-T9U9-V9W9-X9Y9-Z929-3949-5969-7989-9P", all.code)
        assertTrue(all.code.length <= HomeArrangement.INPUT_LIMIT)
        assertNull(HomeArrangement.decode(all.code.replace("6789", "6889")))
        assertEquals(all, HomeArrangement.decode(all.code.lowercase().replace('-', ' ')))
        assertEquals(listOf("BQCM-PS", "AAWB-XY3", "BRDE-NJKK"), HomeArrangement.presets.map { it.second.code })
        assertEquals(listOf(HomeShelf.Highlights), HomeArrangement.decode("AZ6")?.shelves)
        assertEquals(HomeArrangement.slots.take(22), HomeArrangement.decode("BABC-DEFG-HJKM-NPQR-STUV-WXY3")?.shelves)
        assertEquals("AA", HomeArrangement(HomeLayout.restore(recent = false)).code)
    }

    @Test fun preservesLocalDataAndRejectsMistakes() {
        val pin = Pin(Kind.Mix, "private", "My mix")
        val home = HomeLayout.restore(listOf(pin), shelves = listOf(HomeShelf.Popular))
        val change = requireNotNull(HomeArrangement.decode("aawbxy3"))
        val result = change.applyTo(home)
        assertEquals(home.pins, result.pins)
        assertFalse(result.recent)
        assertEquals(HomeShelf.NeverPlayed, result.shelves.last())
        assertEquals(home.shelves, HomeArrangement(home).applyTo(result).shelves)
        for (raw in listOf("E95", "E9VT", "C9A9", "EA2", "E9B9-BY", "", "       ", "AAAB-XY3", "AABW-XY3", "AAAA", "A23", "CA", "ＡＡ", "-".repeat(70) + "AA"))
            assertNull(raw, HomeArrangement.decode(raw))
    }
}
