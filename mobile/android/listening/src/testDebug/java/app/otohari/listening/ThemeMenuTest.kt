package app.otohari.listening

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.otohari.core.ArtworkScope
import app.otohari.core.DeviceTheme
import app.otohari.core.ThemePreset
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w390dp-h840dp-port-mdpi")
class ThemeMenuTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun previewsEachThemeAndKeepsArtworkChoiceIndependent() {
        val session = runBlocking { JourneyServer().client("otohari").link("fixture") {} }
        lateinit var library: LibraryPlayer
        ui.setContent {
            val player = remember { LibraryPlayer(ui.activity, session, rememberQueue = false).also {
                library = it
                it.connectQueue("theme.menu.fixture")
                it.preferences.selectTheme(DeviceTheme(ThemePreset.Dark))
                it.preferences.setArtworkScope(ArtworkScope.Off)
            } }
            DisposableEffect(player) { onDispose { player.release() } }
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ThemeSettings(session, player.preferences, { error("Session expired") }, standalone = true) {}
                }
            }
        }
        fun swatches() = ui.onAllNodesWithTag("Theme swatch", useUnmergedTree = true)
        swatches().assertCountEquals(1)
        ui.onNodeWithText("Dark").performClick()
        swatches().assertCountEquals(ThemePreset.entries.size + 1)
        ui.onNodeWithText("Light").performClick()
        swatches().assertCountEquals(1)
        ui.onNodeWithText("Album artwork background").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Off").performScrollTo().performClick()
        ui.onNodeWithText(ArtworkScope.Player.label).performClick()
        ui.runOnIdle {
            assertEquals(DeviceTheme(ThemePreset.Light), library.preferences.theme.value)
            assertEquals(ArtworkScope.Player, library.preferences.artworkScope.value)
        }
    }

    @Test fun updatesPopularTrackFlamesFromThemeSettings() {
        val server = JourneyServer().apply { flameSetting = "all" }
        val session = runBlocking { server.client("otohari").link("fixture") {} }
        lateinit var library: LibraryPlayer
        ui.setContent {
            val player = remember { LibraryPlayer(ui.activity, session, rememberQueue = false).also {
                library = it
                it.connectQueue("theme.flames.fixture")
            } }
            DisposableEffect(player) { onDispose { player.release() } }
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ThemeSettings(session, player.preferences, { error("Session expired") }, standalone = true) {}
                }
            }
        }
        ui.waitUntilExactlyOneExists(hasText("All flames"), 5000)
        ui.onNodeWithText("Popular track flames").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("All flames").performScrollTo().performClick()
        ui.onNodeWithText("Album standouts").performClick()
        ui.waitUntil(5000) { server.flameSetting == "standouts" }
    }
}
