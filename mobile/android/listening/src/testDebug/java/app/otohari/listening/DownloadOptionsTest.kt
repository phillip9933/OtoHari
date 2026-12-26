package app.otohari.listening

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.otohari.core.CollectionKind
import app.otohari.core.DownloadCollection
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w390dp-h840dp-port-mdpi")
class DownloadOptionsTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun multipleRetainsPendingEditsAndOnlyOffCanSaveAnEmptySelection() {
        val session = runBlocking { JourneyServer().client("otohari").link("Phone") {} }
        val player = LibraryPlayer(ui.activity, session, rememberQueue = true, background = true)
        session.offlineOnly = true
        val store = requireNotNull(player.downloads)
        var open by mutableStateOf(true)
        ui.setContent {
            DisposableEffect(player) { onDispose { player.release() } }
            val status by store.status.collectAsState()
            MaterialTheme {
                Column(Modifier.fillMaxSize()) {
                    val initial = status.index?.policy
                    if (open && initial != null) {
                        DownloadOptions(store, initial, emptyList(), emptyList(), false, session) { open = false }
                    }
                }
            }
        }
        fun awaitSources(expected: List<DownloadCollection>) {
            ui.waitUntil(5000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
                    .idleFor(10, java.util.concurrent.TimeUnit.MILLISECONDS)
                val state = store.status.value
                state.ready && !state.busy && state.index?.policy?.sources == expected
            }
        }
        fun choose(from: String, to: String) {
            ui.onNodeWithText(from).performClick()
            ui.onNodeWithText(to).performClick()
        }
        val multiple = "Multiple collections"
        val favorites = "Favorite songs"
        val boxes = ui.onAllNodes(isToggleable())
        val both = listOf(DownloadCollection(CollectionKind.Recent), DownloadCollection(CollectionKind.Favorites))
        awaitSources(emptyList())
        choose("Off", multiple)
        ui.onNodeWithText("Save").assertIsNotEnabled()
        ui.onNodeWithText("Select at least one collection or choose Off.").assertIsDisplayed()
        boxes[0].performClick()
        boxes[1].performClick()
        choose(multiple, favorites)
        choose(favorites, "Off")
        choose("Off", multiple)
        boxes[0].assertIsOn()
        boxes[1].assertIsOn()
        assertTrue(store.status.value.index!!.policy.sources.isEmpty())
        ui.onNodeWithText("Save").performClick()
        awaitSources(both)
        ui.runOnIdle { assertFalse(open); open = true }
        boxes[0].performClick()
        boxes[1].performClick()
        choose(multiple, favorites)
        choose(favorites, multiple)
        ui.onNodeWithText("Save").assertIsNotEnabled()
        choose(multiple, "Off")
        ui.onNodeWithText("Save").performClick()
        ui.onNode(hasText("Cancel") and hasAnyAncestor(isDialog())).performClick()
        assertEquals(both, store.status.value.index!!.policy.sources)
        ui.onNodeWithText("Save").performClick()
        ui.onNode(hasText("Save") and hasAnyAncestor(isDialog())).performClick()
        awaitSources(emptyList())
    }
}
