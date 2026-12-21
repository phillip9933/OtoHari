package app.otohari.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DiscoverProgressTest {
    private val calls = mutableListOf<okhttp3.Request>()
    private fun client(vararg data: String) = DroppedNeedle("https://example.test/dn", "client", { call, _ ->
        val json = data[calls.size]
        calls.add(call)
        Reply(200, json.toByteArray())
    }, { 0L }, {}).Session("token", "TV")

    private val cold = """{"refreshing":true,"sections":[]}"""
    private val ready = """{"refreshing":false,"sections":[{"key":"daily_mixes","content":{"shape":"mixes","mixes":[{"id":"daily-1","name":"Morning","tracks":[{"local_track_id":"1","title":"First","artist_name":"Band","file_format":"wav","duration_seconds":12}]}]}}]}"""
    private val build = DiscoverProgress(JSONObject(cold))

    @Test fun coldBoardSettlesWithoutRebuilding() = runBlocking {
        val account = client(cold, cold, ready)
        val first = BrowseSource(Destination.Discover).load(account, HomeLayout.restore())
        val delays = mutableListOf<Long>()
        val progress = requireNotNull(first.progress)
        assertEquals("Updating recommendations…", progress.notice(DiscoverLayout(), true))
        val result = requireNotNull(progress.settled(account, false) { delays.add(it) })
        assertEquals("Morning", result.picks.single().pin.title)
        assertNull(result.progress?.notice(DiscoverLayout(), false))
        assertEquals(listOf(2000L, 3000L), delays)
        assertEquals(3, calls.size)
        assertTrue(calls.all { it.method == "GET" && it.url.encodedPath == "/dn/api/v3/discover" })
    }

    @Test fun timeoutAndLegacyBoardStopReading() = runBlocking {
        val account = client(cold, cold, cold, cold, cold)
        assertNull(build.settled(account, false) {})
        assertEquals(5, calls.size)
        for (raw in listOf("{}", """{"refreshing":1}""", """{"refreshing":"true"}""")) {
            assertNull(DiscoverProgress(JSONObject(raw)).settled(account, false) { fail() })
        }
        assertEquals(5, calls.size)
    }

    @Test fun homeLabelsPreserveCustomHeadingsAndStableGroupingKeys() {
        for (shelf in HomeShelf.entries) {
            assertEquals(shelf.title, shelf.label(AppLanguage.en))
            for (language in AppLanguage.entries) assertTrue(shelf.label(language).isNotBlank())
        }
        val layout = HomeLayout.restore(shelves = listOf(HomeShelf.Favorites))
        assertEquals("お気に入りの曲", layout.title(HomeShelf.Favorites, AppLanguage.ja))
        val custom = layout.renamed(HomeShelf.Favorites, "Daily mixes")
        assertEquals("Daily mixes", custom.title(HomeShelf.Favorites, AppLanguage.ja))
        assertEquals("人気のアルバム · 今週", HomeShelf.PopularMonth.titleFor(ChartPeriod.Week, AppLanguage.ja))
    }

    @Test fun noticesRespectVisibilityAndTitles() {
        val layout = DiscoverLayout().renamed(DiscoverBlock.Mixes, "Today")
        val state = DiscoverProgress(JSONObject("""{"section_states":[{"key":"daily_mixes","state":"needs_taste"},{"key":"unknown","state":"kept"}],"sections":[]}"""))
        assertEquals("Play more music to help DN build Today.", state.notice(layout, true))
        assertEquals("さらに音楽を聴くと、DN が「Today」を作成できます。", state.notice(layout, true, AppLanguage.ja))
        assertNull(state.notice(layout, false))
        assertNull(state.notice(layout.toggle(DiscoverBlock.Mixes), true))
    }

    @Test fun cancellationAndMalformedPageDoNotReturnEmptyRows() = runBlocking {
        val account = client("""{"refreshing":false}""")
        try { build.settled(account, false) { throw CancellationException() }; fail() }
        catch (_: CancellationException) {}
        assertTrue(calls.isEmpty())
        try { build.settled(account, false) {}; fail() }
        catch (_: IllegalArgumentException) {}
        assertEquals(1, calls.size)
    }
}
