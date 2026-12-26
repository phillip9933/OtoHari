package app.otohari.listening

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import app.otohari.core.Track
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w360dp-h640dp-port-mdpi")
class PhonePlayerMenuTest {
    @get:Rule val ui = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private var actions = 0
    private var dismissals = 0
    private var visualizerOpens = 0

    private fun open() {
        ui.setContent {
            MaterialTheme {
                PhonePlayerMenu(
                    track = Track("id", "Northbound", "The Slow Hours", "Signals", "album"),
                    dismiss = { dismissals++ },
                    artwork = {},
                    feedback = {},
                    queueBar = {},
                    songActions = {
                        repeat(18) { index ->
                            MenuAction(false, R.drawable.oh_list_music, "Action $index") { actions++ }
                        }
                    },
                    mixActions = {},
                    audioActions = {
                        PlayerVisualizerRow { visualizerOpens++ }
                        MenuSectionCard {
                            Text("Keep screen on", Modifier.height(48.dp))
                        }
                    },
                    edit = {},
                    collapse = null
                )
            }
        }
        ui.waitForIdle()
    }

    @Test fun holdAndScrollOverActionsDoesNotPullOrDismissTheSheet() {
        open()
        val title = ui.onNodeWithText("Northbound")
        val header = title.fetchSemanticsNode().boundsInRoot
        val rows = ui.onNode(hasScrollAction())
        rows.performTouchInput {
            down(center)
            advanceEventTime(650)
            repeat(6) { moveBy(Offset(0f, -20f), 32) }
            moveBy(Offset.Zero, 160)
            up()
        }
        ui.waitForIdle()
        ui.onNodeWithText("Action 0").assertIsNotDisplayed()
        assertEquals(header, title.fetchSemanticsNode().boundsInRoot)
        // Reverse through the first row and hold the finger down beyond it.
        rows.performTouchInput {
            down(center)
            advanceEventTime(650)
            repeat(12) { moveBy(Offset(0f, 20f), 32) }
        }
        ui.waitForIdle()
        ui.onNodeWithText("Action 0").assertIsDisplayed()
        assertEquals(header, title.fetchSemanticsNode().boundsInRoot)
        rows.performTouchInput { up() }
        ui.waitForIdle()
        assertEquals(0, actions)
        assertEquals(0, dismissals)
        ui.onNodeWithText("Action 0").performClick()
        assertEquals(1, actions)
    }

    @Test fun visualizerHasItsOwnTapTargetAboveTheScreenSwitch() {
        open()
        ui.onNodeWithText("Audio").performClick()
        val row = ui.onNodeWithText("Playback visualizer").assertIsDisplayed().assertHasClickAction()
        val next = ui.onNodeWithText("Keep screen on")
        val bounds = row.fetchSemanticsNode().boundsInRoot
        assertTrue(bounds.height >= 48f)
        assertTrue(next.fetchSemanticsNode().boundsInRoot.top - bounds.bottom >= 12f)
        row.performTouchInput { click(centerRight - Offset(12f, 0f)) }
        assertEquals(1, visualizerOpens)
        assertEquals(0, dismissals)
    }
}
