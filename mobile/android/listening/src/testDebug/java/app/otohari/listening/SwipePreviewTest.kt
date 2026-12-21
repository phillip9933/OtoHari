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
}
