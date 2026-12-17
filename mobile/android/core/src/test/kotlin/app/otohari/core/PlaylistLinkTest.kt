package app.otohari.core

import org.junit.Assert.*
import org.junit.Test

class PlaylistLinkTest {
    @Test fun lookupIsLocalToOneAccountAndCannotTakeServerInputFromTheLauncher() {
        for (kind in listOf(Kind.Playlist, Kind.LocalSmart, Kind.Smart)) {
            val pin = Pin(kind, "id", "My music", "private")
            val link = requireNotNull(PlaylistLink.create(pin))
            val store = mapOf(link.token to link.encode())
            assertEquals(pin.copy(detail = ""), PlaylistLink.resolve(link.token, store::get))
            assertNull(PlaylistLink.resolve(link.token) { null })
            assertNull(PlaylistLink.resolve(link.token) { "{" })
            assertNull(PlaylistLink.resolve(link.token) { Pins.encode(listOf(pin.copy(kind = Kind.Track))) })
            assertNull(PlaylistLink.resolve("album:1") { error("unexpected lookup") })
        }
    }

    @Test fun invalidLinksAreRejectedBeforeStorage() {
        for (bad in listOf("", "..", "a/b", "a\\b", "x\n", "x".repeat(321))) {
            assertNull(PlaylistLink.create(Pin(Kind.Playlist, bad, "Demo")))
        }
        assertNull(PlaylistLink.create(Pin(Kind.Album, "123", "Demo")))
        assertNull(PlaylistLink.create(Pin(Kind.Playlist, "123", "    ")))
        assertNull(PlaylistLink.create(Pin(Kind.Smart, "123", "Demo"), "-".repeat(36)))
    }
}
