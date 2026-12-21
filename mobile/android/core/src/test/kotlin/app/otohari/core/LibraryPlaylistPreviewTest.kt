package app.otohari.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LibraryPlaylistPreviewTest {
    @Test fun previewKeepsEverySourceAndUsesCurrentListenersListsOnRetry() = runBlocking {
        val id = "11111111-1111-4111-8111-111111111111"
        val device = DeviceList("Ballads", SmartRules(TrackFilter(rating = 3)), id)
        val saved = """{"playlists":[{"id":"g","name":"Weekly","kind":"weekly_mix"},{"id":"$id","name":"Covers"}]}"""
        val smart = """[{"id":"$id","name":"Ambient","min_rating":4}]"""
        val replies = listOf(saved, null, saved, smart, saved, smart).iterator()
        val session = DroppedNeedle("https://music.example", "otohari-tv", { _, _ ->
            replies.next()?.let { Reply(200, it.toByteArray()) } ?: Reply(409, byteArrayOf())
        }, { 0L }, {}).Session("test", "Phone")
        val layout = HomeLayout.restore(smart = listOf(device))
        val partial = session.librarySection(LibraryBlock.Playlists, layout)
        assertTrue(partial.playlistsIncomplete)
        assertEquals(listOf("Ballads", "Covers", "Weekly"), partial.picks.map { it.pin.title })
        val preview = session.librarySection(LibraryBlock.Playlists, layout)
        assertFalse(preview.playlistsIncomplete)
        assertEquals(listOf("Ambient", "Ballads", "Covers", "Weekly"), preview.picks.map { it.pin.title })
        assertEquals(4, preview.picks.map { it.pin.key }.distinct().size)
        assertEquals("Generated playlists", preview.picks.last().shelf)
        val emptyLayout = session.librarySection(LibraryBlock.Playlists)
        assertFalse(emptyLayout.picks.any { it.pin.kind == Kind.LocalSmart })
    }
}
