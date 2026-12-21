package app.otohari.core

import org.junit.Assert.*
import org.junit.Test

class EarlierDiscoverTest {
    @Test fun libraryReviewLeavesNativeEditsAndUnknownKeysUntilAccepted() {
        val raw = """{"modern":false,"hidden":["library-tracks"],"sections":[
            {"id":"library-playlists","title":"  My picks  ","preview":false},
            {"id":"library-albums","display":{"layout":"list","listColumns":4,"rows":5,"density":"compact"}},
            {"id":"library-artists","hidden":true},{"id":"library-artists"},{"id":"library-tracks"},
            {"id":"library-filter-custom"},{"id":"discover-genre_list"}]}"""
        val current = LibraryLayout.restore("future,albums").renamed(LibraryBlock.Albums, "My albums")
        val review = requireNotNull(EarlierLibrary.read(raw, current))
        assertEquals(3, review.skipped)
        val draft = review.layout
        assertEquals("playlists,albums,future", draft.order)
        assertEquals("My picks", draft.label(LibraryBlock.Playlists, AppLanguage.en))
        assertEquals("Albums", draft.label(LibraryBlock.Albums, AppLanguage.en))
        assertFalse(draft.displays.getValue(LibraryBlock.Playlists).preview)
        assertEquals(ShelfDisplay(false, listColumns = 4, rows = 5, density = ShelfDisplay.Density.Compact),
            draft.displays[LibraryBlock.Albums])
        assertEquals("My albums", current.titles[LibraryBlock.Albums])
        assertEquals(draft.titles, draft.move(LibraryBlock.Albums, -1).toggle(LibraryBlock.Genres).titles)
        assertNull(EarlierLibrary.read(raw.replace("library-", "bad-"), current))
        assertNull(EarlierLibrary.read(raw.replace("false", "0"), current))
        assertNull(EarlierLibrary.read(raw + "x", current))
        assertNull(EarlierLibrary.read(" ".repeat(65537) + raw, current))
    }

    @Test fun migrationPreservesVisibilityAndDisplay() {
        val raw = """
            {"modern":true,"hidden":["discover-genre_list"],"sections":[
            {"id":"discover-top_picks","title":"  Today's picks  ","preview":false,"display":{"layout":"list","listColumns":3,"rows":4,"density":"compact"}},
            {"id":"discover-weekly_set"},{"id":"discover-unexplored_genres"},{"id":"discover-sound_bench","title":"Listen"},
            {"id":"discover-fresh_releases","hidden":true},{"id":"discover-new_from_followed"},
            {"id":"discover-lastfm_weekly_artist_chart"},{"id":"discover-unknown"},{"id":"discover-radio_sections"}]}
        """
        val current = DiscoverLayout.restore("weekly_set,future")
        val review = checkNotNull(EarlierDiscover.read(raw, current))
        val draft = review.layout
        assertEquals("preview_week,sound_bench,radio_sections,future", draft.order)
        assertEquals(4, review.skipped)
        assertEquals("Today's picks", draft.rows(emptyList(), emptyList()).first().title)
        assertEquals("Listen", draft.titles[DiscoverBlock.ByEar])
        assertEquals(ShelfDisplay(false, 2, 3, 4, ShelfDisplay.Density.Compact, false), draft.displays[DiscoverBlock.WeekPreview])
    }

    @Test fun renamingKeepsFocusIdentityAndOrder() {
        val base = DiscoverLayout.restore("from_your_shelves")
        val album = Pick(Pin(Kind.Album, "id", "Album"), "Rediscover")
        fun row(layout: DiscoverLayout) = layout.rows(listOf(album), emptyList()).single()
        val draft = base.renamed(DiscoverBlock.Albums, "  My albums ")
        assertEquals("My albums", row(draft).title)
        assertEquals(row(base).id, row(draft).id)
        assertEquals(base, draft.renamed(DiscoverBlock.Albums, " "))
    }

    @Test fun legacyAndInvalid() {
        val raw = """{"modern":false,"hidden":[],"sections":[{"id":"discover-top_picks"},{"id":"discover-lastfm_weekly_album_chart"}]}"""
        assertEquals(listOf(DiscoverBlock.TopPicks, DiscoverBlock.WeeklyAlbums), EarlierDiscover.read(raw, DiscoverLayout())?.layout?.visible)
        for (invalid in listOf(raw + "x", raw.replace("false", "0"), raw.replace("discover-", "other-"),
            raw.replace("\"id\"", "\"hidden\":true,\"id\""), raw.replace("\"id\"", "\"hidden\":0,\"id\""),
            " ".repeat(65537) + raw)) assertNull(EarlierDiscover.read(invalid, DiscoverLayout()))
    }
}
