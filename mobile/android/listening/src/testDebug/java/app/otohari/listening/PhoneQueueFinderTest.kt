package app.otohari.listening

import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.otohari.core.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w568dp-h256dp-land-mdpi")
class PhoneQueueFinderTest {
    @get:Rule val ui = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private val language = AppLanguage.de
    private val tracks = listOf("First", "Second", "First").map { Track(it, it, "Band", "Signals", "record01", 90.0) }
    private var selection: QueueHit? = null
    private var visible by mutableStateOf(true)
    private var loads = 0

    private fun open(saved: Boolean = false, scale: Float = 1.6f) {
        // The dialog has its own window, so apply font scaling to that window too.
        RuntimeEnvironment.setFontScale(scale)
        ui.setContent {
            ListeningTheme(null, ArtworkSurface(), true) {
                CompositionLocalProvider(LocalLanguage provides InterfaceLanguage(language, language) {}) {
                    if (visible) QueueFinder(tracks, index = 1, saved = saved, windowStart = if (saved) 0 else 8,
                        hasMore = !saved, loadMore = { loads++ }, close = { visible = false },
                        select = { selection = it; visible = false })
                }
            }
        }
    }

    private fun scrollTo(text: String) {
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(text))
        ui.onNodeWithText(text).assertIsDisplayed()
    }

    @Test fun pagedQueueCanCloseAfterScrollingToShortcuts() {
        open()
        scrollTo(language[InterfaceLabel.QueueLast])
        ui.onNodeWithContentDescription(language[InterfaceLabel.Close]).assertIsDisplayed().performTouchInput { click() }
        ui.onNode(isDialog()).assertDoesNotExist()
        ui.runOnIdle {
            assertNull(selection)
            assertEquals(0, loads)
        }
    }

    @Test fun savedQueueCanJumpToTheLastOccurrence() {
        open(saved = true)
        scrollTo(language[InterfaceLabel.QueueLast])
        ui.onNodeWithText(language[InterfaceLabel.QueueLast]).performTouchInput { click() }
        ui.runOnIdle { assertEquals(QueueHit(2, "First"), selection) }
    }

    @Test fun pagedSearchCanSelectAnOccurrenceInLandscape() {
        open()
        val input = ui.onNode(hasSetTextAction())
        input.performTextReplacement("#10")
        input.performImeAction()
        input.assertTextContains("#10")
        ui.onNodeWithText(language[InterfaceLabel.LoadMoreSongs]).performScrollTo().performTouchInput { click() }
        ui.waitUntilExactlyOneExists(hasText("Second"), 5000)
        scrollTo("Second")
        ui.onNodeWithText("Second").performTouchInput { click() }
        ui.runOnIdle {
            assertEquals(1, loads)
            assertEquals(QueueHit(1, "Second", 8), selection)
        }
    }

    @Test @Config(qualifiers = "w320dp-h560dp-port-mdpi")
    fun backClosesOnlyTheFinderAtDoubleTextSize() {
        open(scale = 2f)
        scrollTo(language[InterfaceLabel.QueueLast])
        ui.onNode(hasSetTextAction()).performTextReplacement("#10")
        ui.onNodeWithContentDescription(language[InterfaceLabel.Close]).assertIsDisplayed()
        ui.runOnIdle {
            val dialog = ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog
            dialog.onBackPressedDispatcher.onBackPressed()
        }
        ui.onNode(isDialog()).assertDoesNotExist()
        ui.runOnIdle { assertNull(selection) }
    }
}
