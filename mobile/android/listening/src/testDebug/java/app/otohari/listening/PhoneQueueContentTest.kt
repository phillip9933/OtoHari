package app.otohari.listening

import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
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
class PhoneQueueContentTest {
    @get:Rule val ui = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private val server = JourneyServer()
    private var returned = false
    private lateinit var player: LibraryPlayer
    private val language = AppLanguage.en
    private val tracks = List(30) { Track("song$it", "Track $it", "Band", "Record", "record", 120.0) }

    private fun open(floating: Boolean? = null, index: Int = 0, songs: List<Track> = tracks,
                     paged: Boolean = false, mixOnly: Boolean = false, locale: AppLanguage = language) {
        val account = kotlinx.coroutines.runBlocking { server.client("otohari").link("Phone") {} }
        account.offlineOnly = !paged
        player = LibraryPlayer(ui.activity, account, rememberQueue = false)
        player.setAutoplay(true)
        if (!paged) player.setGuestDJ(GuestDJMode.DeepCuts)
        if (songs === tracks) player.load(
            QueueName(java.util.UUID.randomUUID(), "An exceptionally long queue title on a small phone".repeat(2), tracks.size),
            QueueSnapshot(tracks, index, 0, 0, if (paged) Continuation("page-two", true, false, null, "Rock") else null))
        ui.setContent {
            var snapshot by remember { mutableStateOf(songs) }
            DisposableEffect(player) {
                val listener = object : Player.Listener {
                    override fun onEvents(p: Player, events: Player.Events) {
                        if (paged) snapshot = player.queue
                    }
                }
                player.player.addListener(listener)
                onDispose {
                    player.player.removeListener(listener)
                    player.release()
                }
            }
            ListeningTheme(player, ArtworkSurface(), true) {
                CompositionLocalProvider(LocalDensity provides Density(1f, 1.6f),
                    LocalLanguage provides InterfaceLanguage(locale, locale) {}) {
                    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).padding(horizontal = 16.dp)) {
                        if (mixOnly) {
                            Column(Modifier.verticalScroll(rememberScrollState())) {
                                GuestDJCard(player, offlineOnly = true)
                            }
                            return@Column
                        }
                        val content: @Composable ColumnScope.() -> Unit = {
                            Queue(player, snapshot, index, false, account, {}, {},
                                back = if (floating == null) ({ returned = true }) else null,
                                swipeToPlayer = floating == null) {}
                        }
                        if (floating == null) content() else BrowseDock(floating, controls = {
                            Box(Modifier.fillMaxWidth().height(120.dp).testTag("dock").background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
                                Text("Mini player and navigation")
                            }
                        }, allowDockedOverlay = floating, content = content)
                    }
                }
            }
        }
    }

    private fun capture(name: String, dialog: Boolean = false) {
        val directory = System.getenv("OTOHARI_NAV_CAPTURE") ?: return
        ui.waitForIdle()
        val bitmap = ui.runOnIdle {
            val view = if (dialog) org.robolectric.shadows.ShadowDialog.getLatestDialog()!!.window!!.decorView else ui.activity.findViewById<android.view.View>(android.R.id.content)
            android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888).also {
                view.draw(android.graphics.Canvas(it))
            }
        }
        java.io.File(directory, "$name.png").outputStream().use {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    private fun end() {
        ui.onNode(hasScrollToIndexAction()).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 1_000_000f) }
        ui.waitForIdle()
    }

    @Test fun floatingDockKeepsLastSongClear() = mainQueue(true)
    @Test fun solidDockKeepsLastSongClear() = mainQueue(false)
    private fun mainQueue(floating: Boolean) {
        open(floating)
        val dock = ui.onNodeWithTag("dock").fetchSemanticsNode().boundsInRoot
        val list = ui.onNode(hasScrollToIndexAction()).fetchSemanticsNode().boundsInRoot
        capture("queue-$floating")
        assertTrue("No room for a row $list $dock", minOf(list.bottom, dock.top) - list.top >= 48)
        end()
        capture("queue-end-$floating")
        assertTrue(ui.onNodeWithText("Track 29").assertIsDisplayed().fetchSemanticsNode().boundsInRoot.bottom <= dock.top)
    }

    @Test @Config(qualifiers = "w320dp-h568dp-port-mdpi")
    fun longMixNameLeavesBothActionsAvailable() {
        open()
        capture("mix")
        fits("Overlooked Tracks · Offline")
        ui.onNodeWithContentDescription("Switch Queue Mix").assertIsDisplayed()
        ui.onNodeWithContentDescription("Turn off Queue Mix").assertIsDisplayed().performTouchInput { click() }
        ui.onNodeWithContentDescription("Switch Queue Mix").assertDoesNotExist()
    }

    private fun fits(text: String) {
        ui.onNodeWithText(text, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { get ->
                val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
                assertTrue(get(layouts))
                val result = layouts.single()
                val last = result.lineCount - 1
                assertFalse("$text ellipsized", result.isLineEllipsized(last))
                assertEquals("$text incomplete", text.length, result.getLineEnd(last))
                assertTrue("$text clipped horizontally", (0..last).all { result.getLineRight(it) <= result.size.width + 1 })
                assertTrue("$text clipped vertically", result.getLineBottom(last) <= result.size.height + 1)
            }
    }

    @Test @Config(qualifiers = "w320dp-h568dp-port-mdpi")
    fun queueMixCardShowsCompleteExplanationsAndKeepsTheSelectedMode() {
        open(mixOnly = true)
        capture("card")
        ui.onNodeWithText("Offline Picks").performScrollTo().assertIsDisplayed()
        capture("card-end")
        fits("Queue Mix")
        fits("Overlooked Tracks")
        ui.onNodeWithText("Overlooked Tracks").assertIsSelected()
        ui.onNodeWithText("Off").performScrollTo().performTouchInput { click() }
        ui.onNodeWithText("Off").assertIsSelected()
        ui.runOnIdle { assertEquals(GuestDJMode.Off, player.guestDJ.value) }
    }

    @Test @Config(qualifiers = "w320dp-h568dp-port-mdpi")
    fun germanMixCardKeepsDisabledChoicesReadable() {
        val locale = AppLanguage.de
        open(mixOnly = true, locale = locale)
        val selected = GuestDJMode.DeepCuts.label(locale)
        ui.onNodeWithText(selected).performScrollTo().assertIsSelected()
        capture("card-de")
        // Offline cannot establish DN's sound capabilities. The six existing
        // choices remain visible and server-only choices must stay out of the card.
        GuestDJMode.entries.forEach { mode ->
            if (mode in listOf(GuestDJMode.Bridge, GuestDJMode.Freeze, GuestDJMode.Scout)) {
                ui.onNodeWithText(mode.label(locale)).assertDoesNotExist()
                return@forEach
            }
            fits(mode.label(locale))
            ui.onNodeWithText(mode.label(locale)).run {
                if (mode.requiresNetwork) assertIsNotEnabled() else assertIsEnabled()
            }
        }
        ui.onNodeWithText(GuestDJMode.Off.label(locale)).performScrollTo().performTouchInput { click() }
        ui.runOnIdle { assertEquals(GuestDJMode.Off, player.guestDJ.value) }
    }

    @Test @Config(qualifiers = "w320dp-h568dp-port-mdpi")
    fun frenchMixCanSwitchAndStopAtLargeText() {
        val locale = AppLanguage.fr
        open(locale = locale)
        val switch = locale[InterfaceLabel.QueueMixSwitch]
        ui.onNodeWithContentDescription(switch).assertIsDisplayed().performTouchInput { click() }
        ui.onNodeWithText(locale[InterfaceLabel.QueueMixTitle]).assertIsDisplayed()
        capture("picker-fr", dialog = true)
        ui.onNodeWithText(GuestDJMode.OfflineLocal.label(locale)).performScrollTo().performTouchInput { click() }
        fits(GuestDJMode.OfflineLocal.label(locale))
        capture("mix-fr")
        ui.onNodeWithContentDescription(locale[InterfaceLabel.QueueMixStop]).assertIsDisplayed().performTouchInput { click() }
        ui.onNodeWithContentDescription(switch).assertDoesNotExist()
        ui.runOnIdle { assertEquals(GuestDJMode.Off, player.guestDJ.value) }
    }

    @Test fun longQueueShowsLastSongAndReturnsToPlayer() {
        val songs = List(QueueSnapshot.RESTORE_LIMIT + 1) { Track("id$it", "Track $it", "Band", "Record", "record", 120.0) }
        open(songs = songs)
        capture("long")
        // Row zero is the controls. Jump directly to the last track so the test
        // doesn't measure ten thousand intermediate rows in a single frame.
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(songs.size)
        ui.waitForIdle()
        capture("long-end")
        ui.onNodeWithText("Track 10000").assertIsDisplayed()
        ui.onNodeWithContentDescription("Now Playing").performTouchInput { click() }
        ui.runOnIdle { assertTrue(returned) }
    }

    @Test fun pagingFailureKeepsRetryAtTheLastSong() {
        open(floating = true, paged = true)
        end()
        ui.onNodeWithText("Load more songs").assertIsDisplayed().performTouchInput { click() }
        ui.waitUntilExactlyOneExists(hasText("Retry loading songs"), 5000)
        capture("retry")
        val retry = ui.onNodeWithText("Retry loading songs").assertIsDisplayed()
        val dock = ui.onNodeWithTag("dock").fetchSemanticsNode().boundsInRoot
        assertTrue(retry.fetchSemanticsNode().boundsInRoot.bottom <= dock.top)
        assertEquals(1, server.pageReads.size)
        retry.performTouchInput { click() }
        ui.waitUntil(5000) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
                .idleFor(10, java.util.concurrent.TimeUnit.MILLISECONDS)
            server.pageReads.size == 2
        }
        server.finishRefill()
        ui.waitUntil(5000) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
                .idleFor(10, java.util.concurrent.TimeUnit.MILLISECONDS)
            player.queueRefill.value == null
        }
        ui.runOnIdle {
            assertEquals(31, player.queue.size)
            assertEquals("Next song", player.queue.last().title)
            assertEquals(2, server.pageReads.size)
        }
        end()
        ui.onNodeWithText("Next song").assertIsDisplayed()
        capture("refill")
        ui.runOnIdle {
            assertEquals(0, player.player.currentMediaItemIndex)
            assertFalse(player.player.playWhenReady)
        }
    }

    @Test fun emptyQueueKeepsTheOfflineHintReachable() {
        open(floating = false, songs = emptyList())
        val hint = ui.onNodeWithText(language[InterfaceLabel.EmptyQueueHint])
        hint.performScrollTo().assertIsDisplayed()
        capture("empty")
    }

    @Test fun selectionKeepsRowsVisibleAndCancelsWithoutPlayback() {
        open(floating = true)
        end()
        ui.onNodeWithText("Track 29").performTouchInput { longClick() }
        capture("selection")
        ui.onNodeWithText("1 selected").assertIsDisplayed()
        val row = ui.onNodeWithContentDescription("Track 29").assertIsSelected().fetchSemanticsNode().boundsInRoot
        val dock = ui.onNodeWithTag("dock").fetchSemanticsNode().boundsInRoot
        assertTrue("Selected song covered $row $dock", minOf(row.bottom, dock.top) - row.top >= 48f)
        ui.onNodeWithContentDescription("Select loaded").performTouchInput { click() }
        ui.onNodeWithText("30 selected").assertIsDisplayed()
        ui.onNodeWithContentDescription("More selection actions").performTouchInput { click() }
        ui.onNodeWithText("Play").assertIsDisplayed()
        ui.onNodeWithText("Add to queue").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Play").performScrollTo().performTouchInput { click() }
        ui.onNodeWithText("Some songs are no longer downloaded.").assertIsDisplayed()
        capture("selection-error", dialog = true)
        ui.onNodeWithText("Close").performTouchInput { click() }
        ui.onNodeWithContentDescription("Track 29").assertIsSelected()
        ui.onNodeWithContentDescription("Cancel selection").performTouchInput { click() }
        ui.onNodeWithText("Track 29").assertIsDisplayed()
        ui.runOnIdle { assertFalse(player.player.playWhenReady) }
    }

    @Test fun findAndJumpReturnTheRightPositionWithoutPlayback() {
        org.robolectric.RuntimeEnvironment.setFontScale(1.6f)
        open(floating = false, index = 7)
        ui.onNodeWithText("Track 7").assertIsDisplayed()
        capture("playing")
        fun action(label: InterfaceLabel) {
            ui.onNodeWithContentDescription(language[InterfaceLabel.QueueMenu]).performTouchInput { click() }
            capture("options", dialog = true)
            val target = ui.onNodeWithText(language[label])
            target.performScrollTo().assertIsDisplayed()
            capture("options-$label", dialog = true)
            target.performTouchInput { click() }
            ui.waitForIdle()
        }
        action(InterfaceLabel.FindInQueue)
        ui.onNode(hasSetTextAction()).performTextInput("#25")
        val hit = hasText("Track 24") and hasAnyAncestor(isDialog())
        ui.waitUntilExactlyOneExists(hit, 5000)
        ui.onNode(hit).performScrollTo().assertIsDisplayed().performClick()
        ui.onNodeWithText("Track 24").assertIsDisplayed()
        capture("hit")
        action(InterfaceLabel.QueueJump)
        ui.onNodeWithText("Track 7").assertIsDisplayed()
        ui.runOnIdle {
            assertEquals(7, player.player.currentMediaItemIndex)
            assertFalse(player.player.playWhenReady)
        }
    }
}
