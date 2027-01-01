package app.otohari.listening

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w568dp-h256dp-land-mdpi")
class PhoneSavedQueueReviewTest {
    @get:Rule val ui = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private val server = JourneyServer()
    private var loaded: QueueHit? = null
    private var closed = false
    private val longTitle = "Evening music in six movements · ".repeat(5) + "Finale"
    private val songs = List(500) {
        Track(if (it == 499) "song473" else "song$it", if (it == 498) longTitle else "Piece $it",
            "Band", "Record", "record", 120.0)
    }
    private val language = AppLanguage.de
    private val title = "Morning drive"
    private val position = 473
    private val row = QueueName(java.util.UUID.randomUUID(), title, songs.size + 21)
    private val notice = language[InterfaceLabel.QueueSkipMany].replace("{n}", "21")

    private fun open(index: Int = position, active: Boolean = false, scale: Float = 1.6f) {
        org.robolectric.RuntimeEnvironment.setFontScale(scale)
        val account = kotlinx.coroutines.runBlocking { server.client("otohari").link("Phone") {} }
        account.offlineOnly = true
        val player = LibraryPlayer(ui.activity, account, rememberQueue = false)
        val state = QueueSnapshot(songs, index, 57000, 0, null)
        ui.setContent {
            DisposableEffect(player) { onDispose { player.release() } }
            ListeningTheme(player, ArtworkSurface(), true) {
                CompositionLocalProvider(LocalLanguage provides InterfaceLanguage(language, language) {}) {
                    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)
                        .padding(horizontal = 20.dp).padding(top = 32.dp)) {
                        if (active) ActiveQueueStatusCard(row, row.count, false, false, language) {}
                        else QueueReview(player, true, row, state, false, { closed = true }, null, null) { loaded = it }
                    }
                }
            }
        }
    }

    private fun capture(name: String, dialog: Boolean = false) {
        val directory = System.getenv("OTOHARI_NAV_CAPTURE") ?: return
        ui.waitForIdle()
        val bitmap = ui.runOnIdle {
            val view = if (dialog) org.robolectric.shadows.ShadowDialog.getLatestDialog()!!.window!!.decorView
                else ui.activity.findViewById<android.view.View>(android.R.id.content)
            android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888).also {
                view.draw(android.graphics.Canvas(it))
            }
        }
        java.io.File(directory, "$name.png").outputStream().use {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    private fun fits(text: String) {
        ui.onNodeWithText(text, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { get ->
                val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
                assertTrue(get(layouts))
                val result = layouts.single()
                assertEquals("Unexpected wrapping of $text", 1, result.lineCount)
                val last = result.lineCount - 1
                assertFalse("$text ellipsized", result.isLineEllipsized(last))
                assertEquals("$text incomplete", text.length, result.getLineEnd(last))
                assertTrue("$text clipped horizontally", (0..last).all { result.getLineRight(it) <= result.size.width + 1 })
                assertTrue("$text clipped vertically", result.getLineBottom(last) <= result.size.height + 1)
            }
    }

    @Test fun skippedNoticePrecedesResumeAndLastSong() {
        open()
        capture("start")
        ui.onNodeWithText(notice).assertIsDisplayed()
        val list = ui.onNode(hasScrollToIndexAction())
        val area = list.fetchSemanticsNode().boundsInRoot
        assertTrue("The songs have no room $area", area.height >= 104)
        val jump = ui.onNodeWithText(language[InterfaceLabel.QueueResume])
        jump.performScrollTo()
        capture("summary")
        jump.performTouchInput { click() }
        capture("jump")
        ui.onNodeWithText("Piece $position").assertIsDisplayed()
        assertNull(loaded)
        list.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 100000f) }
        ui.onNodeWithText("Piece 499").assertIsDisplayed()
        capture("end")
        ui.onNodeWithContentDescription(language[InterfaceLabel.Back]).performTouchInput { click() }
        assertTrue(closed)
        assertNull(loaded)
    }

    @Test fun bottomOptionsLoadTheSavedOccurrence() {
        open()
        ui.onNode(hasScrollToIndexAction()).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 100000f) }
        ui.onNodeWithContentDescription(language[InterfaceLabel.QueueMenu]).performTouchInput { click() }
        capture("saved-options", dialog = true)
        ui.onNode(hasAnyAncestor(isDialog()) and hasText(language[InterfaceLabel.LoadPaused]))
            .performScrollTo().assertIsDisplayed().performTouchInput { click() }
        assertEquals(QueueHit(position, songs[position].id), loaded)
    }

    @Test fun firstSongOffersDirectLoadAndNoRedundantJump() {
        open(index = 0)
        ui.onNodeWithText(language[InterfaceLabel.QueueResume]).assertDoesNotExist()
        ui.onNodeWithText(language[InterfaceLabel.LoadPaused]).performScrollTo().assertIsDisplayed()
            .performTouchInput { click() }
        assertEquals(QueueHit(0, songs[0].id), loaded)
    }

    @Test fun anotherOccurrenceOnlyLoadsAfterConfirmation() {
        open()
        ui.onNode(hasScrollToIndexAction()).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 100000f) }
        val last = ui.onNodeWithText("Piece 499")
        last.performTouchInput { click() }
        capture("confirm", dialog = true)
        ui.onNodeWithText("500 · Piece 499 · 0:00").assertIsDisplayed()
        ui.onNodeWithText(language[InterfaceLabel.Cancel]).performTouchInput { click() }
        assertNull(loaded)
        last.performTouchInput { click() }
        ui.onNode(hasAnyAncestor(isDialog()) and hasText(language[InterfaceLabel.LoadPaused]))
            .performTouchInput { click() }
        assertEquals(QueueHit(499, songs[position].id), loaded)
    }

    @Test fun longSongKeepsBothDetailsAndLoadActionAtDoubleText() {
        open(scale = 2f)
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(499)
        ui.onNodeWithText(longTitle).assertIsDisplayed().performTouchInput { click() }
        capture("confirm-long", dialog = true)
        val label = "499 · $longTitle · 0:00"
        ui.onNodeWithText(label).assertIsDisplayed()
        val detail = ui.onNode(hasScrollAction() and hasAnyAncestor(isDialog()))
        detail.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 2000f) }
        capture("confirm-long-end", dialog = true)
        val range = detail.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange]
        assertTrue(range.value() > 0 && range.value() == range.maxValue())
        ui.onNode(hasAnyAncestor(isDialog()) and hasText(language[InterfaceLabel.LoadPaused]))
            .assertIsDisplayed().performTouchInput { click() }
        assertEquals(QueueHit(498, songs[498].id), loaded)
    }

    @Test fun queueSearchRemainsAvailableAfterAddingLoadAction() {
        open()
        ui.onNodeWithContentDescription(language[InterfaceLabel.QueueMenu]).performTouchInput { click() }
        ui.onNodeWithText(language[InterfaceLabel.FindInQueue]).performScrollTo().assertIsDisplayed()
            .performTouchInput { click() }
        ui.onNode(hasSetTextAction()).performTextReplacement("#500")
        ui.waitUntilExactlyOneExists(hasText("Piece 499"), 5000)
        ui.onNodeWithText("Piece 499").performScrollTo().performTouchInput { click() }
        ui.onNodeWithText("500 · Piece 499 · 0:00").assertIsDisplayed()
        assertNull(loaded)
    }

    @Test @Config(qualifiers = "w320dp-h568dp-port-mdpi")
    fun narrowReviewWrapsActions() {
        open()
        capture("wrapped")
        val primary = ui.onNodeWithText(language[InterfaceLabel.LoadPaused]).assertIsDisplayed()
        val jump = ui.onNodeWithText(language[InterfaceLabel.QueueResume]).assertIsDisplayed()
        assertTrue(primary.fetchSemanticsNode().boundsInRoot.bottom <= jump.fetchSemanticsNode().boundsInRoot.top)
        fits(language[InterfaceLabel.QueueResume])
        fits(language[InterfaceLabel.LoadPaused])
    }

    @Test @Config(qualifiers = "w320dp-h568dp-port-mdpi")
    fun activeQueueKeepsTheNameAndNumberReadable() {
        open(active = true)
        capture("active")
        fits(title)
        fits(language.trackCount(row.count))
    }
}
