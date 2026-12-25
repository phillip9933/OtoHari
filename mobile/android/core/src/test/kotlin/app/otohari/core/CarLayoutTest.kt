package app.otohari.core

import org.junit.Assert.*
import org.junit.Test

class CarLayoutTest {
    @Test fun defaultLayoutMatchesLegacyFourCarRoots() {
        val roots = QuickMusic.carRoots(4, downloads = true)
        assertEquals(listOf("Library", "Playlists", "Favorite songs", "Downloads"), roots.map { it.title })
        assertTrue(QuickMusic.carRoots(4, downloads = false).none { it.folder is QuickMusic.Files })
    }

    @Test fun roundTripAndSanitizationEnforceBoundsAndUniqueness() {
        val custom = CarLayout(
            tabs = listOf(CarTab.Queue, CarTab.Pinned, CarTab.Playlists, CarTab.Recent, CarTab.Discover, CarTab.Queue),
            gridBrowse = false,
            showArtwork = false,
            offlineOnly = true,
            actions = listOf(CarAction.Speed, CarAction.TrackRadio, CarAction.Speed),
        )
        val restored = CarLayout.restore(custom.encode())
        assertEquals(listOf(CarTab.Queue, CarTab.Pinned, CarTab.Playlists, CarTab.Recent), restored.normalizedTabs)
        assertEquals(listOf(CarAction.Speed, CarAction.TrackRadio), restored.normalizedActions)
        assertFalse(restored.gridBrowse)
        assertFalse(restored.showArtwork)
        assertTrue(restored.offlineOnly)
    }

    @Test fun tabEditingRespectsMinimumOneAndMaximumFour() {
        var layout = CarLayout(tabs = listOf(CarTab.Library))
        assertEquals(listOf(CarTab.Library), layout.toggleTab(CarTab.Library).normalizedTabs)
        layout = layout.toggleTab(CarTab.Playlists).toggleTab(CarTab.Queue).toggleTab(CarTab.Pinned)
        assertEquals(4, layout.normalizedTabs.size)
        // Cannot exceed 4 tabs.
        assertEquals(layout.normalizedTabs, layout.toggleTab(CarTab.Discover).normalizedTabs)
        // Reorder moves tab cleanly.
        layout = layout.moveTab(CarTab.Queue, -1)
        assertEquals(listOf(CarTab.Library, CarTab.Queue, CarTab.Playlists, CarTab.Pinned), layout.normalizedTabs)
    }

    @Test fun offlineCarModeShowsDownloadsAndOptionalQueueOnly() {
        val withQueue = CarLayout(tabs = listOf(CarTab.Library, CarTab.Queue, CarTab.Downloads), offlineOnly = true)
        assertEquals(listOf(CarTab.Downloads, CarTab.Queue), withQueue.effectiveTabs(4, downloads = true))
        val withoutQueue = CarLayout(tabs = listOf(CarTab.Library, CarTab.Playlists), offlineOnly = true)
        assertEquals(listOf(CarTab.Downloads), withoutQueue.effectiveTabs(4, downloads = true))
        assertTrue(withoutQueue.effectiveTabs(4, downloads = false).isEmpty())
    }

    @Test fun carSettingsTopicMatchesCarPlayAndAndroidAutoSearches() {
        val full = SettingsTopic.matching("android auto", downloads = true, online = true, cache = true, listener = true, history = true, speakerPicker = true)
        assertEquals(setOf(SettingsTopic.Car), full)
        val carplay = SettingsTopic.matching("carplay", downloads = true, online = true, cache = true, listener = true, history = true, speakerPicker = true)
        assertEquals(setOf(SettingsTopic.Car), carplay)
    }

    @Test fun defaultActionsIncludeFavoriteRateRadioAndRepeatAndRoundTripRate() {
        assertEquals(
            listOf(CarAction.Favorite, CarAction.Rate, CarAction.TrackRadio, CarAction.Repeat),
            CarLayout.defaultActions,
        )
        val restored = CarLayout.restore(CarLayout(actions = listOf(CarAction.Rate, CarAction.TrackRadio)).encode())
        assertEquals(listOf(CarAction.Rate, CarAction.TrackRadio), restored.normalizedActions)
    }
}
