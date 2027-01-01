package app.otohari.listening

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import app.otohari.core.AppLanguage
import app.otohari.core.ChartPeriod
import app.otohari.core.ExploreSection
import app.otohari.core.InterfaceLabel
import app.otohari.home.HomeModel
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w320dp-h568dp-port-mdpi")
class PhoneBrowseRecoveryTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun retryOnFirstChartFailureReloadsTheSamePageAndKeepsThePeriod() {
        val server = JourneyServer()
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        val library = LibraryPlayer(ui.activity, account, rememberQueue = false)
        val model = HomeModel(ui.activity.getSharedPreferences("chart-retry", 0))
        val path = "/dn/api/v3/home/popular/albums"
        server.artistCapture = mapOf(path to "invalid")
        ui.setContent {
            DisposableEffect(library) { onDispose { library.release() } }
            CompositionLocalProvider(LocalLanguage provides InterfaceLanguage(AppLanguage.en, AppLanguage.en) {}) {
                ListeningTheme(library, ArtworkSurface(), true) {
                    Column(Modifier.fillMaxSize().padding(16.dp)) {
                        Explore(account, library, television = false, guide = null,
                            initial = ExploreSection.Popular, initialPeriod = ChartPeriod.Week,
                            cursors = emptyList(), changePage = { error("Unexpected page change") },
                            model = model, started = {}, expired = { error("Unexpected sign-out") },
                            open = {}, play = { _, _ -> }, add = {}, trackActions = {},
                            recommendationsChanged = {}, close = { error("Unexpected navigation") })
                    }
                }
            }
        }
        val error = AppLanguage.en[InterfaceLabel.ExploreLoadError]
        ui.waitUntilExactlyOneExists(hasText(error), 5_000)
        ui.onNodeWithText(error).assertIsDisplayed()
        server.artistCapture = mapOf(path to """
            {"items":[{"title":"Returned album","artist_name":"Band","local_id":"first","in_library":true}],
             "offset":0,"limit":24,"has_more":false}
        """)
        val retry = ui.onNodeWithText("Retry").assertIsDisplayed()
        val bounds = retry.getUnclippedBoundsInRoot()
        assertTrue(bounds.bottom - bounds.top >= 48.dp)
        retry.performClick()
        ui.waitUntilExactlyOneExists(hasText("Returned album", substring = true), 5_000)
        ui.onNodeWithText(error).assertDoesNotExist()
        ui.onNodeWithText("Retry").assertDoesNotExist()
        ui.onNodeWithText("Popular").assertIsDisplayed()
        ui.onNodeWithText("This week").assertIsDisplayed()
        assertEquals(listOf("0", "0"), server.exploreOffsets)
        assertTrue(server.events.isEmpty())
    }
}
