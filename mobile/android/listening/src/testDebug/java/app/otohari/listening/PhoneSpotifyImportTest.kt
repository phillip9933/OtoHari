package app.otohari.listening

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h780dp-port-mdpi")
class PhoneSpotifyImportTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val server = JourneyServer().apply {
        spotifyListing = """
            {"playlists":[
                {"id":"spotifyA","name":"Morning","track_count":10,"owner":"Me","synced":false,"imported_playlist_id":"existing"},
                {"id":"spotifyB","name":"Evening","track_count":3,"owner":"Me","synced":true,"imported_playlist_id":"auto"}],
             "liked_songs":{"access":"ready","track_count":null,"synced":false,"imported_playlist_id":null}}
        """.trimIndent()
    }
    private var imports = 0
    private fun start(play: Boolean = false) {
        val session = runBlocking { server.client("otohari").link("Phone") {} }
        val policy: (() -> String)? = if (play) ({ "Policy" }) else null
        ui.setContent {
            CompositionLocalProvider(LocalPlayPolicy provides policy, LocalTelevision provides false) {
                MaterialTheme {
                    PlaylistImportButton(session, { error("Unexpected sign-out") }, false) { imports++ }
                }
            }
        }
        ui.onNodeWithText("Import").performClick()
        ui.onNodeWithText("Choose file").assertExists()
    }

    @Test fun userReviewsListBeforeReplacementAndOnlyQueuesOnce() {
        start()
        ui.onNodeWithText("Spotify").performClick()
        ui.onNodeWithText("Show playlists").assertExists()
        assertEquals(0, server.spotifyReads)
        ui.onNodeWithText("Show playlists").performClick()
        ui.waitUntilExactlyOneExists(hasText("Morning"), 10_000)
        ui.onNodeWithText("Liked Songs").assertExists()
        ui.onNodeWithText("Evening").performClick()
        ui.onNodeWithText("Sync now").assertExists()
        ui.onNodeWithText("Back").performClick()
        ui.onNodeWithText("Morning").performClick()
        ui.onNodeWithText("Songs you added manually", substring = true).assertExists()
        assertNull(server.spotifyPost)
        ui.onNodeWithText("Replace tracks").performClick()
        ui.waitUntilExactlyOneExists(hasText("Import queued"), 10_000)
        assertEquals("/dn/api/v3/acquire/spotify/playlists/spotifyA/import", server.spotifyPost)
        assertEquals(1, imports)
        assertEquals(2, server.spotifyReads)
        ui.onNodeWithText("Done").performClick()
    }

    @Test fun playKeepsFileImportOnly() {
        start(play = true)
        ui.onNodeWithText("Spotify").assertDoesNotExist()
        ui.onNodeWithText("Create from file").assertExists()
        assertEquals(0, server.spotifyReads)
        assertNull(server.spotifyPost)
    }
}
