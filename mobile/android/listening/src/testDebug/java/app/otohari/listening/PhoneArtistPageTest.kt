package app.otohari.listening

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.otohari.core.*
import app.otohari.home.HomeModel
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w390dp-h840dp-port-mdpi")
class PhoneArtistPageTest {
    @get:Rule val ui = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private val artistMbid = "11111111-1111-4111-8111-111111111111"
    private val groupOwned = "22222222-2222-4222-8222-222222222222"
    private val groupMissing = "33333333-3333-4333-8333-333333333333"
    private val groupRequested = "44444444-4444-4444-8444-444444444444"
    private val groupEp = "55555555-5555-4555-8555-555555555555"
    private val groupSingle = "66666666-6666-4666-8666-666666666666"

    private fun startServer(): JourneyServer = JourneyServer().also { server ->
        server.artistCapture = mapOf(
            "/dn/api/v3/library/artists/artist01" to
                """{"id":"artist01","name":"Radiohead","artist_mbid":"$artistMbid","album_count":3,"track_count":28}""",
            "/dn/api/v3/library/artists/artist01/albums" to
                """{"items":[{"id":"alb01","title":"OK Computer","artist_name":"Radiohead","year":1997}]}""",
            "/dn/api/v3/library/tracks" to
                """{"items":[{"id":"trk01","title":"Paranoid Android","artist_id":"artist01","artist_name":"Radiohead","album_id":"alb01","album_title":"OK Computer","favorite":true,"duration_seconds":383,"track_number":2}]}""",
            "/dn/api/v3/artists/$artistMbid" to
                """{"name":"Radiohead","type":"Group","country":"GB","tags":["Alternative rock","Art rock"]}""",
            "/dn/api/v3/artists/$artistMbid/extended" to
                """{"description":"English rock band formed in Abingdon."}""",
            "/dn/api/v3/discover/stated-artists" to
                """{"limit":10,"items":[{"artist_name":"Radiohead","artist_mbid":"$artistMbid","stated_at":1}]}""",
            "/dn/api/v3/artists/$artistMbid/releases" to
                """{
                    "albums":[
                        {"id":"$groupOwned","title":"OK Computer","year":1997,"type":"Album","in_library":true,"local_album_id":"alb01","requested":false},
                        {"id":"$groupMissing","title":"In Rainbows","year":2007,"type":"Album","in_library":false,"requested":false},
                        {"id":"$groupRequested","title":"The King of Limbs","year":2011,"type":"Album","in_library":false,"requested":true}
                    ],
                    "eps":[
                        {"id":"$groupEp","title":"Airbag / How Am I Driving?","year":1998,"type":"EP","in_library":false,"requested":false}
                    ],
                    "singles":[
                        {"id":"$groupSingle","title":"Creep","year":1992,"type":"Single","in_library":false,"requested":false}
                    ],
                    "has_more":false,"warming":false
                }"""
        )
    }

    private fun mountArtistPage(
        server: JourneyServer,
        openedAlbums: MutableList<String> = mutableListOf(),
        playedTracks: MutableList<String> = mutableListOf(),
        offline: Boolean = false
    ): Pair<DroppedNeedle.Session, LibraryPlayer> {
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        if (offline) account.offlineOnly = true
        val library = LibraryPlayer(ui.activity, account, rememberQueue = false)
        val prefs = ui.activity.getSharedPreferences("home-artist-test", Context.MODE_PRIVATE)
        val home = HomeModel(prefs)
        val pin = Pin(Kind.Artist, "artist01", "Radiohead")
        val source = BrowseSource(Destination.Artists, pin, artistSection = ArtistSection.Songs)
        val layout = HomeLayout.restore()

        ui.setContent {
            DisposableEffect(library) { onDispose { library.release() } }
            ListeningTheme(library, ArtworkSurface(), true) {
                CompositionLocalProvider(LocalLanguage provides InterfaceLanguage(AppLanguage.en, AppLanguage.en) {}) {
                    val personal = remember { mutableStateOf(ArtistSection.Favorites) }
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        ArtistTitle(pin, {}, {})
                        PhoneArtistHeader(
                            account = account,
                            artist = pin,
                            home = home,
                            source = source,
                            partial = false,
                            count = 28,
                            shuffleControl = ShuffleControl.Start,
                            expired = {},
                            radio = {},
                            browse = {},
                            play = { playedTracks.add("hero-play") },
                            shuffle = { playedTracks.add("hero-shuffle") },
                            more = {},
                            queue = {},
                            downloads = {},
                            change = { _, _ -> }
                        )
                        PhoneArtistOverview(
                            account = account,
                            source = source,
                            layout = layout,
                            personal = personal,
                            revision = 0,
                            current = null,
                            expired = {},
                            open = { albumPin, _ -> openedAlbums.add(albumPin.id) },
                            change = { _, _ -> },
                            play = { songs, index, _ -> playedTracks.add(songs[index].title) },
                            more = {},
                            player = library
                        )
                    }
                }
            }
        }
        return account to library
    }

    @Test fun heroHeaderAndInYourLibraryRenderImmediatelyWithoutDiscographySubTabs() {
        val server = startServer()
        try {
            val prefs = ui.activity.getSharedPreferences("install", Context.MODE_PRIVATE)
            prefs.edit().clear().apply()
            val played = CopyOnWriteArrayList<String>()
            mountArtistPage(server, playedTracks = played)

            ui.waitUntilExactlyOneExists(hasText("3 albums · 28 tracks in your library"), 5000)
            ui.onAllNodesWithText("Full discography", useUnmergedTree = true).onFirst().assertIsDisplayed()
            ui.onNodeWithText("Play").assertIsDisplayed()
            ui.onNodeWithText("Shuffle").assertIsDisplayed()
            ui.onNodeWithText("Artist radio").assertIsDisplayed()

            // In your library is active immediately with Your albums + Your tracks directly below.
            ui.onNode(hasText("In your library") and isSelected()).assertExists()
            ui.waitUntilExactlyOneExists(hasText("OK Computer"), 5000)
            ui.waitUntilExactlyOneExists(hasText("Paranoid Android"), 5000)
            ui.onNodeWithText("EPs").assertDoesNotExist()
            ui.onNodeWithText("Singles").assertDoesNotExist()
        } finally {
        }
    }

    @Test fun fullDiscographyShortcutAndSegmentedPillsShowOwnedMissingAndPendingStates() {
        val server = startServer()
        try {
            ui.activity.getSharedPreferences("install", Context.MODE_PRIVATE).edit().clear().apply()
            File(ui.activity.cacheDir, "artist-discography").deleteRecursively()
            val opened = mutableListOf<String>()
            mountArtistPage(server, openedAlbums = opened)

            ui.waitUntilExactlyOneExists(hasText("3 albums · 28 tracks in your library"), 5000)
            // Click the compact Full discography shortcut near the header.
            ui.onAllNodesWithText("Full discography").onFirst().performScrollTo().performClick()

            // Segmented pill bar appears under Full discography.
            ui.waitUntilExactlyOneExists(hasText("In Rainbows"), 5000)
            ui.onNodeWithText("Albums").assertIsDisplayed()
            ui.onNodeWithText("EPs").assertIsDisplayed()
            ui.onNodeWithText("Singles").assertIsDisplayed()

            // Owned, missing, and requested states render cleanly.
            ui.onNodeWithText("In library").performScrollTo().assertIsDisplayed()
            ui.onNodeWithContentDescription("Play OK Computer").assertIsDisplayed()
            ui.onNodeWithText("2007").performScrollTo().assertIsDisplayed()
            ui.onNodeWithContentDescription("Request album In Rainbows").assertIsDisplayed()
            ui.onNodeWithText("2011 · Requested").performScrollTo().assertIsDisplayed()
            ui.onNodeWithContentDescription("The King of Limbs Requested").assertIsDisplayed()

            // Tapping owned row opens the library album.
            ui.onNodeWithText("OK Computer").performScrollTo().performClick()
            assertEquals(listOf("alb01"), opened)

            // Switch to EPs and Singles.
            ui.onNodeWithText("EPs").performScrollTo().performClick()
            ui.waitUntilExactlyOneExists(hasText("Airbag / How Am I Driving?"), 5000)
            ui.onNodeWithText("Singles").performScrollTo().performClick()
            ui.waitUntilExactlyOneExists(hasText("Creep"), 5000)
        } finally {
        }
    }

    @Test fun libraryOnlyTogglePersistsInSharedPreferencesAndBlocksDiscographyTab() {
        val server = startServer()
        try {
            val prefs = ui.activity.getSharedPreferences("install", Context.MODE_PRIVATE)
            prefs.edit().clear().apply()
            mountArtistPage(server)

            ui.waitUntilExactlyOneExists(hasText("OK Computer"), 5000)
            ui.onNodeWithText("Library only").performScrollTo().performClick()
            ui.waitForIdle()
            assertTrue(prefs.getBoolean("interface.artist.library_only", false))
            ui.onNode(hasText("Full discography") and isSelectable()).assertIsNotEnabled()
        } finally {
        }
    }

    @Test fun diskCacheRendersImmediatelyWhileOfflineAndFailureNoticeKeepsLibraryUsable() {
        val server = startServer()
        try {
            ui.activity.getSharedPreferences("install", Context.MODE_PRIVATE).edit().clear().apply()
            val cacheDir = File(ui.activity.cacheDir, "artist-discography").apply { deleteRecursively() }
            val cache = ArtistDiscographyCache(cacheDir)
            val preloaded = parseArtistDiscography(
                org.json.JSONObject(
                    """{"albums":[{"id":"$groupMissing","title":"Cached Moon Shaped Pool","year":2016,"in_library":false,"requested":false}],"eps":[],"singles":[]}"""
                ),
                "Radiohead"
            )
            val account = runBlocking { server.client("otohari").link("Phone") {} }
            cache.write(account.connectedAddress, artistMbid, preloaded)

            // Simulate MusicBrainz / releases failure while online.
            server.artistCapture = server.artistCapture + ("/dn/api/v3/artists/$artistMbid/releases" to "missing")
            mountArtistPage(server)

            ui.waitUntilExactlyOneExists(hasText("OK Computer"), 5000)
            ui.onNode(hasText("Full discography") and isSelectable()).performScrollTo().performClick()
            ui.waitUntilExactlyOneExists(hasText("Cached Moon Shaped Pool"), 5000)
            ui.onNodeWithText("Couldn’t refresh discography. Showing saved copy.").performScrollTo().assertIsDisplayed()
        } finally {
        }
    }
}
