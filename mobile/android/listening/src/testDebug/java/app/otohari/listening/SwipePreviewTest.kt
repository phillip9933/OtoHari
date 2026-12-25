package app.otohari.listening

import app.otohari.core.*
import org.junit.Assert.*
import org.junit.Test

class SwipePreviewTest {
    @Test fun returnsToTheLocalizedTabEvenWhenRequestsIsOpenOverIt() {
        for (language in AppLanguage.entries) {
            for (tab in PhoneTab.entries) {
                val route = tab.route ?: continue
                assertEquals(language[tab.label], route.previewTitle(false, language))
                assertEquals(language[InterfaceLabel.Requests], route.previewTitle(true, language))
            }
            for (block in LibraryBlock.entries) {
                val route = block.destination ?: continue
                assertEquals(language[block.heading], route.previewTitle(false, language))
            }
        }
    }

    @Test fun returningToLibraryIncludesOnlyItsOwnFiltersInDisplayOrder() {
        val layout = LibraryLayout().forPhone(null, false)
        val hidden = FilteredSection(name = "Home only", library = null, home = SectionSlot())
        val top = FilteredSection(name = "Saved")
        val second = FilteredSection(name = "Second", library = SectionSlot(after = 1))
        assertEquals(listOf("playlists", "artists", "albums", "tracks", "genres"), layout.previewKeys(listOf(hidden)))
        assertEquals(listOf(top.key, "playlists", second.key, "artists", "albums", "tracks", "genres"),
            layout.previewKeys(listOf(hidden, second, top)))
    }

    @Test fun sectionActionNavigatesInConfiguredDockOrder() {
        val tabs = listOf(PhoneTab.Discover, PhoneTab.Home, PhoneTab.Albums, PhoneTab.Library)
        val atStart = SectionAction(PhoneTab.Discover, tabs, offline = false, home = null) {}
        assertNull(atStart.target(-1))
        assertEquals(PhoneTab.Home, atStart.target(1))

        val middle = SectionAction(PhoneTab.Albums, tabs, offline = false, home = null) {}
        assertEquals(PhoneTab.Home, middle.target(-1))
        assertEquals(PhoneTab.Library, middle.target(1))

        val atEnd = SectionAction(PhoneTab.Library, tabs, offline = false, home = null) {}
        assertEquals(PhoneTab.Albums, atEnd.target(-1))
        assertNull(atEnd.target(1))
    }
}
