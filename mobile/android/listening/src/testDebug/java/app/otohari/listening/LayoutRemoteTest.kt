package app.otohari.listening

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.otohari.core.LayoutTarget
import app.otohari.playback.PlaybackPreferences
import org.junit.Assert.assertTrue
import app.otohari.core.SeekStyle
import app.otohari.core.TimelineOptions
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-television-mdpi")
class LayoutRemoteTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    private fun press(key: Key) {
        ui.onRoot().performKeyInput { pressKey(key) }
        ui.waitForIdle()
    }

    private fun back() {
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.waitForIdle()
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneEditorUsesActiveBarAndProtectsEditsOnExitAndSwitch() {
        val session = kotlinx.coroutines.runBlocking { JourneyServer().client("otohari").link("Phone") {} }
        val player = app.otohari.playback.LibraryPlayer(ui.activity, session, rememberQueue = true)
        player.connectQueue("test.timeline")
        val prefs = player.preferences
        val profile = LayoutTarget.PhonePortrait
        prefs.setTimeline(TimelineOptions(SeekStyle.Animated))
        var closed = false
        ui.setContent {
            androidx.compose.runtime.DisposableEffect(player) { onDispose { player.release() } }
            MaterialTheme { GridEditor(prefs, profile, false) { closed = true } }
        }
        fun click(title: String) = ui.onNodeWithText(title).performClick()
        click("Add item")
        click("Category")
        click("Artwork & widgets")
        ui.onNodeWithText("Clock").performScrollTo().assertHasClickAction()
        click("Cancel")
        click("Selected item")
        ui.onNodeWithText("Playback position").performScrollTo().performClick()
        click("Edit item")
        ui.onNodeWithText("Animated wave").performScrollTo().assertIsDisplayed()
        click("Seek style")
        click("Glow")
        click("Apply item")
        click("Exit")
        click("Cancel")
        assertTrue(!closed && prefs.grids.value.isEmpty())
        click("Screen")
        click("Tablet portrait")
        click("Save changes")
        assertTrue(prefs.grids.value[profile]?.item(app.otohari.core.PlayerField.Timeline)?.timeline?.style == SeekStyle.Glow)
        assertTrue(prefs.layoutOverride.value == null && prefs.grids.value.size == 1)
        ui.onNodeWithText("Tablet portrait").assertIsDisplayed()
        click("Selected item")
        ui.onNodeWithText("Playback position").performScrollTo().performClick()
        click("Edit item")
        ui.onNodeWithText("Glow").performScrollTo().assertIsDisplayed()
        click("Seek style")
        click("LCD")
        click("Apply item")
        back()
        click("Discard changes")
        ui.runOnIdle {
            assertTrue(closed && prefs.grids.value.size == 1)
            assertTrue(prefs.draft(LayoutTarget.TabletPortrait) == null)
            assertTrue(prefs.timeline.value.style == SeekStyle.Animated)
        }
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun applyingSongWaveformChangesOnlyTheTimelineAndSurvivesReopening() {
        val session = kotlinx.coroutines.runBlocking { JourneyServer().client("otohari").link("Phone") {} }
        val owner = "test.waveform"
        val player = app.otohari.playback.LibraryPlayer(ui.activity, session, rememberQueue = true)
        player.connectQueue(owner)
        val prefs = player.preferences
        val profile = LayoutTarget.PhonePortrait
        val initial = profile.playerGrid(prefs.grids.value, prefs.timeline.value)
        var closed = false
        ui.setContent {
            androidx.compose.runtime.DisposableEffect(player) { onDispose { player.release() } }
            MaterialTheme { GridEditor(prefs, profile, false) { closed = true } }
        }
        fun click(title: String) = ui.onNodeWithText(title).performClick()
        click("Selected item")
        ui.onNodeWithText("Playback position").performScrollTo().performClick()
        click("Edit item")
        click("Seek style")
        ui.onNodeWithText("Song waveform").performScrollTo().performClick()
        click("Apply item")
        assertTrue(prefs.grids.value.isEmpty())
        click("Apply layout")
        ui.runOnIdle {
            assertTrue(closed && prefs.draft(profile) == null)
            val reopened = app.otohari.playback.LibraryPlayer(ui.activity, session, rememberQueue = true)
            try {
                reopened.connectQueue(owner)
                val saved = requireNotNull(profile.resolve(reopened.preferences.grids.value))
                assertTrue(saved.usesWaveform)
                assertTrue(saved.tiles.filterNot { it.field.progress } == initial.tiles.filterNot { it.field.progress })
                assertTrue(saved.tiles == profile.playerGrid(reopened.preferences.grids.value, TimelineOptions()).tiles)
            } finally { reopened.release() }
        }
    }

    @Test @Config(qualifiers = "w760dp-h360dp-land-mdpi")
    fun phoneLandscapeKeepsTransferReachableAndSavesOnlyTheChosenScreen() {
        val session = kotlinx.coroutines.runBlocking { JourneyServer().client("otohari").link("Phone") {} }
        val player = app.otohari.playback.LibraryPlayer(ui.activity, session, rememberQueue = true)
        player.connectQueue("test.landscape")
        val prefs = player.preferences
        var closed = false
        ui.setContent {
            androidx.compose.runtime.DisposableEffect(player) { onDispose { player.release() } }
            MaterialTheme { GridEditor(prefs, windowTarget(false), false) { closed = true } }
        }
        ui.onNodeWithText("Phone landscape").assertIsDisplayed()
        ui.onNodeWithText("Layout library").performScrollTo().performClick()
        ui.onNodeWithContentDescription("Import or share layout").performClick()
        ui.onNodeWithText("Share draft").assertIsDisplayed()
        ui.onNodeWithContentDescription("Back to editing").performClick()
        ui.onNodeWithText("Screen").performClick()
        ui.onNodeWithText("Tablet landscape").performScrollTo().performClick()
        ui.onNodeWithText("Selected item").performClick()
        ui.onNodeWithText("Playback position").performScrollTo().performClick()
        ui.onNodeWithText("Edit item").performScrollTo().performClick()
        ui.onNodeWithText("Seek style").performScrollTo().performClick()
        ui.onNodeWithText("Animated wave").performScrollTo().performClick()
        ui.onNodeWithText("Apply item").performClick()
        ui.onNodeWithText("Exit").performClick()
        ui.onNodeWithText("Save changes").performClick()
        ui.runOnIdle {
            assertTrue(closed && prefs.layoutOverride.value == null)
            assertTrue(prefs.grids.value.keys == setOf(LayoutTarget.TabletLandscape))
            assertTrue(prefs.grids.value.values.single().item(app.otohari.core.PlayerField.Timeline)?.timeline?.style == SeekStyle.Animated)
        }
    }

    @Test @Config(qualifiers = "w1000dp-h1000dp-port-mdpi")
    fun resizingPreservesCategoryAndPendingEditOnOriginalScreen() {
        val session = kotlinx.coroutines.runBlocking { JourneyServer().client("otohari").link("Phone") {} }
        val player = app.otohari.playback.LibraryPlayer(ui.activity, session, rememberQueue = true)
        player.connectQueue("test.window")
        val prefs = player.preferences
        val window = mutableStateOf(IntSize(390, 840))
        ui.setContent {
            androidx.compose.runtime.DisposableEffect(player) { onDispose { player.release() } }
            val size = window.value
            val bounds = object : WindowInfo by LocalWindowInfo.current {
                override val containerSize = size
            }
            CompositionLocalProvider(LocalWindowInfo provides bounds) {
                Box(Modifier.requiredSize(size.width.dp, size.height.dp)) {
                    MaterialTheme { GridEditor(prefs, windowTarget(false), false) {} }
                }
            }
        }
        fun tap(title: String) = ui.onNodeWithText(title).assertIsDisplayed().performTouchInput { click() }
        tap("Add item")
        tap("Category")
        ui.onNodeWithText("Artwork & widgets").performClick()
        ui.runOnIdle { window.value = IntSize(760, 360) }
        ui.onNodeWithText("Artwork & widgets").assertIsDisplayed()
        ui.onNodeWithText("Fireplace").performScrollTo().performClick()
        tap("Cancel")
        ui.onNodeWithText("Artwork & widgets").assertIsDisplayed()
        ui.onNodeWithText("Fireplace").performScrollTo().performClick()
        ui.runOnIdle { window.value = IntSize(800, 900) }
        tap("Apply item")
        ui.onNodeWithText("Phone portrait").assertIsDisplayed()
        tap("Apply layout")
        ui.runOnIdle {
            assertTrue(prefs.grids.value.keys == setOf(LayoutTarget.PhonePortrait))
            assertTrue(prefs.grids.value.values.single().item(app.otohari.core.PlayerField.Fireplace) != null)
        }
    }

    private fun focusFirstTrackItemWithRemote() {
        repeat(2) { press(Key.DirectionDown) }
        press(Key.DirectionRight)
        ui.onNodeWithText("Add item").assertIsFocused()
        press(Key.DirectionCenter)
        ui.onNodeWithText("Category").assertIsFocused()
        press(Key.DirectionCenter)
        ui.onNode(isPopup()).performKeyInput { pressKey(Key.DirectionDown) }
        ui.onNodeWithText("Track information").assertIsFocused()
        ui.onNode(isPopup()).performKeyInput { pressKey(Key.DirectionCenter) }
        ui.onNodeWithText("Category").assertIsFocused()
        press(Key.DirectionDown)
    }

    @Test fun addCategoryAndReturnWithRemote() {
        val prefs = PlaybackPreferences(ui.activity)
        ui.setContent {
            val input = LocalInputModeManager.current
            LaunchedEffect(Unit) { input.requestInputMode(InputMode.Keyboard) }
            MaterialTheme { GridEditor(prefs, LayoutTarget.TV, true) { error("Unexpected exit") } }
        }
        focusFirstTrackItemWithRemote()
        // The TV preset already shows the album, so focus skips to custom text.
        ui.onNodeWithText("Custom text").assertIsFocused()
        back()
        ui.onNodeWithText("Add item").assertIsFocused()
        ui.onNodeWithText("Undo").assertDoesNotExist()
        assertTrue(prefs.grids.value.isEmpty())
    }

    @Test fun addAlbumToSavedWideLayoutWithRemote() {
        // A saved wide grid has a queue panel and no album field.
        val session = kotlinx.coroutines.runBlocking { JourneyServer().client("otohari").link("TV") {} }
        val player = app.otohari.playback.LibraryPlayer(ui.activity, session, rememberQueue = true)
        player.connectQueue("test.tv.wide")
        val prefs = player.preferences
        val original = app.otohari.core.PlayerGrid.starter(wide = true)
        prefs.saveGrid(LayoutTarget.TV, original)
        ui.setContent {
            androidx.compose.runtime.DisposableEffect(player) { onDispose { player.release() } }
            val input = LocalInputModeManager.current
            LaunchedEffect(Unit) { input.requestInputMode(InputMode.Keyboard) }
            MaterialTheme { GridEditor(prefs, LayoutTarget.TV, true) { error("Unexpected exit") } }
        }
        focusFirstTrackItemWithRemote()
        ui.onNodeWithText("Album").assertIsFocused()
        press(Key.DirectionCenter)
        ui.onNodeWithText("Cancel").assertIsFocused()
        ui.onNodeWithText("Applying this item will shorten the queue panel.").assertIsDisplayed()
        back()
        ui.onNodeWithText("Album").assertIsFocused()
        back()
        ui.onNodeWithText("Add item").assertIsFocused()
        ui.onNodeWithText("Undo").assertDoesNotExist()
        press(Key.DirectionCenter)
        press(Key.DirectionDown)
        press(Key.DirectionCenter)
        press(Key.DirectionRight)
        ui.onNodeWithText("Apply item").assertIsFocused()
        press(Key.DirectionCenter)
        ui.onNodeWithText("Add item").assertIsFocused()
        ui.onNodeWithText("Undo").assertExists()
        assertTrue(prefs.grids.value[LayoutTarget.TV] == original)
    }

    @Test fun offlineBrowsePreviewReturnApplyAndUndoWithRemote() {
        val prefs = PlaybackPreferences(ui.activity)
        ui.setContent {
            val input = LocalInputModeManager.current
            LaunchedEffect(Unit) { input.requestInputMode(InputMode.Keyboard) }
            MaterialTheme { GridEditor(prefs, LayoutTarget.TV, true) { error("Unexpected exit") } }
        }
        ui.onNodeWithText("Layout library").assertIsFocused()
        press(Key.DirectionCenter)
        ui.onNodeWithText("On device").assertIsFocused()
        ui.onNodeWithText("From 1.8").assertDoesNotExist()
        press(Key.DirectionDown)
        ui.onNodeWithText("All").assertIsFocused()
        press(Key.DirectionDown)
        ui.onNodeWithText("Starter").assertIsFocused()
        press(Key.DirectionDown)
        ui.onNodeWithText("Cassette deck").assertIsFocused()
        press(Key.DirectionCenter)
        ui.onNodeWithText("Apply to draft").assertIsFocused()
        back()
        ui.onNodeWithText("Cassette deck").assertIsFocused().assertIsDisplayed()
        repeat(2) { press(Key.DirectionDown) }
        ui.onNodeWithText("Portable CD player").assertIsFocused()
        repeat(2) { press(Key.DirectionRight) }
        ui.onNodeWithText("Halo turntable").assertIsFocused()
        press(Key.DirectionCenter)
        ui.onNodeWithText("Apply to draft").assertIsFocused()
        back()
        ui.onNodeWithText("Halo turntable").assertIsFocused().assertIsDisplayed()
        press(Key.DirectionRight)
        ui.onNodeWithText("Fireplace").assertIsFocused()
        press(Key.DirectionCenter)
        ui.onNodeWithText("Apply to draft").assertIsFocused()
        back()
        ui.onNodeWithText("Fireplace").assertIsFocused().assertIsDisplayed()
        press(Key.DirectionCenter)
        press(Key.DirectionCenter)
        ui.onNodeWithText("Layout library").assertIsFocused()
        press(Key.DirectionDown)
        press(Key.DirectionRight)
        ui.onNodeWithText("Undo").assertIsFocused()
        press(Key.DirectionCenter)
        ui.onNodeWithText("Redo").assertExists()
        assertTrue(prefs.grids.value.isEmpty())
    }
}
