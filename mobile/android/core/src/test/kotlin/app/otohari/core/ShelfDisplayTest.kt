package app.otohari.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ShelfDisplayTest {
    @Test fun standardPreviewKeepsBothTypesOfSmartPlaylist() {
        val shelf = HomeShelf.Smart
        val local = (1..14).map { Pick(Pin(Kind.LocalSmart, it.toString(), "Local"), shelf.title) }
        val remote = (1..12).map { Pick(Pin(Kind.Smart, it.toString(), "Account"), shelf.title) }
        assertEquals(local.take(10) + remote.take(10), shelf.standardPreview(local + remote))
        assertEquals(local.take(10), HomeShelf.Favorites.standardPreview(local + remote))
    }

    @Test fun independentListAndGridDimensionsAndPreviewVisibility() {
        val covers = ShelfDisplay.suggested(HomeShelf.Added.key)
        assertEquals(4, covers.capacity)
        val trial = covers.resize(6).copy(grid = false, rows = 6, density = ShelfDisplay.Density.Compact).resize(3)
        assertEquals(18, trial.capacity)
        assertEquals(36, trial.copy(grid = true).capacity)
        assertEquals(0, trial.copy(preview = false).capacity)
        assertEquals("list/6/3/6/compact/show", trial.encode())
        assertEquals(trial, ShelfDisplay.decode(trial.encode()))
        assertEquals(3, ShelfDisplay.suggested(ShelfDisplay.RECENT).capacity)
        assertEquals(ShelfDisplay.keys.size, ShelfDisplay.keys.distinct().size)
    }

    @Test fun badSettingsNeverHideMusicAndFutureSectionsKeepTheirOffsets() {
        for (raw in listOf(null, "", "list/6/3/6/future/show", "grid/0/1/2/normal/show", "list/1/1/7/normal/show",
            "list/2/99999/2/normal/hide", "grid/2/1/3/normal/unknown")) assertNull(ShelfDisplay.decode(raw))
        val previous = listOf("daily_mixes", "future", "radio_sections", "future2")
        assertEquals(listOf("radio_sections", "future", "daily_mixes", "future2"),
            listOf(HomeShelf.Stations, HomeShelf.Mixes).preservingUnknown(previous))
    }

    @Test fun playbackContinuesAfterPreviewWithOriginalFiltersAndNoStaleRows() = runBlocking {
        val items = (1..40).map { """{"id":"s$it","title":"Song","album_id":"a","artist_name":"Band","album_title":"Album"}""" }
        val first = """{"items":[${items.joinToString(",")}],"total":500,"next":"advance"}"""
        val second = """{"items":[${items.last()},${items.first().replace("s1","s41")}],"total":500,"next":"more"}"""
        var count = 0
        val session = DroppedNeedle("https://music.example/dn", "client", { request, _ ->
            val n = count++
            val query = request.url
            assertEquals("/dn/api/v3/library/tracks", query.encodedPath)
            assertEquals(if (n < 3) null else "advance", query.queryParameter("after"))
            when (n % 3) {
                0 -> assertEquals("true", query.queryParameter("favorites"))
                1 -> {
                    assertEquals("4", query.queryParameter("rating"))
                    assertEquals("date_added", query.queryParameter("sort"))
                }
                else -> assertEquals("random", query.queryParameter("sort"))
            }
            Reply(200, (if (n < 3) first else second).toByteArray())
        }, { 0L }, {}).Session("token", "TV")
        val shelves = listOf(HomeShelf.Favorites, HomeShelf.Rated, HomeShelf.Shuffle)
        val home = session.homePicks(shelves)
        assertEquals(120, home.picks.size)
        for (shelf in shelves) {
            val next = home.continuation(shelf)!!
            assertEquals(460, next.extent?.remaining)
            val page = next.load(session)
            val extended = home.appending(shelf, next, page)
            assertEquals(121, extended.picks.size)
            assertEquals("s41", extended.picks.last { it.shelf == shelf.title }.pin.id)
            assertEquals("more", extended.continuation(shelf)?.cursor)
            val rows = extended.picks.filter { it.shelf == shelf.title }
            val selection = requireNotNull(shelfSong(rows, 40, extended.picks, extended.continuation(shelf)))
            assertEquals(458, selection.next?.extent?.remaining)
            assertEquals("41 of 499 · 41 loaded", QueueCount(0, selection.tracks.size, selection.next?.extent?.remaining)
                .position(selection.index, AppLanguage.en))
            assertSame(extended, extended.appending(shelf, next, page))
            val overlap = extended.appending(shelf, extended.continuation(shelf)!!, page)
            assertNull(overlap.continuation(shelf))
            assertEquals(121, overlap.picks.size)
        }
    }

    @Test fun ratedShelfSkipsOverlappingPagesButKeepsLoadMoreAfterFour() = runBlocking {
        val seen = mutableListOf<String?>()
        val session = DroppedNeedle("https://music.example/dn", "client", { request, _ ->
            assertEquals("4", request.url.queryParameter("rating"))
            seen += request.url.queryParameter("after")
            val id = if (seen.size == 7) "b" else "a"
            val next = if (id == "b") "null" else org.json.JSONObject.quote(seen.size.toString())
            Reply(200, """{"items":[{"id":"$id","title":"Song","artist_name":"Band","album_id":"x","album_title":"Album"}],"total":7,"next":$next}""".toByteArray())
        }, { 0L }, {}).Session("token", "TV")
        val shelf = HomeShelf.Rated
        var home = session.homePicks(listOf(shelf))
        suspend fun advance() {
            val cursor = home.continuation(shelf)!!
            val page = cursor.loadShelfPage(session, home.songs(shelf))
            home = home.appending(shelf, cursor, page)
        }
        advance()
        assertEquals(listOf("a"), home.songs(shelf).map { it.id })
        assertEquals("5", home.continuation(shelf)?.cursor)
        assertEquals(5, seen.size)
        assertEquals(2, home.continuation(shelf)?.extent?.remaining)
        advance()
        assertEquals(listOf("a", "b"), home.songs(shelf).map { it.id })
        assertNull(home.continuation(shelf))
        assertEquals(listOf(null, "1", "2", "3", "4", "5", "6"), seen)
    }

    @Test fun retryingAnEmptyShelfDropsOnlyItsOwnCursor() = runBlocking {
        val full = """{"items":[{"id":"s","title":"Song","album_id":"a","artist_name":"Band","album_title":"Album"}],"next":"next"}"""
        val docs = listOf(full, full, """{"items":[]}""").iterator()
        val api = DroppedNeedle("https://music.example", "client", { _, _ -> Reply(200, docs.next().toByteArray()) }, { 0L }, {}).Session("token", "TV")
        val old = api.homePicks(listOf(HomeShelf.Favorites, HomeShelf.Shuffle))
        val updated = old.replacing(api.homePicks(listOf(HomeShelf.Favorites)))
        assertNull(updated.continuation(HomeShelf.Favorites))
        assertEquals(old.continuation(HomeShelf.Shuffle), updated.continuation(HomeShelf.Shuffle))
        assertEquals(listOf(HomeShelf.Shuffle), updated.visible)
    }
}
