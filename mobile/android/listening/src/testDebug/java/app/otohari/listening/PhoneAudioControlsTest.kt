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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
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

    @Test fun graphDragCommitsOnceAndFineTuningWorksOnASmallPhone() {
        val curve = mutableStateOf(List(10) { 0 })
        var changes = 0
        ui.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    GraphicBands(curve.value) { curve.value = it; changes++ }
                }
            }
        }
        ui.onNodeWithContentDescription("Equalizer curve, 1 kHz").performTouchInput {
            swipe(Offset(16f, centerY), Offset(16f, 1f))
        }
        ui.runOnIdle {
            assertEquals(1, changes)
            assertEquals(listOf(12) + List(9) { 0 }, curve.value)
        }
        ui.onNodeWithContentDescription("Increase 31 Hz").assertIsNotEnabled()
        ui.onNodeWithContentDescription("Decrease 31 Hz").performClick()
        ui.onNodeWithText("+11 dB").assertIsDisplayed()
        ui.onNodeWithContentDescription("Equalizer curve, 31 Hz").performTouchInput {
            swipe(Offset(width - 16f, centerY), Offset(width - 16f, height - 1f))
        }
        ui.runOnIdle {
            assertEquals(11, curve.value.first())
            assertEquals(-12, curve.value.last())
        }
        ui.onNodeWithContentDescription("Decrease 16 kHz").assertIsNotEnabled()
    }

    @Test fun offlineProfileSheetsUseDraftsAndAllowFineTuning() {
        val profile = app.otohari.playback.OutputProfile.create()
        var result: app.otohari.playback.OutputProfile? = null
        ui.setContent {
            MaterialTheme {
                OutputProfileSheet(profile, "New profile", app.otohari.core.SoundSettings(), emptyList(),
                    true, true, close = {}) { result = it }
            }
        }
        ui.onNodeWithText("Save").assertIsNotEnabled()
        ui.onNode(hasSetTextAction()).performTextInput("Evening")
        ui.onNodeWithContentDescription("Increase 1 kHz").performScrollTo().performClick()
        ui.onNodeWithText("Go online to browse AutoEq profiles.").performScrollTo().assertExists()
        ui.runOnIdle { assertNull(result) }
        ui.onNodeWithText("Save").performClick()
        ui.runOnIdle {
            assertEquals("Evening", result?.alias)
            assertEquals(1, result?.curve?.levels?.get(5))
        }
    }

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
