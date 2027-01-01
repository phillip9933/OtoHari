package app.otohari.listening

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.unit.dp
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
    private val similarMbid = "77777777-7777-4777-8777-777777777777"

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
        openedPins: MutableList<String> = mutableListOf(),
        playedTracks: MutableList<String> = mutableListOf(),
        offline: Boolean = false,
        returning: androidx.compose.runtime.State<Boolean>? = null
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
                    // The artwork extends 16dp into the page gutter on both the live page and swipe preview.
                    // LibraryBrowseHeader stays outside the scrolling viewport.
                    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
                        if (returning?.value == true) {
                            DetailPreview(account, pin)
                            return@Column
                        }
                        ArtistTitle(pin, {})
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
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
                                open = { targetPin, _ -> openedPins.add(targetPin.id) },
                                change = { _, _ -> },
                                play = { songs, index, _ -> playedTracks.add(songs[index].title) },
                                more = {},
                                player = library
                            )
                        }
                    }
                }
            }
        }
        return account to library
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-port-mdpi")
    fun artistBackStaysAvailableWhileTheLazyHeaderIsClipped() {
        val server = startServer()
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        val player = LibraryPlayer(ui.activity, account, rememberQueue = false)
        val home = HomeModel(ui.activity.getSharedPreferences("home-artist-test", Context.MODE_PRIVATE))
        val pin = Pin(Kind.Artist, "artist01", "Radiohead")
        val source = BrowseSource(Destination.Artists, pin, artistSection = ArtistSection.Popularity)
        val scroll = LazyListState()
        var backs = 0
        ui.setContent {
            DisposableEffect(player) { onDispose { player.release() } }
            ListeningTheme(player, ArtworkSurface(), true) {
                CompositionLocalProvider(LocalLanguage provides InterfaceLanguage(AppLanguage.en, AppLanguage.en) {}) {
                    Column(Modifier.fillMaxSize()) {
                        ArtistTitle(pin, { backs++ })
                        LazyColumn(state = scroll) {
                            item {
                                Column {
                                    PhoneArtistHeader(
                                        account, pin, home, source, false, 28, ShuffleControl.Start,
                                        expired = {}, radio = {}, browse = {}, play = {}, shuffle = {},
                                        more = {}, queue = {}, downloads = {}, change = { _, _ -> }
                                    )
                                    // The overview and related controls can share the same tall item.
                                    Spacer(Modifier.height(900.dp))
                                }
                            }
                            items(20) { Spacer(Modifier.height(60.dp)) }
                        }
                    }
                }
            }
        }
        fun checkHeader(offset: Int, item: Int = 0) {
            ui.runOnIdle { scroll.requestScrollToItem(item, offset) }
            ui.waitForIdle()
            ui.runOnIdle { assertEquals(item, scroll.firstVisibleItemIndex) }
            ui.onNodeWithContentDescription("Back").assertIsDisplayed().performClick()
            ui.onNodeWithText("Radiohead").assertIsDisplayed()
        }
        ui.waitUntilExactlyOneExists(hasText("3 albums · 28 tracks in your library"), 5000)
        checkHeader(0)
        // Cross the hero button's 8dp top inset in both directions. The fixed header
        // must not change the list offset, hide Back, or create a second Back action.
        for (offset in listOf(1, 3, 8, 9, 11, 8, 7, 0)) {
            ui.runOnIdle { scroll.dispatchRawDelta((offset - scroll.firstVisibleItemScrollOffset).toFloat()) }
            ui.waitForIdle()
            ui.runOnIdle { assertEquals(offset, scroll.firstVisibleItemScrollOffset) }
            val back = ui.onNodeWithContentDescription("Back").assertIsDisplayed()
            assertTrue(back.fetchSemanticsNode().boundsInRoot.height >= 44f)
            ui.onNodeWithText("Radiohead").assertIsDisplayed()
        }
        checkHeader(100)
        checkHeader(510)
        checkHeader(0, item = 3)
        checkHeader(0)
        ui.onNodeWithContentDescription("More artist options").assertIsDisplayed()
        ui.runOnIdle { assertEquals(5, backs) }
    }

    @Test fun playerReturnKeepsTheArtistHeroAndDoesNotMountASecondArtistTitle() {
        val returning = mutableStateOf(false)
        mountArtistPage(startServer(), returning = returning)
        val stats = "3 albums · 28 tracks in your library"
        ui.waitUntilExactlyOneExists(hasText(stats), 5000)
        val title = ui.onNode(hasText("Radiohead") and isHeading())
        val loved = AppLanguage.en[InterfaceLabel.DiscoverLoved]
        ui.waitUntilExactlyOneExists(hasContentDescription(loved), 5000)
        val playBounds = ui.onNodeWithText("Play").fetchSemanticsNode().boundsInRoot
        val menu = ui.onNodeWithContentDescription("More artist options")
        val titleBounds = title.fetchSemanticsNode().boundsInRoot
        val menuBounds = menu.fetchSemanticsNode().boundsInRoot
        assertEquals(48f, menuBounds.width, .5f)
        assertEquals(48f, ui.onNodeWithContentDescription("Back").fetchSemanticsNode().boundsInRoot.width, .5f)

        ui.runOnIdle { returning.value = true }
        ui.onNodeWithText(stats).assertIsDisplayed()
        assertEquals(titleBounds, title.fetchSemanticsNode().boundsInRoot)
        assertEquals(menuBounds, menu.fetchSemanticsNode().boundsInRoot)
        assertEquals(playBounds, ui.onNodeWithText("Play").fetchSemanticsNode().boundsInRoot)
        ui.onNodeWithContentDescription(loved).assertIsDisplayed().assertIsNotEnabled()
        ui.onNodeWithContentDescription("Back").assertIsDisplayed()
        ui.onNodeWithText("In your library").assertDoesNotExist()

        ui.runOnIdle { returning.value = false }
        assertEquals(titleBounds, title.fetchSemanticsNode().boundsInRoot)
        menu.performClick()
        ui.onNodeWithText("Browse music").assertIsDisplayed()
    }

    @Test fun heroHeaderAndStackedDefaultLayoutRenderImmediately() {
        val server = startServer()
        ui.activity.getSharedPreferences("install", Context.MODE_PRIVATE).edit().clear().apply()
        File(ui.activity.cacheDir, "artist-discography").deleteRecursively()
        val played = CopyOnWriteArrayList<String>()
        mountArtistPage(server, playedTracks = played)

        ui.waitUntilExactlyOneExists(hasText("3 albums · 28 tracks in your library"), 5000)
        ui.onNodeWithContentDescription("Back").assertIsDisplayed()
        ui.onNodeWithContentDescription("More artist options").assertIsDisplayed()
        ui.onNodeWithText("Play").assertIsDisplayed()
        ui.onNodeWithText("Shuffle").assertIsDisplayed()
        ui.onNodeWithText("Artist radio").assertIsDisplayed()
        ui.onAllNodesWithText("Full discography", useUnmergedTree = true).assertCountEquals(1)

        // In your library with inline Library only checkbox and horizontal album strip.
        ui.onNodeWithText("In your library").assertIsDisplayed()
        ui.onNode(hasText("Library only") and isToggleable()).assertIsDisplayed().assertIsOff()
        ui.waitUntilAtLeastOneExists(hasText("OK Computer"), 5000)

        // Swipeable TrackSpotlight chips and track row.
        ui.onNode(hasText("Top Songs") and isSelected()).assertIsDisplayed()
        ui.onNodeWithText("My Favorites").assertIsDisplayed()
        ui.onNodeWithText("My Rated").assertIsDisplayed()
        ui.waitUntilExactlyOneExists(hasText("Paranoid Android"), 5000)

        // Full discography stacked directly below with back-to-top and segmented pills.
        ui.waitUntilExactlyOneExists(hasText("In Rainbows"), 5000)
        ui.onNode(hasText("Full discography") and isHeading()).performScrollTo().assertIsDisplayed()
        ui.onNodeWithContentDescription("Back to top").assertIsDisplayed()
        ui.onNodeWithText("Albums").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("EPs").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Singles").performScrollTo().assertIsDisplayed()

        // Artist bio widget renders cleanly below.
        ui.onNodeWithText("Artist bio").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("English rock band formed in Abingdon.").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Alternative rock").performScrollTo().assertIsDisplayed()
    }

    @Test fun scrollingToFullDiscographyBackToTopAndSegmentedPillsWork() {
        val server = startServer()
        ui.activity.getSharedPreferences("install", Context.MODE_PRIVATE).edit().clear().apply()
        File(ui.activity.cacheDir, "artist-discography").deleteRecursively()
        val opened = mutableListOf<String>()
        mountArtistPage(server, openedPins = opened)

        ui.waitUntilExactlyOneExists(hasText("3 albums · 28 tracks in your library"), 5000)
        ui.waitUntilExactlyOneExists(hasText("In Rainbows"), 5000)
        ui.onAllNodesWithText("Full discography").assertCountEquals(1)
        ui.onNode(hasText("Full discography") and isHeading()).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("In library").performScrollTo().assertIsDisplayed()
        ui.onNodeWithContentDescription("Play OK Computer").assertIsDisplayed()
        ui.onNodeWithText("2007").performScrollTo().assertIsDisplayed()
        ui.onNodeWithContentDescription("Request album In Rainbows").assertIsDisplayed()
        ui.onNodeWithText("2011 · Requested").performScrollTo().assertIsDisplayed()
        ui.onNodeWithContentDescription("The King of Limbs Requested").assertIsDisplayed()

        // Tapping owned row opens the library album.
        ui.onAllNodesWithText("OK Computer").onLast().performScrollTo().performClick()
        assertEquals(listOf("alb01"), opened)

        // Switch to EPs and Singles.
        ui.onNodeWithText("EPs").performScrollTo().performClick()
        ui.waitUntilExactlyOneExists(hasText("Airbag / How Am I Driving?"), 5000)
        ui.onNodeWithText("Singles").performScrollTo().performClick()
        ui.waitUntilExactlyOneExists(hasText("Creep"), 5000)

        // Tap ↑ back-to-top button.
        ui.onNodeWithContentDescription("Back to top").performScrollTo().performClick()
        ui.waitForIdle()
        ui.onNodeWithText("Play").assertIsDisplayed()
    }

    @Test fun artistRefreshLoadsTheSameActiveSectionOnceForEachRevision() {
        val revision = mutableStateOf(1)
        val reads = CopyOnWriteArrayList<Int>()
        val active = BrowseSource(Destination.Artists, artistSection = ArtistSection.Popularity)
        ui.setContent {
            val current = revision.value
            val pages = androidx.compose.runtime.key(current) {
                val scope = androidx.compose.runtime.rememberCoroutineScope()
                remember { ArtistTrackPages(scope, {
                    assertEquals(active, it)
                    reads.add(current)
                    BrowsePage()
                }, { error("Unexpected expiry") }, { error("Unexpected ratings") }) }
            }
            pages.observe(active)
            pages.observe(active)
            pages.observe(active.copy(artistSection = ArtistSection.Rated), active = false)
        }
        ui.runOnIdle {
            assertEquals(listOf(1), reads)
            revision.value++
        }
        ui.runOnIdle { assertEquals(listOf(1, 2), reads) }
    }

    @Test fun trackSpotlightSwitchesBetweenTopSongsFavoritesAndRated() {
        val server = startServer()
        ui.activity.getSharedPreferences("install", Context.MODE_PRIVATE).edit().clear().apply()
        File(ui.activity.cacheDir, "artist-discography").deleteRecursively()
        mountArtistPage(server)

        ui.waitUntilExactlyOneExists(hasText("Paranoid Android"), 5000)
        ui.onNode(hasText("Top Songs") and isSelected()).assertExists()

        ui.onNodeWithText("My Favorites").performScrollTo().performClick()
        ui.waitUntilExactlyOneExists(hasText("My Favorites") and isSelected(), 5000)
        ui.waitUntilExactlyOneExists(hasText("Paranoid Android"), 5000)

        ui.onNodeWithText("My Rated").performScrollTo().performClick()
        ui.waitUntilExactlyOneExists(hasText("My Rated") and isSelected(), 5000)
        ui.waitUntilExactlyOneExists(hasText("Paranoid Android"), 5000)
    }

    @Test fun libraryOnlyCheckboxPersistsAndHidesFullDiscographySection() {
        val server = startServer()
        val prefs = ui.activity.getSharedPreferences("install", Context.MODE_PRIVATE)
        prefs.edit().clear().apply()
        mountArtistPage(server)

        ui.waitUntilAtLeastOneExists(hasText("OK Computer"), 5000)
        ui.onNode(hasText("Library only") and isToggleable()).performScrollTo().performClick()
        ui.waitForIdle()

        assertTrue(prefs.getBoolean("interface.artist.library_only", false))
        ui.onAllNodesWithText("Full discography").assertCountEquals(0)
        ui.onNodeWithText("EPs").assertDoesNotExist()

        // Unchecking restores Full discography.
        ui.onNode(hasText("Library only") and isToggleable()).performScrollTo().performClick()
        ui.waitUntilExactlyOneExists(hasText("In Rainbows"), 5000)
        assertFalse(prefs.getBoolean("interface.artist.library_only", true))
    }

    @Test fun diskCacheRendersImmediatelyWhileOfflineAndFailureNoticeKeepsLibraryUsable() {
        val server = startServer()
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

        ui.waitUntilAtLeastOneExists(hasText("OK Computer"), 5000)
        ui.waitUntilExactlyOneExists(hasText("Paranoid Android"), 5000)
        ui.waitUntilExactlyOneExists(hasText("Cached Moon Shaped Pool"), 5000)
        ui.onNodeWithText("Couldn’t refresh discography. Showing saved copy.").performScrollTo().assertIsDisplayed()
    }

    @Test fun topSongsCanStandAloneWithoutSpotlightTabs() {
        val layout = ArtistPageLayout(listOf(ArtistWidget.TopSongs))
        val prefs = ui.activity.getSharedPreferences("install", Context.MODE_PRIVATE)
        prefs.edit().clear().putString(ArtistPageLayout.PREFS_KEY, layout.encode()).apply()
        mountArtistPage(startServer())
        ui.waitUntilExactlyOneExists(hasText("Paranoid Android"), 5000)
        ui.onNode(hasText("Top Songs") and isHeading()).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("My Favorites").assertDoesNotExist()
        ui.onNodeWithContentDescription("More for Paranoid Android").performScrollTo().assertIsDisplayed()
    }

    @Test fun customizeArtistPageReordersTogglesPersistsAndResets() {
        val server = startServer()
        val prefs = ui.activity.getSharedPreferences("install", Context.MODE_PRIVATE)
        prefs.edit().clear().apply()
        File(ui.activity.cacheDir, "artist-discography").deleteRecursively()
        mountArtistPage(server)

        ui.waitUntilExactlyOneExists(hasText("Artist bio"), 5000)

        // Open Customize artist page from More Actions (⋮) menu.
        ui.onNodeWithContentDescription("More artist options").performClick()
        ui.onNodeWithText("Appears on").assertDoesNotExist()
        ui.onNodeWithText("Browse music").performClick()
        ui.onNodeWithText("Appears on").assertIsDisplayed()
        ui.onAllNodesWithContentDescription("Back").onLast().performClick()
        ui.onNodeWithText("Customize artist page").performClick()

        // Toggle Artist bio OFF, enable standalone My favorites, and move Full discography up.
        ui.onNode(hasText("Artist bio") and isToggleable()).performScrollTo().performClick()
        ui.onNode(hasText("My favorites") and isToggleable()).performScrollTo().performClick()
        ui.onNodeWithContentDescription("Move up · Full discography").performScrollTo().performClick()
        ui.onNodeWithText("Done").performClick()
        ui.waitForIdle()

        // Verify persisted layout and live UI updates.
        val saved = ArtistPageLayout.decode(prefs.getString(ArtistPageLayout.PREFS_KEY, null))
        assertFalse(saved.isVisible(ArtistWidget.Bio))
        assertTrue(saved.isVisible(ArtistWidget.Favorites))
        assertEquals(ArtistWidget.FullDiscography, saved.widgets[1])
        ui.onNode(hasText("Artist bio") and isHeading()).assertDoesNotExist()
        ui.onNode(hasText("My favorites") and isHeading()).performScrollTo().assertIsDisplayed()

        // Re-open from subtle bottom edit button and reset to defaults.
        ui.onNodeWithText("Edit layout").performScrollTo().performClick()
        ui.onNodeWithText("Reset to defaults").performClick()
        ui.onNodeWithText("Done").performClick()
        ui.waitForIdle()

        val restored = ArtistPageLayout.decode(prefs.getString(ArtistPageLayout.PREFS_KEY, null))
        assertEquals(ArtistPageLayout.default(), restored)
        ui.onNode(hasText("Artist bio") and isHeading()).performScrollTo().assertIsDisplayed()
        ui.onNode(hasText("My favorites") and isHeading()).assertDoesNotExist()
    }

    @Test fun similarArtistsRendersWhenAvailableAndOpensTargetArtist() {
        val server = startServer()
        server.artistCapture = server.artistCapture + (
            "/dn/api/v3/artists/$artistMbid/similar" to
                """{"similar_artists":[{"local_id":"artist02","name":"Thom Yorke","musicbrainz_id":"$similarMbid"}]}"""
            )
        ui.activity.getSharedPreferences("install", Context.MODE_PRIVATE).edit().clear().apply()
        File(ui.activity.cacheDir, "artist-discography").deleteRecursively()
        val opened = mutableListOf<String>()
        mountArtistPage(server, openedPins = opened)

        ui.waitUntilExactlyOneExists(hasText("Similar artists"), 5000)
        ui.waitUntilExactlyOneExists(hasText("Thom Yorke"), 5000)
        ui.onNodeWithText("Edit layout").performScrollTo()
        ui.onNodeWithText("Thom Yorke").performClick()
        assertEquals(listOf("artist02"), opened)
    }
}
