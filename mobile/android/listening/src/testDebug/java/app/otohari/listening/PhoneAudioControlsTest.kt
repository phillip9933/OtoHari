package app.otohari.listening

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SliderDefaults
import androidx.compose.ui.graphics.lerp
import app.otohari.core.DeviceTheme
import app.otohari.core.ThemePreset
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.otohari.core.SleepDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w320dp-h568dp-port-mdpi")
class PhoneAudioControlsTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun sliderTrackUsesTheListeningPaletteAcrossThemes() {
        ui.setContent {
            for (preset in ThemePreset.entries) {
                val palette = DeviceTheme(preset).phonePalette(true)
                WithPalette(palette) {
                    assertEquals(preset.name, lerp(rgb(palette.surface), rgb(palette.muted), .28f),
                        SliderDefaults.colors().inactiveTrackColor)
                    assertEquals(preset.name, rgb(palette.accent), SliderDefaults.colors().thumbColor)
                }
            }
        }
    }

    @Test fun switchingUnitsKeepsSeparateDraftsAndWaitsForCommit() {
        var saved: SleepDraft? = null
        ui.setContent {
            MaterialTheme {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                    PhoneTimerControls(null, cancel = { error("No timer") }) { saved = it }
                }
            }
        }
        fun tap(label: String) = ui.onNodeWithText(label).performScrollTo().performClick()
        ui.onNodeWithContentDescription("90 min").assertIsDisplayed().performClick()
        ui.onNodeWithContentDescription("Increase").performClick()
        tap("Finish last track")
        tap("Tracks")
        ui.onNodeWithContentDescription("Decrease").assertIsNotEnabled()
        ui.onNodeWithText("Finish last track").assertDoesNotExist()
        ui.onNodeWithContentDescription("5 tracks").performClick()
        tap("Minutes")
        ui.onNodeWithText("91 min").assertExists()
        ui.onNodeWithText("Finish last track").assertIsOn()
        tap("Tracks")
        ui.onNodeWithText("5 tracks").assertExists()
        ui.runOnIdle { assertNull(saved) }
        tap("Start timer")
        ui.runOnIdle {
            assertEquals(5, saved?.count)
            assertEquals(false, saved?.minutes)
        }
    }

    @Test fun cancelDoesNotStartAnotherTimer() {
        var cancelled = false
        ui.setContent {
            MaterialTheme {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                    PhoneTimerControls("2 tracks", cancel = { cancelled = true }) { error("Timer replaced") }
                }
            }
        }
        ui.onNodeWithText("Replace timer").assertExists()
        ui.onNodeWithText("Cancel timer").performClick()
        ui.runOnIdle { assertEquals(true, cancelled) }
    }
}
