package app.otohari.listening

import app.otohari.core.LibraryBlock
import org.junit.Assert.*
import org.junit.Test

class BoardStateTest {
    @Test fun downloadedSearchBackRestoresResultsButNewScopeResetsPosition() {
        val state = BoardState().apply { search("folk", LibraryBlock.Artists) }
        val results = state.scroll
        state.block = LibraryBlock.Artists
        state.selected = "Artist:one"
        state.focus = state.selected
        state.back()
        assertNull(state.block)
        assertNull(state.selected)
        assertEquals("folk", state.deviceQuery)
        assertEquals(LibraryBlock.Artists, state.category)
        assertEquals("Artist:one", state.focus)
        assertSame(results, state.scroll)
        state.search("folk", LibraryBlock.Albums)
        assertNull(state.focus)
        assertNotSame(results, state.scroll)
    }

    @Test fun ordinaryCategoryStillReturnsToTheListFirst() {
        val state = BoardState()
        state.block = LibraryBlock.Albums
        state.selected = "Album:one"
        state.back()
        assertNull(state.selected)
        assertEquals(LibraryBlock.Albums, state.block)
        state.back()
        assertNull(state.block)
    }
}
