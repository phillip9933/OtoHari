package app.otohari.listening

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w320dp-h680dp-port-mdpi")
class AutomationSettingsTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun automationRequiresConfirmationAndRevokesImmediately() {
        val host = object : TaskerHost {
            override var taskerEnabled = false
            override val taskerBridge: TaskerBridge get() = error("No playback required")
        }
        ui.setContent { MaterialTheme { AutomationSettings(host) } }
        val toggle = ui.onNodeWithText("Tasker automation")
        toggle.assertIsOff().performClick()
        ui.onNodeWithText("Cancel").performClick()
        ui.runOnIdle { assertFalse(host.taskerEnabled) }
        toggle.assertIsOff().performClick()
        ui.onNodeWithText("Allow automation").performClick()
        ui.runOnIdle { assertTrue(host.taskerEnabled) }
        toggle.assertIsOn().performClick()
        toggle.assertIsOff()
        ui.runOnIdle { assertFalse(host.taskerEnabled) }
    }
}
