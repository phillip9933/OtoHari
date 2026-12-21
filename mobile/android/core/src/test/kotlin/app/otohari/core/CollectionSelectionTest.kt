package app.otohari.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test

class CollectionSelectionTest {
    private val album = Pin(Kind.Album, "a", "First")
    private val artist = Pin(Kind.Artist, "a", "Second")
    private val song = Track("s", "Song", "", "", "a")
    private val picks = listOf(album, artist, song.pin(), album).map { Pick(it, "") }
    private val chosen = CollectionSelection.from(picks, artist)!!.toggle(0)

    @Test fun snapshotChoosesOnlyIdentifiedCollectionsInTapOrder() = runBlocking {
        assertNull(CollectionSelection.from(listOf(Pick(song.pin(), ""))))
        assertNull(CollectionSelection.from(picks, song.pin()))
        assertEquals(1, chosen.first)
        assertEquals(2, chosen.count)
        assertEquals(0, chosen.clear().count)
        assertEquals(0, chosen.toggle(1).toggle(-1).toggle(2).first)
        val review = chosen.review { pin, _ -> TrackPage(listOf(song.copy(title = pin.title)), null) }
        assertEquals(listOf("Second", "First"), review.selected().map { it.title })
        assertEquals(listOf("First"), review.toggle(0).selected().map { it.title })
        assertEquals(0, chosen.all().first)
    }

    @Test fun shuffledAllKeepsEveryAlbumIntactInTrackOrder() = runBlocking {
        val albums = (1..6).map { Pin(Kind.Album, "alb-$it", "Album $it") }
        val base = CollectionSelection.from(albums.map { Pick(it, "") })!!
        val shuffled = base.shuffledAll()
        assertEquals(6, shuffled.count)
        assertEquals(albums.map { it.id }.toSet(), shuffled.rows.map { it.id }.toSet())
        val review = shuffled.review { pin, _ ->
            TrackPage(listOf(
                song.copy(id = "${pin.key}-1", title = "${pin.title} · 1"),
                song.copy(id = "${pin.key}-2", title = "${pin.title} · 2")
            ), null)
        }
        val tracks = review.selected()
        assertEquals(12, tracks.size)
        for (i in 0 until 6) {
            val a = tracks[i * 2].id
            val b = tracks[i * 2 + 1].id
            assertEquals(a.substringBeforeLast("-"), b.substringBeforeLast("-"))
            assertTrue(a.endsWith("-1") && b.endsWith("-2"))
        }
    }

    @Test fun readsEveryPageAndKeepsDuplicateTracks() = runBlocking {
        val calls = mutableListOf<Request>()
        val api = DroppedNeedle("https://music.example/dn", "client", { request, _ ->
            calls.add(request)
            val next = if (calls.size == 1) "\"two\"" else "null"
            Reply(200, """{"items":[{"id":"s","title":"Song","album_id":"a","artist_name":"Artist","album_title":"Album"}],"next":$next}""".toByteArray())
        }, { 0 }, {}).Session("test", "TV")
        val result = chosen.review(api, HomeLayout.restore())
        assertEquals(listOf("s", "s", "s"), result.selected().map { it.id })
        assertEquals(listOf(null, "two", null), calls.map { it.url.queryParameter("after") })
        assertEquals(listOf("a", "a", null), calls.map { it.url.queryParameter("artist_id") })
        assertEquals("a", calls.last().url.queryParameter("album_id"))
        assertEquals("album", calls.last().url.queryParameter("sort"))
    }

    @Test fun deviceAndServerSmartListsWithSameIDKeepIndependentRules() = runBlocking {
        val device = DeviceList("Local", SmartRules(TrackFilter(rating = 4)))
        val remote = Pin(Kind.Smart, device.id, "Account")
        val draft = CollectionSelection.from(listOf(Pick(device.pin, ""), Pick(remote, "")))!!.all()
        val calls = mutableListOf<Request>()
        val api = DroppedNeedle("https://music.example/dn", "client", { request, _ ->
            calls.add(request)
            Reply(200, """{"items":[{"id":"s","title":"Song","artist_name":"Band","album_id":"a","album_title":"Album","duration_seconds":13.8}]}""".toByteArray())
        }, { 0 }, {}).Session("test", "TV")
        val reviewed = draft.review(api, HomeLayout.restore().saveSmart(device))
        assertEquals(listOf(13.8, 13.8), reviewed.rows.map { it.durationSeconds })
        assertEquals("4", calls.first().url.queryParameter("rating"))
        assertEquals("/dn/api/v3/smart-playlists/" + device.id + "/tracks", calls.last().url.encodedPath)
        assertTrue(calls.all { it.method == "GET" })
    }

    @Test fun noPartialResultOnEmptyFailedCyclicCancelledOrOversizedPage() = runBlocking {
        val empty = runCatching {
            chosen.review { pin, _ -> TrackPage(if (pin == artist) listOf(song) else emptyList(), null) }
        }.exceptionOrNull()
        assertEquals("First", (empty as EmptyCollection).title)
        val cycle = runCatching {
            chosen.review { _, cursor -> TrackPage(listOf(song), if (cursor == "a") "b" else "a") }
        }.exceptionOrNull()
        assertTrue(cycle is IllegalArgumentException)
        val limit = runCatching { chosen.review { _, _ -> TrackPage(List(5001) { song }, null) } }.exceptionOrNull()
        assertTrue(limit is CollectionLimit)
        for (error in listOf(CancellationException(), java.io.IOException())) {
            val thrown = runCatching {
                chosen.review { _, cursor -> if (cursor == null) TrackPage(listOf(song), "two") else throw error }
            }.exceptionOrNull()
            assertSame(error, thrown)
        }
    }
}
