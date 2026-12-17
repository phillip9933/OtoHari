package app.otohari.listening

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.otohari.core.ReplayGain
import app.otohari.playback.LibraryPlayer
import app.otohari.playback.PlaybackPreferences
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w390dp-h840dp-port-mdpi")
class EarlierEqualizerTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun reviewingIsReadOnlyAndEachCopyIsIndependent() {
        val session = runBlocking { JourneyServer().client("otohari").link("Phone") {} }
        val key = runBlocking { session.homeKey() }
        val id = java.security.MessageDigest.getInstance("SHA-256")
            .digest("https://music.example/dn\nlistener".toByteArray()).joinToString("") { "%02x".format(it) }
        val saved = ui.activity.getSharedPreferences("dn_playback_equalizer", 0)
        saved.edit().putBoolean("enabled", true).putString("curve", """{"60000":400,"910000":-200}""")
            .putString("music.$id", """{"preset":"Rock","levels":[500,400,300,100,-100,100,300,400,500,500]}""").apply()
        val before = saved.all
        assertNull(PlaybackPreferences(ui.activity).earlierEqualizer()?.music)
        val player = LibraryPlayer(ui.activity, session, rememberQueue = false)
        player.connectQueue(key)
        player.setReplayGain(ReplayGain.Album)
        val eq = player.preferences.equalizer
        val television = mutableStateOf(false)
        ui.setContent {
            DisposableEffect(player) { onDispose { player.release() } }
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    EqualizerControls(player, television.value)
                }
            }
        }
        fun tap(name: String) { ui.onNodeWithText(name).performScrollTo().performTouchInput { click() } }
        tap("Review 1.8 equalizer")
        ui.onNodeWithText("Estimated for ten bands", substring = true).assertExists()
        assertFalse(eq.value.curve.enabled)
        assertNull(eq.value.music)
        tap("Use Rock music preset")
        ui.onNodeWithText("Rock · Current music preset").assertExists()
        assertFalse(eq.value.curve.enabled)
        tap("Copy Default EQ")
        ui.onNodeWithText("Already in use").assertExists()
        assertEquals(ReplayGain.Album, eq.value.effective.gain)
        assertTrue(eq.value.curve.enabled)
        assertEquals("Rock", eq.value.music)
        assertEquals(4, eq.value.curve.levels.first())
        assertEquals(-2, eq.value.curve.levels.last())
        assertTrue(PlaybackPreferences(ui.activity).equalizer.value.curve.enabled)
        assertEquals(before, saved.all)
        ui.runOnIdle { television.value = true }
        ui.onNodeWithText("Close 1.8 review").assertDoesNotExist()
        ui.onNodeWithText("Review 1.8 equalizer").assertDoesNotExist()
    }
}
