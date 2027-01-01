package app.otohari.listening

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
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
@Config(sdk = [35], qualifiers = "w390dp-h840dp-port-mdpi")
class PhoneHomeChromeTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun menuStaysAtTrailingEdgeWithShortTitleAndOfflineBadge() {
        val offline = mutableStateOf(false)
        ui.setContent {
            MaterialTheme {
                Box(Modifier.width(340.dp).testTag("header")) {
                    PhoneHeader(offline.value, title = "Home") {}
                }
            }
        }
        for (showBadge in listOf(false, true)) {
            ui.runOnIdle { offline.value = showBadge }
            val bounds = ui.onNodeWithTag("header").getUnclippedBoundsInRoot()
            val menu = ui.onNode(hasContentDescription("Settings") and hasClickAction())
                .assertIsDisplayed().getUnclippedBoundsInRoot()
            assertEquals(bounds.right.value, menu.right.value, 1f)
        }
    }

    @Test fun libraryTitlesAreHeadingsAndLeaveNavigationToBack() {
        var backs = 0
        val tab = mutableStateOf(Destination.Albums)
        ui.setContent { MaterialTheme { LibraryCategoryHeader(BrowseSource(tab.value), back = { backs++ }) } }
        val sections = listOf(Destination.Albums, Destination.Playlists, Destination.Artists, Destination.Genres, Destination.Tracks)
        for (section in sections) {
            ui.runOnIdle { tab.value = section }
            ui.onNodeWithText(section.name).assertIsDisplayed().assert(hasNoClickAction())
                .performTouchInput { click() }
            ui.onNodeWithContentDescription("Settings").assertDoesNotExist()
            ui.onNodeWithText("Your Year").assertDoesNotExist()
            ui.onNodeWithContentDescription("Back").performClick()
        }
        ui.runOnIdle { assertEquals(sections.size, backs) }
    }

    @Test fun returnPreviewOnlyKeepsTheFirstShelfAndSixPins() {
        val picks = (1..10).map { Pick(Pin(Kind.Album, "album$it", "Title $it"), HomeShelf.Top.title) }
        assertNull(homeSwipeSample(null, picks))
        assertEquals(picks.take(6).map { it.pin }, homeSwipeSample("account", picks)?.items)
        val second = Pick(Pin(Kind.Album, "record", "Different shelf"), HomeShelf.Popular.title)
        assertEquals(listOf(picks.first().pin), homeSwipeSample("account", listOf(picks.first(), second))?.items)
    }

    @Test fun appUpdatesRequireDirectHostEvenWhenThereIsNoNewRelease() {
        val session = runBlocking { JourneyServer().client("otohari").link("Phone") {} }
        val player = LibraryPlayer(ui.activity, session, rememberQueue = true)
        player.connectQueue("test.home")
        val direct = mutableStateOf(false)
        val host = object : PhoneUpdateSettings {
            @Composable override fun availableVersion(): String? = null
            @Composable override fun UpdatePage(close: () -> Unit) {
                Dialog(onDismissRequest = close) {
                    TextButton(onClick = close) { Text("Leave updates") }
                }
            }
        }
        ui.setContent {
            DisposableEffect(player) { onDispose { player.release() } }
            CompositionLocalProvider(LocalPhoneUpdates provides (if (direct.value) host else null)) {
                MaterialTheme {
                    PhoneSettingsDirectory(session, player, rememberScrollState(), offline = false,
                        matches = emptySet(), query = "", change = {}, clear = {}, back = {}, navigate = {},
                        layoutEditor = null, downloadOptions = null, expired = {}, signOut = {}, preview = true,
                        selectedCategory = SettingsCategory.App, select = {})
                }
            }
        }
        ui.onNodeWithText("App updates").assertDoesNotExist()
        ui.runOnIdle { direct.value = true }
        ui.onNodeWithText("App updates").assertIsDisplayed().performClick()
        ui.onNodeWithText("Leave updates").assertIsDisplayed().performClick()
        ui.onNodeWithText("Leave updates").assertDoesNotExist()
    }
}
