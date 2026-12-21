package app.otohari.core

import org.junit.Assert.*
import org.junit.Test

class AlbumContinuityTest {
    private val a = Track("a", "Intro", "First", "Live", "release", trackNumber = 1)
    private val b = a.copy(id = "b", trackNumber = 2, artist = "Guest", discNumber = 1)

    @Test fun onlyConsecutiveTracksFromTheSameReleaseJoin() {
        assertTrue(a.continuesAlbum(b, false))
        assertTrue(b.continuesAlbum(a.copy(discNumber = 2), false))
        assertFalse(a.continuesAlbum(b, true))
        assertFalse(a.continuesAlbum(b.copy(id = "a"), false))
        assertFalse(a.continuesAlbum(b.copy(albumId = "edition"), false))
        assertFalse(a.continuesAlbum(b.copy(trackNumber = 3), false))
        assertFalse(a.continuesAlbum(b.copy(trackNumber = null), false))
        assertFalse(a.continuesAlbum(b.copy(albumId = ""), false))
        assertTrue(a.continuesAlbum(b.copy(albumId = "", artist = "FIRST", album = "live"), false))
    }

    @Test fun differentReleaseGroupsOverrideTitleFallbackOnly() {
        val group = RadioSeed(null, "11111111-1111-4111-8111-111111111111", null, null)
        val other = RadioSeed(null, "22222222-2222-4222-8222-222222222222", null, null)
        val first = a.copy(seed = group, albumId = "")
        val next = b.copy(seed = other, artist = first.artist)
        assertFalse(first.continuesAlbum(next, false))
        assertFalse(first.continuesAlbum(next.copy(albumId = ""), false))
        assertTrue(first.continuesAlbum(next.copy(seed = group), false))
        assertTrue(first.continuesAlbum(next.copy(seed = null), false))
        assertTrue(first.copy(albumId = next.albumId).continuesAlbum(next, false))
    }

    @Test fun fallbackUsesAlbumArtistBeforeGuestCredit() {
        val first = a.copy(albumId = "", albumArtistName = "Band")
        val guest = b.copy(albumArtistName = "BAND")
        assertTrue(first.continuesAlbum(guest, false))
        assertFalse(first.continuesAlbum(guest, true))
        assertFalse(first.continuesAlbum(guest.copy(albumArtistName = "Another band"), false))
        assertFalse(first.copy(albumId = "different").continuesAlbum(guest, false))
    }

    @Test fun queueAndOfflinePinsKeepBothPositionsAndOlderRowsRemainReadable() {
        val tracks = listOf(a, b, b.copy(trackNumber = null), a.copy(trackNumber = null))
        assertEquals(tracks.take(2), Pins.decode(Pins.encode(tracks.take(2).map { it.pin() })).map { it.track() })
        val queue = QueueSnapshot(tracks, 0, 0, 0, null)
        assertEquals(queue, QueueSnapshot.decode(queue.encode()))
        assertNull(Pins.decode("""[{"kind":"Track","id":"legacy","title":"Older"}]""").single().track().trackNumber)
    }
}
