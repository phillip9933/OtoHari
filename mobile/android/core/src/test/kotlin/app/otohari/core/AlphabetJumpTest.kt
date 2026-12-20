package app.otohari.core

import org.junit.Assert.*
import org.junit.Test

class AlphabetJumpTest {
    @Test fun indexFollowsSortAndGroupsAccentsBeforeScrolling() {
        val artist = LibrarySort(LibraryField.ArtistName)
        assertFalse(AlphabetJump.enabled(artist, 30))
        assertTrue(AlphabetJump.enabled(artist.reversed, 31))
        assertFalse(AlphabetJump.enabled(LibrarySort(LibraryField.Plays), 50))
        assertEquals('E', AlphabetJump.initial("  Élodie"))
        assertEquals('#', AlphabetJump.initial("東京"))
        assertEquals('#', AlphabetJump.initial("123"))
        assertEquals('#', AlphabetJump.letters[AlphabetJump.index(-1f)])
        assertEquals('Z', AlphabetJump.letters[AlphabetJump.index(1.5f)])
        assertEquals('A', AlphabetJump.letters[AlphabetJump.index(1.5f / 27)])
    }

    @Test fun scansOnlyAppendedRowsAndStopsOnRepeatedCursorOrStalledPage() {
        val search = AlphabetJump('Z')
        assertEquals(AlphabetJump.Step.More, search.advance(40, "a") { "A" })
        assertEquals(AlphabetJump.Step.Found(40), search.advance(41, null) { check(it == 40); "Zulu" })
        val absent = AlphabetJump('B')
        assertEquals(AlphabetJump.Step.More, absent.advance(40, "a") { "A" })
        assertEquals(AlphabetJump.Step.Stopped, absent.advance(41, "a") { "A" })
        assertEquals(AlphabetJump.Step.Stopped, AlphabetJump('A').advance(0, "b") { error("empty") })
        assertEquals(AlphabetJump.Step.Missing, AlphabetJump('A').advance(1, null) { "Zulu" })
    }
}
