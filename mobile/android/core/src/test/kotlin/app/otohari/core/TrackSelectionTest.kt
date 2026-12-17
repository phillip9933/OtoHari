package app.otohari.core

import org.junit.Assert.*
import org.junit.Test

class TrackSelectionTest {
    @Test fun frozenLoadedOrderPreservesRepeatedOccurrences() {
        val album = mutableListOf("a", "b", "a", "c").map { Track(it, it, "", "", "") }.toMutableList()
        val selection = TrackSelection(album, 2)
        album.clear()
        val changed = selection.toggle(0).toggle(3).toggle(2).toggle(1).toggle(-1).toggle(4)
        assertEquals(listOf("a", "b", "c"), changed.selected().map { it.id })
        assertEquals(listOf("a", "a"), selection.toggle(0).selected().map { it.id })
        assertEquals(2, selection.first)
        assertEquals(1, selection.count)
        assertEquals(4, changed.all().count)
        assertTrue(changed.clear().selected().isEmpty())
        assertEquals(0, TrackSelection(emptyList(), 0).count)
    }
}
