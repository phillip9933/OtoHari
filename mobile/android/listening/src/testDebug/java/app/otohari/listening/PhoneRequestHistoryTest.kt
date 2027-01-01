package app.otohari.listening

import android.Manifest
import androidx.compose.foundation.background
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
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w568dp-h256dp-land-mdpi")
class PhoneRequestHistoryTest {
    @get:Rule val ui = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private val server = JourneyServer()

    private fun reply(page: Int) {
        val item = """{"album_title":"Arrival $page","artist_name":"The Slow Hours","request_kind":"album",
            "requested_at":200,"user_id":"me","status":"imported",
            "musicbrainz_id":"11111111-1111-4111-8111-111111111111"}"""
        server.artistCapture = mapOf(
            "/dn/api/v3/me" to """{"id":"me","role":"user"}""",
            "/dn/api/v3/requests/active" to """{"items":[]}""",
            "/dn/api/v3/requests/history" to """{"page":$page,"total_pages":2,"items":[$item]}"""
        )
    }

    private fun open(floating: Boolean, language: AppLanguage = AppLanguage.en) {
        val app = ui.activity.application
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        val player = LibraryPlayer(ui.activity, account, rememberQueue = false)
        val launch = PlaylistLaunch()
        reply(1)
        val delivery = RequestAlertDelivery(app)
        assertTrue(delivery.post(RequestNews(arrived = listOf("Arrival 1")), false))
        val notice = shadowOf(app.getSystemService(android.app.NotificationManager::class.java)!!)
            .getNotification(RequestAlertDelivery.PERSONAL)!!
        assertTrue(launch.receive(app, shadowOf(notice.contentIntent).savedIntent))
        delivery.clear()
        ui.setContent {
            DisposableEffect(player) { onDispose { player.release() } }
            ListeningTheme(player, ArtworkSurface(), true) {
                CompositionLocalProvider(LocalDensity provides Density(1f, 1.5f),
                    LocalLanguage provides InterfaceLanguage(language, language) {}) {
                    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
                        BrowseDock(floating, controls = {
                            Box(Modifier.fillMaxWidth().height(120.dp).testTag("dock").background(MaterialTheme.colorScheme.surface)) {
                                Text("Mini player and navigation")
                            }
                        }, allowDockedOverlay = floating) {
                            RequestList(account, player, false, true, { error("Unexpected sign-out") }, launch) {}
                        }
                    }
                }
            }
        }
        ui.waitForIdle()
        assertNull(launch.requestLane)
        ui.onNodeWithText("Active").assertDoesNotExist()
    }

    private fun capture(name: String) {
        val directory = System.getenv("OTOHARI_NAV_CAPTURE") ?: return
        ui.waitForIdle()
        val bitmap = ui.runOnIdle {
            val view = ui.activity.findViewById<android.view.View>(android.R.id.content)
            android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888).also {
                view.draw(android.graphics.Canvas(it))
            }
        }
        java.io.File(directory, "$name.png").outputStream().use {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    private fun scrollToEnd() {
        ui.onNode(hasScrollToIndexAction()).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 8000f) }
        ui.waitForIdle()
    }

    private fun visible(label: String) {
        val row = ui.onNodeWithText(label).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val dock = ui.onNodeWithTag("dock").fetchSemanticsNode().boundsInRoot
        assertTrue("$label is covered by the player $row $dock", row.bottom <= dock.top)
    }

    @Test fun floatingPlayerDoesNotCoverHistoryOrPaging() = history(true)
    @Test fun dockedPlayerDoesNotStarveTheListOfHeight() = history(false)

    @Test fun downloadFailureKeepsRecoveryAndActivityReachable() {
        open(floating = true)
        server.artistCapture = server.artistCapture + ("/dn/api/v3/downloads/tasks" to "{}")
        ui.onNodeWithText("Downloads").performTouchInput { click() }
        val message = "Couldn’t refresh DN downloads. Check your connection or server version."
        ui.waitUntilExactlyOneExists(hasText(message), 5000)
        capture("download-error")
        val list = ui.onNode(hasScrollToIndexAction()).fetchSemanticsNode().boundsInRoot
        val dock = ui.onNodeWithTag("dock").fetchSemanticsNode().boundsInRoot
        assertTrue("Download list hidden $list $dock", minOf(list.bottom, dock.top) - list.top >= 48f)
        server.artistCapture = server.artistCapture + ("/dn/api/v3/downloads/tasks" to
            """{"page":1,"page_size":30,"items":[]}""")
        visible("Retry")
        ui.onNodeWithText("Retry").performTouchInput { click() }
        ui.waitUntilExactlyOneExists(hasText("No DN downloads yet."), 5000)
        scrollToEnd()
        capture("download-recovered")
        visible("No DN downloads yet.")
        ui.onNodeWithText("Activity").performTouchInput { click() }
        ui.onNodeWithText("Activity").assertIsSelected()
    }

    @Test @Config(qualifiers = "w320dp-h480dp-port-mdpi")
    fun frenchRetryAndDownloadTabsFitANarrowWindow() {
        val language = AppLanguage.fr
        open(floating = true, language)
        server.artistCapture = server.artistCapture + ("/dn/api/v3/downloads/tasks" to "{}")
        val downloads = language[InterfaceLabel.Downloads]
        ui.onNodeWithText(downloads).performTouchInput { click() }
        val retry = language[InterfaceLabel.Retry]
        ui.waitUntilExactlyOneExists(hasText(retry), 5000)
        capture("french-narrow")
        visible(retry)
        visible(downloads)
        ui.onNodeWithText(downloads, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { get ->
                val layout = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
                assertTrue(get(layout))
                assertEquals(1, layout.single().lineCount)
                assertFalse(layout.single().hasVisualOverflow)
            }
        server.artistCapture = server.artistCapture + ("/dn/api/v3/downloads/tasks" to
            """{"page":1,"page_size":30,"items":[]}""")
        ui.onNodeWithText(retry).performTouchInput { click() }
        scrollToEnd()
        visible(language[InterfaceLabel.DNDownloadsEmpty])
        capture("french-recovered")
        ui.onNodeWithText(language[InterfaceLabel.RequestActivityTab]).performTouchInput { click() }
        ui.onNodeWithText(language[InterfaceLabel.RequestActivityTab]).assertIsSelected()
    }

    @Test fun downloadsCanPageBothWaysWithoutLosingTheDock() {
        open(floating = false)
        fun downloads(page: Int) {
            val song = """{"id":"job$page","user_id":"me","download_type":"album","artist_name":"Band",
                "album_title":"Record $page","status":"completed","source":"fixture"}"""
            server.artistCapture = server.artistCapture + ("/dn/api/v3/downloads/tasks" to
                """{"page":$page,"page_size":30,"has_more":${page == 1},"items":[$song]}""")
        }
        fun showPager(page: Int) {
            ui.waitUntil(5000) {
                scrollToEnd()
                ui.onAllNodesWithText("Page $page").fetchSemanticsNodes().isNotEmpty()
            }
            visible("Page $page")
            visible("Previous")
            visible("Next")
        }
        downloads(1)
        ui.onNodeWithText("Downloads").performTouchInput { click() }
        showPager(1)
        ui.onNodeWithText("Previous").assertIsNotEnabled()
        capture("download-pages")
        downloads(2)
        ui.onNodeWithText("Next").performTouchInput { click() }
        showPager(2)
        ui.onNodeWithText("Next").assertIsNotEnabled()
        downloads(1)
        ui.onNodeWithText("Previous").performTouchInput { click() }
        showPager(1)
    }

    private fun history(floating: Boolean) {
        open(floating)
        val style = if (floating) "floating" else "docked"
        capture("$style-start")
        val list = ui.onNode(hasScrollToIndexAction())
        val bounds = list.fetchSemanticsNode().boundsInRoot
        val dock = ui.onNodeWithTag("dock").fetchSemanticsNode().boundsInRoot
        assertTrue("No usable height above dock $bounds $dock", minOf(bounds.bottom, dock.top) - bounds.top >= 48f)
        list.performScrollToIndex(1)
        capture("$style-history")
        visible("Arrival 1")
        scrollToEnd()
        capture("$style-end")
        visible("My active")
        list.performScrollToIndex(2)
        visible("Next")
        capture("$style-pages")
        reply(2)
        ui.onNodeWithText("Next").performTouchInput { click() }
        ui.waitUntil(5000) {
            scrollToEnd()
            ui.onAllNodesWithText("My active").fetchSemanticsNodes().isNotEmpty()
        }
        list.performScrollToIndex(2)
        ui.onNodeWithText("2 / 2").assertIsDisplayed()
        visible("Previous")
        reply(1)
        scrollToEnd()
        ui.onNodeWithText("My active").performTouchInput { click() }
        list.performScrollToIndex(1)
        ui.waitUntilExactlyOneExists(hasText("Active"), 5000)
    }
}
