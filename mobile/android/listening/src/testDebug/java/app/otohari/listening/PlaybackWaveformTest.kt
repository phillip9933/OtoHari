package app.otohari.listening

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.otohari.core.SeekStyle
import app.otohari.core.TimelineOptions
import app.otohari.core.Track
import app.otohari.playback.LibraryPlayer
import app.otohari.playback.WaveformProgress
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h780dp-port-mdpi")
class PlaybackWaveformTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun waveformStatesKeepTheSliderAndTheSelectedStyle() {
        val account = runBlocking { JourneyServer().client("otohari").link("Phone") {} }
        val song = Track("1", "Midnight Lines", "Mira", "Night Signals", "record", 180.0)
        var result by mutableStateOf<PlaybackWaveform?>(null)
        ui.setContent {
            val library = remember { LibraryPlayer(ui.activity, account, rememberQueue = false) }
            DisposableEffect(library) { onDispose { library.release() } }
            MaterialTheme {
                val waveform = result ?: waveformPeaks(library, song, 180000, active = true)
                SeekRow(library, song, true, true, 45000, 180000, 60000, true,
                    TimelineOptions(SeekStyle.Waveform), waveform)
            }
        }
        fun checkSlider(status: String) {
            ui.onNodeWithContentDescription("Track position").assertIsDisplayed()
                .assert(hasStateDescription("0:45 / 3:00, $status"))
                .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
        }
        checkSlider("Play for waveform")
        for (status in listOf("Loading waveform…", "No waveform")) {
            ui.runOnIdle { result = PlaybackWaveform(status = status) }
            checkSlider(status)
            ui.onNodeWithText(status, useUnmergedTree = true).assertIsDisplayed()
        }
        ui.runOnIdle { result = WaveformProgress.Reading(50).display() }
        checkSlider("Reading audio · 50%")
        ui.runOnIdle { result = WaveformProgress.Decoding(List(56) { .3f }).display() }
        checkSlider("Analyzing · 50%")
        ui.onNodeWithText("Loading waveform…", useUnmergedTree = true).assertDoesNotExist()
        ui.runOnIdle { result = PlaybackWaveform(List(112) { it / 112f }) }
        checkSlider("Song waveform")
        ui.onNodeWithText("No waveform", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun transientZeroLengthAndInactiveTransitionDoNotLatchNoWaveform() {
        val account = runBlocking { JourneyServer().client("otohari").link("Phone") {} }
        val first = Track("1", "Midnight Lines", "Mira", "Night Signals", "record", 180.0)
        val second = Track("2", "Second Light", "Mira", "Night Signals", "record", 180.0)
        var track by mutableStateOf(first)
        var length by mutableLongStateOf(0L)
        var active by mutableStateOf(false)
        ui.setContent {
            val library = remember { LibraryPlayer(ui.activity, account, rememberQueue = false) }
            DisposableEffect(library) { onDispose { library.release() } }
            MaterialTheme {
                val waveform = waveformPeaks(library, track, length, active = active)
                SeekRow(library, track, true, length > 0, 0, length, 0, active,
                    TimelineOptions(SeekStyle.Waveform), waveform)
            }
        }
        // Track transitions while inactive and length is momentarily 0L.
        ui.runOnIdle { track = second; length = 0L; active = false }
        ui.onNodeWithText("No waveform", useUnmergedTree = true).assertDoesNotExist()
        // Becoming active with a valid length recovers cleanly to Play for waveform (not stuck on No waveform).
        ui.runOnIdle { active = true; length = 180000L }
        ui.onNodeWithContentDescription("Track position").assertIsDisplayed()
            .assert(hasStateDescription("0:00 / 3:00, Play for waveform"))
        ui.onNodeWithText("No waveform", useUnmergedTree = true).assertDoesNotExist()
    }
}
