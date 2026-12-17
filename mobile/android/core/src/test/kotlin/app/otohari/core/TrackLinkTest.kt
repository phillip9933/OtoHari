package app.otohari.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TrackLinkTest {
    private val song = Track("file", "Song", "Guest", "Record", "album", artistId = "singer",
        albumArtistId = "band", albumArtistName = "Band")
    private val match = """{"id":"file","title":"Song","artist_name":"Guest","artist_id":"singer",
        "album_id":"album","album_title":"Record","artist_mbid":"11111111-1111-4111-8111-111111111111"}"""

    @Test fun creditsRespectGuestArtistsAndUnknownIds() {
        assertEquals("singer", TrackLink.Artist.target(song)?.id)
        assertEquals("album", TrackLink.Album.target(song)?.id)
        val uncredited = song.copy(artistId = null)
        assertNull(TrackLink.Artist.target(uncredited))
        assertEquals("band", TrackLink.Artist.target(uncredited.copy(artist = "Band"))?.id)
        assertNull(TrackLink.Artist.target(song.copy(artistId = "../artist")))
    }

    @Test fun sparseTrackUsesOnlyExactFileAndAlbumAndOnlyOnDemand() = runBlocking {
        val responses = listOf(match.replace("file", "other"), "$match,$match", match.replace("\"album\"", "\"other\""), match, match)
        var count = 0
        val api = DroppedNeedle("https://music.example/dn", "otohari-tv", { request, _ ->
            assertEquals("/dn/api/v3/library/tracks", request.url.encodedPath)
            Reply(200, ("""{"items":[""" + responses[count++] + "]}").toByteArray())
        }, { 0 }, {}).Session("test", "TV")
        assertEquals("singer", api.resolveLink(song, TrackLink.Artist)?.id)
        assertEquals(0, count)
        val partial = song.copy(artistId = null)
        repeat(3) { assertNull(api.resolveLink(partial, TrackLink.Artist)) }
        val artist = api.resolveLink(partial, TrackLink.Artist)
        assertEquals("singer", artist?.id)
        assertEquals("artist:11111111-1111-4111-8111-111111111111", artist?.libraryRadio?.id)
        assertEquals("album", api.resolveLink(partial.copy(albumId = ""), TrackLink.Album)?.id)
    }
}
