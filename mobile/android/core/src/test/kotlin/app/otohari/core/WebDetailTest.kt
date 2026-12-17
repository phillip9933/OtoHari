package app.otohari.core

import org.junit.Assert.*
import org.junit.Test

class WebDetailTest {
    @Test fun onlyOnlineWebResourcesUseTheConfiguredServer() {
        val root = "https://example.test:4443/sub/dn"
        val session = DroppedNeedle("$root/", "otohari").Session("private", "phone")
        fun link(kind: Kind, id: String = "123") = session.webPage(Pin(kind, id, "Example"))
        assertEquals("$root/library/albums/123", link(Kind.Album))
        assertEquals("$root/library/artists/123", link(Kind.Artist))
        assertEquals("$root/playlists/%E9%9B%AA%20%3F%23", link(Kind.Playlist, "雪 ?#"))
        val group = "12ab0000-0000-0000-0000-000000000001"
        assertEquals("$root/album/$group", session.webAlbum(group))
        assertNull(session.webAlbum("not-a-group"))
        for (kind in listOf(Kind.Smart, Kind.LocalSmart, Kind.Mix)) assertNull(link(kind))
        for (id in listOf("..", "%2F", " ", "https://other.test", "a\nb")) assertNull(link(Kind.Album, id))
        assertEquals(root, session.connectedAddress)
        assertEquals(8, session.webTools.size)
        assertTrue(session.webTools.all { it.second.substringBefore('#') == "$root/profile" })
        val tools = session.webToolGroups(admin = true, play = false).flatMap { it.links }
        assertEquals(47, tools.size)
        assertTrue(tools.all { it.second.startsWith("$root/") && !it.second.contains("private") })
        assertEquals("$root/settings?tab=security", tools.single { it.first == "Security" }.second)
        val play = session.webToolGroups(admin = true, play = true).flatMap { it.links }
        assertEquals(41, play.size)
        assertFalse(play.any { it.first == "Indexers and Prowlarr" })
        assertEquals(listOf("Home", "Discover"), session.webToolGroups(false, false).last().links.map { it.first })
        session.offlineOnly = true
        assertTrue(session.webToolGroups(true, false).isEmpty())
        assertTrue(session.webTools.isEmpty())
        assertNull(link(Kind.Artist))
        assertNull(session.webAlbum(group))
    }
}
