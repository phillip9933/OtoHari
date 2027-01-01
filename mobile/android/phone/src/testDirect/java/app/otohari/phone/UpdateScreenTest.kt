package app.otohari.phone

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.activity.compose.setContent
import org.robolectric.Robolectric
import org.junit.After
import io.github.phillip9933.appupdater.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w390dp-h840dp-port-mdpi")
class UpdateScreenTest {
    @get:Rule val ui = createEmptyComposeRule()
    private val host by lazy { Robolectric.buildActivity(ComponentActivity::class.java).setup() }

    @After fun closeHost() { host.pause().stop().destroy() }
    private val release = AndroidUpdateRelease("android-v2.1.0", "New demo features", "otohari-android-2.1.0.apk",
        "https://example.invalid", 4096, null, null)
    private var state by mutableStateOf(UpdateState(installedVersion = "2.0.0", available = release, offer = true))
    private var allowed by mutableStateOf(false)
    private val clicks = mutableListOf<String>()
    private val actions = object : UpdateActions {
        override fun check() { clicks += "check" }
        override fun channel(value: AndroidUpdateChannel) { clicks += value.name }
        override fun automatic(enabled: Boolean) { clicks += "automatic $enabled" }
        override fun wifi(enabled: Boolean) { clicks += "wifi $enabled" }
        override fun download(tag: String) { clicks += "download $tag" }
        override fun cancel(tag: String) { clicks += "cancel $tag" }
        override fun dismiss(tag: String) { clicks += "dismiss $tag" }
        override fun permission(tag: String) { clicks += "permission $tag" }
        override fun install(tag: String) { clicks += "install $tag" }
    }

    private fun open() {
        host.get().setContent {
            MaterialTheme {
                UpdateScreen(state, actions, allowed, false, null) { clicks += "close" }
            }
        }
    }

    private fun tap(label: String) { ui.onNodeWithText(label).performScrollTo().performClick() }

    @Test fun skippedAssetsDoNotImplyTheInstalledVersionIsCurrent() {
        state = state.copy(available = null, offer = false, lastChecked = 1)
        open()
        ui.onNodeWithText("missing or duplicate phone APKs", substring = true).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Download update").assertDoesNotExist()
    }

    @Test fun downloadCanBeCancelledAndPermissionNeverStartsAnInstall() {
        open()
        tap("Release notes for available update 2.1.0")
        ui.onNodeWithText("New demo features").performScrollTo().assertIsDisplayed()
        tap("Dismiss reminder")
        tap("Download update")
        ui.runOnIdle { state = state.copy(downloading = true, bytesDownloaded = 1024, offer = false) }
        ui.onNodeWithContentDescription("Update download").assertExists()
        ui.onNodeWithText("Check for updates").assertIsNotEnabled()
        tap("Cancel download")
        ui.runOnIdle { state = state.copy(downloading = false, ready = true) }
        tap("Allow app installs")
        ui.runOnIdle { allowed = true }
        ui.onNodeWithText("Install update").assertIsEnabled()
        assertEquals(listOf("dismiss", "download", "cancel", "permission").map { "$it " + release.tag }, clicks)
        tap("Install update")
        assertEquals("install " + release.tag, clicks.last())
    }

    @Test @Config(qualifiers = "w840dp-h390dp-land-mdpi")
    fun checkAndPreferencesRemainReachableInLandscape() {
        open()
        tap("Check for updates")
        tap("Beta")
        tap("Check automatically")
        tap("Download automatically on Wi-Fi")
        ui.onNodeWithText("Close").assertIsDisplayed().performClick()
        assertEquals(listOf("check", "BETA", "automatic false", "wifi true", "close"), clicks)
    }
}
