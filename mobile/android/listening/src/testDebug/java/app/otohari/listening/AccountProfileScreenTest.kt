package app.otohari.listening

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-television-mdpi")
class AccountProfileScreenTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val server = JourneyServer()

    private fun show(television: Boolean) {
        server.profileName = "Listener"
        val session = runBlocking { server.client(if (television) "otohari-tv" else "otohari").link("fixture") {} }
        ui.setContent {
            MaterialTheme { AccountProfileScreen(session, television, { error("Unexpected sign-out") }, {}) }
        }
        ui.onNodeWithText("Listener").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneEditingProtectsWebChangesAndSavesOnlyOnConfirmation() {
        show(false)
        fun edit() {
            ui.onNodeWithContentDescription("Edit display name").performClick()
            ui.onNode(hasSetTextAction()).performTextReplacement("  Alex  ")
        }
        edit()
        ui.onNodeWithText("Cancel").performClick()
        ui.onNodeWithText("Listener").assertIsDisplayed()
        edit()
        server.profileName = "Updated on web"
        ui.onNodeWithText("Save to DN").performClick()
        ui.onNodeWithText("Your DN profile changed.", substring = true).assertIsDisplayed()
        assertEquals(0, server.profileWrites.get())
        ui.onNodeWithText("Cancel").performClick()
        ui.onNodeWithText("Refresh").performClick()
        ui.onNodeWithText("Updated on web").assertIsDisplayed()
        edit()
        ui.onNodeWithText("Save to DN").performClick()
        ui.onNodeWithText("Profile saved to DN.").assertIsDisplayed()
        ui.onNodeWithText("Alex").assertIsDisplayed()
        assertEquals(1, server.profileWrites.get())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun connectedPlaylistsRespectWebChangesOnPhone() {
        server.connectedPlaylists = """{"include_public_playlists":false,"include_smart_playlists":true}"""
        show(false)
        val smart = ui.onNodeWithText("My smart playlists (read-only)")
        smart.performScrollTo().assertIsOn().performClick()
        smart.assertIsOff()
        val changed = """{"include_public_playlists":true,"include_smart_playlists":false}"""
        server.connectedPlaylists = changed
        smart.performClick()
        ui.onNodeWithText("Your playlist preferences changed.", substring = true).assertIsDisplayed()
        assertEquals(changed, server.connectedPlaylists)
        ui.onNodeWithText("Refresh").performClick()
        ui.onNodeWithText("Other listeners’ public playlists").performScrollTo().assertIsOn()
    }

    @Test fun tvRemoteChangesPlaylistVisibility() {
        server.connectedPlaylists = """{"include_public_playlists":false,"include_smart_playlists":true}"""
        show(true)
        ui.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
        ui.onNodeWithText("Other listeners’ public playlists · Off").assertIsFocused()
        ui.onRoot().performKeyInput { pressKey(Key.DirectionCenter) }
        ui.onNodeWithText("Other listeners’ public playlists · On").assertIsDisplayed()
        ui.onNodeWithText("My smart playlists (read-only) · On").assertIsDisplayed()
    }

    @Test fun tvRemoteRefreshKeepsFocusAndPrivateFieldsOffScreen() {
        show(true)
        ui.onNodeWithText("Back").assertIsFocused()
        ui.onNodeWithContentDescription("Edit DN profile").assertIsDisplayed()
        ui.onNodeWithText("https://music.example/dn/profile#account").assertIsDisplayed()
        ui.onNodeWithText("private-login", substring = true).assertDoesNotExist()
        ui.onNodeWithText("private@dn.test", substring = true).assertDoesNotExist()
        ui.onNode(hasSetTextAction()).assertDoesNotExist()
        server.profileName = "Updated on phone"
        ui.onRoot().performKeyInput { pressKey(Key.DirectionRight); pressKey(Key.DirectionCenter) }
        ui.onNodeWithText("Updated on phone").assertIsDisplayed()
        ui.onNodeWithText("Refresh").assertIsFocused()
        assertEquals(0, server.profileWrites.get())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneProfileFocusesOnIdentityAndExcludesMovedSettings() {
        server.flameSetting = "all"
        show(false)
        ui.onNodeWithText("Account status").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Popular track flames").assertDoesNotExist()
        ui.onNodeWithText("Show server QR code").assertDoesNotExist()
        ui.onNodeWithText("One rating for every copy").assertDoesNotExist()
    }
}
