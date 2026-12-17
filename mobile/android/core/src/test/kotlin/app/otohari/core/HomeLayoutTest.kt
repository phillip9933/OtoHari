package app.otohari.core

import org.junit.Assert.*
import org.junit.Test

class HomeLayoutTest {
    private val track = Track("same", "Song", "Artist", "Record", "same")
    private val song = track.pin()
    private val album = requireNotNull(track.albumPin)
    private val mix = Pin(Kind.Mix, "slot", "Daily")

    @Test fun shelfOrderSurvivesPinChanges() {
        val rows = HomeShelf.decode("daily_mixes,future,radio_sections,daily_mixes")
        val layout = HomeLayout.restore(shelves = rows)
        assertEquals(listOf(HomeShelf.Mixes, HomeShelf.Stations), layout.shelves)
        val revised = layout.toggle(mix).toggleRecent().move(HomeShelf.Stations, -1)
        assertEquals(rows.reversed(), revised.shelves)
        assertSame(revised, revised.move(HomeShelf.Stations, -1))
        assertEquals(listOf(HomeShelf.Mixes), revised.toggle(HomeShelf.Stations).shelves)
        assertFalse(revised.recent)
        assertEquals(listOf(mix), revised.pins)
    }

    @Test fun refreshedPlaylistTitlesRespectEditsAndPinTypes() {
        val list = Pin(Kind.Playlist, "same", "Late trains", "Owner")
        val smart = Pin(Kind.Smart, "same", "Stars", "DN")
        val local = Pin(Kind.LocalSmart, "same", "On device")
        val before = HomeLayout.restore(listOf(list, smart, local, song))
        val rows = listOf(Pick(list.copy(title = "Night trains", detail = ""), "Playlists"),
            Pick(smart.copy(title = "Favorites"), "Smart"), Pick(local.copy(title = "Other"), "Local"))
        val updated = before.move(smart, -1).refreshPlaylistTitles(rows, before)
        assertEquals(listOf(smart.copy(title = "Favorites"), list.copy(title = "Night trains"), local, song), updated.pins)
        assertEquals(updated.pins, Pins.decode(Pins.encode(updated.pins)))
        val edited = before.reconcilePlaylist(list.copy(title = "My list"), false).toggle(smart)
        assertSame(edited, edited.refreshPlaylistTitles(rows, before))
        assertSame(before, before.refreshPlaylistTitles(listOf(rows.first(), rows.first(), Pick(smart.copy(title = " \n"), "Smart")), before))
        assertSame(before, before.refreshPlaylistTitles(emptyList(), before))
    }

    @Test fun stableIdentityAndOrdering() {
        val renamed = mix.copy(title = "Today")
        val layout = HomeLayout.restore(listOf(song, album, mix, renamed))
        assertTrue(renamed in layout)
        assertSame(layout, layout.move(song, -1))
        assertSame(layout, layout.move(mix, 1))
        val reordered = layout.move(renamed, -1).move(song, 1)
        assertEquals(listOf(mix, song, album), reordered.pins)
        assertEquals(listOf(song, album), reordered.toggleRecent().toggle(renamed).pins)
        assertTrue(layout.recent)
        assertFalse(reordered.toggleRecent().toggle(renamed).recent)
        assertEquals(listOf(song, album, mix), layout.pins)
    }

    @Test fun playbackPlanRequiresAPinnedStationOrSavedRecipe() {
        val station = Pin(Kind.Radio, "genre:Jazz", "Midnight radio")
        val id = "12345678-1234-4234-8234-123456789012"
        val recipe = LibraryMix("Trip", MixMode.Artists, listOf(MixSeed(id, "Band", "Band", id)))
        val layout = HomeLayout.restore(listOf(mix, station, song, album, recipe.pin))
        for (pin in listOf(song, album, mix, recipe.pin)) assertNull(layout.playbackPlan(pin))
        assertEquals(station, layout.playbackPlan(station)?.pin)
        assertNull(layout.toggle(station).playbackPlan(station))
        val saved = layout.saveMix(recipe)
        val plan = saved.playbackPlan(recipe.pin)
        assertEquals(recipe, plan?.mix)
        assertNotEquals(plan, saved.saveMix(recipe.copy(title = "Edited")).playbackPlan(recipe.pin))
        assertNull(saved.toggle(recipe.pin).playbackPlan(recipe.pin))
    }

    @Test fun existingPinsKeepTheirActions() {
        val layout = HomeLayout.restore(Pins.decode(Pins.encode(listOf(song, album, mix))), recent = false)
        assertEquals(track, layout.pins.first().directTrack)
        assertNull(album.directTrack)
        assertNull(mix.directTrack)
        assertFalse(layout.move(album, 1).recent)
        assertThrows(IllegalArgumentException::class.java) {
            Pins.decode("""[{"kind":"Future","id":"1","title":"New"}]""")
        }
    }

    @Test fun continuationFollowsTheSelection() {
        assertEquals(Continuation("a", false, true, null), BrowseSource(Destination.Home).continuation("a"))
        val detail = BrowseSource(Destination.Home, album)
        assertFalse(detail.isHome)
        assertEquals(Continuation("a", false, false, album), detail.continuation("a"))
        assertEquals(Continuation("a", true, false, null), BrowseSource(Destination.Favorites).continuation("a"))
        assertNull(detail.continuation(null))
    }
}
