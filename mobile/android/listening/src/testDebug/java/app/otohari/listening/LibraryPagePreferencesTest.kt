package app.otohari.listening

import app.otohari.core.Destination
import app.otohari.home.LibraryPageDisplay
import app.otohari.home.LibraryPagePreferences
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LibraryPagePreferencesTest {
    private val prefs get() = RuntimeEnvironment.getApplication().getSharedPreferences("page-test", 0)
    private fun load(owner: String? = "first") = LibraryPagePreferences(prefs, owner)

    @Test fun defaultPagesMatchPhoneAndGenresRemainListOnly() {
        val pages = load()
        assertEquals(LibraryPageDisplay(true, 2), pages[Destination.Playlists])
        assertEquals(LibraryPageDisplay(true, 3), pages[Destination.Artists])
        assertEquals(LibraryPageDisplay(true, 3), pages[Destination.Albums])
        assertEquals(LibraryPageDisplay(false, 2), pages[Destination.Tracks])
        assertEquals(LibraryPageDisplay(false, 1), pages[Destination.Genres])
        pages.toggle(Destination.Genres)
        pages.toggle(Destination.Home)
        assertTrue(prefs.all.isEmpty())
        pages.save(mapOf(Destination.Genres to LibraryPageDisplay(true, 6, true)))
        assertEquals(LibraryPageDisplay(false, 1, true), load()[Destination.Genres])
    }

    @Test fun draftDoesNotTouchLivePagesUntilSaveAndToolbarPreservesColumnChoice() {
        val pages = load()
        val draft = pages.settings + mapOf(
            Destination.Playlists to LibraryPageDisplay(true, 6, true),
            Destination.Artists to LibraryPageDisplay(false, 3)
        )
        assertTrue(prefs.all.isEmpty())
        assertEquals(2, pages[Destination.Playlists].width)
        pages.save(draft)
        assertEquals(6, load()[Destination.Playlists].width)
        assertEquals(1, load()[Destination.Artists].width)
        pages.toggle(Destination.Playlists)
        assertEquals(1, load()[Destination.Playlists].width)
        pages.toggle(Destination.Playlists)
        assertEquals(draft, load().settings)
        assertEquals(2, prefs.all.size)
    }

    @Test fun anonymousChoicesAreTransientAndOwnedChoicesAreIsolated() {
        load(null).toggle(Destination.Albums)
        assertTrue(prefs.all.isEmpty())
        load().toggle(Destination.Albums)
        assertEquals(1, load()[Destination.Albums].width)
        assertEquals(3, load("second")[Destination.Albums].width)
        assertEquals(3, load(null)[Destination.Albums].width)
    }

    @Test fun favoritesDisplayIsIndependentOfTracksAndListener() {
        val pages = load()
        assertEquals(LibraryPageDisplay(false, 2), pages.settings[Destination.Favorites])
        pages.toggle(Destination.Favorites)
        assertEquals(2, load()[Destination.Favorites].width)
        assertEquals(1, load()[Destination.Tracks].width)
        assertEquals(1, load("second")[Destination.Favorites].width)
    }

    @Test fun unreadablePageDoesNotBreakOtherPages() {
        prefs.edit().putString("first.library.page.Albums", "grid/100/1/2/normal/show").apply()
        val pages = load()
        assertEquals(3, pages[Destination.Albums].width)
        pages.toggle(Destination.Playlists)
        assertEquals(1, load()[Destination.Playlists].width)
        assertEquals("grid/100/1/2/normal/show", prefs.getString("first.library.page.Albums", null))
    }
}
