package app.otohari.core

import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test

class ArtistPortraitTest {
    private val id = "aabbaabb-1111-2222-3333-444455556666"
    private val photo = "https://upload.wikimedia.org/wikipedia/commons/a/b/Example.jpg"
    private val artist = Pin(Kind.Artist, "local", "Same")

    @Test fun linkedImageIsOptInAndNeverUsesServerAuthorization() = runBlocking {
        val calls = mutableListOf<Request>()
        val responses = listOf("{}", """{"image":"$photo"}""", "photo")
        val api = DroppedNeedle("https://music.example/dn", "client", { request, limit ->
            if (calls.size == 2) assertEquals(ArtistPortrait.MAX_BYTES.toLong(), limit)
            calls.add(request)
            Reply(200, responses[calls.lastIndex].toByteArray())
        }, { 0 }, {}).Session("private-token", "TV")
        val profile = api.catalogProfile(CatalogArtist(id, "Same", "", null))
        assertEquals(2, calls.size)
        assertEquals("photo", api.linkedPortrait(requireNotNull(profile.portrait)).decodeToString())
        assertEquals(photo, calls.last().url.toString())
        assertEquals("GET", calls.last().method)
        assertEquals(0, calls.last().headers.size)
    }

    @Test fun rejectOtherDestinationsAndExcessiveImages() {
        for (raw in listOf(photo.replace("https:", "http:"), "$photo#x", "$photo\\x", "$photo\n",
            "https://upload.wikimedia.org.example.org/x", "https://upload.wikimedia.org@evil.example/x",
            "https://upload.wikimedia.org:8080/x", photo + "a".repeat(4096))) assertNull(PortraitLink.parse(raw))
        assertTrue(ArtistPortrait.valid(5000, 4000))
        assertFalse(ArtistPortrait.valid(5001, 4000))
        assertFalse(ArtistPortrait.valid(8193, 1))
        assertFalse(ArtistPortrait.valid(0, 0))
        assertFalse(ArtistPortrait.valid(Int.MAX_VALUE, Int.MAX_VALUE))
        assertArrayEquals(byteArrayOf(1, 2), ArtistPortrait.read(byteArrayOf(1, 2).inputStream()))
        for (size in listOf(0, ArtistPortrait.MAX_BYTES + 1)) {
            assertThrows(IllegalArgumentException::class.java) { ArtistPortrait.read(ByteArray(size).inputStream()) }
        }
    }

    @Test fun onlyStableIDsWithinOneListenerSharePhotos() {
        val key = ArtistPortrait.key("one", artist, null)
        assertEquals(64, key?.length)
        assertNotEquals(key, ArtistPortrait.key("two", artist, null))
        assertNotEquals(key, ArtistPortrait.key("one", artist.copy(id = "other"), null))
        assertNull(ArtistPortrait.key(null, artist, null))
        assertNull(ArtistPortrait.key("one", artist.copy(kind = Kind.Album), "group:$id"))
        assertNull(Pick(artist.copy(id = "name:same"), "").savedArtist)
        val guest = Track("1", "Song", "Guest", "Album", "a", artistId = "guest", seed = RadioSeed(id, null, null, null))
        val saved = Pick(artist.copy(id = "id:local"), "", listOf(guest))
        assertEquals(key, ArtistPortrait.key("one", saved.savedArtist, null))
        val exact = saved.copy(tracks = listOf(guest.copy(artistId = "local")))
        val linked = ArtistPortrait.key("one", null, "artist:" + id.uppercase())
        assertNotNull(linked)
        assertEquals(linked, ArtistPortrait.key("one", exact.savedArtist, null))
        assertEquals(linked, ArtistPortrait.key("one", artist.copy(seed = guest.seed), null))
    }
}
