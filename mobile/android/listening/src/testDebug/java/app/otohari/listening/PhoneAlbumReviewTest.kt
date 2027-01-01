package app.otohari.listening

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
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
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h780dp-port-mdpi")
class PhoneAlbumReviewTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val server = JourneyServer().apply {
        artistCapture = mapOf(
            "/dn/api/v3/me" to """{"id":"listener","role":"user","library_mode":"own","adds_need_approval":true}""",
            "/dn/api/v3/library/albums/record01" to """{"id":"record01","title":"Signals","place":"on_server","track_count":1,"expected_track_count":8}"""
        )
    }
    private val pin = Pin(Kind.Album, "record01", "Signals")
    private var done = false
    private fun review(allow: Boolean) {
        val session = runBlocking { server.client("otohari").link("Phone") {}.also { it.refreshAccess() } }
        ui.setContent {
            MaterialTheme {
                AlbumBatchReview(session, listOf(pin), allow, { error("Expired") }, { done = true }, { error("Changed") })
            }
        }
    }

    @Test fun asksBeforeSpendingQuotaAndShowsPartialEdition() {
        review(true)
        ui.waitUntilExactlyOneExists(hasText("Ask to add"), 8_000)
        ui.onNodeWithText("Incomplete · 1 of 8 tracks").assertExists()
        ui.onNodeWithText("use your request quota", substring = true).assertExists()
        ui.onNodeWithText("Cancel").performClick()
        ui.runOnIdle { assertTrue(done) }
    }

    @Test fun restrictedDistributionCannotAddFromSelection() {
        review(false)
        ui.waitUntilExactlyOneExists(hasText("Done"), 8_000)
        ui.onNodeWithText("Ask to add").assertDoesNotExist()
        ui.onNodeWithText("None of these albums can be changed here.").assertExists()
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun printedSleeveIsOptionalAndRetainsPlaybackAndNavigation() {
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        lateinit var player: LibraryPlayer
        var plays = 0
        ui.setContent {
            player = remember { LibraryPlayer(ui.activity, account, false).also { it.connectQueue("test") } }
            DisposableEffect(player) { onDispose { player.release() } }
            ListeningTheme(player, ArtworkSurface(), true) {
                Column(Modifier.fillMaxSize()) {
                    PhoneAlbumHeader(account, pin, remember { AlbumDetails() }, emptyList(), 1, false, {}, null,
                        PlaylistAvailability.All, {}, ShuffleControl.Start, { done = true }, null, {}, {},
                        { plays++ }, {}, {})
                }
            }
        }
        ui.runOnIdle { assertFalse(player.preferences.needleStyle.value); player.preferences.setNeedleStyle(true) }
        ui.onNodeWithText("Signals").assertIsDisplayed()
        ui.onNodeWithText("Play").performClick()
        ui.onNodeWithContentDescription("Back").performClick()
        ui.runOnIdle {
            assertTrue(done)
            assertEquals(1, plays)
            player.preferences.setNeedleStyle(false)
        }
        ui.onNodeWithText("ALBUM").assertIsDisplayed()
    }
}
