package app.otohari.listening

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w1280dp-h720dp-land-television-mdpi")
class FireplacePlayerTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun barePortraitScene() = bareScene(false)

    @Test @Config(qualifiers = "w880dp-h390dp-land-mdpi")
    fun bareLandscapeScene() = bareScene(true)

    private fun bareScene(wide: Boolean) {
        val account = runBlocking { JourneyServer().client("otohari").link("phone") {} }
        val track = Track("1", "Midnight Lines", "Mira", "Night Signals", "record", 180.0)
        val base = PlayerGrid.fireplace(wide)
        val scene = base.tiles.filterNot { it.field == PlayerField.Fireplace }.fold(base) { grid, tile ->
            requireNotNull(grid.removing(tile.field))
        }
        var closed = false
        ui.setContent {
            val player = remember { LibraryPlayer(ui.activity, account, rememberQueue = false) }
            DisposableEffect(player) { onDispose { player.release() } }
            MaterialTheme {
                GridPlayer(scene, account, player, track, listOf(track), 0, playing = true, television = false,
                    active = false, lyricPanel = remember { LyricPanel(LyricsMode.Sheet, false) }, lyrics = {},
                    actions = {}, showQueue = {}, rate = {}, feedbackChanged = {}, settings = {},
                    timer = {}, close = { closed = true }, playlist = {}, soundMix = {}, follow = { _, _ -> })
            }
        }
        ui.onAllNodes(hasClickAction()).assertCountEquals(0)
        val dismiss = androidx.compose.ui.semantics.SemanticsActions.Dismiss
        ui.onNode(SemanticsMatcher.keyIsDefined(dismiss)).performSemanticsAction(dismiss)
        ui.runOnIdle { check(closed) }
    }

    @Test fun stillSceneKeepsTheTrackAndControlsAvailable() {
        val account = runBlocking { JourneyServer().client("otohari-tv").link("TV") {} }
        val track = Track("1", "Midnight Lines", "Mira", "Night Signals", "record", 180.0)
        val base = PlayerGrid.fireplace(true)
        val fire = requireNotNull(base.item(PlayerField.Fireplace))
        val grid = requireNotNull(base.putting(fire.copy(decorations = Decorations.Always, still = true)))
        var opened = false
        ui.setContent {
            val input = LocalInputModeManager.current
            LaunchedEffect(Unit) { input.requestInputMode(InputMode.Keyboard) }
            val player = remember { LibraryPlayer(ui.activity, account, rememberQueue = false) }
            DisposableEffect(player) { onDispose { player.release() } }
            MaterialTheme {
                GridPlayer(grid, account, player, track, listOf(track), 0, playing = true, television = true,
                    active = true, lyricPanel = remember { LyricPanel(LyricsMode.Sheet, true) }, lyrics = {},
                    actions = { opened = true }, showQueue = {}, rate = {}, feedbackChanged = {}, settings = {},
                    timer = {}, close = {}, playlist = {}, soundMix = {}, follow = { _, _ -> })
            }
        }
        ui.onNodeWithText(track.title).assertIsDisplayed()
        ui.onNodeWithText(track.artist).assertIsDisplayed()
        fun focused(label: String) = ui.onNodeWithContentDescription(label).assertIsDisplayed().assertIsFocused()
        fun press(key: Key) {
            ui.onRoot().performKeyInput { pressKey(key) }
            ui.waitForIdle()
        }
        focused("Pause")
        System.getenv("OTOHARI_HEARTH_CAPTURE")?.let { path ->
            val bitmap = ui.runOnIdle {
                val view = ui.activity.findViewById<android.view.View>(android.R.id.content)
                Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also {
                    view.draw(android.graphics.Canvas(it))
                }
            }
            java.io.File(path).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        press(Key.DirectionLeft)
        focused("Previous")
        press(Key.DirectionRight)
        focused("Pause")
        press(Key.DirectionRight)
        focused("Next")
        press(Key.DirectionRight)
        focused("More actions")
        press(Key.DirectionCenter)
        ui.runOnIdle { check(opened) }
    }
}
