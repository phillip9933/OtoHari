package app.otohari.listening

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w390dp-h844dp-port-mdpi")
class PhonePlaylistFolderTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val server = JourneyServer().apply { playlistFixture = true }
    private fun open(fontScale: Float = 1f) {
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        val launch = PlaylistLaunch()
        ui.setContent {
            val player = remember { LibraryPlayer(ui.activity, account, rememberQueue = false) }
            DisposableEffect(player) { onDispose { player.release() } }
            ListeningTheme(player, ArtworkSurface(), true) {
                CompositionLocalProvider(LocalDensity provides Density(1f, fontScale)) {
                    Column(Modifier.fillMaxSize()) {
                        Library(account, player, false, true, {}, launch, false, {}, { error("Unexpected sign-out") })
                    }
                }
            }
        }
        ui.onNodeWithText("Library").performClick()
        ui.onAllNodes(hasText("Playlists") and hasClickAction()).onFirst().performClick()
        ui.waitUntilExactlyOneExists(hasText(if (fontScale == 1f) "Night stars" else "Regular list"), 10_000)
        assertEquals(0, server.folderReads)
    }

    @Test fun folderBrowseBackAndUnfilePreserveSmartPlaylistWithSameId() {
        open()
        ui.onNodeWithContentDescription("Playlist folders").performClick()
        ui.waitUntilExactlyOneExists(hasText("Personal"), 10_000)
        ui.onNodeWithText("Personal").performClick()
        ui.waitUntilExactlyOneExists(hasText("Favourites"), 10_000)
        ui.onNodeWithText("Favourites").performClick()
        ui.onNodeWithText("Folder order").assertExists()
        ui.onNode(hasText("Playlists") and hasClickAction()).assertIsDisplayed()
        ui.onNode(hasText("Personal") and hasClickAction()).assertIsDisplayed()
        ui.onNodeWithText("Regular list").assertExists()
        ui.onNodeWithText("Night stars").assertDoesNotExist()
        ui.onNodeWithContentDescription("Manage Regular list").performClick()
        ui.onNodeWithText("Move to folder").performClick()
        ui.waitUntilExactlyOneExists(hasText("Move out of folder"), 10_000)
        ui.onNodeWithText("Move here").assertIsNotEnabled()
        ui.onNodeWithText("Move out of folder").performClick()
        ui.onNodeWithText("Move here").performClick()
        ui.waitUntilExactlyOneExists(hasText("This folder is empty.", substring = true), 10_000)
        assertTrue(server.folderUnfiled)
        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithText("Personal").assertExists()
        ui.onNodeWithText("Night stars").assertDoesNotExist()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("Night stars").assertExists()
        ui.onNodeWithText("Regular list").assertExists()
        ui.onNodeWithText("Personal").assertExists()
        ui.onNodeWithContentDescription("Playlist folders").performClick()
        ui.onNodeWithText("Personal").assertDoesNotExist()
        ui.onNodeWithText("Night stars").assertExists()
        assertTrue(server.events.isEmpty())
    }

    @Test fun newFolderFromOverflowAndOlderServerFallbackKeepAll() {
        open()
        ui.onNodeWithContentDescription("More playlist options").performClick()
        ui.onNodeWithText("New folder").performScrollTo().assertIsDisplayed().performClick()
        ui.waitUntilExactlyOneExists(hasText("Create folder"), 10_000)
        ui.onNodeWithText("Create folder").assertIsNotEnabled()
        ui.onNode(hasSetTextAction() and hasText("Folder name")).performTextInput("Late night")
        ui.onNodeWithText("Create folder").assertIsEnabled()
        ui.onNodeWithText("Cancel").performClick()
        server.noFolders = true
        ui.onNodeWithContentDescription("Playlist folders").performClick()
        ui.waitUntilExactlyOneExists(hasText("Playlist folders aren’t available on this server."), 10_000)
        ui.onNodeWithText("Close").performClick()
        ui.onNodeWithContentDescription("Playlist folders").assertDoesNotExist()
        ui.onNodeWithText("Regular list").assertExists()
        ui.onNodeWithText("Night stars").assertExists()
        assertNull(server.createdPlaylist)
        assertFalse(server.folderUnfiled)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun pinFolderAndOpenItDirectlyFromHome() {
        open()
        ui.onNodeWithContentDescription("Playlist folders").performClick()
        ui.waitUntilExactlyOneExists(hasText("Personal"), 10_000)
        ui.onNodeWithText("Personal").performClick()
        ui.onNodeWithText("Favourites").performClick()
        ui.onNodeWithContentDescription("Manage folder Favourites").performClick()
        ui.waitUntilExactlyOneExists(hasText("Pin to Home"), 10_000)
        ui.onNodeWithText("Pin to Home").performClick()
        ui.onNodeWithText("Home").performClick()
        ui.waitUntilExactlyOneExists(hasText("Favourites"), 10_000)
        ui.onNodeWithText("Favourites").performClick()
        ui.waitUntilExactlyOneExists(hasText("Regular list"), 10_000)
        ui.onNodeWithText("Night stars").assertDoesNotExist()
        ui.onNodeWithText("Personal").performClick()
        ui.onNodeWithText("Favourites").assertExists()
        ui.onNodeWithText("Regular list").assertDoesNotExist()
    }

    private fun startBatch(second: String = "Second list") {
        server.createdPlaylist = "Second list"
        open()
        ui.onNodeWithText("Regular list").performScrollTo().performTouchInput { longClick() }
        ui.onNodeWithContentDescription(second).performScrollTo().performClick()
        ui.onNodeWithText("2 selected").assertExists()
        ui.onNodeWithContentDescription("More selection actions").performClick()
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun createAndFileSelectionThenBrowseFromSameList() {
        startBatch()
        ui.onNodeWithText("Move to folder").performScrollTo().assertIsEnabled().assertIsDisplayed()
            .performClick()
        ui.waitUntilExactlyOneExists(hasText("Move here"), 10_000)
        assertEquals(1, server.folderReads)
        ui.onNodeWithText("New folder").performClick()
        ui.onNode(hasSetTextAction() and hasText("Folder name")).performTextInput("Late night")
        ui.onNodeWithText("Create and move").performClick()
        ui.waitUntil(10_000) { server.folderWrites == 2 }
        ui.waitUntilDoesNotExist(hasText("Create and move"), 10_000)
        assertEquals("created", server.firstFolder)
        assertEquals("created", server.secondFolder)
        ui.onNodeWithContentDescription("Playlist folders").performClick()
        ui.waitUntilExactlyOneExists(hasText("Late night"), 10_000)
        capture("playlist-folders", "Personal")
        ui.onNodeWithText("Late night").performClick()
        ui.onNodeWithText("Regular list").assertExists()
        ui.onNodeWithText("Second list").assertExists()
        ui.onNodeWithText("Night stars").assertDoesNotExist()
        capture("playlist-breadcrumb", "Second list")
    }

    @Test fun stopAfterConflictingWriteAndReportProgress() {
        server.failSecondMove = true
        startBatch()
        ui.onNodeWithText("Move to folder").performScrollTo().assertIsEnabled().assertIsDisplayed()
            .performClick()
        ui.waitUntilExactlyOneExists(hasText("Move here"), 10_000)
        ui.onNodeWithText("Move here").assertIsNotEnabled()
        ui.onNodeWithText("Personal").performClick()
        ui.onNodeWithText("Move here").performClick()
        ui.waitUntilExactlyOneExists(hasText("Moved 1 of 2. Folders changed", substring = true), 10_000)
        assertEquals(2, server.folderWrites)
        assertEquals(1, listOf(server.firstFolder, server.secondFolder).count { it == "parent" })
        ui.onNodeWithText("Move here").assertDoesNotExist()
    }

    @Test fun mixedSelectionCannotMoveSmartPlaylistSharingId() {
        startBatch("Night stars")
        ui.onNodeWithText("Folders require regular playlists").assertIsNotEnabled()
        assertEquals(0, server.folderWrites)
    }

    private fun startMove() {
        ui.onNodeWithContentDescription("Manage Regular list").performScrollTo().assertIsDisplayed().performClick()
        ui.onNodeWithText("Move to folder").performScrollTo().performClick()
        ui.waitUntilExactlyOneExists(hasText("Move here"), 10_000)
    }

    @Test fun missingFolderSupportDuringSaveRetiresStaleChoices() {
        open()
        startMove()
        ui.onNodeWithText("Move out of folder").performClick()
        server.noFolders = true
        ui.onNodeWithText("Move here").performClick()
        ui.waitUntilExactlyOneExists(hasText("Playlist folders aren’t available on this server."), 10_000)
        ui.onNodeWithText("Move here").assertDoesNotExist()
        ui.onNodeWithText("Cancel").performClick()
        ui.onNodeWithContentDescription("Playlist folders").assertDoesNotExist()
        ui.onNodeWithText("Regular list").assertExists()
        assertFalse(server.folderUnfiled)
    }

    @Test
    @Config(qualifiers = "w568dp-h320dp-land-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun largeTextLandscapeLongFolderPathLeavesDestinationsAndMoveReachable() {
        server.parentFolderName = "Evening live recordings and sessions ".repeat(5).trim()
        org.robolectric.RuntimeEnvironment.setFontScale(1.6f)
        open(fontScale = 1.6f)
        startMove()
        capture("folder-move")
        val list = ui.onAllNodes(hasScrollToIndexAction()).onLast()
        val bounds = list.fetchSemanticsNode().boundsInRoot
        assertTrue("Destination list needs one usable row, got $bounds", bounds.height >= 48f)
        list.performScrollToNode(hasText("Move out of folder"))
        ui.onNodeWithText("Move out of folder").assertIsDisplayed().performClick()
        capture("folder-chosen")
        ui.onNodeWithText("Move here").assertIsDisplayed().assertIsEnabled().performClick()
        ui.waitUntilDoesNotExist(hasText("Move here"), 10_000)
        ui.waitUntil(10_000) { server.folderUnfiled }
        ui.onNodeWithText("Regular list").assertExists()
    }

    private fun capture(name: String, target: String = "Move here") {
        val directory = System.getenv("OTOHARI_NAV_CAPTURE") ?: return
        ui.waitForIdle()
        val view = (ui.onNodeWithText(target).fetchSemanticsNode().root as android.view.View).rootView
        val bitmap = ui.runOnIdle {
            android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888).also {
                view.draw(android.graphics.Canvas(it))
            }
        }
        java.io.File(directory, "$name.png").outputStream().use {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }
}
