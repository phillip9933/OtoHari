package app.otohari.core

import org.junit.Assert.*
import org.junit.Test

class UpcomingOrderTest {
    @Test fun wholeQueueEditsFollowEveryOccurrenceAcrossThePlayingRow() {
        for (size in 1..7) {
            // Use distinct objects with identical metadata so lookup by song ID can't pass.
            val songs = List(size) { Track("repeat", "Song", "", "", "") }
            for (current in songs.indices) for (from in songs.indices) {
                val order = UpcomingOrder(size)
                val edit = UpcomingEdit.open(from, current, 8, songs, order, wholeQueue = true)!!
                assertEquals(1, edit.moves.first)
                assertEquals((from - 1).takeIf { it >= 0 }, edit.up)
                assertFalse(edit.matches(current, 9, songs, order))
                val cut = edit.change(null)!!
                assertEquals(size - 1, cut.queue.size)
                assertEquals(current == from, cut.replaceCurrent)
                val expected = if (current != from) current else if (current + 1 < size) current + 1 else current - 1
                assertSame(songs.getOrNull(expected), cut.index?.let { cut.queue[it] })
                for (to in songs.indices) {
                    if (to == from) { assertNull(edit.change(to)); continue }
                    val move = edit.change(to)!!
                    assertSame(songs[current], move.queue[move.index!!])
                    assertSame(songs[from], move.queue[to])
                    assertFalse(move.replaceCurrent)
                    if (from <= current || to <= current) assertNull(edit.change(to, prioritize = true))
                }
            }
        }
    }

    @Test fun fullQueueMovesConsumePicksOnlyWhenTheyPassTheActiveSong() {
        val songs = List(5) { Track("$it", "Song", "", "", "") }
        val order = UpcomingOrder(3).inserted(2, 2, true)
        fun edit(row: Int) = UpcomingEdit.open(row, 1, 7, songs, order, wholeQueue = true)!!
        val earlier = edit(2).change(0)!!
        assertFalse(earlier.order.picked(0))
        assertTrue(earlier.order.picked(3))
        val cut = edit(1).change(null)!!
        assertEquals(1, cut.index)
        assertFalse(cut.order.picked(1))
        assertTrue(cut.order.picked(2))
        assertNull(UpcomingEdit.open(3, 1, 7, songs, order)!!.change(0))
    }

    @Test fun headingsMarkOnlyBoundariesAfterThePlayingOccurrence() {
        val order = UpcomingOrder(4).inserted(1, 2, true).inserted(5, 1, true)
        val picks = UpcomingOrder.Group.Picks
        val original = UpcomingOrder.Group.Original
        assertEquals(listOf(null, picks, null, original, null, picks, original), (0..6).map { order.heading(it, 0) })
        assertEquals(picks, order.heading(2, 1))
        assertNull(order.heading(3, 2))
        assertNull(order.heading(1, 2))
        assertNull(order.heading(7, 0))
        assertNull(order.heading(1, -1))
    }

    @Test fun browserPickFollowsPlaybackButNeverReplacesOrDetaches() {
        val order = UpcomingOrder(4).inserted(2, 1, true)
        fun slot(placement: QueuePlacement, id: Long = 8, size: Int = 5, current: Int = 1, radio: Boolean = false) =
            order.pickPosition(8, id, size, current, radio, placement)
        assertEquals(2, slot(QueuePlacement.Next))
        assertEquals(3, slot(QueuePlacement.UpNext))
        assertEquals(5, slot(QueuePlacement.End))
        assertEquals(4, slot(QueuePlacement.Next, current = 3))
        assertNull(slot(QueuePlacement.Next, id = 9))
        assertNull(slot(QueuePlacement.End, radio = true))
        assertNull(slot(QueuePlacement.UpNext, size = 4))
        assertNull(slot(QueuePlacement.Next, current = -1))
    }

    @Test fun remoteMoveDraftBoundsAndNeighborsKeepThePlayingPrefix() {
        val range = MoveRange(5, 3, 20)
        assertEquals("4", range.step("", -1))
        assertEquals("3", range.step("4", -10))
        assertEquals("13", range.step("3", 10))
        assertEquals("20", range.step("19", 10))
        assertEquals("6", range.step("bad", 1))
        assertEquals("Before · row 2", range.preview("3", AppLanguage.en) { "row $it" })
        assertEquals("After · row 19", range.preview("20", AppLanguage.en) { "row $it" })
        for (value in listOf("2", "5", "21", "")) assertNull(range.preview(value, AppLanguage.en) { error("Invalid preview") })
    }

    @Test fun exactMovesUseDisplayedPositionsAndNeverMoveThePlayingPrefix() {
        val songs = List(10_000) { Track("repeat", "Duplicate", "", "", "") }
        val choices = UpcomingEdit.open(3, 1, 9, songs, UpcomingOrder(songs.size))!!.moves
        assertEquals(4, choices.number)
        assertEquals(3, choices.first)
        assertEquals(2, choices.index(" 3 "))
        assertEquals(9999, choices.index("10000"))
        for (value in listOf("", "-1", "0", "2", "4", "12.5", "+3", "1 2", "10001", "90000000000000000000"))
            assertNull(choices.index(value))
    }

    @Test fun remoteEditsRejectStaleTargetsAndProtectPastRows() {
        val songs = List(5) { Track("duplicate", "Song", "", "", "") }
        val order = UpcomingOrder(4).inserted(2, 1, true)
        assertNull(UpcomingEdit.open(0, 1, 9, songs, order))
        assertNull(UpcomingEdit.open(1, 1, 9, songs, order))
        assertNull(UpcomingEdit.open(5, 1, 9, songs, order))
        val first = UpcomingEdit.open(2, 1, 9, songs, order)!!
        assertNull(first.playNext)
        assertNull(first.afterPicks)
        assertNull(first.up)
        assertEquals(3, first.down)
        val last = UpcomingEdit.open(4, 1, 9, songs, order)!!
        assertEquals(2, last.playNext)
        assertEquals(3, last.afterPicks)
        assertEquals(3, last.up)
        assertNull(last.down)
        assertTrue(last.matches(1, 9, songs, order))
        assertFalse(last.matches(1, 10, songs, order))
        assertFalse(last.matches(2, 9, songs, order))
        assertFalse(last.matches(1, 9, songs, order.moved(3, 4)))
        assertFalse(last.matches(1, 9, songs.dropLast(1), order))
    }

    @Test fun upNextPreservesDuplicatesAndConsumedPicksStayConsumed() {
        var order = UpcomingOrder(4)
        val songs = mutableListOf("0", "1", "3", "4")
        fun put(id: String, where: QueuePlacement) {
            val slot = order.insertion(0, where)
            songs.add(slot, id)
            order = order.inserted(slot, 1, where != QueuePlacement.End)
        }
        put("2", QueuePlacement.UpNext)
        put("2", QueuePlacement.UpNext)
        put("4", QueuePlacement.Next)
        assertEquals(listOf("0", "4", "2", "2", "1", "3", "4"), songs)
        val slot = order.destination(0, 5)!!
        assertEquals(4, slot)
        songs.add(slot, songs.removeAt(5))
        order = order.moved(5, slot, true)
        assertNull(order.destination(0, 1))
        val (shuffled, plan) = order.toggle(0)!!
        assertEquals(listOf("4", "2", "2", "3"), plan.filter { shuffled.picked(it) }.map { songs[it] })
        val tracks = plan.map { Track(songs[it], "", "", "", "") }
        val saved = QueueSnapshot(tracks, 0, 5000, 0, null, shuffled)
        val restored = QueueSnapshot.decode(saved.encode())!!.order!!
        val back = restored.toggle(0)!!.first.consumed(2)
        assertEquals(listOf(3, 4), songs.indices.filter { back.picked(it) })
        assertEquals(5, back.insertion(0, QueuePlacement.UpNext))
        assertEquals(4, back.destination(0, 1))
        assertEquals(1, back.insertion(0, QueuePlacement.Next))
        assertEquals(7, back.insertion(0, QueuePlacement.End))
        assertFalse(saved.downloaded(setOf("2"))!!.order!!.picked(0))
        assertTrue(saved.downloaded(setOf("2"))!!.order!!.picked(1))
    }

    @Test fun shuffledPagesAndPlayNextSurviveReloadWithDuplicateSongs() {
        val start = UpcomingOrder(6).inserted(2, 2, true)
        val (shuffled, plan) = start.toggle(1)!!
        assertEquals(listOf(0, 1, 2, 3), plan.take(4))
        assertNotEquals((4..7).toList(), plan.drop(4))
        val (more, page) = shuffled.page(4)
        val order = plan + page.map { it + 8 }
        val tracks = order.map { Track("duplicate", it.toString(), "", "", "") }
        val saved = QueueSnapshot(tracks, 1, 3800, 1, null, more.snapshot())
        val loaded = QueueSnapshot.decode(saved.encode())!!
        assertEquals(saved, loaded)
        val (restored, undo) = loaded.order!!.toggle(1)!!
        assertFalse(restored.shuffled)
        assertEquals((0..11).toList(), undo.map { loaded.tracks[it].title.toInt() })
    }

    @Test fun restoringKeepsPlayedPrefixEditsAndRemovals() {
        val (shuffled, order) = UpcomingOrder(9).toggle(0)!!
        val edited = shuffled.removed(7).moved(6, 3).inserted(2, 1, true)
        val actual = order.toMutableList().apply { removeAt(7); add(3, removeAt(6)); add(2, 20) }
        val undo = edited.toggle(1)!!.second
        val changed = undo.map { actual[it] }
        assertEquals(actual.take(3), changed.take(3))
        assertEquals(actual[4], changed[4])
        assertEquals(actual.sorted(), changed.sorted())
        assertEquals(actual.drop(3).minus(actual[4]).sorted(), changed.drop(3).minus(actual[4]))
    }

    @Test fun noShuffleWithOneEligibleSongAndInvalidStateRejected() {
        assertNull(UpcomingOrder(2).inserted(1, 1, true).toggle(0))
        assertNull(UpcomingOrder(3).toggle(-1))
        val duplicate = UpcomingOrder(true, listOf(1, 1))
        val track = Track("a", "", "", "", "")
        assertTrue(runCatching { QueueSnapshot(listOf(track, track), 0, 0, 0, null, duplicate).encode() }.isFailure)
    }

    @Test fun offlineSubsetRetainsRestorationRanksAndOffset() {
        val (shuffled, plan) = UpcomingOrder(10).toggle(0)!!
        val tracks = plan.map { Track(it.toString(), "", "", "", "") }
        val subset = QueueSnapshot(tracks, 0, 4400, 0, null, shuffled).downloaded(setOf("0","1","4","7"))!!
        val undo = subset.order!!.toggle(0)!!.second
        assertEquals(listOf("0", "1", "4", "7"), undo.map { subset.tracks[it].id })
        assertEquals(4400, subset.offsetMs)
    }
}
