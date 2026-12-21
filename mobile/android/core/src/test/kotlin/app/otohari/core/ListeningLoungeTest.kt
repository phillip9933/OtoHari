package app.otohari.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ListeningLoungeTest {
    private val picks = (1..22).joinToString(",") { i ->
        """{"album":{"title":"Album $i","artist_name":"Band","in_library":true,"local_id":"release-$i"}}"""
    }
    private fun board(extra: String = "") =
        """{"sections":[$extra{"key":"top_picks","content":{"shape":"picks","picks":{"items":[$picks]}}}]}"""
    private val prefs = """{"pages":{"discover":[{"key":"top_picks","enabled":true},{"key":"listeners_like_you","enabled":true}]}}"""
    private var calls = 0
    private fun account(vararg replies: String) = DroppedNeedle("https://music.example/dn", "client", { _, _ ->
        Reply(200, replies[calls++].toByteArray())
    }, { 0L }, {}).Session("token", "TV")

    @Test fun fillsOnlyTheRequestedAndEnabledLounge() = runBlocking {
        val session = account(board(), board(), prefs, board(), prefs.replace("true}]", "false}]"))
        val source = BrowseSource(Destination.Discover)
        val hidden = source.load(session, HomeLayout.restore())
        assertEquals(1, calls)
        assertEquals(listOf(DiscoverBlock.TopPicks), hidden.guides.map { it.block })
        val page = source.load(session, HomeLayout.restore(), includeLounge = true)
        assertEquals(22, page.guides.single { it.block == DiscoverBlock.TopPicks }.items.size)
        val lounge = page.guides.single { it.block == DiscoverBlock.Lounge }
        assertEquals((4..18).map { "Album $it" }, lounge.items.map { it.title })
        val home = session.homePicks(listOf(HomeShelf.Lounge))
        assertTrue(home.guides(HomeShelf.Lounge).isEmpty())
        assertEquals(5, calls)
    }

    @Test fun homeKeepsSimilarListenersFirstWithoutDuplicatesOrAnotherRead() = runBlocking {
        val shelf = """{"key":"listeners_like_you","content":{"shape":"shelf","shelf":{"title":"Similar","items":[
            {"kind":"album","title":"Preferred","artist_name":"Band","in_library":true,"local_id":"release-6"}]}}},"""
        val session = account(board(shelf))
        val home = session.homePicks(listOf(HomeShelf.Lounge))
        val row = home.guides(HomeShelf.Lounge).single()
        assertEquals("Similar", row.title)
        assertEquals(listOf("Preferred", "Album 4", "Album 5", "Album 7"), row.items.take(4).map { it.title })
        assertEquals(15, row.items.size)
        assertEquals(1, calls)
    }
}
