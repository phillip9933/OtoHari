package app.otohari.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SavedDevicePlaylistTest {
    private val a = Track("a", "Amber", "Band", "Record", "id", year = 1991, format = "flac")
    private val b = a.copy(id = "b", title = "Blue", format = "mp3")
    private val c = a.copy(id = "c", title = "Clay", year = 2020, format = "mp3")
    private val files = listOf(c, b, a)
    private val favorite = files.fold(FeedbackLedger()) { ledger, song ->
        ledger.editing(song.id, FeedbackField.Favorite, 1)
    }
    private val saved = DeviceList("My picks", SmartRules(scope = SearchScope(true, "Band"),
        groups = listOf(SmartRules(any = true, extras = mapOf(Condition.Year to "2020", Condition.Formats to "flac"))),
        limit = 1))

    @Test fun offlineLibraryHomeAndSearchAgreeWithoutSyncOrCachedRows() = runBlocking {
        val index = DownloadIndex(DownloadPolicy(), excluded = setOf("a"))
        val library = DownloadedLibrary(files + c, index, favorite)
        val layout = HomeLayout.restore(listOf(saved.pin), false, listOf(HomeShelf.Smart), smart = listOf(saved))
        val page = library.playlistPage(layout.smart, emptyMap())
        val results = DownloadSearch.build(library, page).results("my picks", LibraryBlock.Playlists)
        assertEquals(listOf(c), page.picks.single().tracks)
        assertEquals(page.picks, results.getValue(LibraryBlock.Playlists).picks)
        val rows = library.home(layout)
        assertEquals(listOf("pins", "smart_playlists"), rows.map { it.key })
        rows.forEach { assertEquals(listOf(c), it.preview().single().tracks) }
        assertEquals(listOf(a), DownloadedLibrary(files, null, favorite).deviceTracks(saved, emptyList()))
    }

    @Test fun knownLocalEditsOverrideCachedMatchesButMissingFlagsCanUseThem() {
        val rated = DeviceList("Rated", SmartRules(TrackFilter(rating = 4), scope = SearchScope(true, "")))
        val edits = FeedbackLedger().editing(a.id, FeedbackField.Favorite, 0)
            .editing(b.id, FeedbackField.Rating, 0)
        val library = DownloadedLibrary(files, null, edits)
        assertEquals(listOf(c), library.deviceTracks(rated, listOf("b", "a", "c", "gone")))
        assertTrue(library.deviceTracks(rated, emptyList()).isEmpty())
        val history = DeviceList("By plays", SmartRules(extras = mapOf(Condition.Plays to "4")))
        assertEquals(listOf(b, a), library.deviceTracks(history, listOf("gone", "b", "a")))
        assertTrue(library.deviceTracks(history, emptyList()).isEmpty())
    }

    @Test fun syncedEmptyAndLegacyOrderSurviveUntilDefinitionChanges() {
        val source = DownloadCollection.from(saved.pin)!!
        val pending = DownloadIndex(DownloadPolicy(listOf(source)))
        val waiting = DownloadIndex.decode(pending.encode())
        assertEquals(pending, waiting)
        assertEquals(listOf(a), DownloadedLibrary(files, waiting, favorite).deviceTracks(saved, emptyList()))
        val legacy = DownloadIndex(DownloadPolicy(listOf(source)), members = mapOf(source.key to listOf("c", "a")))
        val current = legacy.copy(members = mapOf(source.key to emptyList()), deviceRules = mapOf(source.key to saved.rules))
        val restored = DownloadIndex.decode(current.encode())
        assertEquals(current, restored)
        assertEquals(listOf(c), DownloadedLibrary(files, legacy, favorite).deviceTracks(saved, emptyList()))
        val library = DownloadedLibrary(files, restored, favorite)
        assertTrue(library.deviceTracks(saved.copy(title = "Renamed"), listOf("c")).isEmpty())
        val changed = saved.copy(rules = SmartRules(extras = mapOf(Condition.Year to "1991")))
        assertEquals(listOf(a, b), library.deviceTracks(changed, listOf("c")))
        assertTrue(DownloadedLibrary(files, legacy, favorite).playlistPage(emptyList(), emptyMap()).picks.isEmpty())
    }
}
