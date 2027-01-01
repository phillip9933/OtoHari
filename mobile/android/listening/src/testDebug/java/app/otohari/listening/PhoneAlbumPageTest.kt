package app.otohari.listening

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w360dp-h780dp-port-mdpi")
class PhoneAlbumPageTest {
    @get:Rule val ui = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    @Test @Config(qualifiers = "w320dp-h640dp-port-mdpi")
    fun albumListenMenuExplainsPaginationAndChangesAsCountsArrive() {
        val account = runBlocking { JourneyServer().client("otohari").link("Phone") {} }
        val library = LibraryPlayer(ui.activity, account, rememberQueue = false)
        val pin = Pin(Kind.Album, "record01", "Signals", "Band")
        val tracks = listOf("a", "b", "c").map { Track(it, it, "Band", "Signals", "record01", 90.0) }
        val details = AlbumDetails()
        var paged by mutableStateOf(true)
        ui.setContent {
            DisposableEffect(library) { onDispose { library.release() } }
            ListeningTheme(library, ArtworkSurface(), true) {
                CompositionLocalProvider(
                    LocalLanguage provides InterfaceLanguage(AppLanguage.ja, AppLanguage.ja) {},
                    androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(1f, 1.5f)
                ) {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        PhoneAlbumHeader(account, pin, details, tracks, tracks.size, paged,
                            sort = { details.order = it }, savedCount = 1, availability = PlaylistAvailability.All,
                            filter = {}, shuffleControl = ShuffleControl.Start, back = {},
                            download = {}, versions = {}, open = {}, play = {}, shuffle = {}, more = {})
                    }
                }
            }
        }
        val language = AppLanguage.ja
        fun text(label: InterfaceLabel) = ui.onNodeWithText(language[label])
        ui.onNodeWithContentDescription(language[InterfaceLabel.AlbumSort]).performScrollTo().performClick()
        text(InterfaceLabel.AlbumCountsPaged).performScrollTo().assertIsDisplayed()
        text(InterfaceLabel.AlbumMost).assertIsNotEnabled()
        ui.runOnIdle { paged = false; details.loadingListens = true }
        text(InterfaceLabel.AlbumCountsLoading).assertExists()
        text(InterfaceLabel.AlbumFewest).assertIsNotEnabled()
        ui.runOnIdle { details.loadingListens = false }
        text(InterfaceLabel.AlbumCountsMissing).assertExists()
        ui.runOnIdle { details.popularity = AlbumPopularity(listens = mapOf("a" to 0L, "c" to 4L)) }
        text(InterfaceLabel.AlbumCountsPartial).performScrollTo().assertIsDisplayed()
        text(InterfaceLabel.AlbumFewest).assertIsEnabled().performScrollTo().performClick()
        ui.runOnIdle {
            assertEquals(AlbumTrackOrder.Fewest, details.order)
            assertTrue(details.trackInfo(tracks.first(), pin, null, language).contains("0回再生"))
            assertFalse(details.trackInfo(tracks[1], pin, null, language).contains("回再生"))
        }
        text(InterfaceLabel.AlbumSavedOnly).performScrollTo().assertIsDisplayed()
    }

    @Test fun compactToolbarKeepsRatingsAndSortsAndFiltersPlayback() {
        val account = runBlocking { JourneyServer().client("otohari").link("Phone") {} }
        val library = LibraryPlayer(ui.activity, account, rememberQueue = false)
        val pin = Pin(Kind.Album, "record01", "Signals", "Band")
        val tracks = listOf(Track("a", "First", "Band", "Signals", "record01", 90.0),
            Track("b", "Second", "Band", "Signals", "record01", 120.0))
        val details = AlbumDetails().apply {
            ratings = mapOf("a" to 4)
            popularity = AlbumPopularity(listens = mapOf("a" to 5L, "b" to 71L))
        }
        var played = listOf<Track>()
        ui.setContent {
            DisposableEffect(library) { onDispose { library.release() } }
            ListeningTheme(library, ArtworkSurface(), true) {
                CompositionLocalProvider(LocalLanguage provides InterfaceLanguage(AppLanguage.en, AppLanguage.en) {}) {
                    var availability by remember { mutableStateOf(PlaylistAvailability.All) }
                    val rows = if (availability == PlaylistAvailability.Saved) tracks.take(1) else tracks
                    val songs = details.order.ordered(rows, details.listens)
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        PhoneAlbumHeader(account, pin, details, tracks, songs.size, false,
                            sort = { details.order = it }, savedCount = 1, availability = availability,
                            filter = { availability = it }, shuffleControl = ShuffleControl.Start, back = {},
                            download = {}, versions = {}, open = {}, play = { played = songs }, shuffle = {}, more = {})
                        songs.forEachIndexed { index, song ->
                            PhoneAlbumTrack(song, index + 1, false, details.trackInfo(song, pin, null, AppLanguage.en), details, {}, {}, {})
                        }
                    }
                }
            }
        }
        ui.onNodeWithText("Settings").assertDoesNotExist()
        ui.onNodeWithText("Ratings").assertDoesNotExist()
        ui.onNodeWithText("2 tracks").assertDoesNotExist()
        ui.onNodeWithText("Online only").assertDoesNotExist()
        ui.onNodeWithText("★★★★", substring = true).assertExists()
        val download = ui.onNodeWithText("Save album offline").getUnclippedBoundsInRoot()
        val more = ui.onNodeWithText("More").getUnclippedBoundsInRoot()
        assertTrue(download.right <= more.left)
        ui.onNodeWithText("Track number").performClick()
        ui.onNodeWithText("Most listens").performClick()
        ui.onNodeWithText("71 listens", substring = true).assertExists()
        ui.onNodeWithText("Play").performClick()
        assertEquals(tracks.reversed(), played)
        ui.onNodeWithText("Offline only").performClick().assertIsSelected()
        ui.onNodeWithText("Second").assertDoesNotExist()
        ui.onNodeWithText("Play").performClick()
        assertEquals(tracks.take(1), played)
        ui.onNodeWithText("Offline only").performClick().assertIsNotSelected()
        ui.onNodeWithText("Second").assertExists()
    }
}
