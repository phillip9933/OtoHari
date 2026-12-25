package app.otohari.core

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ArtistLayoutTest {
    @Test fun defaultOrderExcludesStandalonePersonalWidgetsUntilEnabled() {
        val layout = ArtistPageLayout.default()
        assertEquals(
            listOf(
                ArtistWidget.InLibrary,
                ArtistWidget.TrackSpotlight,
                ArtistWidget.FullDiscography,
                ArtistWidget.Bio,
                ArtistWidget.SimilarArtists
            ),
            layout.widgets
        )
        assertEquals(layout.widgets, layout.visibleWidgets)
        assertTrue(layout.hidden.isEmpty())
        assertFalse(layout.isVisible(ArtistWidget.Favorites))
        assertFalse(layout.isVisible(ArtistWidget.Rated))
        assertEquals(ArtistWidget.entries.size, layout.allOrderedWidgets.size)
    }

    @Test fun jsonRoundTripPreservesOrderAndHiddenWidgets() {
        val custom = ArtistPageLayout.default()
            .toggle(ArtistWidget.Favorites)
            .moveUp(ArtistWidget.Favorites)
            .toggle(ArtistWidget.Bio)
            .moveDown(ArtistWidget.InLibrary)

        val decoded = ArtistPageLayout.decode(custom.encode())
        assertEquals(custom, decoded)
        assertTrue(decoded.isVisible(ArtistWidget.Favorites))
        assertFalse(decoded.isVisible(ArtistWidget.Bio))
    }

    @Test fun reorderAndToggleVisibilityAndReset() {
        val start = ArtistPageLayout.default()
        val movedUp = start.moveUp(ArtistWidget.FullDiscography)
        assertEquals(
            listOf(
                ArtistWidget.InLibrary,
                ArtistWidget.FullDiscography,
                ArtistWidget.TrackSpotlight,
                ArtistWidget.Bio,
                ArtistWidget.SimilarArtists
            ),
            movedUp.widgets
        )
        // Boundary moves are safe no-ops.
        assertEquals(movedUp, movedUp.moveUp(ArtistWidget.InLibrary))
        assertEquals(movedUp, movedUp.moveDown(ArtistWidget.SimilarArtists))

        val movedDown = movedUp.moveDown(ArtistWidget.InLibrary)
        assertEquals(ArtistWidget.FullDiscography, movedDown.widgets[0])
        assertEquals(ArtistWidget.InLibrary, movedDown.widgets[1])

        // Hiding keeps position; showing restores position.
        val hiddenBio = movedDown.toggle(ArtistWidget.Bio)
        assertFalse(hiddenBio.isVisible(ArtistWidget.Bio))
        assertEquals(ArtistWidget.Bio, hiddenBio.widgets[3])
        val restoredBio = hiddenBio.toggle(ArtistWidget.Bio)
        assertTrue(restoredBio.isVisible(ArtistWidget.Bio))
        assertEquals(movedDown.widgets, restoredBio.widgets)

        // Enabling standalone widget appends it cleanly.
        val withRated = restoredBio.toggle(ArtistWidget.Rated)
        assertTrue(withRated.isVisible(ArtistWidget.Rated))
        assertEquals(ArtistWidget.Rated, withRated.visibleWidgets.last())

        // Reset restores exact defaults.
        assertEquals(ArtistPageLayout.default(), withRated.reset())
    }

    @Test fun decodeResilientToUnknownKeysDuplicatesAndCorruptJson() {
        assertEquals(ArtistPageLayout.default(), ArtistPageLayout.decode(null))
        assertEquals(ArtistPageLayout.default(), ArtistPageLayout.decode(""))
        assertEquals(ArtistPageLayout.default(), ArtistPageLayout.decode("{broken-json"))

        val payload = JSONObject()
            .put("widgets", JSONArray(listOf("unknown_widget", "bio", "in_library", "bio", "another_future_key")))
            .put("hidden", JSONArray(listOf("bio", "missing_future_key", "rated")))
            .toString()

        val decoded = ArtistPageLayout.decode(payload)
        assertEquals(listOf(ArtistWidget.Bio, ArtistWidget.InLibrary), decoded.widgets)
        assertEquals(setOf(ArtistWidget.Bio), decoded.hidden)
        assertEquals(listOf(ArtistWidget.InLibrary), decoded.visibleWidgets)

        val onlyUnknown = JSONObject()
            .put("widgets", JSONArray(listOf("future_a", "future_b")))
            .toString()
        assertEquals(ArtistPageLayout.default(), ArtistPageLayout.decode(onlyUnknown))
    }
}
