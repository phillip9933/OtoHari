package app.otohari.core

import org.junit.Assert.*
import org.junit.Test

class DetailSequenceTest {
    @Test fun playerPanesAreAdjacentAndHorizontalOrShortDragsDoNothing() {
        assertEquals(PlayerPane.Playing, PlayerPane.Mini.swipe(1f, -56f))
        assertEquals(PlayerPane.Queue, PlayerPane.Playing.swipe(-40f, -65f))
        assertEquals(PlayerPane.Queue, PlayerPane.Playing.swipe(0f, -90f))
        assertNull(PlayerPane.Playing.swipe(0f, -40f))
        assertEquals(PlayerPane.Playing, PlayerPane.Queue.swipe(-4f, 75f))
        assertEquals(PlayerPane.Mini, PlayerPane.Playing.swipe(0f, 57f))
        assertNull(PlayerPane.Mini.swipe(0f, 90f))
        assertNull(PlayerPane.Queue.swipe(0f, -90f))
        for (pane in PlayerPane.entries) {
            assertNull(pane.swipe(0f, 55f))
            assertNull(pane.swipe(100f, -60f))
            assertNull(pane.swipe(-65f, 70f))
            assertNull(pane.swipe(0f, Float.NaN))
        }
    }

    private val a = Pin(Kind.Album, "one", "Same title")
    private val b = Pin(Kind.Album, "two", "Same title")
    private val artist = Pin(Kind.Artist, "one", "Same title")

    @Test fun sourceOrderStaysFrozenWithinOneKindAndRemembersActualRows() {
        val pins = mutableListOf(b, artist, b, a, artist.copy(id = "two"))
        val order = DetailSequence.start(a, pins)!!
        val artists = DetailSequence.start(artist, pins)!!
        pins.clear()
        assertEquals(2, order.size)
        assertEquals(3, order.sourceIndex)
        assertEquals(b, order.previous)
        assertNull(order.next)
        assertNull(order.moved(1))
        assertNull(order.moved(-2))
        val previous = order.moved(-1)!!
        assertNull(previous.previous)
        assertEquals(0, previous.sourceIndex)
        assertEquals(a, previous.next)
        assertEquals(a, order.current)
        assertEquals(4, artists.moved(1)?.sourceIndex)
        assertEquals(Kind.Artist, artists.next?.kind)
    }

    @Test fun directLinksSingleCardsUnsupportedKindsAndHiddenRowsDoNotPage() {
        val song = Pin(Kind.Track, "song", "Song")
        assertNull(DetailSequence.start(a, emptyList()))
        assertNull(DetailSequence.start(a, listOf(a, a, artist)))
        assertNull(DetailSequence.start(a, listOf(b, b.copy(id = "three"))))
        assertNull(DetailSequence.start(song, listOf(song, song.copy(id = "two"))))
        assertNull(DetailSequence.start(a, listOf(a, b).take(ShelfDisplay(false, rows = 1).capacity)))
    }

    @Test fun extendWhileMovingKeepsCurrentAndUpdatesParentOrder() {
        val pins = List(40) { a.copy(id = it.toString()) }
        val picks = pins.map { Pick(it, "Albums") }
        val source = BrowseSource(Destination.Added)
        val run = DetailSequence.start(pins[36], pins, source, picks, "A")!!
        assertFalse(run.nearEnd)
        val moved = run.moved(1)!!
        assertTrue(moved.nearEnd)
        val ticket = moved.request!!
        val page = BrowsePage(picks = listOf(picks.last(), Pick(b, "Albums"), Pick(b, "Albums")), next = "B")
        val update = moved.moved(1)!!.extending(ticket, page)!!
        val parent = BrowsePage(picks = picks, next = "A").append(update.additions)
        assertEquals("B", parent.next)
        assertEquals(41, parent.picks.size)
        assertEquals(pins[38], update.run.current)
        val last = update.run.moved(1)!!.moved(1)!!
        assertEquals(40, last.sourceIndex)
        assertEquals(b, parent.picks[last.sourceIndex].pin)
        assertEquals(pins.last(), last.previous)
        assertNull(last.extending(ticket, page))
        val other = DetailSequence.start(pins[39], pins, source, picks, "A")!!
        assertNull(other.extending(ticket, page))
    }

    @Test fun sparsePageRequiresOptInAndCursorLoopStops() {
        val rows = listOf(Pick(a, "Albums"))
        val source = BrowseSource(Destination.Artists, artist, artistSection = ArtistSection.Albums, release = LibraryRelease.EPs)
        val first = DetailSequence.start(a, listOf(a), source, rows, "a")!!
        assertTrue(first.request!!.automatic)
        val sparse = first.extending(first.request!!, BrowsePage(next = "b"))!!.run
        assertFalse(sparse.request!!.automatic)
        val finished = sparse.extending(sparse.request!!, BrowsePage(picks = listOf(Pick(b, "Albums")), next = "a"))!!
        assertEquals(b, finished.run.next)
        assertNull(finished.run.request)
        assertNull(finished.additions.next)
    }

    @Test fun previewsAndDirectLinksNeverInheritParentCursors() {
        val rows = listOf(Pick(a, "Albums"), Pick(b, "Albums"))
        assertNull(DetailSequence.start(a, listOf(a), BrowseSource(Destination.Albums), rows, "after"))
        assertNull(DetailSequence.start(a, emptyList(), BrowseSource(Destination.Albums), rows, "after"))
        assertNull(DetailSequence.start(a, listOf(a,b), BrowseSource(Destination.Home), rows, "after")!!.request)
        assertNull(DetailSequence.start(a, listOf(b,a), BrowseSource(Destination.Albums), rows, "after")!!.request)
        assertNull(DetailSequence.start(a, listOf(a,b), BrowseSource(Destination.Albums, a), rows, "after")!!.request)
    }

    @Test fun largePagedResultReturnsToTheRightPageAndPosition() {
        val pins = List(120) { a.copy(id = it.toString()) }
        val order = DetailSequence.start(pins[39], pins)!!
        val after = (1..77).fold(order) { current, _ -> current.moved(1)!! }
        assertEquals(116, after.sourceIndex)
        assertEquals("116", after.current.id)
        assertEquals("115", after.previous?.id)
    }

    @Test fun aNewPlaybackOccurrenceOrMissingNeighborCancelsAPendingSkip() {
        val page = SwipePage("7", "track", false, true)
        assertTrue(page.accepts("7", 1))
        assertFalse(page.accepts("7", -1))
        assertFalse(page.accepts("7", 0))
        assertFalse(page.copy(id = "8").accepts("7", 1))
        assertFalse(page.copy(next = false).accepts("7", 1))
    }

    @Test fun horizontalIntentMatchesTouchThresholdsAndNeverHijacksVerticalScrolling() {
        assertEquals(1, SwipePage.swipe(-52f, 8f, 0f))
        assertEquals(-1, SwipePage.swipe(32f, 1f, 450f))
        assertEquals(0, SwipePage.swipe(31f, 0f, 1600f))
        assertEquals(0, SwipePage.swipe(-51f, 0f, -449f))
        assertEquals(0, SwipePage.swipe(-45f, 0f, 900f))
        assertEquals(0, SwipePage.swipe(92f, -99f, 1200f))
        assertEquals(0, SwipePage.swipe(Float.NaN, 0f, 1200f))
    }
}
