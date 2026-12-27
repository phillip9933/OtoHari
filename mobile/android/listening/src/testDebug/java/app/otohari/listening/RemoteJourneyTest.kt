package app.otohari.listening

import androidx.activity.ComponentActivity
import app.otohari.core.Visualizer
import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import android.view.KeyEvent
import android.media.AudioManager
import okio.buffer
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.Protocol
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.MediaType.Companion.toMediaType
import org.robolectric.util.ReflectionHelpers
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import app.otohari.core.AppLanguage
import app.otohari.core.ThemeCopy
import app.otohari.core.ThemeDraft
import app.otohari.core.ThemePreset
import app.otohari.core.DeviceTheme
import app.otohari.core.Pins
import app.otohari.core.DroppedNeedle
import app.otohari.core.signInWithToken
import kotlinx.coroutines.CompletableDeferred
import app.otohari.core.pin
import app.otohari.core.homePicks
import app.otohari.core.HomeLayout
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONObject
import org.robolectric.shadows.ShadowAudioTrack
import app.otohari.core.QuickMusic
import app.otohari.core.Station
import app.otohari.core.soundRadio
import app.otohari.core.accountQueue
import app.otohari.core.jams
import kotlinx.coroutines.async
import app.otohari.playback.StationPhase
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.Assert.*
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
// Use one playback clock for every journey. The default shadow consumes the
// entire buffered song immediately, racing UI assertions on slower machines.
@Config(sdk = [35], qualifiers = "w960dp-h540dp-land-television-mdpi", shadows = [RemoteJourneyTest.ClockedTrack::class])
class RemoteJourneyTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    private val captureDirectory = System.getenv("OTOHARI_NAV_CAPTURE")?.takeIf { it.isNotBlank() }?.let { File(it) }
    private var capturePhone = false

    private val albumTitles = listOf("Signals", "Return Trip", "Last Train", "Starboard")

    private fun homeFixture(account: DroppedNeedle.Session, history: Boolean = false): List<String> {
        val owner = runBlocking { account.homeKey() }
        ui.activity.getSharedPreferences("home", 0).edit()
            .putString("$owner.shelves", if (history) "recently_added,recent_listens" else "recently_added,favorite_tracks")
            .putBoolean("$owner.recent", false).apply()
        server.quickPanels = true
        val titles = albumTitles
        val records = titles.mapIndexed { index, title ->
            val id = "record0${index + 1}"
            val group = "11111111-1111-4111-8111-11111111111$index"
            val artist = if (index == 3) "Night Train" else "The Slow Hours"
            server.sampleCovers[id] = sampleCover(index)
            server.sampleCovers[group] = server.sampleCovers[id]
            """{"kind":"album","title":"$title","local_id":"$id","artist_name":"$artist","musicbrainz_id":"$group","in_library":true}"""
        }
        server.homeDocument = """{"sections":[{"key":"recently_added","content":{"shape":"shelf","shelf":{"title":"Recently added","items":$records}}}]}"""
        if (history) server.homeDocument = server.homeDocument.dropLast(2) + """,
            {"key":"recently_played","content":{"shape":"shelf","shelf":{"type":"tracks","source":"local","items":[
            {"kind":"track","title":"Northbound","artist_name":"The Slow Hours","album_name":"Signals",
            "local_album_id":"record01","listened_at":"2026-12-15T22:14:32+09:00"}]}}}]}"""
        return records
    }

    private fun sampleCover(index: Int): ByteArray {
        val bitmap = android.graphics.Bitmap.createBitmap(160, 160, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        val hue = listOf(225f, 336f, 34f, 163f)[index]
        fun tone(value: Float) = android.graphics.Color.HSVToColor(floatArrayOf(hue, .55f, value))
        paint.shader = android.graphics.LinearGradient(0f, 0f, 0f, 100f, tone(.45f), tone(.93f), android.graphics.Shader.TileMode.CLAMP)
        canvas.drawPaint(paint)
        paint.shader = null
        paint.color = 0xffffdfac.toInt()
        canvas.drawCircle(49f, 61f, 26f, paint)
        repeat(5) { band ->
            paint.color = tone(.62f - .12f * band)
            val path = android.graphics.Path()
            path.moveTo(0f, 160f)
            for (x in 0..160) path.lineTo(x.toFloat(), 78f + 15f * band + 12f * kotlin.math.cos(x * .044f + band * .6f))
            path.lineTo(160f, 160f)
            canvas.drawPath(path, paint)
        }
        val data = java.io.ByteArrayOutputStream()
        bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, data)
        return data.toByteArray()
    }

    private fun capture(name: String) {
        val directory = captureDirectory ?: return
        directory.mkdirs()
        // These fixtures supply every cover. A settled Compose frame can still
        // show placeholders while the background decoder is processing the bitmaps.
        if (name == "playlist" || name == "playlist-smart") {
            // Both fixtures share one album across their rows. QueueCover uses an icon
            // placeholder, so wait for the decoded image instead of looking for ♫.
            ui.waitUntil(5_000) {
                ui.onAllNodesWithTag("queue-cover", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
        } else if (name in setOf("artists", "albums", "tracks", "filters", "discover", "search-results", "playlists")) {
            ui.waitUntil(5_000) {
                ui.onAllNodes(hasText("♫"), useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
            }
        }
        ui.waitForIdle()
        val bitmap = ui.runOnIdle {
            val dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }
            val view = dialog?.window?.decorView ?: ui.activity.findViewById<android.view.View>(android.R.id.content)
            android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888).also {
                val canvas = android.graphics.Canvas(it)
                if (dialog != null && (name.startsWith("jam-") || name.startsWith("weekly-options") || name.startsWith("create-playlist-") || name.startsWith("edit-playlist-") || name in setOf("player-actions", "saved-queues"))) {
                    // Compose draws the modal scrim in its own full-window layer.
                    val content = ui.activity.findViewById<android.view.View>(android.R.id.content)
                    if (content.width == view.width && content.height == view.height) content.draw(canvas)
                }
                view.draw(canvas)
            }
        }
        File(directory, "$name.png").outputStream().use {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    private fun press(key: Key) {
        ui.onRoot().performKeyInput { pressKey(key) }
        ui.waitForIdle()
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneHandoffTransfersCompleteQueueOnceAndWithdraws() = handoffJourney(false)

    @Test @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun remoteHandoffTransfersCompleteQueueOnceAndWithdraws() = handoffJourney(true)

    private fun handoffJourney(tv: Boolean) {
        val account = runBlocking { server.client(if (tv) "otohari-tv" else "otohari").link("Player") {} }
        val player = LibraryPlayer(ui.activity, account, rememberQueue = false)
        val owner = runBlocking { account.homeKey() }
        val first = app.otohari.core.Track("1", "First", "Band", "Record", "album", 30.0)
        val second = first.copy(id = "2", title = "Second")
        val snapshot = app.otohari.core.QueueSnapshot(listOf(first, second, first), 1, 2300L, 0, null)
        val label = app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Commute", 3)
        var visible by mutableStateOf(true)
        lateinit var link: PlayerHandoffLink
        ui.setContent {
            DisposableEffect(player) { onDispose { player.release() } }
            link = requireNotNull(rememberHandoff(owner, account, player, visible, tv))
            if (tv) {
                val input = androidx.compose.ui.platform.LocalInputModeManager.current
                LaunchedEffect(Unit) { input.requestInputMode(androidx.compose.ui.input.InputMode.Keyboard) }
            }
            CompositionLocalProvider(LocalHandoff provides link, LocalTelevision provides tv) {
                ListeningTheme(player, ArtworkSurface(), true, tv) {
                    Column(Modifier.fillMaxSize().padding(16.dp)) {
                        AccountAccess(account, tv, { error("Expired") }) { error("Unexpected back") }
                    }
                }
            }
        }
        // Robolectric parks Media3's application looper while a background reply is pending.
        fun awaitReply(done: () -> Boolean) = ui.waitUntil(5000) { ui.runOnIdle(done) }
        fun click(label: String) {
            ui.waitUntilExactlyOneExists(hasText(label), 5000)
            val node = ui.onNodeWithText(label).performScrollTo()
            if (tv) {
                node.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.RequestFocus).assertIsFocused()
                press(Key.DirectionCenter)
            } else node.performClick()
        }
        ui.runOnIdle { player.load(label, snapshot) }
        click("Player handoff")
        assertTrue(server.syncs.isEmpty())
        click("Allow player handoff")
        ui.waitUntilExactlyOneExists(hasText("Player handoff isn’t available on this server for your account.", substring = true), 5000)
        assertEquals(1, server.syncs.size)
        server.supportsHandoff = true
        ui.runOnIdle { link.refresh() }
        ui.waitUntilExactlyOneExists(hasText("Listening room"), 5000)
        capture(if (tv) "tv-linked" else "phone-linked")
        val id = server.syncs.last().getString("id")
        click("Move queue there")
        awaitReply { server.controls.size == 1 && !link.busy }
        assertEquals(id, server.controls.first().getString("target"))
        assertEquals(server.peerID, server.controls.first().getString("destination"))
        click("Continue here")
        awaitReply { server.controls.size == 2 && !link.busy }
        assertEquals(server.peerID, server.controls.last().getString("target"))
        assertEquals(id, server.controls.last().getString("destination"))
        if (tv) click("Pause")
        else ui.onNodeWithContentDescription("Pause on Listening room").performClick()
        awaitReply { server.controls.size == 3 && !link.busy }
        assertEquals("pause", server.controls.last().getString("action"))
        assertEquals(server.peerID, server.controls.last().getString("target"))
        assertFalse(server.controls.last().has("destination"))
        val move = java.util.UUID.randomUUID().toString()
        fun send(command: String) {
            server.handoffCommand = command
            ui.runOnIdle { link.refresh() }
        }
        fun sent(command: String) = server.syncs.count { it.optJSONObject("receipt")?.optString("id") == command }
        send("""{"action":"transfer","id":"$move"}""")
        awaitReply { sent(move) >= 1 }
        val queue = server.syncs.first { it.has("receipt") }.getJSONObject("receipt").getJSONObject("queue")
        assertEquals(2300L, queue.getLong("position_ms"))
        assertEquals(1, queue.getInt("index"))
        assertEquals(false, queue.getBoolean("playing"))
        assertEquals(3, queue.getJSONArray("tracks").length())
        val receive = java.util.UUID.randomUUID().toString()
        val generation = ui.runOnIdle { player.queueID }
        val invalid = java.util.UUID.randomUUID().toString()
        send("""{"action":"transfer","id":"$invalid","queue":{"tracks":[]}}""")
        awaitReply { sent(invalid) > 0 }
        val rejected = server.syncs.last().getJSONObject("receipt")
        assertTrue(rejected.has("error"))
        assertFalse(rejected.has("queue"))
        ui.runOnIdle { assertEquals(generation, player.queueID) }
        send("""{"action":"transfer","id":"$receive","queue":$queue}""")
        awaitReply { sent(receive) >= 1 }
        ui.runOnIdle { link.refresh() }
        awaitReply { sent(receive) >= 2 }
        ui.runOnIdle {
            assertEquals(generation + 1, player.queueID)
            assertEquals(listOf("1", "2", "1"), player.queue.map { it.id })
            assertEquals(2300L, player.player.currentPosition)
            assertFalse(player.player.playWhenReady)
            server.handoffCommand = null
            visible = false
        }
        awaitReply { server.syncs.last().optBoolean("disconnect") }
        ui.runOnIdle { visible = true }
        awaitReply { server.syncs.last().getString("id") != id && link.peers.isNotEmpty() }
        click("Allow player handoff")
        awaitReply { server.syncs.last().optBoolean("disconnect") }
        ui.runOnIdle { assertFalse(link.enabled); assertTrue(link.peers.isEmpty()) }
    }

    @Test fun remoteAccountSourceAndPersonalMixAreIndependent() {
        server.discoverySource = "listenbrainz"
        val session = runBlocking { server.client("otohari-tv").link("TV") {} }
        var closed = false
        ui.setContent { ListeningSettings(session, true, { error("Unexpected sign-out") }) { closed = true } }
        ui.waitUntilExactlyOneExists(hasText("✓ ListenBrainz"), 5000)
        ui.onNodeWithText("✓ ListenBrainz").requestFocus()
        press(Key.DirectionDown)
        ui.onNodeWithText("Last.fm").assertIsFocused()
        press(Key.DirectionCenter)
        ui.onNodeWithText("✓ Last.fm").assertIsFocused()
        repeat(4) { press(Key.DirectionDown) }
        ui.onNodeWithText("Refresh personal mix").assertIsFocused()
        press(Key.DirectionCenter)
        ui.waitUntilExactlyOneExists(hasText("Refreshing your personal mix in the background."), 5000)
        assertEquals(1, server.personalRefreshes)
        assertEquals("listenbrainz", server.discoverySource)
        ui.onNodeWithText("Save to DN").requestFocus()
        press(Key.DirectionCenter)
        ui.waitUntil(5000) { closed }
        assertEquals("lastfm", server.discoverySource)
    }

    @Test fun remoteWebPageShowsOnlyTheDestinationAndClosesWithSelect() {
        val url = "https://music.example/dn/library/albums/record01"
        ui.setContent { WebDetail(url, "Open in web app", television = true) }
        ui.onNodeWithText("Open on phone").requestFocus()
        press(Key.DirectionCenter)
        ui.onNodeWithText(url).assertIsDisplayed()
        ui.onNodeWithContentDescription("Scan to open on phone").assertIsDisplayed()
        ui.onNodeWithText("Close").assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        ui.onNodeWithText(url).assertDoesNotExist()
        ui.onNodeWithText("Open on phone").assertIsFocused()
    }

    private val server = JourneyServer()
    private val launches = PlaylistLaunch()
    private var generation by mutableIntStateOf(0)
    private var foreground by mutableStateOf(true)

    private var playPolicy: (() -> String)? = null
    private var testFontScale: Float? = null

    @Test @Config(qualifiers = "w320dp-h640dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneSearchLongLabelsAndExplicitDisplayAtLargeText() {
        var typeScale by mutableFloatStateOf(1.8f)
        lateinit var display: SearchDisplayPreference
        val category = app.otohari.core.Destination.Albums
        val inherited = app.otohari.home.LibraryPageDisplay(true, 3)
        ui.setContent {
            CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(1f, typeScale),
                LocalLanguage provides InterfaceLanguage(AppLanguage.fr, null) {}
            ) {
                val current = rememberSearchDisplay("search-fixture", category, inherited)
                SideEffect { display = current }
                MaterialTheme {
                    Column(Modifier.fillMaxSize().padding(16.dp)) {
                        PhoneSearchHeader("", {}, true, {}, {}, {}, {}, null, {}, {}) { }
                    }
                }
            }
        }
        for (label in listOf("Rechercher", "Ma bibliothèque", "Catégorie de recherche", "Principaux résultats")) {
            val bounds = ui.onNodeWithText(label).assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue(bounds.left >= 16.dp && bounds.right <= 304.dp)
        }
        ui.runOnIdle { assertFalse(display.value.grid); typeScale = 1f }
        ui.runOnIdle { assertEquals(inherited, display.value); typeScale = 1.8f }
        ui.runOnIdle { assertFalse(display.value.grid); display.save(inherited); typeScale = 1f }
        ui.runOnIdle { typeScale = 1.8f }
        ui.runOnIdle { assertEquals(inherited, display.value) }
    }

    @Test @Config(qualifiers = "w320dp-h640dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneSearchCategoryKeepsQueryAndLibraryScopeAtLargeText() {
        capturePhone = true
        testFontScale = 1.8f
        homeFixture(runBlocking { server.client("otohari").link("Phone") {} })
        launchLibrary(false)
        ui.onNode(hasText("Search") and isSelectable()).performClick()
        val field = ui.onNode(hasSetTextAction())
        ui.onNodeWithText("Library only").performClick()
        field.performTextReplacement("River")
        ui.onNodeWithText("Search category").assertIsDisplayed().performClick()
        for (name in listOf("Artists", "Albums", "Songs", "Genres", "Playlists")) {
            ui.onNodeWithText(name).assertExists()
        }
        ui.onNodeWithText("Albums").performClick()
        field.assertTextContains("River")
        ui.onNodeWithText("Library only").assertIsOn()
        ui.onNodeWithText("Search category").assertIsDisplayed()
        ui.onNodeWithText("Albums").assertIsDisplayed()
        ui.onNodeWithText("Songs").assertDoesNotExist()
        ui.waitUntilExactlyOneExists(hasText("Couldn’t load search results."), 5000)
        ui.onNodeWithText("No matches in your library.").assertDoesNotExist()
        capture("search-retry")
        server.artistCapture = mapOf("/dn/api/v3/library/albums" to
            """{"items":[{"id":"record01","title":"River Lights","artist_name":"The Slow Hours"}]}""")
        ui.onNodeWithText("Retry").performClick()
        ui.waitUntilExactlyOneExists(hasText("River Lights"), 5000)
        ui.onNodeWithText("River Lights").assertIsDisplayed()
        field.assertTextContains("River")
        ui.onNodeWithText("Library only").assertIsOn()
        ui.onNodeWithText("Retry").assertDoesNotExist()
        capture("search-large")
        field.performTextReplacement("River draft")
        ui.onNode(hasText("Home") and isSelectable()).performClick()
        ui.onNode(hasText("Search") and isSelectable()).performClick()
        field.assertTextContains("River draft")
        // A draft shows hints. Restoring the submitted text should reveal the prior results without submitting.
        field.performTextReplacement("River")
        ui.waitUntilExactlyOneExists(hasText("River Lights"), 5000)
        ui.onNodeWithText("Albums").assertIsDisplayed()
        ui.onNodeWithText("Library only").assertIsOn()
        field.performTextReplacement("spotify:track:1234567890123456789012")
        ui.onNodeWithText("Search category").assertDoesNotExist()
        ui.onNodeWithText("Look up song link").assertDoesNotExist()
        ui.onNodeWithText("Turn off Library only to look up a song link.").assertIsDisplayed()
        ui.onNode(hasText("Library") and isSelectable()).performClick()
        ui.onNode(hasText("Search") and isSelectable()).performClick()
        ui.onNodeWithText("Search category").assertIsDisplayed()
        ui.onNodeWithText("Top results").assertIsDisplayed()
        ui.onNodeWithContentDescription("Clear search").assertDoesNotExist()
        assertTrue(server.events.isEmpty())
    }

    private fun launchLibrary(television: Boolean, rememberQueue: Boolean = false, withDownloads: Boolean = false,
                              account: DroppedNeedle.Session = runBlocking {
                                  server.client(if (television) "otohari-tv" else "otohari").link(if (television) "TV" else "Phone") {}
                              }, setup: (LibraryPlayer) -> Unit = {}) {
        ui.setContent {
            key(generation) {
                val context = LocalContext.current
                val player = remember { LibraryPlayer(context, account, rememberQueue = rememberQueue, background = withDownloads).also(setup) }
                val launch = launches
                DisposableEffect(player) { onDispose { player.release() } }
                var surface by remember { mutableStateOf(ArtworkSurface()) }
                val screen: @Composable () -> Unit = {
                    val body = Modifier.fillMaxSize()
                    ListeningColumn(player, television, when {
                        television -> body.padding(horizontal = 42.dp, vertical = 26.dp)
                        capturePhone -> body.listeningInsets(false) { surface.immersive }
                        else -> body
                    }) {
                        val density = androidx.compose.ui.platform.LocalDensity.current
                        // The plain MaterialTheme host also needs the production TV/phone
                        // mode for nested controls such as the smart filter editor.
                        CompositionLocalProvider(LocalPlayPolicy provides playPolicy,
                            LocalTelevision provides television,
                            androidx.compose.ui.platform.LocalDensity provides (testFontScale?.let {
                                androidx.compose.ui.unit.Density(density.density, it)
                            } ?: density)) {
                            Library(account, player, television, foreground, { surface = it }, launch, false, {}, { error("Unexpected sign-out") })
                        }
                    }
                }
                if (capturePhone) ListeningTheme(player, surface, true, television, screen)
                else MaterialTheme(content = screen)
            }
        }
    }

    @Test @Config(qualifiers = "w410dp-h820dp-port-mdpi")
    fun phoneSharesQueueAndBrowsesJamWithoutReplacingLocalQueue() = sharedQueueJourney(false)

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneLibraryJamSourcesPreservePersonalPlayback() {
        capturePhone = true
        val session = runBlocking { server.client("otohari").link("Phone") {} }
        homeFixture(session)
        val track = app.otohari.core.Track("1", "Personal", "Band", "Home", "record01", 30.0)
        val other = track.copy(id = "2", title = "Morning")
        server.sampleCovers["x"] = sampleCover(1)
        val named = app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Commute", 2)
        val personal = app.otohari.core.QueueSnapshot(listOf(other, track), 1, 2000, 0, null)
        server.jam = """{"jam":null,"invites":[]}"""
        server.startedJam = """{"invites":[],"jam":{"id":"r","name":"Night","revision":1,"now_ms":100500,
            "people":[{"id":11,"user_id":"listener","name":"Jo","host":true,"state":"joined"}],
            "playing":{"song_id":7,"is_playing":false,"player":"web","at_ms":100500,"position_ms":0},"songs_wait":true,"members_steer":true,"queue":[7,8],"waiting":[],
            "songs":[{"id":7,"track":{"id":"2","title":"Morning","artist_name":"Band","album_id":"x","album_title":"Album"}},
            {"id":8,"track":{"id":"2","title":"Morning","artist_name":"Band","album_id":"x","album_title":"Album"}}]}}"""
        val local = """{"source_type":"local","library_file_id":"2","track_name":"Morning","artist_name":"Band","album_id":"x"}"""
        server.artistCapture = mapOf(
            "/dn/api/v3/playlists" to """{"playlists":[{"id":"mix","name":"Daybreak"},{"id":"none","name":"Unavailable"}]}""",
            "/dn/api/v3/smart-playlists" to "[]",
            "/dn/api/v3/playlists/mix" to """{"id":"mix","tracks":[$local,{"source_type":""},$local]}""",
            "/dn/api/v3/playlists/none" to """{"id":"none","tracks":[{"source_type":""}]}""")
        lateinit var library: LibraryPlayer
        launchLibrary(false, account = session) {
            library = it
            it.load(named, personal)
        }
        ui.waitUntil(5000) { library.savedQueues.value != null }
        val queues = requireNotNull(library.savedQueues.value)
        repeat(6) { queues.save("Trip $it", personal) }
        val saved = queues.save("Weekend", personal.copy(tracks = listOf(track, other), offsetMs = 7000L))
        fun tap(label: String) {
            ui.waitUntilAtLeastOneExists(hasText(label), 5000)
            ui.onNodeWithText(label).performClick()
        }
        ui.onNode(hasText("Library") and isSelectable()).performClick()
        ui.onNodeWithText("Jams").performScrollTo().performClick()
        ui.waitUntilExactlyOneExists(hasText("Now Playing queue"), 5000)
        capture("jam-sources")
        tap("Now Playing queue")
        ui.onNode(hasText("1 song", substring = true) and hasText("0:02", substring = true)).assertIsDisplayed()
        ui.onNode(hasText("Personal") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        ui.runOnIdle { library.load(named, personal.copy(index = 0)) }
        tap("Start Jam")
        ui.onNodeWithText("The queue changed. Choose it again to review.").assertIsDisplayed()
        assertTrue(server.jamStarts.isEmpty())
        ui.runOnIdle { library.load(named, personal) }
        tap("Saved queue")
        ui.waitUntilExactlyOneExists(hasText("Search saved queues"), 5000)
        ui.onNode(hasSetTextAction()).performTextInput("Week")
        ui.waitUntilExactlyOneExists(hasText("Weekend"), 5000)
        capture("jam-saved")
        tap("Weekend")
        // Saved queue details arrive from Dispatchers.IO after the tap.
        ui.waitUntilExactlyOneExists(hasText("Start Jam"), 5000)
        ui.onNode(hasText("Weekend", substring = true) and hasText("0:07", substring = true)).assertIsDisplayed()
        ui.onNode(hasText("Morning") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        tap("Cancel")
        ui.waitUntilExactlyOneExists(hasText("Weekend"), 5000)
        ui.onNodeWithText("Week").assertExists()
        ui.onNodeWithContentDescription("Clear search").performClick()
        ui.onNodeWithText("Trip 1").assertExists()
        tap("Back")
        tap("Playlist")
        ui.waitUntilExactlyOneExists(hasText("Daybreak"), 5000)
        capture("jam-playlists")
        tap("Unavailable")
        ui.waitUntilExactlyOneExists(hasText("This playlist has no playable library songs."), 5000)
        tap("Daybreak")
        ui.waitUntilExactlyOneExists(hasText("Start Jam"), 5000)
        ui.onNode(hasText("2 songs", substring = true) and hasText("1 unavailable song", substring = true)).assertIsDisplayed()
        ui.waitUntil(5000) { ui.onAllNodesWithTag("queue-cover", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        capture("jam-review")
        assertTrue(server.jamStarts.isEmpty())
        tap("Start Jam")
        ui.waitUntilAtLeastOneExists(hasText("Play Jam here"), 5000)
        capture("jam-queue")
        tap("People")
        capture("jam-people")
        tap("Settings")
        capture("jam-settings")
        ui.onNodeWithText("Review song requests").assertIsOn().performClick()
        ui.onNodeWithText("Approve requests automatically?").assertIsDisplayed()
        tap("Cancel")
        ui.onNodeWithText("Review song requests").assertIsOn()
        tap("End Jam")
        ui.onNodeWithText("This ends the Jam for everyone.").assertIsDisplayed()
        tap("Cancel")
        tap("Queue")
        val request = server.jamStarts.single()
        assertEquals("""["2","2"]""", request.getJSONArray("track_ids").toString())
        assertFalse(request.getBoolean("is_playing"))
        assertEquals(0L, request.getLong("position_ms"))
        tap("Close")
        ui.runOnIdle {
            assertEquals("Personal", library.current?.title)
            assertEquals(2000L, library.player.currentPosition)
            assertFalse(library.player.playWhenReady)
            assertEquals(personal.tracks, library.queue)
        }
        assertEquals(7000L, queues.load(saved.id).offsetMs)
    }

    @Test @Config(qualifiers = "w320dp-h640dp-port-mdpi")
    fun phoneLibraryJamAllowsPlaylistWithoutPlayback() {
        capturePhone = true
        val session = runBlocking { server.client("otohari").link("Phone") {} }
        homeFixture(session)
        server.jam = """{"jam":null,"invites":[]}"""
        launchLibrary(false, account = session)
        ui.onNode(hasText("Library") and isSelectable()).performClick()
        ui.onNodeWithText("Jams").performScrollTo().performClick()
        ui.waitUntilExactlyOneExists(hasText("Start a Jam"), 5000)
        ui.onNodeWithText("Now Playing queue").assertDoesNotExist()
        ui.onNodeWithText("Playlist").assertIsDisplayed()
        ui.onNodeWithText("Saved queue").performClick()
        ui.waitUntilExactlyOneExists(hasText("No saved queues on this device."), 5000)
        ui.onNodeWithText("Back").performClick()
        ui.onNodeWithText("Close").performClick()
        assertTrue(server.jamStarts.isEmpty())
    }

    @Test fun remoteSharesQueueAndBrowsesJamWithoutReplacingLocalQueue() = sharedQueueJourney(true)

    @Test @Config(qualifiers = "w410dp-h820dp-port-mdpi")
    fun phoneEditsJamAndAdmitsGuest() = editJamJourney(false)

    @Test fun remoteEditsJamAsMember() = editJamJourney(true)

    @Test fun remoteHostsGuestLink() = editJamJourney(true, host = true)

    @Test fun remoteSeeksJamWithoutTouchingLocalQueue() = editJamJourney(true, host = false, seek = true)

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneSeeksJamWithoutTouchingLocalQueue() = editJamJourney(false, host = false, seek = true)

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneReviewsJamBatch() = editJamJourney(false, batch = true)
    @Test fun remoteReviewsJamBatch() = editJamJourney(true, host = true, batch = true)

    private fun editJamJourney(television: Boolean, host: Boolean = !television,
                               seek: Boolean = false, batch: Boolean = false) {
        val account = runBlocking { server.client(if (television) "otohari-tv" else "otohari").link("Device") {} }
        server.jam = """{"invites":[],"jam":{"id":"r","name":"Night","revision":2,
            "people":[{"id":11,"user_id":"listener","name":"Jo","host":$host,"state":"joined"},
                {"id":12,"name":"Pat","host":false,"state":"waiting"},{"id":13,"user_id":"other","name":"Kai","host":${!host},"state":"joined"}],
            "playing":{"song_id":7,"is_playing":false,"player":"web"},"songs_wait":true,"members_steer":true,"queue":[7,8,9],"waiting":[],
            "songs":[{"id":7,"track":{"id":"3","title":"Now","artist_name":"Band","album_id":"x","album_title":"Album"}},
                {"id":8,"added_by":13,"track":{"id":"4","title":"Other","artist_name":"Band","album_id":"x","album_title":"Album"}},
                {"id":9,"added_by":11,"track":{"id":"5","title":"Later","artist_name":"Band","album_id":"x","album_title":"Album"}}]}}"""
        if (batch) server.jam = server.jam.replace("""[7,8,9],"waiting":[]""", """[7],"waiting":[8,9]""")
        if (seek) {
            val doc = JSONObject(server.jam)
            val jam = doc.getJSONObject("jam").put("now_ms", 11000)
            jam.getJSONObject("playing").put("at_ms", 10000).put("position_ms", 5000).put("is_playing", true)
            jam.getJSONArray("songs").getJSONObject(0).getJSONObject("track").put("duration_seconds", 60)
            server.jam = doc.toString()
        }
        fun snapshot() = JSONObject(server.jam).getJSONObject("jam")
        lateinit var library: LibraryPlayer
        ui.setContent {
            val owner = remember {
                LibraryPlayer(ui.activity, account, rememberQueue = false).also {
                    library = it
                    val track = app.otohari.core.Track("1", "Personal", "Band", "Record", "record", 12.0)
                    it.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Saved", 1),
                        app.otohari.core.QueueSnapshot(listOf(track), 0, 2500, 0, null))
                }
            }
            DisposableEffect(owner) { onDispose { owner.release() } }
            androidx.compose.runtime.CompositionLocalProvider(LocalTelevision provides television) {
                MaterialTheme { JamButton(account, owner, { error("Session expired") }) }
            }
        }
        fun activate(label: String, scroll: Boolean = true) {
            if (scroll) ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(label))
            val node = ui.onNodeWithText(label)
            if (television) {
                node.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.RequestFocus)
                node.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
            } else node.performClick()
            ui.waitForIdle()
        }
        activate("Jams", false)
        assertTrue(server.guestCalls.isEmpty())
        if (batch) {
            activate("Approve all")
            activate("Cancel", false)
            assertEquals(2, snapshot().getInt("revision"))
            activate("Approve all")
            activate("Confirm", false)
            assertEquals("[7,8,9]", snapshot().getJSONArray("queue").toString())
            activate("Clear up next")
            activate("Cancel", false)
            assertEquals(3, snapshot().getInt("revision"))
            activate("Clear up next")
            activate("Confirm", false)
            assertEquals("[7]", snapshot().getJSONArray("queue").toString())
            assertEquals(4, snapshot().getInt("revision"))
            activate("Close", false)
            ui.runOnIdle {
                assertEquals("Personal", library.current?.title)
                assertTrue(server.hostWrites.isEmpty())
            }
            return
        }
        if (seek) {
            activate("Forward 15s")
            val ask = snapshot().getJSONObject("playing").getJSONObject("asked")
            assertEquals(21000, ask.getInt("position_ms"))
            assertEquals(7, ask.getInt("song_id"))
            ui.onNodeWithText("Waiting for the host’s player…").assertExists()
            ui.onNodeWithText("Forward 15s").assertDoesNotExist()
            activate("Close", false)
            ui.runOnIdle {
                assertEquals("Personal", library.current?.title)
                assertFalse(library.player.playWhenReady)
                assertTrue(server.hostWrites.isEmpty())
            }
            return
        }
        if (!television) {
            activate("Settings", false)
            ui.onNodeWithText(if (host) "End Jam" else "Leave Jam").assertExists()
            activate("People", false)
        }
        if (host) {
            activate("Guest link")
            activate("Create guest link", false)
            activate("Cancel", false)
            assertEquals(listOf("GET"), server.guestCalls)
            activate("Create guest link", false)
            activate("Confirm", false)
            ui.onNodeWithText("003456").assertIsDisplayed()
            val qr = ui.onNodeWithContentDescription("Scan to join the Jam").assertIsDisplayed()
            val bounds = qr.fetchSemanticsNode().boundsInRoot
            assertTrue("QR clipped: $bounds", bounds.width >= 174 && bounds.height >= 174)
            activate("Turn off guest link", false)
            activate("Confirm", false)
            ui.onNodeWithText("003456").assertDoesNotExist()
            assertEquals(listOf("POST", "DELETE"), server.guestCalls.filter { it != "GET" })
        }
        if (television) activate("Listeners") else ui.onNodeWithText("Listeners").assertExists()
        if (!host) {
            ui.onNodeWithText("Admit guest").assertDoesNotExist()
        } else {
            activate("Admit guest")
            activate("Confirm", false)
            assertEquals("joined", snapshot().getJSONArray("people").getJSONObject(1).getString("state"))
        }
        activate(if (television) "Back" else "Queue", false)
        if (television) activate("Later · Band") else {
            val song = hasText("Later") and hasText("Band")
            ui.onNode(hasScrollToIndexAction()).performScrollToNode(song)
            ui.onNode(song).performClick()
        }
        ui.onNodeWithText("Added by you").assertExists()
        activate("Move up")
        assertEquals("[7,9,8]", snapshot().getJSONArray("queue").toString())
        activate("Remove from Jam")
        activate("Cancel", false)
        assertEquals("[7,9,8]", snapshot().getJSONArray("queue").toString())
        activate("Remove from Jam")
        activate("Confirm", false)
        assertEquals("[7,8]", snapshot().getJSONArray("queue").toString())
        activate("Close", false)
        ui.runOnIdle {
            assertEquals("Personal", library.current?.title)
            assertEquals(2500L, library.player.currentPosition)
            assertFalse(library.player.playWhenReady)
            assertTrue(server.events.isEmpty())
            assertEquals(0, server.queueWrites.get())
            assertTrue(server.hostWrites.isEmpty())
        }
    }

    private fun sharedQueueJourney(television: Boolean) {
        val account = runBlocking { server.client(if (television) "otohari-tv" else "otohari").link("Device") {} }
        val song = app.otohari.core.Track("1", "Here", "Band", "Record", "record", 12.0)
        server.sharedQueue = """{"tracks":[{"id":"2","title":"Elsewhere","artist_name":"Band","album_id":"record","album_title":"Record"}],"current_index":0,"position_ms":3200,"changed_at":7,"changed_by":"Web"}"""
        server.jam = """{"invites":[],"jam":{"id":"r","name":"Night","revision":2,"people":[{"user_id":"listener","host":false,"state":"joined"}],
            "playing":{"song_id":7,"is_playing":true,"player":"web"},"songs_wait":true,"members_steer":false,"queue":[7],"waiting":[],
            "songs":[{"id":7,"track":{"id":"3","title":"Together","artist_name":"Band","album_id":"x","album_title":"Album"}}]}}"""
        lateinit var library: LibraryPlayer
        ui.setContent {
            val owner = remember {
                LibraryPlayer(ui.activity, account, rememberQueue = false).also {
                    library = it
                    serveAudio(it, wave(), java.util.concurrent.CopyOnWriteArrayList())
                    it.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Saved", 1),
                        app.otohari.core.QueueSnapshot(listOf(song), 0, 2000, 0, null))
                }
            }
            DisposableEffect(owner) { onDispose { owner.release() } }
            androidx.compose.runtime.CompositionLocalProvider(LocalTelevision provides television) {
                MaterialTheme { Column(Modifier.fillMaxSize()) {
                    Queue(owner, owner.queue, 0, television, account, {}, {}, {})
                } }
            }
        }
        fun activate(text: String) {
            val node = ui.onNodeWithText(text)
            if (television) {
                node.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.RequestFocus)
                node.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
            } else node.performClick()
            ui.waitForIdle()
        }
        if (!television) activate("Options")
        activate("Jams")
        if (television) ui.onNodeWithText("Together · Band").assertIsDisplayed()
        else ui.onNode(hasText("Together") and hasText("Band")).assertIsDisplayed()
        ui.onNodeWithText("Next").assertDoesNotExist()
        activate("Close")
        ui.runOnIdle { assertEquals("Here", library.current?.title) }
        if (!television) {
            activate("Options")
            ui.waitUntilExactlyOneExists(hasText("Shared play queue"), 5000)
        }
        activate("Shared play queue")
        ui.onNodeWithText("Elsewhere", substring = true).assertIsDisplayed()
        activate("Load paused")
        ui.onNodeWithContentDescription("Share on pause").assertIsOff().apply {
            if (!television) performClick()
        }
        activate("Load paused")
        ui.runOnIdle {
            assertEquals("Elsewhere", library.current?.title)
            assertEquals(3200L, library.player.currentPosition)
            assertFalse(library.player.playWhenReady)
            assertTrue(server.events.isEmpty())
            assertEquals(!television, library.sharedQueue.value != null)
            library.toggle()
        }
        awaitPlayback(library) { library.player.isPlaying }
        ui.runOnIdle { library.toggle() }
        if (television) {
            ui.waitForIdle()
            assertEquals(0, server.queueWrites.get())
            return
        }
        awaitPlayback(library) { library.sharedQueue.value?.changedAt == 8L }
        assertEquals(1, server.queueWrites.get())
        server.sharedQueue = JSONObject(server.sharedQueue).put("changed_at", 9).toString()
        ui.runOnIdle { library.toggle() }
        awaitPlayback(library) { library.player.isPlaying }
        ui.runOnIdle { library.toggle() }
        awaitPlayback(library) { library.sharingStopped.value }
        assertNull(library.sharedQueue.value)
        assertEquals(1, server.queueWrites.get())
    }

    @Test @Config(qualifiers = "w410dp-h820dp-port-mdpi")
    fun phoneListensAlongAndRestoresPersonalQueue() = listenAlongJourney(false)

    @Test fun remoteListensAlongAndRestoresPersonalQueue() = listenAlongJourney(true)

    @Test @Config(qualifiers = "w410dp-h820dp-port-mdpi")
    fun phoneHostsJamAndStopsOnTakeover() = listenAlongJourney(false, hosting = true)

    @Test fun remoteHostsJamAndPausesOnExit() = listenAlongJourney(true, hosting = true)

    @Test fun remoteHostsJamThroughTwoNaturalEnds() = listenAlongJourney(true, hosting = true, natural = true)

    @Test @Config(qualifiers = "w410dp-h820dp-port-mdpi")
    fun phoneSelectsJamOccurrence() = listenAlongJourney(false, hosting = true, pick = true)
    @Test fun remoteSelectsJamOccurrence() = listenAlongJourney(true, hosting = true, pick = true)

    private fun listenAlongJourney(television: Boolean, hosting: Boolean = false, natural: Boolean = false, pick: Boolean = false) {
        val account = runBlocking { server.client(if (television) "otohari-tv" else "otohari").link("Guest") {} }
        val personal = app.otohari.core.Track("1", "Here", "Band", "Record", "record", 12.0)
        val name = app.otohari.core.QueueName(java.util.UUID.randomUUID(), "My queue", 2)
        fun update(song: Int, playing: Boolean, revision: Int, offset: Long) {
            server.jam = """{"invites":[],"jam":{"id":"r","name":"Night","revision":$revision,"now_ms":100500,
                "people":[{"user_id":"listener","host":$hosting,"state":"joined"}],
                "playing":{"song_id":$song,"is_playing":$playing,"player":"web","at_ms":100000,"position_ms":$offset},
                "songs_wait":true,"members_steer":false,"queue":[7,8],"waiting":[],
                "songs":[{"id":7,"track":{"id":"2","title":"Together","artist_name":"Band","album_id":"x","album_title":"Album","duration_seconds":12}},
                         {"id":8,"track":{"id":"2","title":"Together","artist_name":"Band","album_id":"x","album_title":"Album","duration_seconds":12}}]}}"""
        }
        val staleSample = runBlocking { account.discover().firstNotNullOf { it.mix }.entries.firstNotNullOf { it.sample } }
        update(7, !hosting, 1, if (hosting) 2000 else 1500)
        lateinit var library: LibraryPlayer
        ui.setContent {
            val owner = remember {
                LibraryPlayer(ui.activity, account, rememberQueue = false).also {
                    library = it
                    serveAudio(it, wave(), java.util.concurrent.CopyOnWriteArrayList())
                    it.load(name, app.otohari.core.QueueSnapshot(listOf(personal, personal), 1, 3100, 2, null))
                    it.setAutoplay(true)
                }
            }
            DisposableEffect(owner) { onDispose { owner.release() } }
            androidx.compose.runtime.CompositionLocalProvider(LocalTelevision provides television) {
                MaterialTheme { Column(Modifier.fillMaxSize()) {
                    Queue(owner, owner.queue, owner.player.currentMediaItemIndex, television, account, {}, {}, {})
                } }
            }
        }
        fun pressLabel(text: String) {
            val node = ui.onNodeWithText(text)
            if (television) {
                node.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.RequestFocus)
                node.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
            } else node.performClick()
            ui.waitForIdle()
        }
        if (!television) pressLabel("Options")
        pressLabel("Jams")
        pressLabel(if (hosting) "Play Jam here" else "Listen along")
        pressLabel("Close")
        awaitPlayback(library) { library.player.isPlaying && library.current?.title == "Together" }
        assertTrue(library.player.currentPosition >= 2000)
        assertEquals(0, library.player.repeatMode)
        assertNull(library.accountSnapshot())
        val first = library.occurrence.value
        ui.runOnIdle {
            assertFalse(library.preview.open(staleSample))
            assertNotNull(library.listeningAlong.value)
            assertTrue(library.player.isPlaying)
            assertEquals(first, library.occurrence.value)
            assertTrue(server.previews.isEmpty())
        }
        if (hosting) {
            val owner = server.hostWrites.first().getString("player")
            assertTrue(server.hostWrites.first().getBoolean("take"))
            ui.runOnIdle {
                library.player.repeatMode = 1
                library.pauseJam(true)
                library.pauseJam(false)
            }
            awaitPlayback(library) { library.player.isPlaying }
            assertEquals(0, library.player.repeatMode)
            pressLabel("Pause Jam")
            awaitPlayback(library) { !library.player.playWhenReady && !server.hostWrites.last().getBoolean("is_playing") }
            pressLabel("Resume Jam")
            awaitPlayback(library) { library.player.isPlaying && server.hostWrites.last().getBoolean("is_playing") }
            assertEquals(first, library.occurrence.value)
            if (natural) {
                awaitNaturalEnd(library) { library.player.isPlaying && library.occurrence.value != first }
            } else {
                if (pick) {
                    val row = (if (television) hasText("Together · Band") else hasText("Together") and hasText("Band")) and hasClickAction()
                    if (!television) {
                        pressLabel("Jams")
                        val list = ui.onNode(hasScrollToIndexAction() and hasAnyAncestor(isDialog()))
                        list.performScrollToNode(row)
                        ui.onNode(row and hasAnyAncestor(isDialog())).performClick()
                        list.performScrollToNode(hasText("Play now"))
                        pressLabel("Play now")
                        pressLabel("Close")
                    } else {
                        val occurrence = ui.onNode(row)
                        occurrence.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.RequestFocus)
                        occurrence.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
                    }
                } else pressLabel("Next")
                awaitPlayback(library) { library.player.isPlaying && library.occurrence.value != first }
            }
            assertEquals(8L, server.hostWrites.last().getLong("song_id"))
            if (natural) {
                awaitNaturalEnd(library) { library.listeningAlong.value == null }
                assertFalse(server.hostWrites.last().getBoolean("is_playing"))
            } else if (television) {
                pressLabel("Stop hosting")
                awaitPlayback(library) { !server.hostWrites.last().getBoolean("is_playing") }
            } else {
                update(8, true, 20, 3500)
                awaitPlayback(library) { library.listeningAlong.value == null }
                assertTrue(server.hostWrites.last().getBoolean("is_playing"))
            }
            assertTrue(server.hostWrites.all { it.getString("player") == owner })
            assertEquals(1, server.hostWrites.count { it.getBoolean("take") })
        } else {
            update(7, false, 2, 2400)
            awaitPlayback(library) { !library.player.playWhenReady }
            assertFalse(library.jamPaused.value)
            ui.runOnIdle { library.player.play() } // Headset Play while host is paused.
            ui.runOnIdle {
                assertFalse(library.player.playWhenReady)
                assertFalse(library.jamPaused.value)
            }
            update(7, true, 3, 4100)
            awaitPlayback(library) { library.player.isPlaying && library.player.currentPosition >= 4600 }
            assertEquals(first, library.occurrence.value)
            pressLabel("Pause here")
            update(8, true, 4, 200)
            awaitPlayback(library) { library.listeningAlong.value?.jam?.upcoming?.first()?.id == 8L }
            assertFalse(library.player.playWhenReady)
            assertEquals(first, library.occurrence.value)
            pressLabel("Rejoin live")
            awaitPlayback(library) { library.player.isPlaying && library.occurrence.value != first }
            if (television) {
                server.jam = """{"jam":null,"invites":[]}"""
                awaitPlayback(library) { library.listeningAlong.value == null }
            } else pressLabel("Stop listening")
        }
        ui.runOnIdle {
            assertEquals(name, library.queueName.value)
            assertEquals(listOf(personal, personal), library.queue)
            assertEquals(3100L, library.player.currentPosition)
            assertEquals(1, library.player.currentMediaItemIndex)
            assertEquals(2, library.player.repeatMode)
            assertFalse(library.player.playWhenReady)
            assertEquals(0, server.queueWrites.get())
        }
    }

    private fun dragGrip(from: String, to: String) {
        val a = ui.onNodeWithContentDescription("Move track " + from)
        val b = ui.onNodeWithContentDescription("Move track " + to)
        val distance = b.fetchSemanticsNode().boundsInRoot.center.y - a.fetchSemanticsNode().boundsInRoot.center.y
        a.performTouchInput { swipe(center, center.copy(y = center.y + distance), 160) }
        ui.waitForIdle()
    }

    @Test @Config(qualifiers = "w410dp-h900dp-port-mdpi")
    fun phoneGripMovesOnlyTheSelectedUpcomingOccurrence() {
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        val song = app.otohari.core.Track("1", "Same", "Band", "Record", "record", 12.0)
        val songs = listOf(song, song, song.copy(id = "2", title = "Other"), song)
        lateinit var library: LibraryPlayer
        ui.setContent {
            val owner = remember {
                LibraryPlayer(ui.activity, account, rememberQueue = false).also {
                    library = it
                    it.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Saved", 4),
                        app.otohari.core.QueueSnapshot(songs, 0, 2000, 0, null))
                }
            }
            DisposableEffect(owner) { onDispose { owner.release() } }
            val order by owner.upcoming.collectAsState()
            MaterialTheme { Column(Modifier.fillMaxSize()) {
                Queue(owner, remember(order) { owner.queue }, 0, false, account, {}, {}, {})
            } }
        }
        ui.onNodeWithContentDescription("Move track 2 · Same").assertIsDisplayed()
        ui.onNodeWithContentDescription("Move track 1 · Same").assertIsDisplayed()
        val playing = ui.runOnIdle { library.occurrence.value }
        ui.onAllNodesWithText("Same")[1].performTouchInput { longClick() }
        ui.onNodeWithText("1 selected").assertIsDisplayed()
        ui.onAllNodesWithContentDescription("Same")[0].performClick()
        ui.onNodeWithText("2 selected").assertIsDisplayed()
        ui.onNodeWithContentDescription("Cancel selection").performClick()
        ui.onAllNodesWithText("More actions for Same")[0].performClick()
        ui.onNodeWithText("Song details").assertIsDisplayed()
        ui.onNodeWithText("Cancel").performClick()
        dragGrip("4 · Same", "2 · Same")
        ui.runOnIdle {
            assertEquals(listOf("1", "1", "1", "2"), library.queue.map { it.id })
            assertEquals(0, library.player.currentMediaItemIndex)
            assertFalse(library.player.playWhenReady)
        }
        dragGrip("2 · Same", "4 · Other")
        ui.runOnIdle { assertEquals(songs, library.queue) }
        ui.onNodeWithContentDescription("Move track 3 · Other").performSemanticsAction(
            androidx.compose.ui.semantics.SemanticsActions.RequestFocus)
        press(Key.DirectionUp)
        ui.runOnIdle { assertEquals(listOf("1", "2", "1", "1"), library.queue.map { it.id }) }
        ui.onNodeWithContentDescription("Move track 2 · Other").performTouchInput { click() }
        ui.onNodeWithText("Loaded queue · Position 2 of 4").assertExists()
        ui.onNode(hasText("Last") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        ui.onNodeWithText("Last").performClick()
        ui.onNodeWithText("Move to 4").assertExists()
        ui.onNodeWithText("After · Same · Band").assertExists()
        ui.onNodeWithText("Cancel").performClick()
        ui.runOnIdle {
            assertEquals(listOf("1", "2", "1", "1"), library.queue.map { it.id })
            assertEquals(playing, library.occurrence.value)
            assertEquals(2000L, library.player.currentPosition)
            assertFalse(library.player.playWhenReady)
        }
    }

    @Test @Config(qualifiers = "w410dp-h900dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneGripMovesPlaylistByEntryAcrossMissingSongAndRejectsWebChange() {
        openRegularPlaylist()
        ui.onNodeWithText("More").performClick()
        ui.onNodeWithText("Edit tracks").performClick()
        capture("playlist-edit")
        ui.waitUntilExactlyOneExists(hasContentDescription("Move track 3 · Repeat"), 10_000)
        ui.onNodeWithContentDescription("Move track 3 · Repeat").performTouchInput { click() }
        ui.onNodeWithText("DN playlist · Position 3 of 3").assertExists()
        ui.onNodeWithText("Move").assertIsNotEnabled()
        for (value in listOf("3", "4", "0", "X")) {
            ui.onNode(hasSetTextAction()).performTextReplacement(value)
            ui.onNodeWithText("Choose a different position in range.").assertExists()
            ui.onNodeWithText("Move").assertIsNotEnabled()
        }
        ui.onNodeWithText("First").performClick()
        ui.onNodeWithText("Before · Repeat · Band").assertExists()
        capture("move-playlist")
        ui.onNodeWithText("Cancel").performClick()
        assertTrue(server.moves.isEmpty())
        dragGrip("3 · Repeat", "1 · Repeat")
        ui.waitUntilExactlyOneExists(hasContentDescription("Move track 3 · Remote"), 10_000)
        assertEquals(listOf("repeat:0"), server.moves)
        server.playlistEntries.remove("first")
        dragGrip("1 · Repeat", "2 · Repeat")
        ui.waitUntilExactlyOneExists(hasText("This playlist changed.", substring = true), 10_000)
        assertEquals(listOf("repeat:0"), server.moves)
    }

    @Test @Config(qualifiers = "w410dp-h900dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phonePlaylistInlineRenameRemoveAndDelete() {
        openRegularPlaylist()
        ui.onNodeWithContentDescription("Edit playlist artwork").assertExists()
        capture("playlist-owner")
        ui.onNodeWithText("Rename playlist").performClick()
        ui.onNode(hasSetTextAction()).performTextReplacement("Road music")
        capture("playlist-rename")
        ui.onNodeWithText("Save").performClick()
        ui.waitUntilExactlyOneExists(hasText("Road music") and !hasAnyAncestor(isDialog()), 5000)
        assertEquals("Road music", server.regularName)
        ui.onNodeWithText("More").performClick()
        ui.onNodeWithText("Manage playlist").assertDoesNotExist()
        ui.onNodeWithText("Edit tracks").performClick()
        ui.onNodeWithContentDescription("Remove track 3 · Repeat").performClick()
        ui.onNodeWithText("Cancel").performClick()
        assertEquals(3, server.playlistEntries.size)
        ui.onNodeWithContentDescription("Remove track 3 · Repeat").performClick()
        ui.onNodeWithText("Remove").performClick()
        ui.waitUntilExactlyOneExists(hasContentDescription("Move track 2 · Remote"), 5000)
        ui.waitUntilDoesNotExist(hasContentDescription("Remove track 3 · Repeat"), 5000)
        assertEquals(listOf("first", "missing"), server.playlistEntries)
        ui.onNodeWithText("Done").performClick()
        ui.onAllNodesWithText("Repeat").assertCountEquals(1)
        ui.onNodeWithText("More").performClick()
        ui.onNodeWithText("Delete playlist").performScrollTo().performClick()
        ui.onNodeWithText("Cancel").performClick()
        assertFalse(server.regularDeleted)
        ui.onNodeWithText("More").performClick()
        ui.onNodeWithText("Delete playlist").performScrollTo().performClick()
        ui.onNodeWithText("Delete").performClick()
        ui.waitUntilExactlyOneExists(hasText("Night stars"), 5000)
        assertTrue(server.regularDeleted)
        ui.onNodeWithText("Road music").assertDoesNotExist()
        ui.onNodeWithText("Regular list").assertDoesNotExist()
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w410dp-h900dp-port-mdpi")
    fun phonePlaylistSelectionRemovesOnlySelectedOccurrences() {
        openRegularPlaylist()
        ui.onNodeWithText("More").performClick()
        ui.onNodeWithText("Select tracks").performScrollTo().performClick()
        ui.waitUntilExactlyOneExists(hasText("Select loaded"), 5000)
        ui.onNodeWithText("Select loaded").performClick()
        ui.onNodeWithContentDescription("More selection actions").performClick()
        ui.onNodeWithText("Remove from playlist").performClick()
        ui.onNodeWithText("Cancel").performClick()
        assertEquals(listOf("first", "missing", "repeat"), server.playlistEntries)
        ui.onNodeWithContentDescription("More selection actions").performClick()
        ui.onNodeWithText("Remove from playlist").performClick()
        ui.onNodeWithText("Remove").performClick()
        ui.waitUntilDoesNotExist(hasText("Repeat"), 5000)
        assertEquals(listOf("missing"), server.playlistEntries)
    }

    @Test @Config(qualifiers = "w390dp-h844dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phonePlaylistUnifiedOrderFilterAndCreateInPlace() {
        capturePhone = true
        server.playlistFixture = true
        launchLibrary(false)
        ui.onNodeWithText("Library").performClick()
        ui.onAllNodes(hasText("Playlists") and hasClickAction()).onFirst().performClick()
        ui.waitUntilExactlyOneExists(hasText("Night stars"), 10_000)
        fun first() = ui.onAllNodes(hasText("Night stars") or hasText("Regular list")).onFirst()
        first().assertTextContains("Night stars")
        ui.onNodeWithText("Title ↑").performClick()
        first().assertTextContains("Regular list")
        ui.onNodeWithText("Filter playlists").performClick()
        ui.onNodeWithText("DN smart playlists").performClick()
        ui.onNodeWithText("Regular list").assertDoesNotExist()
        ui.onNodeWithText("Night stars").assertExists()
        ui.onNodeWithText("Search playlists").performClick()
        ui.onNode(hasSetTextAction()).performTextInput("Night")
        ui.onNodeWithContentDescription("Search").performClick()
        ui.waitUntilExactlyOneExists(hasText("Night stars"), 10_000)
        ui.onNodeWithText("New playlist").performClick()
        ui.onNodeWithText("Create playlist").assertIsNotEnabled()
        ui.onNode(hasSetTextAction() and hasText("Playlist name")).performTextInput("  Sunday  ")
        ui.onNodeWithText("Smart").performClick()
        ui.onNodeWithText("Set rules").assertIsEnabled()
        ui.onNodeWithText("Regular").performClick()
        ui.onNodeWithText("  Sunday  ").assertExists()
        capture("create-playlist-regular")
        ui.onNodeWithText("Create playlist").performClick()
        ui.waitUntilExactlyOneExists(hasText("Sunday"), 10_000)
        assertEquals("Sunday", server.createdPlaylist)
        ui.onNodeWithText("Regular list").assertExists()
        ui.onNodeWithText("Night stars").assertExists()
        capture("unified-playlists")
    }

    @Test @Config(qualifiers = "w390dp-h844dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phonePlaylistNewSmartCancelAndSaveOnDevice() {
        capturePhone = true
        server.playlistFixture = true
        server.ruleGroups = true
        launchLibrary(false)
        ui.onNodeWithText("Library").performClick()
        ui.onAllNodes(hasText("Playlists") and hasClickAction()).onFirst().performClick()
        ui.waitUntilExactlyOneExists(hasText("Night stars"), 10_000)
        ui.onNodeWithText("New playlist").performClick()
        ui.onNodeWithText("Smart").performClick()
        ui.onNodeWithText("Cancel").performClick()
        ui.onNodeWithText("New playlist").performClick()
        ui.onNodeWithText("Smart").performClick()
        ui.onNode(hasSetTextAction()).performTextInput("Morning")
        ui.waitUntilExactlyOneExists(hasText("Advanced rules"), 10_000)
        capture("create-playlist-smart")
        ui.onNodeWithText("Set rules").performClick()
        ui.onNodeWithText("Morning").assertExists()
        ui.onNodeWithText("4 ★").performScrollTo().performClick()
        capture("create-playlist-rules")
        ui.onNodeWithText("Save on device").performClick()
        ui.waitUntilExactlyOneExists(hasText("Smart playlist · On this device"), 10_000)
        ui.onNodeWithText("Morning").assertExists()
        ui.onNodeWithText("Regular list").assertExists()
        ui.onNodeWithText("Night stars").assertExists()
        assertNull(server.createdPlaylist)
        assertNull(server.groupWrite)
        capture("unified-playlists-smart")
        ui.onNodeWithContentDescription("Manage Morning").performClick()
        ui.onNodeWithText("Edit smart playlist").performClick()
        ui.waitUntilExactlyOneExists(hasSetTextAction() and hasText("Morning"), 5000)
        ui.onNodeWithText("4 ★").assertIsSelected()
        ui.onNodeWithText("Edit").assertDoesNotExist()
        ui.onNode(hasSetTextAction() and hasText("Morning")).performTextReplacement("Evening")
        ui.onNodeWithText("Save on device").performClick()
        ui.waitUntilExactlyOneExists(hasContentDescription("Manage Evening"), 5000)
        ui.onNodeWithText("Morning").assertDoesNotExist()
        assertNull(server.groupWrite)
    }

    private fun openRegularPlaylist() {
        capturePhone = captureDirectory != null
        server.playlistFixture = true
        launchLibrary(false)
        ui.onNodeWithText("Library").performClick()
        ui.onAllNodes(hasText("Playlists") and hasClickAction()).onFirst().performClick()
        ui.waitUntilExactlyOneExists(hasText("Regular list"), 5000)
        ui.onNodeWithText("Regular list").performClick()
        ui.waitUntilExactlyOneExists(hasText("More"), 5000)
    }

    @Test @Config(qualifiers = "w410dp-h900dp-port-mdpi")
    fun phonePlaylistExportAndSharingReturnToSameList() {
        openRegularPlaylist()
        ui.onNodeWithText("More").performClick()
        ui.onNodeWithText("Export playlist").performScrollTo().performClick()
        ui.onNodeWithText("M3U8 playlist").performClick()
        ui.onNodeWithText("CSV spreadsheet").performClick()
        ui.onNodeWithText("Export file").assertExists()
        ui.onNodeWithText("Back").performClick()
        ui.onNodeWithText("More").performClick()
        ui.onNodeWithText("Share playlist").performScrollTo().performClick()
        ui.waitUntilExactlyOneExists(hasText("Min"), 5000)
        ui.onNode(hasSetTextAction()).performTextReplacement("riv")
        ui.onNodeWithText("Add River").performClick()
        ui.onNodeWithText("Cancel").performClick()
        ui.onNodeWithText("Back").performClick()
        ui.onNodeWithText("Regular list").assertExists()
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w320dp-h640dp-port-mdpi")
    fun phonePlaylistReadOnlyDoesNotOfferEdits() {
        server.playlistReadOnly = true
        openRegularPlaylist()
        ui.onNodeWithText("Rename playlist").assertDoesNotExist()
        ui.onNodeWithText("More").performClick()
        for (label in listOf("Manage playlist", "Edit tracks", "Delete playlist", "Share playlist")) ui.onNodeWithText(label).assertDoesNotExist()
        ui.onNodeWithText("Leave playlist").assertExists()
        ui.onNodeWithText("Export playlist").assertExists()
        ui.onNodeWithText("Play next").assertExists()
    }

    @Test @Config(qualifiers = "w410dp-h900dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phonePlaylistRetryBackAndConfirmedSmartDeleteKeepRegularList() {
        capturePhone = captureDirectory != null
        server.playlistFixture = true
        server.failSmart = true
        launchLibrary(false, rememberQueue = true, withDownloads = true)
        ui.onNodeWithText("Library").performClick()
        ui.onAllNodes(hasText("Playlists") and hasClickAction()).onFirst().performClick()
        ui.waitUntilExactlyOneExists(hasText("Retry playlists"), 10_000)
        ui.onNodeWithText("Regular list").assertExists()
        server.failSmart = false
        server.smartMatches = """{"items":[{"id":"1","title":"Northbound","artist_name":"The Slow Hours",
            "album_title":"Signals","album_id":"record01","duration_seconds":203}],"next_cursor":null}"""
        if (capturePhone) server.sampleCovers["record01"] = sampleCover(0)
        ui.onNodeWithText("Retry playlists").performClick()
        ui.waitUntilExactlyOneExists(hasText("Night stars"), 10_000)
        ui.onNodeWithText("DN smart playlists").assertDoesNotExist()
        ui.onNodeWithText("Smart playlist · DN").assertExists()
        ui.onNodeWithText("Night stars").performScrollTo().performClick()
        ui.waitUntilExactlyOneExists(hasText("Northbound"), 5000)
        capture("playlist-smart")
        ui.onNodeWithText("More").performClick()
        ui.onNodeWithText("Edit smart playlist").performClick()
        ui.waitUntilExactlyOneExists(hasSetTextAction() and hasText("Night stars"), 5000)
        ui.onNodeWithText("4 ★").assertIsSelected()
        ui.onNodeWithText("Edit").assertDoesNotExist()
        ui.onNodeWithText("Cancel").performClick()
        ui.waitUntilExactlyOneExists(hasText("Northbound"), 5000)
        ui.onNodeWithText("More").performClick()
        ui.waitUntilExactlyOneExists(hasText("Delete playlist"), 5000)
        ui.onNodeWithText("Delete playlist").performScrollTo().performClick()
        ui.onNodeWithText("Cancel").performClick()
        assertFalse(server.removedSmart)
        ui.onNodeWithText("Back to playlists").performClick()
        ui.onNodeWithText("New smart playlist").assertDoesNotExist()
        ui.onNodeWithContentDescription("Manage Night stars").performScrollTo().performClick()
        ui.onNodeWithText("Play").assertExists()
        ui.onNodeWithText("Shuffle").assertExists()
        server.failSmart = true
        ui.onNodeWithText("Edit smart playlist").performClick()
        ui.waitUntilExactlyOneExists(hasText("Couldn’t load this smart playlist."), 5000)
        server.failSmart = false
        ui.onNodeWithText("Retry").performClick()
        ui.waitUntilExactlyOneExists(hasSetTextAction() and hasText("Night stars"), 5000)
        ui.onNodeWithText("Edit").assertDoesNotExist()
        ui.onNodeWithText("4 ★").assertIsSelected()
        capture("edit-playlist-smart")
        ui.onNodeWithText("Save to DN").performClick()
        ui.waitUntilDoesNotExist(hasSetTextAction() and hasText("Night stars"), 5000)
        ui.waitUntilExactlyOneExists(hasText("Night stars"), 5000)
        ui.onNodeWithText("Night stars").performClick()
        ui.waitUntilExactlyOneExists(hasText("Northbound"), 5000)
        ui.onNodeWithText("More").performClick()
        ui.waitUntilExactlyOneExists(hasText("Delete playlist"), 5000)
        ui.onNodeWithText("Delete playlist").performScrollTo().performClick()
        ui.onNode(hasText("Delete playlist") and hasAnyAncestor(isDialog())).performClick()
        ui.waitUntilExactlyOneExists(hasText("Regular list"), 10_000)
        assertTrue(server.removedSmart)
        ui.onNodeWithText("Night stars").assertDoesNotExist()
        ui.onNodeWithContentDescription("Manage Regular list").assertExists()
        ui.onNodeWithText("Regular list").performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText("Repeat").fetchSemanticsNodes().size == 2 }
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phonePlaylistAvailabilityFiltersWithoutChangingPlaybackOrLosingActions() {
        capturePhone = captureDirectory != null
        val cards = listOf("Early risers", "Favourites", "Long way home").mapIndexed { i, name ->
            val index = listOf(1, 0, 2)[i]
            val album = "record0${index + 1}"
            server.sampleCovers[album] = sampleCover(index)
            """{"id":"list$i","name":"$name","track_count":9,"cover_urls":["/api/v3/covers/album/$album"]}"""
        }
        val songs = listOf("Northbound", "A Different View", "Light on the Water", "Overnight", "Snowfall",
            "Third Platform", "Sunrise", "River Road", "On the Way Home").mapIndexed { i, title ->
            """{"id":"entry$i","source_type":"local","library_file_id":"file$i","track_name":"$title",
              "artist_name":"The Slow Hours","album_id":"record01","album_name":"Signals","duration_seconds":${203 + i * 7}}"""
        }
        server.artistCapture = mapOf(
            "/dn/api/v3/playlists" to """{"playlists":$cards}""",
            "/dn/api/v3/smart-playlists" to "[]",
            "/dn/api/v3/playlists/list1" to """{"id":"list1","name":"Favourites","tracks":$songs}"""
        )
        val shortcuts = requireNotNull(ui.activity.getSystemService(android.content.pm.ShortcutManager::class.java))
        org.robolectric.Shadows.shadowOf(shortcuts).setIsRequestPinShortcutSupported(true)
        launchLibrary(false, rememberQueue = true, withDownloads = true)
        ui.onNodeWithText("Library").performClick()
        ui.onAllNodes(hasText("Playlists") and hasClickAction()).onFirst().performClick()
        ui.waitUntilExactlyOneExists(hasText("Favourites"), 5000)
        ui.onAllNodesWithText("9 tracks").assertCountEquals(3)
        capture("playlists")
        ui.onNodeWithText("Favourites").performClick()
        ui.waitUntilExactlyOneExists(hasText("All tracks"), 5000)
        ui.onNodeWithText("Northbound").assertExists()
        ui.onNodeWithText("Refresh matches").assertDoesNotExist()
        capture("playlist")
        ui.onNodeWithText("More").performClick()
        ui.waitUntilExactlyOneExists(hasText("Keep offline"), 5000)
        ui.onNodeWithText("Keep offline").performScrollTo()
        val width = ui.onNodeWithText("Save offline").fetchSemanticsNode().boundsInRoot.width
        for (label in listOf("Add launcher shortcut", "Keep offline")) {
            assertEquals(width, ui.onNodeWithText(label).assertHasClickAction().fetchSemanticsNode().boundsInRoot.width, 1f)
        }
        capture("playlist-actions")
        ui.onNodeWithText("Close").performClick()
        ui.onNodeWithText("All tracks").performClick()
        ui.onNodeWithText("Available offline").performClick()
        ui.onNodeWithText("No matching tracks.").assertIsDisplayed()
        ui.onNodeWithText("Northbound").assertDoesNotExist()
        ui.onNodeWithText("Play").assertIsNotEnabled()
        ui.onNodeWithText("More").performClick()
        ui.onNodeWithText("Manage playlist").assertDoesNotExist()
        ui.onNodeWithText("Select tracks").assertDoesNotExist()
        ui.onNodeWithText("Close").performClick()
        ui.onNodeWithText("Available offline").performClick()
        ui.onNodeWithText("All tracks").performClick()
        ui.onNodeWithText("Northbound").assertIsDisplayed()
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phonePlaylistImportWaitsForConfirmationAndRefreshesTheLibrary() {
        server.playlistFixture = true
        launchLibrary(false)
        ui.onNodeWithText("Library").performClick()
        ui.onAllNodes(hasText("Playlists") and hasClickAction()).onFirst().performClick()
        ui.waitUntilExactlyOneExists(hasText("Regular list"), 10_000)
        val text = "#EXTM3U\nNorthbound.flac\nMissing.flac\n"
        val uri = android.net.Uri.parse("content://test.playlists/files/7")
        fun choose(cancel: Boolean) {
            ui.onNodeWithText("Choose file").performScrollTo().performClick()
            ui.runOnIdle {
                val host = org.robolectric.Shadows.shadowOf(ui.activity)
                val request = requireNotNull(host.nextStartedActivityForResult)
                if (cancel) {
                    host.receiveResult(request.intent, android.app.Activity.RESULT_CANCELED, null)
                } else {
                    val provider = org.robolectric.Shadows.shadowOf(ui.activity.contentResolver)
                    provider.setCursor(uri, org.robolectric.fakes.RoboCursor().apply {
                        setColumnNames(listOf(android.provider.OpenableColumns.DISPLAY_NAME, android.provider.OpenableColumns.SIZE))
                        setResults(arrayOf(arrayOf<Any>("Songs.m3u8", text.length.toLong())))
                    })
                    provider.registerInputStreamSupplier(uri) { text.byteInputStream() }
                    host.receiveResult(request.intent, android.app.Activity.RESULT_OK, android.content.Intent().setData(uri))
                }
            }
        }
        ui.onNodeWithText("Import").performClick()
        choose(cancel = true)
        ui.onNodeWithText("Create from file").assertIsNotEnabled()
        ui.onNodeWithText("Cancel").performClick()
        ui.onNodeWithText("Import").performClick()
        choose(cancel = false)
        ui.waitUntilExactlyOneExists(hasText("Songs") and hasSetTextAction(), 5000)
        ui.onNode(hasText("Songs") and hasSetTextAction()).performTextReplacement("Road trip")
        ui.onNodeWithText("Only songs already in the library").performScrollTo().performClick()
        assertTrue(server.imported.isEmpty())
        ui.onNodeWithText("Create from file").assertIsDisplayed().performClick()
        ui.waitUntilExactlyOneExists(hasText("Playlist imported"), 5000)
        val payload = JSONObject(server.imported.single())
        assertEquals(text, payload.getString("content"))
        assertEquals("Road trip", payload.getString("name"))
        assertEquals("m3u8", payload.getString("format"))
        assertTrue(payload.getBoolean("library_only"))
        ui.onNodeWithText("Unmatched entries (1)").performScrollTo().performClick()
        ui.onNodeWithText("Missing", substring = true).assertExists()
        ui.onNodeWithText("Done").assertIsDisplayed().performClick()
        ui.waitUntilExactlyOneExists(hasText("Road trip"), 5000)
        ui.onNodeWithText("Regular list").assertExists()
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w410dp-h900dp-port-mdpi")
    fun phoneSmartPlaylistShortcutBackOpensLibraryWithoutEditorOrPlayback() {
        server.playlistFixture = true
        val owner = runBlocking { server.client("otohari").link("Phone") {}.homeKey() }
        val pin = app.otohari.core.Pin(app.otohari.core.Kind.Smart, "reorder", "Night stars")
        val link = requireNotNull(app.otohari.core.PlaylistLink.create(pin))
        ui.activity.getSharedPreferences("playlist-links.$owner", 0).edit()
            .putString(link.token, link.encode()).putString(pin.key, link.token).apply()
        launches.restore(link.token)
        launchLibrary(false)
        ui.waitUntilExactlyOneExists(hasText("Back to playlists"), 10_000)
        ui.onNodeWithText("Back to playlists").performClick()
        ui.waitUntilExactlyOneExists(hasText("New playlist"), 10_000)
        ui.onNodeWithText("New smart playlist").assertDoesNotExist()
        ui.waitUntilExactlyOneExists(hasText("Night stars"), 10_000)
        assertNull(launches.pending)
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w410dp-h900dp-port-mdpi")
    fun phoneDN35PlaylistPreservesNestedRulesAndPersonalOrderOnConflict() {
        server.artistCapture = mapOf("/dn/api/v3/me" to """{"id":"listener","role":"user","library_mode":"own","adds_need_approval":true}""")
        server.playlistFixture = true
        server.ruleGroups = true
        server.staleGroup = true
        launchLibrary(false)
        fun tap(label: String) {
            val button = hasText(label) and hasClickAction()
            if (label in setOf("Add group", "Favorite", "Add rule", "My play count")) {
                ui.waitUntilAtLeastOneExists(hasScrollToIndexAction(), 8_000)
                ui.onNode(hasScrollToIndexAction() and hasAnyAncestor(isDialog())).performScrollToNode(button)
            }
            ui.waitUntilAtLeastOneExists(button, 8_000)
            val node = ui.onAllNodes(button).onFirst()
            if (!node.isDisplayed()) node.performScrollTo()
            node.performClick()
        }
        tap("Library")
        tap("Playlists")
        ui.waitUntilExactlyOneExists(hasContentDescription("Manage Night stars"), 10_000)
        ui.onNodeWithContentDescription("Manage Night stars").performClick()
        tap("Edit smart playlist")
        ui.waitUntilExactlyOneExists(hasSetTextAction() and hasText("Night stars"), 5000)
        ui.onNodeWithText("Edit").assertDoesNotExist()
        tap("Add group")
        tap("Favorite")
        tap("Lossless")
        tap("Add rule")
        tap("My play count")
        tap("Save to DN")
        ui.waitUntilExactlyOneExists(hasText("Playlist changed. Reopen it before editing."), 10_000)
        val body = org.json.JSONObject(server.groupWrite!!)
        assertEquals("play_count", body.getString("sort"))
        val group = body.getJSONObject("rule_group").getJSONArray("groups").getJSONObject(0)
        assertEquals("any", group.getString("match"))
        assertEquals(2, group.getJSONArray("rules").length())
        assertTrue(group.getJSONArray("rules").getJSONObject(0).getBoolean("value"))
        assertEquals("lossless", group.getJSONArray("rules").getJSONObject(0).getString("field"))
    }

    @Test @Config(qualifiers = "w410dp-h900dp-port-mdpi")
    fun phonePlaylistDirectEditChecksFreshDefinitionAndReturnsAfterGroupedSave() {
        server.playlistFixture = true
        server.ruleGroups = true
        launchLibrary(false)
        ui.onNodeWithText("Library").performClick()
        ui.onAllNodes(hasText("Playlists") and hasClickAction()).onFirst().performClick()
        fun edit() {
            ui.waitUntilExactlyOneExists(hasContentDescription("Manage Night stars"), 5000)
            ui.onNodeWithContentDescription("Manage Night stars").performClick()
            ui.onNodeWithText("Edit smart playlist").performClick()
        }
        server.viewOnlySmart = true
        edit()
        ui.waitUntilExactlyOneExists(hasText("This smart playlist is view only.", substring = true), 5000)
        ui.onNodeWithText("Save to DN").assertDoesNotExist()
        ui.onNodeWithText("Cancel").performClick()
        assertNull(server.groupWrite)
        server.viewOnlySmart = false
        edit()
        ui.waitUntilExactlyOneExists(hasSetTextAction() and hasText("Night stars"), 5000)
        ui.onNodeWithText("Edit").assertDoesNotExist()
        ui.onNodeWithText("Save to DN").performClick()
        ui.waitUntilDoesNotExist(hasSetTextAction() and hasText("Night stars"), 5000)
        assertEquals("7", server.groupRevision)
        ui.waitUntilExactlyOneExists(hasContentDescription("Manage Night stars"), 5000)
        ui.onNodeWithText("Regular list").assertExists()
    }

    @Test @Config(qualifiers = "w410dp-h900dp-port-mdpi")
    fun phoneSmartRulesKeepDraftOnWebConflict() {
        server.playlistFixture = true
        server.ruleGroups = true
        server.staleGroup = true
        launchLibrary(false)
        fun tap(label: String) {
            val button = hasText(label) and hasClickAction()
            ui.waitUntilAtLeastOneExists(button, 10_000)
            val node = ui.onAllNodes(button).onFirst()
            if (!node.isDisplayed()) node.performScrollTo()
            node.performClick()
        }
        tap("Library")
        tap("Playlists")
        ui.waitUntilExactlyOneExists(hasContentDescription("Manage Night stars"), 10_000)
        ui.onNodeWithContentDescription("Manage Night stars").performClick()
        tap("Edit smart playlist")
        ui.waitUntilExactlyOneExists(hasSetTextAction() and hasText("Night stars"), 5000)
        ui.onNodeWithText("Edit").assertDoesNotExist()
        tap("Match any")
        tap("Preview tracks")
        ui.waitUntilExactlyOneExists(hasText("No matching tracks."), 10_000)
        tap("Back to editor")
        tap("Save to DN")
        ui.waitUntilExactlyOneExists(hasText("Playlist changed. Reopen it before editing."), 10_000)
        ui.onNode(hasSetTextAction() and hasText("Night stars")).assertExists()
        assertEquals("7", server.groupRevision)
        val body = JSONObject(server.groupWrite!!)
        assertEquals("any", body.getJSONObject("rule_group").getString("match"))
        assertEquals(25, body.getInt("limit"))
        assertEquals("date_added", body.getString("sort"))
        assertEquals("desc", body.getString("order"))
        assertFalse(body.has("idempotency_key"))
    }

    @Test @Config(qualifiers = "w410dp-h820dp-port-mdpi")
    fun phoneGenresFilterAndResetWithoutReloading() {
        server.ruleGroups = true
        launchLibrary(false)
        ui.onNode(hasText("Library") and isSelectable()).performClick()
        ui.onNodeWithText("Genres").performScrollTo().performClick()
        val soul = hasText("Soul") and hasText("1 track")
        val cafe = hasText("Café") and hasText("12 tracks")
        ui.waitUntilExactlyOneExists(soul, 5000)
        ui.onNodeWithText("Filter genres").performClick()
        ui.onNodeWithText("10+ tracks").performClick()
        ui.onNode(soul).assertDoesNotExist()
        ui.onNode(cafe).assertExists()
        ui.onNodeWithText("Filter genres").performClick()
        ui.onNodeWithText("Any track count").performClick()
        ui.onNode(soul).assertExists()
        assertEquals(1, server.genreRequests.get())
    }

    @Test @Config(qualifiers = "w410dp-h820dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneSmartGenreHasCountsAndClearsTheLastRule() {
        capturePhone = captureDirectory != null
        server.ruleGroups = true
        server.rulesUnavailable = true
        server.playlistFixture = true
        launchLibrary(false)
        fun tap(label: String) {
            val button = hasText(label) and hasClickAction()
            ui.waitUntilAtLeastOneExists(button, 10_000)
            ui.onAllNodes(button).onFirst().performClick()
        }
        tap("Library")
        tap("Playlists")
        ui.waitUntilExactlyOneExists(hasText("New playlist"), 10_000)
        tap("Playlists") // Open the category menu from the title.
        tap("Tracks")
        tap("Filter and sort")
        ui.waitUntilExactlyOneExists(hasText("Retry DN filters"), 10_000)
        server.rulesUnavailable = false
        tap("Retry DN filters")
        tap("Add rule")
        ui.onNodeWithText("Match all of these").assertDoesNotExist()
        tap("Add rule")
        ui.onNodeWithText("Match all of these").assertIsSelected()
        ui.onNodeWithText("Apply").assertIsNotEnabled()
        capture("smart-filter")
        tap("Match any of these")
        ui.onNodeWithText("Match any of these").assertIsSelected()
        tap("Cancel")
        tap("DN smart filter")
        tap("Rating")
        tap("Genre")
        tap("Choose genre")
        ui.waitUntilExactlyOneExists(hasText("Soul · 1 track"), 10_000)
        capture("genre-picker")
        ui.onNode(hasSetTextAction()).performTextInput("cafe")
        ui.onNodeWithText("Soul · 1 track").assertDoesNotExist()
        tap("Café · 12 tracks")
        tap("Apply")
        ui.onNodeWithContentDescription("Remove Genre is Café").performClick()
        ui.waitUntilExactlyOneExists(hasText("Favorites only"), 10_000)
        ui.onNodeWithText("Favorites only").assertIsOff().performClick().assertIsOn()
        ui.onNodeWithContentDescription("4 stars").performClick().assertIsSelected()
        ui.onNodeWithText("DN smart filter").assertDoesNotExist()
        tap("At most")
        ui.onNodeWithText("Advanced filters").assertDoesNotExist()
        ui.onNodeWithText("Save filters as section").assertDoesNotExist()
        ui.onNodeWithText("Save playlist").assertExists()
        tap("More filter options")
        tap("Edit rule groups")
        ui.onNodeWithText("Only favorites").assertExists()
        tap("Cancel")
        ui.onNodeWithContentDescription("4 stars").assertIsSelected()
        ui.onNodeWithText("Favorites only").assertIsOn()
        tap("Clear filters")
        ui.onNodeWithText("Favorites only").assertIsOff()
        ui.onNodeWithContentDescription("4 stars").assertIsNotSelected()
        ui.onNodeWithText("DN smart filter").assertExists()
        assertEquals(1, server.genreRequests.get())
        assertNull(server.groupWrite)
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneDiscoverHistoryWarnsInSelectedLanguageBeforeReadingAnUnconfirmedServer() {
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        ui.setContent {
            CompositionLocalProvider(LocalLanguage provides InterfaceLanguage(AppLanguage.fr, null) {}) {
                MaterialTheme { HistoryScreen(account, false, true, { error("Unexpected sign-out") }) {} }
            }
        }
        ui.waitUntilExactlyOneExists(hasText("Continuer et consulter l’historique"), 5000)
        ui.onNodeWithText("Consulter l’historique sur ce serveur", substring = true).assertIsDisplayed()
        ui.onNodeWithText("Compte DroppedNeedle · tous les appareils").assertIsDisplayed()
        ui.onNodeWithText("Continue and check history").assertDoesNotExist()
    }

    @Test fun remoteCanRestartExpiredHistoryFilterWithoutMixingPages() {
        server.ruleGroups = true
        server.playlistFixture = true
        server.historyPage = """{"items":[{"id":"1","title":"Earlier song","artist_name":"Band","album_title":"One","album_id":"record01","duration_seconds":12}],"next":"yesterday"}"""
        launchLibrary(true)
        fun select(label: String) {
            val button = hasText(label) and hasClickAction()
            ui.waitUntilAtLeastOneExists(button, 10_000)
            ui.waitForIdle()
            ui.onAllNodes(button).onFirst().requestFocus()
            press(Key.DirectionCenter)
        }
        select("Library")
        select("Playlists")
        select("Tracks")
        select("DN smart filter")
        select("Last played")
        select("Apply")
        select("Load more")
        select("Retry page")
        server.historyPage = ""
        select("Refresh from first page")
        ui.waitUntilExactlyOneExists(hasText("Couldn’t refresh. Showing previous results."), 10_000)
        ui.onNodeWithText("Earlier song").assertExists()
        server.historyPage = """{"items":[{"id":"2","title":"New song","artist_name":"Band","album_title":"Two","album_id":"record02","duration_seconds":12}]}"""
        select("Refresh from first page")
        ui.waitUntilExactlyOneExists(hasText("New song"), 10_000)
        ui.onNodeWithText("Earlier song").assertDoesNotExist()
        ui.onNodeWithText("Refresh from first page").assertDoesNotExist()
        assertEquals(listOf("first", "yesterday", "yesterday", "first", "first"), server.historyCursors.toList())
        assertNull(server.groupWrite)
    }

    @Test fun remoteSmartFilterInFavoritesProtectsScope() {
        server.ruleGroups = true
        server.playlistFixture = true
        launchLibrary(true)
        fun activate(label: String) {
            val button = hasText(label) and hasClickAction()
            ui.waitUntilAtLeastOneExists(button, 10_000)
            ui.waitForIdle()
            ui.onAllNodes(button).onFirst().requestFocus()
            press(Key.DirectionCenter)
        }
        activate("Library")
        activate("Playlists")
        activate("Favorites")
        activate("DN smart filter")
        ui.onNodeWithText("Only favorite tracks").assertExists()
        activate("Last played")
        activate("Never")
        activate("Apply")
        activate("Save as smart playlist")
        ui.onNodeWithText("Playlist name").assertExists()
        activate("Cancel")
        activate("Edit DN filter")
        activate("Match any")
        activate("Add rule")
        activate("Apply")
        ui.onNodeWithText("Save as smart playlist").assertDoesNotExist()
        ui.onNodeWithText("To save Favorites as a playlist, use Match all with up to 7 rules.").assertExists()
        assertNull(server.groupWrite)
    }

    @Test fun remoteSmartFilterToPlaylist() {
        server.ruleGroups = true
        server.playlistFixture = true
        launchLibrary(true)
        fun activate(label: String) {
            val button = hasText(label) and hasClickAction()
            ui.waitUntilAtLeastOneExists(button, 10_000)
            ui.onAllNodes(button).onFirst().requestFocus()
            press(Key.DirectionCenter)
        }
        activate("Library")
        activate("Playlists")
        activate("Tracks")
        activate("DN smart filter")
        activate("Match any")
        activate("Add rule")
        activate("Apply")
        ui.onNodeWithContentDescription("Remove Favorite").requestFocus()
        press(Key.DirectionCenter)
        ui.onNodeWithContentDescription("Remove Favorite").assertDoesNotExist()
        ui.onNodeWithContentDescription("Remove Rating 4+ ★").assertExists()
        ui.onNodeWithText("Match any").assertExists()
        activate("Save as smart playlist")
        ui.onNodeWithText("Playlist name").assertExists()
        activate("Cancel")
        activate("Clear filter")
        ui.onNodeWithText("DN smart filter").assertExists()
        assertNull(server.groupWrite)
    }

    @Test fun remoteSmartMatchesRefreshAfterPlaybackLeavesQueueIntact() {
        server.playlistFixture = true
        server.ruleGroups = true
        server.smartMatches = """{"items":[
            {"id":"1","title":"First match","artist_name":"Band","album_title":"One","album_id":"record01","duration_seconds":12},
            {"id":"2","title":"Second match","artist_name":"Band","album_title":"Two","album_id":"record02","duration_seconds":12}
        ],"next_cursor":null}"""
        lateinit var player: LibraryPlayer
        val audio = wave()
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        launchLibrary(true) { player = it; serveAudio(it, audio, requests) }
        fun select(label: String) {
            val button = hasText(label) and hasClickAction()
            ui.waitUntilAtLeastOneExists(button, 10_000)
            ui.onAllNodes(button).onFirst().requestFocus()
            press(Key.DirectionCenter)
        }
        select("Library")
        select("Playlists")
        select("Smart playlists")
        select("View songs")
        select("Play")
        awaitNaturalEnd(player) { "start:2" in server.events && player.historyRevision.value == 1L }
        ui.runOnIdle { player.player.pause() }
        awaitPlayback(player) { !player.player.isPlaying }
        assertEquals(1, server.smartReads.get())
        ui.onNodeWithText("Listening history changed. Refresh to check for new matches.").assertExists()
        server.smartMatches = "bad reply"
        select("Refresh matches")
        ui.waitUntilExactlyOneExists(hasText("Couldn’t refresh. Showing previous results."), 10_000)
        ui.onNodeWithText("2 tracks").assertExists()
        server.smartMatches = """{"items":[],"next_cursor":null}"""
        select("Refresh matches")
        ui.waitUntilExactlyOneExists(hasText("No playable library music here yet."), 10_000)
        ui.onNodeWithText("Listening history changed. Refresh to check for new matches.").assertDoesNotExist()
        ui.runOnIdle {
            assertEquals(listOf("1", "2"), player.queue.map { it.id })
            assertEquals("2", player.current?.id)
            assertFalse(player.player.playWhenReady)
        }
        assertEquals(3, server.smartReads.get())
        assertEquals(listOf("1"), server.counted)
        assertNull(server.groupWrite)
    }

    @Test fun remoteSmartPlaylistManagerReturnsToTheRightScreen() {
        server.playlistFixture = true
        launchLibrary(true)
        fun activate(label: String) {
            ui.waitUntilExactlyOneExists(hasText(label) and hasClickAction(), 10_000)
            ui.onNode(hasText(label) and hasClickAction()).requestFocus()
            press(Key.DirectionCenter)
        }
        activate("Library")
        activate("Playlists")
        activate("Smart playlists")
        activate("View songs")
        activate("Back")
        ui.onNodeWithText("New smart playlist").assertExists()
        activate("Back")
        ui.onNodeWithText("New playlist").assertExists()
        assertFalse(server.removedSmart)
    }

    @Test fun remoteLibraryReviewsSavedQueueAndRestoresFocusBeforePausedLoad() {
        lateinit var library: LibraryPlayer
        launchLibrary(true) { library = it }
        awaitPlayback(library) { library.savedQueues.value != null }
        val songs = (1..40).map { app.otohari.core.Track("$it", "Song $it", "Band", "Record", "record", 12.0) }
        val row = library.savedQueues.value!!.save("Evening",
            app.otohari.core.QueueSnapshot(songs, 30, 4000, 0, null))
        repeat(3) { press(Key.DirectionRight) }
        ui.onNodeWithText("Library").assertIsFocused()
        press(Key.DirectionCenter)
        fun focused(label: String) = ui.onAllNodes(hasText(label) and isFocused()).fetchSemanticsNodes().isNotEmpty()
        press(Key.DirectionDown)
        if (focused("Refresh") || focused("Edit")) press(Key.DirectionDown)
        repeat(6) { if (!focused("Saved queues")) press(Key.DirectionRight) }
        ui.onNodeWithText("Saved queues").assertIsFocused()
        press(Key.DirectionCenter)
        ui.waitUntil(5000) { ui.onAllNodes(hasText("Review") and isFocused()).fetchSemanticsNodes().isNotEmpty() }
        press(Key.DirectionCenter)
        ui.waitUntil(5000) { ui.onAllNodesWithText("Resume at 0:04 · Song 31").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Song 31").assertIsDisplayed()
        ui.runOnIdle {
            assertNull(library.current)
            ui.activity.onBackPressedDispatcher.onBackPressed()
        }
        ui.onNodeWithText("Review").assertIsFocused()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("Saved queues").assertIsFocused()
        press(Key.DirectionCenter)
        ui.waitUntil(5000) { ui.onAllNodes(hasText("Review") and isFocused()).fetchSemanticsNodes().isNotEmpty() }
        press(Key.DirectionLeft)
        ui.onNodeWithText("Load paused").assertIsFocused()
        press(Key.DirectionCenter)
        // Load paused restores the queue without starting the playback clock.
        // Wait for the actual navigation result before reading Media3 on the UI thread.
        ui.waitUntil(5000) {
            ui.onNodeWithText("Couldn’t open or update saved queues on this device.").assertDoesNotExist()
            focused("Saved queues")
        }
        ui.runOnIdle {
            assertEquals("Song 31", library.current?.title)
            assertEquals(row, library.queueName.value)
            assertEquals(30, library.player.currentMediaItemIndex)
            assertEquals(4000L, library.player.currentPosition)
            assertFalse(library.player.playWhenReady)
            assertTrue(server.events.isEmpty())
        }
    }

    @Test fun remoteTrackDetailsScrollAndCloseWithoutChangingTheQueue() {
        val session = runBlocking { server.client().link("TV") {} }
        val song = app.otohari.core.Track("1", "Rivers", "Band", "Record", "album", 12.0)
        server.filteredSongs = """{"items":[{"id":"1","album_id":"album","genre":"Folk","sample_rate":44100,
            "bit_depth":16,"format":"flac","bit_rate":1068,"channels":2,"file_size_bytes":12345678}]}"""
        val library = LibraryPlayer(ui.activity, session, rememberQueue = false)
        library.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Saved", 1),
            app.otohari.core.QueueSnapshot(listOf(song), 0, 2400, 0, null))
        ui.setContent {
            DisposableEffect(library) { onDispose { library.release() } }
            MaterialTheme {
                Column(Modifier.fillMaxSize()) {
                    androidx.compose.material3.Text(song.title, Modifier.trackLabel(app.otohari.core.PlayerField.Title,
                        song, trackDetailsAction(session, library, song, television = true)) { _, _ -> error("Unexpected navigation") })
                }
            }
        }
        ui.onNodeWithText("Rivers").requestFocus()
        press(Key.DirectionCenter)
        ui.waitUntil(5000) { ui.onAllNodesWithText("Folk").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Close").assertIsFocused()
        repeat(6) { ui.onNode(isDialog()).performKeyInput { pressKey(Key.DirectionDown) } }
        ui.onNodeWithText("File size").assertExists()
        ui.onNodeWithText("44100 Hz").assertExists()
        ui.onNodeWithText("Folk").assertIsDisplayed()
        repeat(6) { ui.onNode(isDialog()).performKeyInput { pressKey(Key.DirectionUp) } }
        ui.onNodeWithText("File size").assertIsDisplayed()
        ui.onNode(isDialog()).performKeyInput { pressKey(Key.DirectionCenter) }
        ui.onNodeWithText("Track details").assertDoesNotExist()
        assertFalse(library.player.playWhenReady)
        assertEquals(2400L, library.player.currentPosition)
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneQueueLoadsOnlyNearbyCoversAcrossTenThousandSongs() {
        val covers = List(4) { sampleCover(it) }
        val tracks = List(10_000) { n ->
            val album = "group" + n / 2
            server.sampleCovers[album] = covers[n / 2 % covers.size]
            app.otohari.core.Track("song$n", "Song $n", "Band", "Record", album, 120.0)
        }
        server.swipeSongs = true
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        ui.setContent {
            val context = LocalContext.current
            val library = remember { LibraryPlayer(context, account, rememberQueue = false) }
            DisposableEffect(library) { onDispose { library.release() } }
            Column(Modifier.fillMaxSize()) {
                Queue(library, tracks, 0, false, account, {}, {}, {})
            }
        }
        fun awaitCovers() {
            ui.waitUntil(5000) {
                ui.onAllNodesWithTag("queue-cover", useUnmergedTree = true).fetchSemanticsNodes().size >= 6
            }
        }
        awaitCovers()
        assertTrue(server.swipeCovers.size in 3..12)
        val list = ui.onNode(hasScrollToIndexAction())
        list.performScrollToIndex(9999)
        ui.onNodeWithText("Song 9999").assertIsDisplayed()
        awaitCovers()
        ui.waitUntil(5000) { "group4999" in server.swipeCovers }
        list.performScrollToIndex(0)
        awaitCovers()
        assertEquals(1, server.swipeCovers.count { it == "group0" })
        assertTrue(server.swipeCovers.size <= 24)
        assertTrue(server.swipeCovers.none { it == "group2500" })
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneQueueThumbnailsSampleLargeFilesAndIgnoreBrokenArt() {
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        val original = android.graphics.Bitmap.createBitmap(1600, 1600, android.graphics.Bitmap.Config.ARGB_8888)
        server.sampleCovers["large"] = java.io.ByteArrayOutputStream().apply {
            original.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, this)
        }.toByteArray()
        server.sampleCovers["broken"] = byteArrayOf(1, 2, 3)
        server.swipeSongs = true
        val complete = CompletableDeferred<Unit>()
        ui.setContent {
            val context = LocalContext.current
            val library = remember { LibraryPlayer(context, account, rememberQueue = false) }
            DisposableEffect(library) { onDispose { library.release() } }
            LaunchedEffect(library) {
                fun song(album: String) = app.otohari.core.Track("track", "title", "artist", "album", album)
                assertFalse(account.offlineOnly)
                assertNull(library.queueThumbnail(song("large"), cacheOnly = true))
                assertTrue(server.swipeCovers.isEmpty())
                val image = requireNotNull(library.queueThumbnail(song("large")))
                assertTrue(image.width in 1..160 && image.height in 1..160)
                assertNull(library.queueThumbnail(song("broken")))
                assertTrue(library.queueThumbnail(song("large")) === image)
                account.offlineOnly = true
                assertNull(library.queueThumbnail(song("uncached")))
                complete.complete(Unit)
            }
        }
        ui.waitUntil(5000) {
            // Queue work uses the playback dispatcher, independent of Compose frames.
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(20, java.util.concurrent.TimeUnit.MILLISECONDS)
            complete.isCompleted
        }
        assertEquals(listOf("large", "broken"), server.swipeCovers.toList())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneQueueCanEditFromLastSongAndClearWithoutRestarting() {
        val songs = listOf("First", "Second", "Final").mapIndexed { i, title ->
            app.otohari.core.Track(if (i == 1) "2" else "1", title, "Band", "Record", "record", 120.0)
        }
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        lateinit var library: LibraryPlayer
        launchLibrary(false) { library = it; serveAudio(it, wave(seconds = 120), requests) }
        awaitPlayback(library) { library.savedQueues.value != null }
        ui.runOnIdle {
            library.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Saved", songs.size),
                app.otohari.core.QueueSnapshot(songs, 2, 7400, 0, null))
        }
        expandPlayer()
        ui.onNodeWithContentDescription("Queue").performClick()
        ui.onNodeWithText("Edit queue").performClick()
        val token = library.occurrence.value
        ui.onNodeWithContentDescription("Move track 3 · Final").performClick()
        ui.onNode(hasSetTextAction()).performTextReplacement("2")
        ui.onNodeWithText("Move to 2").assertIsEnabled()
        ui.onNode(hasSetTextAction()).performImeAction()
        ui.waitForIdle()
        ui.runOnIdle {
            assertEquals(listOf(songs[0], songs[2], songs[1]), library.queue)
            assertEquals(1, library.player.currentMediaItemIndex)
            assertEquals(7400L, library.player.currentPosition)
            assertEquals(token, library.occurrence.value)
        }
        fun remove(title: String) {
            ui.onNodeWithContentDescription("Remove from queue · $title").performClick()
            ui.waitForIdle()
            assertFalse(library.player.playWhenReady)
        }
        remove("First")
        assertEquals(token, library.occurrence.value)
        assertEquals(7400L, library.player.currentPosition)
        assertEquals(0, library.player.currentMediaItemIndex)
        remove("Final")
        assertEquals(songs[1], library.current)
        assertEquals(0L, library.player.currentPosition)
        remove("Second")
        assertTrue(library.queue.isEmpty())
        assertNull(library.current)
        assertNull(library.queueName.value)
        assertNull(library.snapshot())
        assertTrue(requests.isEmpty())
    }

    @Test fun remoteQueueMovesPlayingSongPastRepeatedOccurrenceWithoutStartingIt() {
        val account = runBlocking { server.client().link("TV") {} }
        val song = app.otohari.core.Track("1", "Repeated", "Band", "Record", "record", 12.0)
        val songs = listOf(song, song.copy(id = "2", title = "Middle"), song)
        lateinit var library: LibraryPlayer
        ui.setContent {
            val owner = remember {
                LibraryPlayer(ui.activity, account, rememberQueue = false).also {
                    library = it
                    it.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Saved", songs.size),
                        app.otohari.core.QueueSnapshot(songs, 2, 2300, 0, null, windowStart = 37))
                }
            }
            DisposableEffect(owner) { onDispose { owner.release() } }
            val order by owner.upcoming.collectAsState()
            MaterialTheme { Column(Modifier.fillMaxSize()) {
                Queue(owner, remember(order) { owner.queue }, owner.player.currentMediaItemIndex, true, account, {}, {}, {})
            } }
        }
        val token = library.occurrence.value
        ui.onNode(hasText("Repeated") and isFocused()).assertExists()
        press(Key.DirectionRight)
        ui.onNode(hasText("Edit") and isFocused()).assertExists()
        press(Key.DirectionCenter)
        ui.onNodeWithText("Move up").assertIsFocused()
        ui.onNode(isDialog()).performKeyInput { pressKey(Key.DirectionCenter) }
        ui.mainClock.advanceTimeBy(300)
        ui.onNode(hasText("Repeated") and isFocused()).assertExists()
        ui.runOnIdle {
            assertEquals(listOf(song, song, songs[1]), library.queue)
            assertEquals(1, library.player.currentMediaItemIndex)
            assertEquals(2300L, library.player.currentPosition)
            assertEquals(token, library.occurrence.value)
            assertEquals(37, library.windowStart.value)
            assertFalse(library.player.playWhenReady)
        }
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneQueueEditsKeepMedia3DeckUntilPlayingOccurrenceIsRemoved() {
        val song = app.otohari.core.Track("1", "One", "Band", "Record", "record", 120.0)
        val songs = listOf(song, song.copy(id = "2", title = "Two"), song, song.copy(id = "other", title = "Three"))
        lateinit var library: LibraryPlayer
        launchLibrary(false) { library = it; serveAudio(it, wave(seconds = 120), java.util.concurrent.CopyOnWriteArrayList()) }
        awaitPlayback(library) { library.savedQueues.value != null }
        ui.runOnIdle { library.play(songs, 2) }
        awaitPlayback(library) { library.player.isPlaying }
        fun target(position: Int) = app.otohari.core.UpcomingEdit.open(position, library.player.currentMediaItemIndex,
            library.occurrence.value, library.queue, library.upcoming.value, wholeQueue = true)!!
        ui.runOnIdle {
            val token = library.occurrence.value
            val item = library.player.currentMediaItem?.localConfiguration?.tag
            val stale = target(1)
            assertTrue(library.editQueue(target(3), 0))
            assertFalse(library.editQueue(stale, null))
            assertEquals(3, library.player.currentMediaItemIndex)
            assertTrue(library.editQueue(target(1), null))
            assertSame(item, library.player.currentMediaItem?.localConfiguration?.tag)
            assertEquals(token, library.occurrence.value)
            assertEquals(2, library.player.currentMediaItemIndex)
            assertTrue(library.player.isPlaying)
            assertTrue(library.editQueue(target(2), null))
            assertEquals(songs[1], library.current)
            assertNotEquals(token, library.occurrence.value)
        }
        awaitPlayback(library) { library.player.isPlaying && library.player.currentMediaItemIndex == 1 }
        ui.runOnIdle {
            val edit = target(0)
            library.jump(0)
            assertFalse(library.editQueue(edit, null))
            assertEquals(2, library.queue.size)
        }
    }

    @Test fun remoteQueueEditSurvivesRestartAndClearingKeepsNamedCopy() {
        val account = runBlocking { server.client().link("TV") {} }
        val owner = "test." + "7".repeat(64)
        val song = app.otohari.core.Track("1", "Song", "Band", "Album", "record", 120.0)
        val songs = listOf(song, song.copy(id = "2", title = "Other"), song)
        ui.setContent { }
        fun restore(): LibraryPlayer {
            val player = ui.runOnIdle {
                LibraryPlayer(ui.activity, account, rememberQueue = true).also { it.connectQueue(owner) }
            }
            val loaded = CoroutineScope(Dispatchers.Main).launch { player.awaitQueueRestore() }
            ui.waitUntil(5000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                loaded.isCompleted
            }
            assertFalse(loaded.isCancelled)
            return player
        }
        fun edit(player: LibraryPlayer, from: Int, to: Int?) {
            val target = app.otohari.core.UpcomingEdit.open(from, player.player.currentMediaItemIndex,
                player.occurrence.value, player.queue, player.upcoming.value, wholeQueue = true)!!
            assertTrue(player.editQueue(target, to))
        }
        val first = restore()
        val snapshot = app.otohari.core.QueueSnapshot(songs, 2, 8500, 0, null)
        val saved = ui.runOnIdle {
            try {
                val name = first.savedQueues.value!!.save("Original", snapshot)
                first.load(name, snapshot)
                edit(first, 1, 2)
                name
            } finally { first.release() }
        }
        val second = restore()
        ui.runOnIdle {
            try {
                assertEquals(listOf(song, song, songs[1]), second.queue)
                assertEquals(1, second.player.currentMediaItemIndex)
                assertEquals(8500L, second.player.currentPosition)
                assertFalse(second.player.playWhenReady)
                edit(second, 1, null)
                assertEquals(songs[1], second.current)
                edit(second, 1, null)
                assertEquals(song, second.current)
                edit(second, 0, null)
                assertNull(second.current)
            } finally { second.release() }
        }
        val empty = restore()
        ui.runOnIdle {
            try {
                assertTrue(empty.queue.isEmpty())
                assertNull(empty.current)
                assertNull(empty.queueName.value)
                val original = empty.savedQueues.value!!.load(saved.id)
                assertEquals(songs, original.tracks)
                assertEquals(2, original.index)
                assertEquals(8500L, original.offsetMs)
            } finally { empty.release() }
        }
    }

    @Test fun remotePositionMovesTheUpcomingOccurrenceOnceWithoutStartingPlayback() = remotePositionMove(0)
    @Test fun remotePositionIncludesEarlierPagesWithoutMovingTheWrongSong() = remotePositionMove(1948)

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneThemeDownloadPreservesLocalEditsAndWorksOffline() = themeDownload(false)
    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun remoteThemeDownloadPreservesLocalEditsAndWorksOffline() = themeDownload(true)

    private fun themeDownload(tv: Boolean) {
        val account = runBlocking { server.client().link("TV") {} }
        val owner = runBlocking { account.homeKey() }
        val original = ThemeDraft.from(DeviceTheme(ThemePreset.Paper), false).copy(name = "Paper edit").applied()!!
        val choice = ThemeCopy.local(ThemeDraft.from(DeviceTheme(ThemePreset.Studio), true).copy(name = "Pines").applied()!!)!!
        var requests = 0
        var launch by mutableIntStateOf(0)
        lateinit var library: LibraryPlayer
        ui.setContent {
            key(launch) {
                if (tv) {
                    val input = androidx.compose.ui.platform.LocalInputModeManager.current
                    LaunchedEffect(Unit) { input.requestInputMode(androidx.compose.ui.input.InputMode.Keyboard) }
                }
                val player = remember {
                    LibraryPlayer(ui.activity, account, rememberQueue = false).also {
                        library = it
                        it.connectQueue(if (launch == 1) "second." + "8".repeat(64) else owner)
                        if (launch == 0) it.preferences.setTheme(original)
                    }
                }
                DisposableEffect(player) { onDispose { player.release() } }
                ListeningTheme(player, ArtworkSurface(), true) {
                    androidx.compose.material3.Surface {
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp)) {
                            ThemeLibrary(player.preferences, tv, {}, catalog = {
                                if (++requests > 1) throw java.io.IOException()
                                listOf(suspend { choice })
                            }) { }
                        }
                    }
                }
            }
        }
        fun tap(label: String) {
            val node = ui.onNodeWithText(label)
            node.performScrollTo()
            if (tv) {
                node.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.RequestFocus)
                node.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
            } else node.performClick()
            ui.waitForIdle()
        }
        ui.waitForIdle()
        assertEquals(0, requests)
        if (tv) {
            ui.onNodeWithText("On device").requestFocus()
            ui.onNodeWithText("On device").assertIsFocused()
            press(Key.DirectionRight)
            ui.onNodeWithText("Community").assertIsFocused()
            press(Key.DirectionCenter)
            press(Key.DirectionDown)
            press(Key.DirectionDown)
            ui.onNodeWithText("Pines").assertIsFocused()
            capture("theme-tv")
            press(Key.DirectionCenter)
            capture("theme-tv-review")
            ui.onNodeWithText("Download").assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        } else {
            tap("Community")
            capture("theme-community")
            tap("Pines")
            capture("theme-preview")
            tap("Download")
        }
        assertEquals(original, library.preferences.theme.value)
        if (tv) {
            ui.onNodeWithText("Apply theme").assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
            ui.onNodeWithText("Pines").assertIsFocused()
        } else tap("Apply theme")
        assertEquals(choice.theme, library.preferences.theme.value)
        assertEquals(original, library.preferences.customTheme.value)
        tap("Undo theme change")
        assertEquals(original, library.preferences.theme.value)
        tap("Refresh")
        ui.onNodeWithText("Community unavailable.", substring = true).assertExists()
        ui.onNodeWithText("Pines").assertExists()
        ui.runOnIdle { launch = 1 }
        ui.onNodeWithText("Pines").assertDoesNotExist()
        ui.runOnIdle { launch = 2 }
        if (!tv) tap("Manage saved themes")
        ui.onNodeWithText("Pines").assertExists()
        tap("Pines")
        tap("Apply theme")
        tap("Pines")
        tap("Remove from device")
        tap("Cancel")
        assertEquals(1, library.preferences.themeCopies().size)
        tap("Remove from device")
        tap("Remove copy")
        assertTrue(library.preferences.themeCopies().isEmpty())
        assertEquals(choice.theme, library.preferences.theme.value)
        ui.runOnIdle { launch = 3 }
        ui.waitForIdle()
        assertEquals(choice.theme, library.preferences.theme.value)
        assertEquals(original, library.preferences.customTheme.value)
        tap("Save theme copy")
        assertEquals(choice.theme, library.preferences.themeCopies().single().theme)
        assertEquals(2, requests)
    }

    private fun remotePositionMove(start: Int) {
        val account = runBlocking { server.client().link("TV") {} }
        val songs = (1..16).map { app.otohari.core.Track("$it", "Song $it", "Band", "Record", "record", 12.0) }
        lateinit var library: LibraryPlayer
        ui.setContent {
            val owner = remember {
                LibraryPlayer(ui.activity, account, rememberQueue = false).also {
                    library = it
                    it.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Saved", songs.size),
                        app.otohari.core.QueueSnapshot(songs, 0, 2000, 0, null, windowStart = start))
                }
            }
            DisposableEffect(owner) { onDispose { owner.release() } }
            val order by owner.upcoming.collectAsState()
            MaterialTheme { Column(Modifier.fillMaxSize()) {
                Queue(owner, remember(order) { owner.queue }, 0, true, account, {}, {}, {})
            } }
        }
        fun dialogKey(key: Key) {
            ui.onNode(isDialog()).performKeyInput { pressKey(key) }
            ui.waitForIdle()
        }
        fun focused(label: String) = ui.onAllNodes(hasText(label) and isFocused()).fetchSemanticsNodes().isNotEmpty()
        ui.onNodeWithText("Song 1").assertIsFocused()
        ui.onNodeWithContentDescription("Move track 2 · Song 2").assertDoesNotExist()
        press(Key.DirectionDown)
        ui.onNodeWithText("Song 2").assertIsFocused()
        press(Key.DirectionRight)
        ui.onNode(hasText("Edit") and isFocused()).assertExists()
        press(Key.DirectionCenter)
        repeat(4) { if (!focused("Move to position…")) dialogKey(Key.DirectionDown) }
        ui.onNodeWithText("Move to position…").assertIsFocused()
        dialogKey(Key.DirectionCenter)
        ui.onNodeWithText("Loaded queue · Position ${start + 2} of ${start + songs.size}").assertExists()
        ui.onNodeWithText("+1").assertIsFocused()
        dialogKey(Key.DirectionRight)
        dialogKey(Key.DirectionCenter)
        ui.onNodeWithText("After · Song 12 · Band").assertIsDisplayed()
        ui.runOnIdle { assertEquals(songs, library.queue) }
        repeat(3) { if (!focused("Move to ${start + 12}")) dialogKey(Key.DirectionDown) }
        if (focused("Cancel")) dialogKey(Key.DirectionRight)
        ui.onNodeWithText("Move to ${start + 12}").assertIsFocused()
        dialogKey(Key.DirectionCenter)
        ui.mainClock.advanceTimeBy(300)
        ui.onNodeWithText("Song 2").assertIsFocused()
        ui.runOnIdle {
            assertEquals(songs.toMutableList().apply { add(11, removeAt(1)) }, library.queue)
            assertEquals(0, library.player.currentMediaItemIndex)
            assertFalse(library.player.playWhenReady)
        }
    }

    private fun expandPlayer(label: String = "Expand player") {
        ui.onNode(SemanticsMatcher("Expand player") {
            it.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsActions.OnClick) { null }?.label == label
        }).performTouchInput { click() }
    }

    private fun downTo(title: String, steps: Int) {
        repeat(steps) {
            if (ui.onAllNodes(hasText(title) and isFocused()).fetchSemanticsNodes().isNotEmpty()) return
            press(Key.DirectionDown)
        }
        ui.onNodeWithText(title).assertIsFocused()
    }

    private fun leadingDrag(x: Float = 4f, dx: Float = 215f, dy: Float = 0f) {
        ui.onRoot().performTouchInput {
            swipe(center.copy(x = x), center.copy(x = x + dx, y = center.y + dy), 320)
        }
        ui.waitForIdle()
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneEdgeBackReturnsOneSettingsLevelAndHonorsSearch() {
        capturePhone = true
        launchLibrary(false)
        ui.onNodeWithContentDescription("Settings").performClick()
        val field = ui.onNode(hasSetTextAction())
        field.performTextReplacement("app icon")
        ui.onNodeWithText("Themes").performScrollTo().performClick()
        ui.onNodeWithText("App icon").assertExists()
        leadingDrag(dx = 48f)
        leadingDrag(dx = 60f, dy = 190f)
        ui.onNodeWithText("App icon").assertExists()
        leadingDrag(x = 84f, dx = 200f, dy = 55f)
        ui.onNodeWithText("App icon").assertExists()
        leadingDrag()
        field.assertTextContains("app icon")
        leadingDrag()
        field.assertTextContains("")
        leadingDrag()
        ui.onNode(hasText("Home") and isSelectable()).assertIsSelected()
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneEdgeBackLeavesAlbumWhileInteriorDragStaysPut() {
        openSwipeAlbums()
        horizontalDrag(true)
        ui.onNodeWithText("Signals").assertIsDisplayed()
        ui.onNodeWithText("Northbound").assertIsDisplayed()
        ui.onNodeWithText("Song record02").assertDoesNotExist()
        horizontalDrag(false)
        ui.onNodeWithText("Signals").assertIsDisplayed()
        leadingDrag(x = 20f)
        ui.onNodeWithText("Starboard").assertExists()
        leadingDrag()
        ui.onNodeWithText("Your Year").assertExists()
    }

    private fun horizontalDrag(leftward: Boolean, distance: Float = 220f) {
        ui.onRoot().performTouchInput {
            val dx = if (leftward) distance else -distance
            swipe(center.copy(x = center.x + dx / 2), center.copy(x = center.x - dx / 2), 180)
        }
        ui.waitForIdle()
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneLibraryAlbumToolbarSeparatesSortSearchGridAndRules() {
        server.ruleGroups = true
        openSwipeAlbums(openDetail = false)
        ui.onNodeWithText("Select music").assertDoesNotExist()
        fun waitForAlbumOrder(descending: Boolean) {
            ui.waitUntil(5000) {
                val first = ui.onAllNodesWithText("Last Train").fetchSemanticsNodes().singleOrNull()
                val last = ui.onAllNodesWithText("Starboard").fetchSemanticsNodes().singleOrNull()
                first != null && last != null &&
                    (if (descending) last.boundsInRoot.top < first.boundsInRoot.top
                     else first.boundsInRoot.top < last.boundsInRoot.top)
            }
        }
        ui.onNodeWithText("Album title ↑").performClick()
        ui.onNodeWithText("Album title ↓").assertIsDisplayed()
        waitForAlbumOrder(true)
        capture("albums-descending")
        ui.onNodeWithText("Album title ↓").performClick()
        ui.onNodeWithText("Album title ↑").assertIsDisplayed()
        waitForAlbumOrder(false)
        capture("albums-ascending")
        ui.onNodeWithText("Sort").performClick()
        ui.onNodeWithText("Album title").assertIsDisplayed()
        capture("album-sort")
        ui.onNodeWithText("Sort").performClick()
        ui.onNodeWithText("More options").performClick()
        ui.onNodeWithText("Save filters as section").assertDoesNotExist()
        ui.onNodeWithText("Select music").assertDoesNotExist()
        capture("album-grid")
        ui.onNode(hasContentDescription("Grid columns,", substring = true)).performClick()
        ui.onNodeWithText("4").performClick()
        ui.onNodeWithText("More options").performClick()
        ui.onNodeWithContentDescription("Grid columns, 4").assertIsDisplayed()
        ui.onNodeWithText("Play next").assertIsDisplayed()
        ui.onNodeWithText("Add to queue").assertIsDisplayed()
        ui.onNodeWithText("List view").performClick()
        ui.onNodeWithText("More options").performClick()
        ui.onNodeWithText("Grid view").performClick()
        ui.onNodeWithText("Filter and sort").performClick()
        ui.waitUntilAtLeastOneExists(hasText("Add rule"), 5000)
        ui.onNodeWithText("Add rule").assertIsDisplayed()
        ui.onNodeWithText("Search albums").assertDoesNotExist()
        capture("album-rules")
        ui.onNodeWithText("Match any").assertDoesNotExist()
        ui.onNodeWithText("Add rule").performClick()
        ui.onNodeWithText("Match any").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneInlineAlbumSelectionDragsAndRetractsInTheOriginalGrid() {
        openSwipeAlbums(openDetail = false)
        val centers = albumTitles.map { ui.onNodeWithText(it).fetchSemanticsNode().boundsInRoot.center }
        ui.onRoot().performTouchInput { down(centers[0]) }
        ui.mainClock.advanceTimeBy(650)
        ui.onNodeWithText("1 selected").assertIsDisplayed()
        ui.onRoot().performTouchInput { moveTo(centers[3]) }
        ui.onNodeWithText("4 selected").assertIsDisplayed()
        ui.onRoot().performTouchInput { moveTo(centers[1]); up() }
        ui.onNodeWithText("2 selected").assertIsDisplayed()
        ui.onNodeWithText("Albums").assertIsDisplayed()
        ui.onNodeWithText("Review tracks").assertDoesNotExist()
        capture("albums-select")
        ui.onNodeWithContentDescription("Starboard").performTouchInput { click() }
        ui.onNodeWithText("3 selected").assertIsDisplayed()
        ui.onRoot().performTouchInput { down(centers[1]) }
        ui.mainClock.advanceTimeBy(650)
        ui.onRoot().performTouchInput { moveTo(centers[3]); moveTo(centers[2]); up() }
        ui.onNodeWithText("2 selected").assertIsDisplayed()
        ui.onNodeWithContentDescription("Starboard").assertIsSelected()
        ui.onNodeWithText("Clear").performClick()
        ui.onNodeWithText("0 selected").assertIsDisplayed()
        ui.onNodeWithText("Select loaded").performClick()
        ui.onNodeWithText("4 selected").assertIsDisplayed()
        ui.onNodeWithContentDescription("Cancel selection").performClick()
        ui.onNodeWithText("Signals").assertIsDisplayed()
        ui.onNodeWithText("Select loaded").assertDoesNotExist()
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneInlineTracksScrollToExtendAndQueueOnlyChosenSongs() {
        capturePhone = true
        homeFixture(runBlocking { server.client("otohari").link("Phone") {} })
        val songs = (1..34).map { i ->
            """{"id":"$i","title":"Track $i","artist_name":"Band","album_id":"record01","album_title":"Signals","duration_seconds":184}"""
        }
        server.artistCapture = mapOf("/dn/api/v3/library/tracks" to """{"items":$songs}""")
        lateinit var player: LibraryPlayer
        launchLibrary(false) { player = it }
        ui.onNode(hasText("Library") and isSelectable()).performClick()
        ui.onNodeWithText("Tracks").performClick()
        ui.waitUntilExactlyOneExists(hasText("Track 1"), 5000)
        val start = ui.onNodeWithText("Track 1").fetchSemanticsNode().boundsInRoot.center
        val target = ui.onNodeWithText("Track 3").fetchSemanticsNode().boundsInRoot.center
        ui.onRoot().performTouchInput { down(start) }
        ui.mainClock.advanceTimeBy(640)
        ui.onRoot().performTouchInput { moveTo(target); up() }
        ui.onNodeWithText("3 selected").assertIsDisplayed()
        capture("tracks-select")
        val original = player.preferences.theme.value
        try {
            for (preset in listOf(ThemePreset.Light, ThemePreset.Ocean)) {
                ui.runOnIdle { player.preferences.selectTheme(DeviceTheme(preset)) }
                ui.waitForIdle()
                assertEquals(preset, player.preferences.theme.value.preset)
                ui.onNodeWithText("3 selected").assertIsDisplayed()
                ui.onNodeWithContentDescription("More selection actions").assertIsDisplayed()
                capture("selection-" + preset.name.lowercase())
            }
        } finally { ui.runOnIdle { player.preferences.selectTheme(original) } }
        ui.onNodeWithText("Clear").performClick()
        ui.onRoot().performTouchInput { down(start) }
        ui.mainClock.advanceTimeBy(650)
        val edge = ui.onNode(hasScrollToIndexAction()).fetchSemanticsNode().boundsInRoot.bottom - 3f
        ui.mainClock.autoAdvance = false
        try {
            ui.onRoot().performTouchInput { moveTo(start.copy(y = edge)) }
            repeat(16) { ui.mainClock.advanceTimeBy(80); ui.waitForIdle() }
            ui.onRoot().performTouchInput { up() }
        } finally { ui.mainClock.autoAdvance = true }
        ui.onNodeWithContentDescription("Track 1").assertDoesNotExist()
        ui.onNodeWithContentDescription("More selection actions").performClick()
        ui.onNodeWithText("Add to queue").performClick()
        ui.waitForIdle()
        assertTrue(player.queue.size > 7)
        assertEquals((1..player.queue.size).map { "Track $it" }, player.queue.map { it.title })
        ui.onNodeWithText("Select loaded").assertDoesNotExist()
    }

    @Test @Config(qualifiers = "w320dp-h640dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneInlineActionsStayReachableWithLargeTypeAndPreservePickOrder() {
        testFontScale = 1.8f
        capturePhone = true
        homeFixture(runBlocking { server.client("otohari").link("Phone") {} })
        val songs = (1..4).map { i ->
            """{"id":"$i","title":"Song $i","artist_name":"Band","album_id":"record01","album_title":"Signals","duration_seconds":184}"""
        }
        server.artistCapture = mapOf("/dn/api/v3/library/tracks" to """{"items":$songs}""")
        lateinit var player: LibraryPlayer
        launchLibrary(false) { player = it }
        ui.onNode(hasText("Library") and isSelectable()).performClick()
        ui.onNodeWithText("Tracks").performScrollTo().performClick()
        ui.waitUntilExactlyOneExists(hasText("Song 2"), 5000)
        ui.onNodeWithText("Song 2").performTouchInput { longClick() }
        ui.onNodeWithText("1 selected").assertIsDisplayed()
        ui.onNodeWithContentDescription("Select loaded").assertIsDisplayed().performClick()
        ui.onNodeWithText("4 selected").assertIsDisplayed()
        for (label in listOf("Cancel selection", "Shuffle", "Play next", "More selection actions")) {
            val hit = ui.onNodeWithContentDescription(label).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue("$label was clipped: $hit", hit.width >= 48 && hit.height >= 48)
        }
        capture("selection-large")
        ui.onNodeWithContentDescription("More selection actions").performClick()
        ui.onNodeWithText("Add to playlist").assertExists()
        ui.onNodeWithText("Add to queue").performClick()
        ui.waitForIdle()
        assertEquals(listOf("Song 2", "Song 1", "Song 3", "Song 4"), player.queue.map { it.title })
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phonePersonalLibraryOpensServerAlbumAndShowsApprovalInsteadOfPlayback() {
        openSwipeAlbums(openDetail = false) {
            server.artistCapture = server.artistCapture + mapOf(
                "/dn/api/v3/me" to """{"id":"listener","role":"user","library_mode":"own","adds_need_approval":true}""",
                "/dn/api/v3/library/albums/record01" to """{"id":"record01","title":"Signals","place":"on_server"}""",
                "/dn/api/v3/library/tracks" to """{"items":[]}"""
            )
        }
        ui.waitUntilExactlyOneExists(hasText("My library"), 5000)
        ui.onNodeWithText("My library").performClick()
        ui.onNodeWithText("On the server").performClick()
        ui.waitUntilExactlyOneExists(hasText("Signals"), 5000)
        ui.onNodeWithText("Signals").performClick()
        ui.waitUntilExactlyOneExists(hasText("Ask to add"), 5000)
        ui.onNodeWithText("Approval is required to play this album.").assertIsDisplayed()
        ui.onNodeWithText("Add to my library").assertDoesNotExist()
        ui.onNodeWithText("Northbound").assertDoesNotExist()
        ui.onNodeWithText("Ask to add").performClick()
        ui.onNodeWithText("use your request quota", substring = true).assertIsDisplayed()
        ui.onNodeWithText("Cancel").performClick()
        ui.onNodeWithText("Ask to add").assertExists()
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phonePersonalLibraryOwnedAlbumOffersRemovalOnlyInMore() {
        openSwipeAlbums {
            server.artistCapture = server.artistCapture + mapOf(
                "/dn/api/v3/me" to """{"id":"listener","role":"user","library_mode":"own","adds_need_approval":false}""",
                "/dn/api/v3/library/albums/record01" to """{"id":"record01","title":"Signals","place":"yours"}"""
            )
        }
        ui.onNodeWithText("Remove from my library").assertDoesNotExist()
        ui.onNodeWithText("More").performClick()
        ui.waitUntilExactlyOneExists(hasText("Remove from my library"), 5000)
        ui.onNodeWithText("Remove from my library").performScrollTo().performClick()
        ui.onNodeWithText("Server files and downloads stay in place.").assertIsDisplayed()
        ui.onNodeWithText("Cancel").performClick()
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phonePersonalLibraryPendingAlbumShowsCancellationInline() {
        openSwipeAlbums(openDetail = false) {
            server.artistCapture = server.artistCapture + mapOf(
                "/dn/api/v3/me" to """{"id":"listener","role":"user","library_mode":"own","adds_need_approval":true}""",
                "/dn/api/v3/library/albums/record01" to """{"id":"record01","title":"Signals","place":"waiting"}""",
                "/dn/api/v3/library/tracks" to """{"items":[]}"""
            )
        }
        ui.waitUntilExactlyOneExists(hasText("My library"), 5000)
        ui.onNodeWithText("My library").performClick()
        ui.onNodeWithText("On the server").performClick()
        ui.waitUntilExactlyOneExists(hasText("Signals"), 5000)
        ui.onNodeWithText("Signals").performClick()
        ui.waitUntilExactlyOneExists(hasText("Cancel ask"), 5000)
        ui.onNodeWithText("Waiting for approval").assertIsDisplayed()
        ui.onNodeWithText("Cancel ask").assertIsDisplayed().assertHasClickAction()
        ui.onNodeWithText("Remove from my library").assertDoesNotExist()
    }

    private fun openSwipeAlbums(openDetail: Boolean = true, setup: (LibraryPlayer) -> Unit = {}) {
        capturePhone = true
        homeFixture(runBlocking { server.client("otohari").link("Phone") {} })
        val catalog = albumTitles.mapIndexed { i, title ->
            """{"id":"record0${i + 1}","title":"$title","artist_name":"The Slow Hours","year":2024}"""
        }
        server.artistCapture = mapOf(
            "/dn/api/v3/library/albums" to """{"items":$catalog}""",
            "/dn/api/v3/library/tracks" to """{"items":[{"id":"1","title":"Northbound","artist_name":"The Slow Hours","album_id":"record01","album_title":"Signals","track_number":1,"file_format":"flac","duration_seconds":203}]}"""
        )
        // Keep IDs stable as the server changes its sort order. A static response
        // only tests the arrow and misses stale results after reversing direction.
        val sorted = albumTitles.zip(catalog).sortedBy { it.first }.map { it.second }
        server.artistCapture = server.artistCapture + mapOf(
            "/dn/api/v3/library/albums?sort=name&order=asc" to """{"items":$sorted}""",
            "/dn/api/v3/library/albums?sort=name&order=desc" to """{"items":${sorted.reversed()}}"""
        )
        // Leave the rule_group capability probe to the DN fixture on the category screen.
        if (!openDetail) server.artistCapture = server.artistCapture - "/dn/api/v3/library/tracks"
        launchLibrary(false, setup = setup)
        ui.onNode(hasText("Library") and isSelectable()).performClick()
        ui.onNodeWithText("Albums").performClick()
        ui.waitUntilExactlyOneExists(hasText("Starboard"), 5000)
        if (!openDetail) return
        ui.onNodeWithText("Signals").performClick()
        ui.waitUntilExactlyOneExists(hasText("Northbound"), 5000)
        server.swipeSongs = true
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneDockKeepsPinnedAlbumsSeparateFromSearch() {
        capturePhone = true
        homeFixture(runBlocking { server.client("otohari").link("Phone") {} })
        server.artistCapture = mapOf("/dn/api/v3/library/albums" to
            """{"items":[{"id":"record01","title":"River Lights","artist_name":"The Slow Hours"}]}""")
        launchLibrary(false) {
            it.preferences.setInterface(app.otohari.core.InterfaceAppearance(tabs = listOf("home", "library", "search", "albums")))
        }
        val role = androidx.compose.ui.semantics.SemanticsProperties.Role
        fun tab(label: String) = ui.onNode(hasText(label) and SemanticsMatcher.expectValue(role, androidx.compose.ui.semantics.Role.Tab)).performClick()
        fun searchAlbums() = ui.onNode(hasText("Search") and SemanticsMatcher.expectValue(role, androidx.compose.ui.semantics.Role.Button)).performClick()
        tab("Search")
        ui.onNodeWithText("Library only").performClick()
        val field = ui.onNode(hasSetTextAction())
        field.performTextReplacement("River")
        ui.onNodeWithText("Search category").performClick()
        ui.onNode(hasText("Albums") and hasAnyAncestor(isPopup())).performClick()
        ui.waitUntilExactlyOneExists(hasText("River Lights"), 5000)
        field.performTextReplacement("River draft")
        tab("Albums")
        ui.onNodeWithText("Album title ↑").assertIsDisplayed()
        searchAlbums()
        ui.onNodeWithText("Search albums").assertIsDisplayed()
        field.performTextReplacement("Lights")
        field.performImeAction()
        tab("Search")
        field.assertTextContains("River draft")
        tab("Albums")
        searchAlbums()
        field.assertTextContains("")
        tab("Search")
        field.assertTextContains("River draft")
    }

    private fun sectionMenu(name: String, japanese: Boolean = false) {
        val more = if (japanese) "その他の操作" else "More actions"
        ui.onNodeWithContentDescription("$more · $name").performClick()
    }

    private fun assertCanRaiseSection(name: String, expected: Boolean, japanese: Boolean = false) {
        val grip = if (japanese) "「$name」を並べ替え" else "Reorder $name"
        val label = if (japanese) "「$name」を上に移動" else "Move $name up"
        val actions = ui.onNodeWithContentDescription(grip).fetchSemanticsNode()
            .config[androidx.compose.ui.semantics.SemanticsActions.CustomActions]
        assertEquals(expected, actions.any { it.label == label })
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneDirectoryEditorMatchesVisibleLinksAfterRestart() {
        capturePhone = captureDirectory != null
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        homeFixture(account)
        val prefs = ui.activity.getSharedPreferences("home", 0)
        val owner = runBlocking { account.homeKey() }
        launchLibrary(false, account = account)
        fun tab() = ui.onNode(hasText("Library") and isSelectable()).performClick()
        fun reveal(matcher: SemanticsMatcher) = ui.onNode(hasScrollToIndexAction()).performScrollToNode(matcher)
        tab()
        ui.onNodeWithText("Genres").assertIsDisplayed()
        ui.onNodeWithContentDescription("Edit Library").performClick()
        assertCanRaiseSection("Playlists", false)
        capture("library-phone-sections")
        sectionMenu("Artists")
        ui.onNodeWithContentDescription("Move Artists up").performClick()
        ui.onNodeWithContentDescription("Settings for Albums").performClick()
        reveal(hasText("Show preview"))
        ui.onNodeWithText("Show preview").assertIsOff().performClick()
        reveal(hasText("Use standard"))
        ui.onNodeWithText("Use standard").performClick()
        ui.onNodeWithText("Show preview").assertIsOff()
        reveal(hasContentDescription("Close settings for Albums"))
        ui.onNodeWithContentDescription("Close settings for Albums").performClick()
        for (name in listOf("Genres", "Favorites")) {
            reveal(hasContentDescription("More actions · $name"))
            sectionMenu(name)
            ui.onNodeWithContentDescription("Remove $name").performClick()
        }
        assertFalse(prefs.contains("$owner.library.links"))
        ui.onNodeWithText("Save layout").performClick()
        ui.waitForIdle()
        assertTrue(prefs.getBoolean("$owner.library.links", false))
        assertEquals("artists,playlists,albums,tracks,recently-added,recently-played", prefs.getString("$owner.library.order", null))
        ui.runOnIdle { generation++ }
        ui.waitForIdle()
        tab()
        ui.onNodeWithText("Artists").assertIsDisplayed()
        ui.onNodeWithText("Genres").assertDoesNotExist()
        ui.onNodeWithText("Mix Builder").assertIsDisplayed()
        ui.onNodeWithText("Favorites").assertDoesNotExist()
        assertTrue(ui.onNodeWithText("Artists").fetchSemanticsNode().boundsInRoot.top <
            ui.onNodeWithText("Playlists").fetchSemanticsNode().boundsInRoot.top)
        capture("library-link-order")
        ui.onNodeWithContentDescription("Edit Library").performClick()
        reveal(hasText("Restore default layout"))
        ui.onNodeWithText("Restore default layout").performClick()
        ui.onNodeWithText("Save layout").performClick()
        ui.onNodeWithText("Genres").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneRenamingCategoryKeepsDirectoryLinksAndDestination() {
        capturePhone = true
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        homeFixture(account)
        val owner = runBlocking { account.homeKey() }
        ui.activity.getSharedPreferences("home", 0).edit()
            .putString("$owner.title.library.albums", "Records").apply()
        server.artistCapture = mapOf("/dn/api/v3/library/albums" to
            """{"items":[{"id":"record1","title":"Signal 1","artist_name":"The Slow Hours","year":2024}]}""")
        launchLibrary(false, account = account)
        ui.onNode(hasText("Library") and isSelectable()).performClick()
        ui.onNodeWithText("Records").assertIsDisplayed()
        ui.onNodeWithText("Mix Builder").assertIsDisplayed()
        ui.onNodeWithText("Records").performClick()
        ui.waitUntilExactlyOneExists(hasText("Signal 1"), 5000)
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneLibraryTabStartsAtRootAfterLeavingScrolledGrid() {
        capturePhone = true
        homeFixture(runBlocking { server.client("otohari").link("Phone") {} })
        val albums = (1..40).map {
            """{"id":"record$it","title":"Signal $it","artist_name":"The Slow Hours","year":2024}"""
        }
        server.artistCapture = mapOf("/dn/api/v3/library/albums" to """{"items":$albums}""")
        launchLibrary(false)
        fun tab(label: String) = ui.onNode(hasText(label) and isSelectable()).performClick()
        tab("Library")
        ui.onNodeWithText("Albums").performClick()
        ui.waitUntilExactlyOneExists(hasText("Signal 1"), 5000)
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Signal 27"))
        val anchor = ui.onNodeWithText("Signal 27")
        anchor.assertIsDisplayed()
        ui.onNodeWithText("Signal 1").assertIsNotDisplayed()
        tab("Home")
        tab("Library")
        ui.onNodeWithText("Artists").assertIsDisplayed()
        anchor.assertDoesNotExist()
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneSearchTabRestoresOpenResultAndItsOwnParent() {
        openSwipeAlbums(openDetail = false)
        val role = androidx.compose.ui.semantics.SemanticsProperties.Role
        fun tab(label: String) = ui.onNode(hasText(label) and SemanticsMatcher.expectValue(role, androidx.compose.ui.semantics.Role.Tab)).performClick()
        tab("Search")
        ui.onNodeWithText("Library only").performClick()
        ui.onNodeWithText("Search category").performClick()
        ui.onNode(hasText("Albums") and hasAnyAncestor(isPopup())).performClick()
        ui.waitUntilExactlyOneExists(hasText("Starboard"), 5000)
        server.swipeSongs = true
        ui.onNodeWithText("Starboard").performClick()
        ui.waitUntilExactlyOneExists(hasText("Song record04"), 5000)
        tab("Library")
        ui.onNodeWithText("Artists").assertIsDisplayed()
        tab("Search")
        ui.waitUntilExactlyOneExists(hasText("Song record04"), 5000)
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("Search category").assertIsDisplayed()
        ui.onNodeWithText("Library only").assertIsOn()
        ui.onNodeWithText("Starboard").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneLibraryTabLeavesDetailWithoutInterruptingPlayback() {
        val paused = app.otohari.core.Track("1", "Morning", "The Slow Hours", "Signals", "record01", 12.0)
        lateinit var library: LibraryPlayer
        openSwipeAlbums(openDetail = false) {
            library = it
            it.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Morning songs", 1),
                app.otohari.core.QueueSnapshot(listOf(paused), 0, 2000, 0, null))
        }
        fun tab(label: String) = ui.onNode(hasText(label) and isSelectable()).performClick()
        ui.onNodeWithText("Album title ↑").performClick()
        ui.waitUntilExactlyOneExists(hasText("Starboard"), 5000)
        server.swipeSongs = true
        ui.onNodeWithText("Starboard").performClick()
        ui.waitUntilExactlyOneExists(hasText("Song record04"), 5000)
        tab("Home")
        tab("Search")
        ui.onNodeWithText("Top results").assertIsDisplayed()
        tab("Library")
        ui.onNodeWithText("Artists").assertIsDisplayed()
        ui.onNodeWithText("Morning").performClick()
        ui.onNodeWithContentDescription("Back to music").assertIsDisplayed().performClick()
        ui.mainClock.advanceTimeBy(500)
        ui.onNodeWithText("Artists").assertIsDisplayed()
        ui.runOnIdle {
            assertEquals(paused.id, library.current?.id)
            assertFalse(library.player.playWhenReady)
            assertEquals(2000L, library.player.currentPosition)
        }
        tab("Requests")
        tab("Library")
        ui.onNodeWithText("Artists").assertIsDisplayed()
        ui.onNodeWithText("Sort").assertDoesNotExist()
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneSettingsIgnoresMidScreenSwipeAndReturnsToSameTabOnBack() {
        capturePhone = true
        homeFixture(runBlocking { server.client("otohari").link("Phone") {} })
        // Exercise the same cache-only artwork path used by the returning Home preview.
        launchLibrary(false, rememberQueue = true)
        ui.waitUntilExactlyOneExists(hasText("Signals"), 5000)
        ui.onNodeWithContentDescription("Settings").performClick()
        ui.waitForIdle()
        ui.onNodeWithText("Appearance").assertExists()
        ui.onRoot().performTouchInput {
            down(center.copy(x = 36f))
            moveBy(androidx.compose.ui.geometry.Offset(230f, 0f))
            up()
        }
        ui.waitForIdle()
        ui.onNodeWithText("Appearance").assertExists()
        ui.onRoot().performTouchInput {
            down(center.copy(x = 4f))
            moveBy(androidx.compose.ui.geometry.Offset(230f, 0f))
        }
        capture("swipe-close-Home")
        ui.onRoot().performTouchInput { up() }
        ui.waitForIdle()
        ui.onNode(hasText("Home") and isSelectable()).assertIsSelected()
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneSwipeNavigatesPinnedSectionsInDockOrder() {
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        homeFixture(account)
        lateinit var player: LibraryPlayer
        launchLibrary(false, account = account, rememberQueue = true) { player = it }
        ui.waitUntilExactlyOneExists(hasText("Signals"), 5000)
        fun tab(label: String) = ui.onNode(hasText(label) and isSelectable() and hasClickAction())

        // Default dock order: Home -> Library -> Search -> Discover -> Requests
        tab("Home").assertIsSelected()
        horizontalDrag(false)
        tab("Home").assertIsSelected()
        horizontalDrag(true)
        tab("Library").assertIsSelected()
        horizontalDrag(true)
        tab("Search").assertIsSelected()
        horizontalDrag(false)
        tab("Library").assertIsSelected()
        horizontalDrag(false)
        tab("Home").assertIsSelected()

        // Custom dock order: Discover -> Home -> Albums -> Library
        ui.runOnIdle {
            player.preferences.setInterface(
                player.preferences.interfaceAppearance.value.copy(tabs = listOf("discover", "home", "albums", "library"))
            )
        }
        ui.waitForIdle()
        tab("Discover").performClick().assertIsSelected()
        horizontalDrag(true)
        tab("Home").assertIsSelected()
        horizontalDrag(true)
        tab("Albums").assertIsSelected()
        horizontalDrag(true)
        tab("Library").assertIsSelected()
        horizontalDrag(false)
        tab("Albums").assertIsSelected()
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneHomeHeaderPlacesLogoNextToTitleAndHidesHeaderOnInnerSections() {
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        homeFixture(account)
        launchLibrary(false, account = account, rememberQueue = true)
        ui.waitUntilExactlyOneExists(hasText("Signals"), 5000)
        fun tab(label: String) = ui.onNode(hasText(label) and isSelectable() and hasClickAction())

        val logo = ui.onNodeWithContentDescription("OtoHari").assertIsDisplayed().getUnclippedBoundsInRoot()
        val homeTitle = ui.onNode(hasText("Home") and !isSelectable()).assertIsDisplayed().getUnclippedBoundsInRoot()
        ui.onNodeWithContentDescription("Settings").assertIsDisplayed()
        assertTrue(logo.right <= homeTitle.left)
        assertTrue(logo.top < homeTitle.bottom && homeTitle.top < logo.bottom)

        tab("Library").performClick().assertIsSelected()
        ui.onNode(hasText("Library") and !isSelectable()).assertIsDisplayed()
        ui.onNodeWithContentDescription("OtoHari").assertDoesNotExist()
        ui.onNodeWithContentDescription("Settings").assertDoesNotExist()

        tab("Search").performClick().assertIsSelected()
        ui.onNodeWithContentDescription("OtoHari").assertDoesNotExist()
        ui.onNodeWithContentDescription("Settings").assertDoesNotExist()

        tab("Discover").performClick().assertIsSelected()
        ui.onNodeWithContentDescription("OtoHari").assertDoesNotExist()
        ui.onNodeWithContentDescription("Settings").assertDoesNotExist()

        tab("Requests").performClick().assertIsSelected()
        ui.onNodeWithContentDescription("OtoHari").assertDoesNotExist()
        ui.onNodeWithContentDescription("Settings").assertDoesNotExist()
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneLibraryYearAndFavoritesRetainPlayerAndNavigation() {
        capturePhone = true
        homeFixture(runBlocking { server.client("otohari").link("Phone") {} })
        val first = app.otohari.core.Track("1", "Morning", "The Slow Hours", "Signals", "record01", 12.0)
        server.favorites = """{"items":[{"id":"2","title":"Northbound","artist_name":"The Slow Hours",
            "album_id":"record02","album_title":"Return Trip","duration_seconds":120}]}"""
        server.artistCapture = mapOf("/dn/api/v3/library/albums" to
            """{"items":[{"id":"record03","title":"Last Train","artist_name":"The Slow Hours"}]}""")
        lateinit var library: LibraryPlayer
        launchLibrary(false) {
            library = it
            it.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Morning songs", 1),
                app.otohari.core.QueueSnapshot(listOf(first), 0, 2000, 0, null))
        }
        fun tab(label: String) = ui.onNode(hasText(label) and isSelectable() and hasClickAction())
        ui.waitUntilExactlyOneExists(hasText("Morning"), 5000)
        tab("Library").performClick()
        ui.onNodeWithText("Your Year").performScrollTo().performClick()
        ui.waitUntilAtLeastOneExists(hasText("2025", substring = true), 5000)
        ui.onNodeWithText("Morning").assertIsDisplayed()
        tab("Library").assertIsDisplayed()
        capture("your-year")
        ui.onNodeWithText("Morning").performClick()
        ui.onNodeWithContentDescription("Back to music").assertIsDisplayed().performClick()
        ui.mainClock.advanceTimeBy(500)
        ui.onNodeWithText("Your Year").assertIsDisplayed()
        tab("Home").performClick()
        tab("Home").assertIsSelected()
        tab("Library").performClick()
        ui.onNodeWithText("Recently added").performScrollTo().performClick()
        ui.waitUntilAtLeastOneExists(hasText("Last Train"), 5000)
        ui.onNodeWithText("Select music").assertDoesNotExist()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("Favorites").performScrollTo().performClick()
        ui.waitUntilAtLeastOneExists(hasText("Northbound"), 5000)
        ui.onNodeWithText("Select music").assertDoesNotExist()
        ui.onNodeWithText("Sort").assertIsDisplayed()
        capture("favorites")
        ui.onNodeWithText("Date favorited ↓").performClick()
        ui.onNodeWithText("Date favorited ↑").assertIsDisplayed()
        assertEquals(2000L, library.player.currentPosition)
        assertFalse(library.player.playWhenReady)
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneSwipeMiniPlayerOwnsBothAxesAndDoesNotOpenSettings() {
        capturePhone = true
        homeFixture(runBlocking { server.client("otohari").link("Phone") {} })
        val first = app.otohari.core.Track("1", "Morning", "Band", "Record", "record01", 12.0)
        val songs = listOf(first, first.copy(id = "2", title = "Evening", albumId = "record02"))
        lateinit var library: LibraryPlayer
        launchLibrary(false) {
            library = it
            it.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "On the road", 2),
                app.otohari.core.QueueSnapshot(songs, 0, 2000, 0, null))
        }
        ui.waitUntilExactlyOneExists(hasText("Morning"), 5000)
        ui.onNodeWithText("Morning").performTouchInput {
            down(center)
            moveBy(androidx.compose.ui.geometry.Offset(-110f, 0f))
        }
        capture("swipe-mini")
        ui.onRoot().performTouchInput { up() }
        ui.waitUntilExactlyOneExists(hasText("Evening"), 5000)
        ui.onNodeWithText("Navigation").assertDoesNotExist()
        ui.onNodeWithText("Evening").performTouchInput {
            down(center)
            moveBy(androidx.compose.ui.geometry.Offset(0f, -290f))
        }
        capture("swipe-playing")
        ui.onRoot().performTouchInput { up() }
        val back = hasContentDescription("Back to music")
        ui.waitUntilExactlyOneExists(back, 5000)
        for (x in listOf(.12f, .5f, .88f)) {
            ui.onRoot().performTouchInput {
                down(androidx.compose.ui.geometry.Offset(width * x, height * .93f))
                moveBy(androidx.compose.ui.geometry.Offset(0f, -190f))
                up()
            }
            ui.waitForIdle()
            ui.onNodeWithText("On the road").assertIsDisplayed()
            ui.onNodeWithText("Edit queue").assertIsDisplayed()
            ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
            ui.waitUntilExactlyOneExists(back, 5000)
        }
        ui.onNodeWithContentDescription("Queue").performClick()
        ui.waitForIdle()
        capture("swipe-bottom-open")
        ui.onNodeWithText("Edit queue").assertIsDisplayed().performClick()
        ui.onNodeWithText("Done editing queue").performClick()
        ui.onNodeWithText("On the road").performTouchInput {
            swipe(center, center.copy(y = center.y + 180f), 200)
        }
        ui.waitUntilExactlyOneExists(back, 5000)
        ui.onNode(back).performTouchInput {
            swipe(center, center.copy(y = center.y + 180f), 200)
        }
        ui.waitForIdle()
        ui.onNodeWithContentDescription("Settings").assertExists()
        val finalLeft = ui.onNodeWithText("Evening").getUnclippedBoundsInRoot().left
        for (system in listOf(true, false)) {
            ui.onNodeWithText("Evening").performClick()
            ui.waitForIdle()
            val top = ui.onNode(back).getUnclippedBoundsInRoot().top
            ui.mainClock.autoAdvance = false
            try {
                if (system) ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
                else ui.onNode(back).performClick()
                ui.mainClock.advanceTimeBy(80)
                assertTrue(ui.onNode(back).getUnclippedBoundsInRoot().top > top)
                if (system) capture("back-to-mini")
                ui.mainClock.advanceTimeBy(300)
            } finally { ui.mainClock.autoAdvance = true }
            ui.waitForIdle()
            ui.onNode(back).assertDoesNotExist()
            assertEquals(finalLeft, ui.onNodeWithText("Evening").getUnclippedBoundsInRoot().left)
        }
        ui.runOnIdle { assertEquals(1, library.player.currentMediaItemIndex) }
    }

    @Test @Config(qualifiers = "w360dp-h740dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneReviewsHeldFilesWithoutChangingTheServerOnCancel() {
        capturePhone = captureDirectory != null
        val session = runBlocking { server.client("otohari").link("Phone") {} }
        server.artistCapture = mapOf(
            "/dn/api/v3/me" to """{"id":"listener","role":"user"}""",
            "/dn/api/v3/downloads/tasks" to """{"page_size":30,"items":[{"id":"last","status":"completed",
                "user_id":"listener","download_type":"album","album_title":"Northbound",
                "artist_name":"The Slow Hours","source":"soulseek","origin":"user","created_at":10}]}""",
            "/dn/api/v3/held" to """{"entries":[{"id":1,"album_title":"Last Train","artist_name":"The Slow Hours",
                "origin":"import_folder","state":"held","created_at":10,
                "files":[{"id":1,"original_name":"Signals.flac","reason_text":"Duration differs.",
                "source":"import_folder","created_at":10,"actions":["import"]}]}]}"""
        )
        ui.setContent {
            val context = LocalContext.current
            val player = remember { LibraryPlayer(context, session, rememberQueue = false, background = false) }
            DisposableEffect(player) { onDispose { player.release() } }
            ListeningTheme(player, ArtworkSurface(), true) {
                Column(Modifier.fillMaxSize().padding(16.dp)) {
                    CompositionLocalProvider(LocalDockInset provides 164.dp) {
                        ServerDownloadList(session, player, false, true, { error("Unexpected sign-out") }) {}
                    }
                }
            }
        }
        ui.waitUntilExactlyOneExists(hasText("Download history"), 5000)
        capture("requests-downloads")
        ui.onNodeWithText("Review held files").performClick()
        ui.waitUntilExactlyOneExists(hasText("Review files"), 5000)
        ui.onNodeWithText("Duration differs.").assertIsDisplayed()
        capture("requests-held-files")
        ui.onNodeWithText("Review files").performClick()
        ui.onNodeWithText("Selected").performClick()
        ui.onNodeWithText("Select files").assertIsNotEnabled()
        ui.onNodeWithText("Select all").performClick()
        capture("requests-held-selection")
        val actions = ui.onNodeWithText("Actions (1)").assertIsDisplayed()
        assertTrue(actions.getUnclippedBoundsInRoot().bottom <= 740.dp - 16.dp - 164.dp)
        actions.performClick()
        capture("requests-held-actions")
        val warning = "Permanently delete these original files from the import folder."
        ui.onNodeWithText(warning).assertIsDisplayed()
        ui.onNodeWithText("Discard (1)").performClick()
        ui.onNodeWithText("Confirm discard").assertIsDisplayed()
        ui.onNodeWithText("Cancel").performClick()
        ui.onNodeWithText("Confirm discard").assertDoesNotExist()
        ui.onNodeWithText("Discard (1)").assertIsDisplayed()
        assertTrue(server.transferWrites.isEmpty())
    }

    @Test @Config(qualifiers = "ja-rJP-w360dp-h740dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneJapaneseBoardLargerTextKeepsSaveAndCancelReachable() {
        testFontScale = 1.6f
        capturePhone = captureDirectory != null
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        homeFixture(account)
        launchLibrary(false, account = account)
        ui.onNodeWithContentDescription("設定").performClick()
        ui.onNodeWithText("外観").performClick()
        ui.onNodeWithText("ライブラリのレイアウト").performScrollTo().performClick()
        ui.onNodeWithText("保存").assertIsDisplayed().assertIsEnabled()
        capture("board-large-ja")
        ui.onNodeWithText("キャンセル").assertIsDisplayed().performTouchInput { click() }
        ui.onNodeWithText("ホームのレイアウト").assertExists()
    }

    @Test @Config(qualifiers = "ja-rJP-w360dp-h740dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneJapaneseBoardSearchAndAccessibleActionsFollowTheSelectedCategory() {
        capturePhone = captureDirectory != null
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        homeFixture(account)
        val owner = runBlocking { account.homeKey() }
        val prefs = ui.activity.getSharedPreferences("home", 0)
        prefs.edit().putString("$owner.title.favorite_tracks", "Night drive").apply()
        launchLibrary(false, account = account)
        ui.onNodeWithContentDescription("設定").performClick()
        ui.onNodeWithText("外観").performClick()
        ui.onNodeWithText("ホームのレイアウト").performScrollTo().performClick()
        ui.onNodeWithText("このデバイスのレイアウト").assertIsDisplayed()
        sectionMenu("Night drive", japanese = true)
        ui.onNodeWithContentDescription("「Night drive」を上に移動").performClick()
        assertCanRaiseSection("Night drive", false, japanese = true)
        ui.onNodeWithContentDescription("Night driveの設定").performClick()
        ui.onNodeWithText("プレビューを表示").assertIsOn().performClick()
        ui.onNodeWithText("列数").assertDoesNotExist()
        ui.onNodeWithText("プレビューを表示").assertIsOff().performClick()
        ui.onNodeWithContentDescription("列数, 1").performScrollTo().performClick()
        ui.onNode(hasText("4") and hasAnyAncestor(isPopup())).performClick()
        ui.onNodeWithContentDescription("列数, 4").assertIsDisplayed()
        capture("board-options-ja")
        ui.onNodeWithText("標準に戻す").performScrollTo().performClick()
        ui.onNodeWithContentDescription("列数, 1").assertExists()
        ui.onNodeWithContentDescription("Night driveの設定を閉じる").performScrollTo().performClick()
        fun reveal(matcher: SemanticsMatcher) = ui.onNode(hasScrollToIndexAction()).performScrollToNode(matcher)
        reveal(hasText("カテゴリ"))
        ui.onNodeWithText("カテゴリ").performClick()
        ui.onNode(hasText("プレイリストとミックス") and hasAnyAncestor(isPopup())).performScrollTo().performClick()
        reveal(hasSetTextAction())
        ui.onNode(hasSetTextAction()).performTextInput("Nonexistent")
        reveal(hasText("一致するセクションがありません。"))
        ui.onNodeWithContentDescription("検索をクリア").performClick()
        reveal(hasContentDescription("「プレイリスト」を追加"))
        ui.onNodeWithContentDescription("「プレイリスト」を追加").performClick()
        reveal(hasContentDescription("その他の操作 · プレイリスト"))
        capture("board-home-ja")
        ui.onNodeWithText("キャンセル").performClick()
        assertEquals("recently_added,favorite_tracks", prefs.getString("$owner.shelves", null))
        assertEquals("Night drive", prefs.getString("$owner.title.favorite_tracks", null))
        ui.onNodeWithText("ライブラリのレイアウト").performScrollTo().performClick()
        ui.onNodeWithText("ライブラリのページ").performClick()
        ui.onNodeWithContentDescription("グリッドの列数, 3").assertExists()
        capture("board-library-ja")
        ui.onNodeWithText("キャンセル").performClick()
        ui.onNodeWithText("見つけるのレイアウト").performScrollTo().performClick()
        ui.onNodeWithText("この画面のセクション").assertExists()
        ui.onNodeWithText("レイアウトを保存").assertIsDisplayed()
        ui.onNodeWithText("キャンセル").performClick()
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneSectionOrderSavesTiedFiltersAndPreservesLibraryPlacement() {
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        homeFixture(account)
        val owner = runBlocking { account.homeKey() }
        val prefs = ui.activity.getSharedPreferences("home", 0)
        val first = app.otohari.core.FilteredSection(name = "First", query = "one", home = app.otohari.core.SectionSlot())
        val second = app.otohari.core.FilteredSection(name = "Second", query = "two", home = app.otohari.core.SectionSlot())
        val saved = listOf(first, second)
        prefs.edit().putString("$owner.filters", app.otohari.core.FilteredSection.encode(saved)).apply()
        launchLibrary(false, account = account)
        ui.onNodeWithContentDescription("Settings").performClick()
        ui.onNodeWithText("Appearance").performClick()
        ui.onNodeWithText("Home layout").performScrollTo().performClick()
        ui.onNodeWithContentDescription("Reorder Second").performTouchInput {
            swipe(center, center.copy(y = center.y - 79f), 450)
        }
        assertCanRaiseSection("Second", false)
        sectionMenu("First")
        ui.onNodeWithContentDescription("Move First down").performClick()
        sectionMenu("Recently added albums")
        ui.onNodeWithContentDescription("Remove Recently added albums").performClick()
        ui.onNodeWithText("Save layout").performClick()
        val sections = app.otohari.core.FilteredSection.decode(prefs.getString("$owner.filters", null))
        assertEquals(saved.map { it.library }, sections.map { it.library })
        assertEquals(listOf(1, 0), sections.map { it.home?.boardIndex })
        assertEquals(listOf(0, 0), sections.map { it.home?.after })
        assertEquals("favorite_tracks", prefs.getString("$owner.shelves", null))
        ui.onNodeWithText("Home layout").performScrollTo().performClick()
        assertCanRaiseSection("Second", false)
        assertCanRaiseSection("First", true)
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w360dp-h740dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneLayoutChangesRemainDraftsUntilSaved() {
        capturePhone = captureDirectory != null
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        homeFixture(account)
        val owner = runBlocking { account.homeKey() }
        val prefs = ui.activity.getSharedPreferences("home", 0)
        prefs.edit().putString("$owner.discover.order", "weekly_set,daily_mixes,genre_list,unknown").apply()
        launchLibrary(false)
        ui.onNodeWithContentDescription("Settings").performClick()
        ui.onNodeWithText("Appearance").performClick()
        fun open(page: String) {
            ui.onNodeWithText("$page layout").performScrollTo().performClick()
            ui.onNodeWithText("Layout on this device").assertIsDisplayed()
        }
        fun reveal(matcher: SemanticsMatcher) {
            ui.onNode(hasScrollToIndexAction()).performScrollToNode(matcher)
        }
        fun finish(action: String) {
            ui.onNodeWithText("Cancel").assertIsDisplayed()
            ui.onNodeWithText("Save layout").assertIsDisplayed()
            ui.onNodeWithText(action).performTouchInput { click() }
            ui.onNodeWithText("Home layout").assertExists()
        }
        open("Home")
        sectionMenu("Favorite songs")
        ui.onNodeWithContentDescription("Move Favorite songs up").performClick()
        assertCanRaiseSection("Favorite songs", false)
        ui.onNodeWithText("On this screen").assertIsDisplayed()
        reveal(hasText("Add sections"))
        fun chooseSection(label: String) {
            reveal(hasText("Category"))
            ui.onNodeWithText("Category").performClick()
            ui.onNode(hasText(label) and hasAnyAncestor(isPopup())).performScrollTo().performClick()
        }
        chooseSection("Playlists & mixes")
        reveal(hasContentDescription("Add Playlists"))
        ui.onNodeWithText("On this screen").assertIsDisplayed()
        ui.onNodeWithContentDescription("Add Library artists").assertDoesNotExist()
        reveal(hasSetTextAction())
        ui.onNode(hasSetTextAction()).performTextInput("No such section")
        ui.onNodeWithText("No matching sections.").assertExists()
        chooseSection("Library")
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        capture("settings-home-library")
        reveal(hasSetTextAction())
        ui.onNode(hasSetTextAction()).performTextInput("Library artists")
        reveal(hasContentDescription("Add Library artists"))
        ui.onNodeWithContentDescription("Add Library artists").performClick()
        reveal(hasText("Pins & layouts"))
        ui.onNodeWithText("Pins & layouts").performClick()
        reveal(hasText("Pinned"))
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        ui.onNodeWithText("On this screen").assertIsDisplayed()
        reveal(hasContentDescription("More actions · Library artists"))
        reveal(hasText("Pinned"))
        finish("Cancel")
        assertEquals("recently_added,favorite_tracks", prefs.getString("$owner.shelves", null))
        open("Home")
        chooseSection("Library")
        reveal(hasContentDescription("Add Library artists"))
        ui.onNodeWithContentDescription("Add Library artists").performClick()
        chooseSection("Discover")
        reveal(hasContentDescription("Add Requests"))
        ui.onNodeWithText("On this screen").assertIsDisplayed()
        ui.onNodeWithText("Back to top").assertIsDisplayed()
        capture("settings-home-scrolled")
        finish("Save layout")
        fun restored() = app.otohari.home.HomeModel(prefs).also { runBlocking { it.connect(account, rememberedPhone = true) } }
        assertEquals(app.otohari.core.HomeShelf.LibraryArtists, restored().layout.shelves.last())
        for (action in listOf("Cancel", "Save layout")) {
            open("Library")
            ui.onNodeWithText("Library pages").performClick()
            ui.onNodeWithText("Compact rows").assertIsOff().performClick()
            ui.onNodeWithContentDescription("Grid columns, 3").performClick()
            ui.onNode(hasText("2") and hasAnyAncestor(isPopup())).performClick()
            ui.onNodeWithContentDescription("Grid columns, 2").assertExists()
            ui.onNodeWithText("Library pages").performClick()
            sectionMenu("Artists")
            ui.onNodeWithContentDescription("Move Artists up").performClick()
            reveal(hasText("New filtered section"))
            ui.onNodeWithText("New filtered section").performClick()
            ui.onNode(hasText("Songs") and hasAnyAncestor(isDialog())).performClick()
            ui.onNodeWithText("Section name").performTextInput("Mix for Sunday")
            ui.onNodeWithText("Show on this device").assertDoesNotExist()
            ui.onNodeWithText("Add section").performClick()
            reveal(hasContentDescription("More actions · Mix for Sunday"))
            sectionMenu("Mix for Sunday")
            ui.onNodeWithContentDescription("Move Mix for Sunday down").performClick()
            assertFalse(prefs.contains("$owner.filters"))
            assertFalse(prefs.contains("$owner.library.order"))
            reveal(hasText("Restore default layout"))
            finish(action)
        }
        assertEquals("artists,playlists,albums,tracks,genres,recently-added,recently-played,favorites", restored().library.order)
        open("Library")
        ui.onNodeWithText("Library pages").performClick()
        ui.onNodeWithText("Compact rows").assertIsOn()
        ui.onNodeWithContentDescription("Grid columns, 2").assertExists()
        finish("Cancel")
        val section = app.otohari.core.FilteredSection.decode(prefs.getString("$owner.filters", null)).single()
        assertEquals("Mix for Sunday", section.name)
        assertEquals(1, section.library!!.after)
        assertNull(section.home)
        open("Discover")
        sectionMenu("Genres")
        ui.onNodeWithContentDescription("Move Genres up").performClick()
        sectionMenu("This week")
        ui.onNodeWithContentDescription("Remove This week").performClick()
        reveal(hasText("Restore default layout"))
        finish("Save layout")
        open("Discover")
        ui.onNodeWithContentDescription("More actions · Genres").assertExists()
        reveal(hasContentDescription("Add This week"))
        finish("Cancel")
        assertEquals("genre_list,daily_mixes,unknown", restored().discover.order)
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneDockKeepsSearchAndOpensRequestsAndQueueWithoutPlaying() {
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        val records = homeFixture(account, history = true)
        val titles = albumTitles
        val suggestions = records.mapIndexed { index, row ->
            val album = org.json.JSONObject(row).apply { remove("local_id"); put("in_library", false) }
            """{"album":$album,"match_pct":${94 - index}}"""
        }
        server.discoverDocument = """{"sections":[{"key":"top_picks","content":{"shape":"picks","picks":{"title":"Top picks for you","items":$suggestions}}}]}"""
        server.albumAdmin = true
        server.playlistFixture = true
        server.favorites = """{"items":[{"id":"1","title":"Northbound","artist_name":"The Slow Hours","album_id":"record01",
            "album_title":"Signals","file_format":"wav","duration_seconds":12}]}"""
        lateinit var playback: LibraryPlayer
        ui.setContent {
            val context = LocalContext.current
            val player = remember {
                val withStorage = captureDirectory != null
                LibraryPlayer(context, account, rememberQueue = withStorage, background = withStorage).also { playback = it }
            }
            DisposableEffect(player) { onDispose { player.release() } }
            ListeningTheme(player, ArtworkSurface(), true) {
                Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Library(account, player, false, true, {}, launches, false, {}, { error("Unexpected sign-out") })
                }
            }
        }
        fun tab(label: String) = ui.onNode(hasText(label) and isSelectable() and hasClickAction())
        ui.onNodeWithContentDescription("OtoHari").assertIsDisplayed()
        ui.onNodeWithContentDescription("Settings").assertIsDisplayed()
        val labels = listOf("Home", "Library", "Search", "Discover", "Requests")
        val bounds = labels.map { tab(it).assertIsDisplayed().getUnclippedBoundsInRoot() }
        assertTrue(bounds.zipWithNext().all { (a, b) -> a.right <= b.left && a.top == b.top })
        assertTrue(bounds.all { it.right - it.left >= 48.dp && it.bottom - it.top >= 48.dp })
        tab("Home").assertIsSelected()
        ui.waitUntilExactlyOneExists(hasText("Signals"), 5000)
        ui.onNodeWithText("Signals").assertIsDisplayed()
        ui.onNodeWithText("Northbound").assertIsDisplayed()
        capture("home")
        tab("Library").performTouchInput { click() }
        tab("Library").assertIsSelected()
        val categories = listOf("Playlists", "Artists", "Albums", "Tracks", "Genres")
        val rows = categories.map { ui.onNodeWithText(it).assertIsDisplayed().getUnclippedBoundsInRoot() }
        assertTrue(rows.zipWithNext().all { (a, b) -> a.bottom <= b.top })
        ui.onNodeWithText("Ranked record").assertDoesNotExist()
        ui.onNodeWithText("Mix Builder").assertIsDisplayed()
        ui.onNodeWithText("Shared play queue").assertIsDisplayed()
        ui.onNodeWithText("Jams").assertIsDisplayed()
        ui.onNodeWithText("Saved queues").assertIsDisplayed()
        capture("library")
        if (captureDirectory != null) {
            ui.onNodeWithText("Downloaded only").assertDoesNotExist()
            ui.onNodeWithText("Library filters").performClick()
            ui.onNodeWithText("Show offline music").performClick()
            ui.onNodeWithText("Show all music").assertIsDisplayed()
            capture("offline-filter")
            ui.onNodeWithText("Show all music").performClick()
            ui.onNodeWithText("Offline music").performScrollTo().performClick()
            ui.waitUntilExactlyOneExists(hasText("Choose Save offline", substring = true), 5000)
            capture("offline-music")
            ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
            ui.onNodeWithText("Saved queues").performClick()
            ui.waitUntilExactlyOneExists(hasText("No queues saved on this device."), 5_000)
            ui.onNodeWithText("Save current queue").assertDoesNotExist()
            ui.onNodeWithText("Queue name").assertDoesNotExist()
            ui.onNodeWithText("Select a track to start a queue.").assertIsDisplayed()
            capture("saved-queues")
            ui.onNode(hasText("Back") and hasAnyAncestor(isDialog())).performClick()
            ui.onNodeWithText("Mix Builder").performClick()
            ui.onNodeWithText("Save mix").assertDoesNotExist()
            ui.onNodeWithText("Play mix").assertDoesNotExist()
            ui.onNodeWithText("Mix name").assertDoesNotExist()
            ui.onNodeWithContentDescription("Find artists").assertIsDisplayed()
            capture("mix-builder")
            ui.onNodeWithText("Albums").performClick()
            ui.onNodeWithContentDescription("Find albums").assertIsDisplayed()
            ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
            server.ruleGroups = true
            ui.onNodeWithText("Genres").performClick()
            ui.waitUntilExactlyOneExists(hasText("Café") and hasText("12 tracks"), 5000)
            ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
            server.ruleGroups = false

            // Preserve the accented genre check above, then capture the same library as the 1.8 reference.
            val artists = listOf("The Slow Hours", "Night Train", "Early Train", "Crescent Trio")
            val artistIds = artists.indices.map { "716d93cc-ee20-4a7e-a6ef-a678369bedb$it" }
            val portraits = artists.mapIndexed { i, artist ->
                server.sampleCovers[artistIds[i]] = server.sampleCovers.getValue("record0${i + 1}")
                """{"id":"artist0${i + 1}","artist_mbid":"${artistIds[i]}","name":"$artist","album_count":${if (i == 0) 3 else 1},"track_count":9}"""
            }
            val albums = titles.take(3).mapIndexed { i, title ->
                """{"id":"record0${i + 1}","title":"$title","artist_name":"The Slow Hours","year":${2026 - i}}"""
            }
            val songs = listOf("Northbound", "A Different View", "Light on the Water", "Overnight", "Snowfall",
                "Third Platform", "Sunrise", "River Road", "On the Way Home")
            val genres = listOf("Jazz", "Jazz", "Soul", "Alt-rock", "Alternative", "Jazz", "Rock", "Rock", "Pop")
            val counts = genres.groupingBy { it }.eachCount().toSortedMap().map { (name, count) ->
                """{"name":"$name","track_count":$count,"album_count":1}"""
            }
            val favorites = songs.mapIndexed { i, song ->
                """{"id":"${i + 1}","title":"$song","artist_id":"artist01","artist_name":"The Slow Hours",
                    "album_id":"record01","album_title":"Signals","file_format":"flac","genre":"${genres[i]}",
                    "favorite":true,"duration_seconds":${203 + 7 * i},"track_number":${i + 1}}"""
            }
            val mbid = artistIds.first()
            val catalog = (titles + listOf("The Valley", "Crescent")).mapIndexed { i, title ->
                val id = "record0${i + 1}"
                server.sampleCovers[id] = server.sampleCovers.getValue("record0${i % 4 + 1}")
                val artist = artists[(i - 2).coerceAtLeast(0)]
                """{"id":"$id","title":"$title","artist_name":"$artist","year":${2026 - i}}"""
            }
            server.artistCapture = mapOf(
                "/dn/api/v3/library/albums" to """{"items":$catalog}""",
                "/dn/api/v3/library/tracks" to """{"items":$favorites}""",
                "/dn/api/v3/library/genres" to """{"items":$counts}""",
                "/dn/api/v3/library/artists" to """{"items":$portraits}""",
                "/dn/api/v3/library/artists/artist01" to """{"id":"artist01","name":"The Slow Hours","artist_mbid":"$mbid","favorite":true}""",
                "/dn/api/v3/library/artists/artist01/albums" to """{"items":$albums}""",
                "/dn/api/v3/artists/$mbid" to """{"name":"The Slow Hours","disambiguation":"Band","country":"United States","tags":["Jazz","Soul"]}""",
                "/dn/api/v3/artists/$mbid/extended" to """{"description":"The Slow Hours are a contemporary jazz trio based in Chicago. Their first record, Last Train, brought together three longtime collaborators who met at the station."}""",
                "/dn/api/v3/discover/stated-artists" to """{"limit":10,"items":[{"artist_name":"The Slow Hours","artist_mbid":"$mbid","stated_at":1}]}"""
            )
            ui.onNodeWithText("Genres").performClick()
            ui.waitUntilExactlyOneExists(hasText("Jazz") and hasText("3 tracks"), 5000)
            capture("genres")
            ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
            ui.onNodeWithText("Albums").performClick()
            ui.waitUntilExactlyOneExists(hasText("Crescent"), 5_000)
            capture("albums")
            ui.onNodeWithText("Signals").performClick()
            ui.waitUntilExactlyOneExists(hasText("Northbound"), 5_000)
            ui.onNodeWithText("Save album offline").assertIsDisplayed()
            capture("album")
            ui.onNodeWithText("More").performClick()
            ui.waitUntilExactlyOneExists(hasText("Album actions"), 5_000)
            capture("album-actions")
            ui.onNodeWithText("Open album in web app").performScrollTo().performClick()
            val browser = org.robolectric.Shadows.shadowOf(ui.activity).nextStartedActivity
            assertEquals("https://music.example/dn/library/albums/record01", browser.dataString)
            assertEquals(android.content.Intent.ACTION_VIEW, browser.action)
            check(browser.extras == null)
            ui.onNodeWithText("Album actions").assertDoesNotExist()
            ui.onNodeWithText("Ratings").assertDoesNotExist()
            ui.onNodeWithContentDescription("Settings").assertDoesNotExist()
            ui.waitUntilExactlyOneExists(hasText("★★★★", substring = true), 5_000)
            capture("album-ratings")
            ui.onNodeWithText("Track number").performClick()
            ui.onNodeWithText("Most listens").assertIsNotEnabled()
            ui.onNodeWithText("Reverse track number").performClick()
            ui.onNodeWithText("On the Way Home").assertIsDisplayed()
            ui.onNodeWithText("Reverse track number").performClick()
            ui.onNodeWithText("Track number").performClick()
            ui.onNodeWithText("Offline only").performClick().assertIsSelected()
            ui.onNodeWithText("Northbound").assertDoesNotExist()
            ui.onNodeWithText("Online only").assertDoesNotExist()
            ui.onNodeWithText("Offline only").performClick().assertIsNotSelected()
            ui.onNodeWithText("Northbound").assertIsDisplayed()
            ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
            ui.onNodeWithText("Crescent").assertExists()
            ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
            ui.onNodeWithText("Tracks").performClick()
            ui.waitUntilExactlyOneExists(hasText("Northbound"), 5_000)
            capture("tracks")
            ui.onNodeWithText("More for Northbound").performClick()
            ui.onNodeWithText("Song").assertIsDisplayed()
            ui.onNode(hasText("Play next") and hasAnyAncestor(isDialog())).assertIsDisplayed()
            ui.onNodeWithText("More actions").assertDoesNotExist()
            ui.waitUntilExactlyOneExists(hasContentDescription("Remove favorite") and hasAnyAncestor(isDialog()), 5_000)
            ui.waitUntilExactlyOneExists(hasContentDescription("Clear rating") and hasAnyAncestor(isDialog()), 5_000)
            capture("track-actions")
            ui.onNodeWithText("Pin song").performScrollTo().performClick()
            ui.onNodeWithText("Unpin song").performScrollTo().performClick()
            ui.onNodeWithText("Track details").performScrollTo().assertIsDisplayed()
            ui.onNodeWithText("Close").performClick()
            ui.onNodeWithText("Filter and sort").performClick()
            ui.onNodeWithText("Favorites only").assertIsDisplayed()
            capture("filters")
            ui.onNodeWithText("Filter and sort").performClick()
            ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
            ui.onNodeWithText("Artists").performClick()
            ui.waitUntilExactlyOneExists(hasText("The Slow Hours"), 5000)
            capture("artists")
            ui.onNodeWithText("The Slow Hours").performClick()
            // The same album title appears on its tile and in every spotlight song.
            val albumTile = hasText("Signals") and hasText("The Slow Hours") and hasClickAction()
            val topSong = hasText("Northbound") and hasText("Signals") and hasClickAction()
            ui.waitUntilExactlyOneExists(albumTile, 5000)
            ui.waitUntilExactlyOneExists(topSong, 5000)
            ui.onNode(albumTile).assertIsDisplayed()
            ui.onNodeWithText("Play").assertIsDisplayed()
            ui.onNodeWithText("Shuffle").assertIsDisplayed()
            capture("artist")
            ui.onNodeWithContentDescription("More artist options").performClick()
            ui.onNodeWithText("Browse music").assertIsDisplayed()
            ui.onNodeWithText("Playback & downloads").assertIsDisplayed()
            ui.onNodeWithText("Artist info & tools").assertIsDisplayed()
            capture("artist-actions")
            ui.onNodeWithContentDescription("Close").performClick()
            ui.onNodeWithText("Top Songs").assertIsSelected()
            ui.onNode(topSong).performScrollTo().assertIsDisplayed()
            ui.onNodeWithText("More for Northbound").assertIsDisplayed()
            capture("artist-top-songs")
            for (label in listOf("My Rated", "My Favorites")) {
                ui.onNodeWithText(label).performScrollTo().performClick()
                ui.waitUntilExactlyOneExists(hasText(label) and isSelected(), 5000)
            }
            val biography = hasText("contemporary jazz", substring = true)
            ui.waitUntilExactlyOneExists(biography, 5000)
            ui.onNode(biography).performScrollTo().performClick()
            ui.onNode(biography and hasAnyAncestor(isDialog())).assertIsDisplayed()
            ui.onNodeWithText("Close").performClick()
            server.artistCapture = emptyMap()
        }
        tab("Discover").performTouchInput { click() }
        tab("Discover").assertIsSelected()
        ui.waitUntilExactlyOneExists(hasText("Signals"), 5000)
        ui.onNodeWithText("Top picks for you").assertIsDisplayed()
        ui.onNodeWithText("Recommendations").assertDoesNotExist()
        ui.onNodeWithText("94% match").assertIsDisplayed()
        capture("discover")
        assertTrue(server.previews.isEmpty())
        server.offerSample = true
        ui.onNodeWithContentDescription("Preview Signals").performClick()
        awaitPlayback(playback) { server.sampleRequests.get() == 1 }
        assertEquals(listOf("The Slow Hours/Signals"), server.previews)
        server.finishSample(wave())
        awaitPlayback(playback) { playback.preview.status.value?.playing == true }
        dismissDialogWithBack()
        assertTrue(playback.queue.isEmpty())
        tab("Discover").assertIsSelected()
        tab("Search").performTouchInput { click() }
        tab("Search").assertIsSelected()
        tab("Library").assertIsNotSelected()
        capture("search")
        ui.onNodeWithText("Library only").performClick()
        ui.onNode(hasSetTextAction()).performTextReplacement("River")
        ui.onNodeWithContentDescription("Play queue").assertDoesNotExist()
        ui.onNode(hasSetTextAction()).assertTextContains("River")
        val activity = titles.mapIndexed { i, title ->
            val status = if (i < 2) "queued" else "imported"
            """{"album_title":"$title","artist_name":"The Slow Hours","request_kind":"album",
              "musicbrainz_id":"11111111-1111-4111-8111-11111111111$i","user_id":"listener",
              "requested_at":1797336000,"status":"$status"}"""
        }
        server.artistCapture = mapOf(
            "/dn/api/v3/me" to """{"id":"listener","role":"user"}""",
            "/dn/api/v3/requests/active" to """{"items":${activity.take(2)}}""",
            "/dn/api/v3/requests/history" to """{"page":1,"total_pages":1,"total":2,"items":${activity.drop(2)}}"""
        )
        tab("Requests").performTouchInput { click() }
        tab("Requests").assertIsSelected()
        ui.onNodeWithText("Downloads").assertIsDisplayed()
        ui.waitUntilExactlyOneExists(hasText("Last Train"), 5000)
        ui.onNodeWithContentDescription("Actions for Signals").assertExists()
        ui.onNodeWithContentDescription("Preview Signals").assertExists()
        capture("requests")
        server.artistCapture = emptyMap()
        ui.onNodeWithContentDescription("Back").performClick()
        tab("Search").assertIsSelected()
        ui.onNode(hasSetTextAction()).assertTextContains("River")
        ui.onNode(hasSetTextAction()).performImeAction()
        ui.onNodeWithText("Beyond your library").assertDoesNotExist()
        ui.onNodeWithText("Library only").performClick()
        ui.waitUntilAtLeastOneExists(hasText("Beyond your library"), 5000)
        ui.onNodeWithText("Beyond your library").assertIsDisplayed()
        val results = titles.take(3).mapIndexed { i, title ->
            """{"kind":"album","id":"record0${i + 1}","title":"$title","artist":"The Slow Hours","in_library":true}"""
        }
        val artistID = "716d93cc-ee20-4a7e-a6ef-a678369bedb0"
        server.sampleCovers[artistID] = sampleCover(0)
        server.artistCapture = mapOf("/dn/api/v3/search" to """{"tracks":[],"albums":$results,"artists":[
            {"kind":"artist","title":"The Slow Hours","id":"artist01","in_library":true,"musicbrainz_id":"$artistID"}]}""")
        ui.onNode(hasSetTextAction()).performTextReplacement("The Slow Hours")
        ui.onNode(hasSetTextAction()).performImeAction()
        ui.waitUntilExactlyOneExists(hasText("Last Train"), 5000)
        ui.onAllNodesWithContentDescription("In library").assertCountEquals(4)
        capture("search-results")
        ui.onNodeWithContentDescription("Search options").performClick()
        ui.onNodeWithText("Result display").performClick()
        ui.onNodeWithText("Compact rows").assertIsDisplayed()
        ui.onNodeWithText("Grid columns").assertDoesNotExist()
        ui.onNodeWithText("Close options").performClick()
        server.artistCapture = emptyMap()
        ui.onNodeWithContentDescription("Clear search").performClick()
        ui.onNodeWithText("Library only").performClick()
        ui.onNodeWithText("Search category").performClick()
        ui.onNodeWithText("Albums").performClick()
        tab("Search").assertIsSelected()
        ui.onNodeWithText("Library only").assertIsOn()
        ui.onNodeWithText("Select music").assertDoesNotExist()
        ui.onNodeWithText("Server plays").assertDoesNotExist()
        ui.onNodeWithContentDescription("Search options").performClick()
        ui.onNodeWithText("Result display").performClick()
        ui.onNodeWithText("Grid columns").assertIsDisplayed()
        capture("search-display")
        ui.onNodeWithText("Close options").performClick()
        server.artistCapture = mapOf("/dn/api/v3/library/tracks" to server.favorites)
        ui.onNodeWithText("Search category").performClick()
        ui.onNodeWithText("Songs").performClick()
        ui.waitUntilAtLeastOneExists(hasText("Northbound"), 5000)
        ui.onNodeWithText("Filter and sort").assertDoesNotExist()
        ui.onNodeWithText("Select music").assertDoesNotExist()
        ui.onNodeWithText("Save as smart playlist").assertDoesNotExist()
        capture("search-songs")
        ui.onNodeWithContentDescription("Search options").performClick()
        ui.onNodeWithText("Song actions").performClick()
        ui.onNodeWithText("Play").assertIsDisplayed()
        ui.onNodeWithContentDescription("Search options").performClick()
        ui.onNodeWithText("Hide song actions").performClick()
        ui.onNodeWithText("Play").assertDoesNotExist()
        server.artistCapture = emptyMap()
        ui.onNodeWithText("Search category").performClick()
        ui.onNodeWithText("Top results").performClick()
        tab("Search").assertIsSelected()
        assertTrue(server.events.isEmpty())
        if (captureDirectory != null) {
            tab("Home").performClick()
            ui.onNodeWithContentDescription("Settings").performClick()
            capture("settings")
            for ((tabName, label, name) in listOf(
                Triple("App", "App language", "settings-app-language"),
                Triple("Appearance", "Themes", "themes"),
                Triple("Appearance", "Mini-player", "settings-mini-player"),
                Triple("Appearance", "Now Playing layout", "settings-now-playing-layout"),
                Triple("Appearance", "Navigation bar and start screen", "settings-navigation-bar-and-start-screen"),
                Triple("Audio", "Playback preferences", "settings-play-queue"),
                Triple("Appearance", "Button style and transitions", "settings-button-style-and-transitions"),
                Triple("Audio", "Track fades", "settings-track-fades"),
                Triple("Audio", "Streaming quality", "settings-streaming-quality"),
                Triple("Audio", "Output EQ", "settings-equalizer"),
                Triple("Audio", "Volume and audio output", "settings-audio-output"),
                Triple("Storage", "Device storage", "settings-device-storage"),
                Triple("Storage", "Download preferences", "settings-download-preferences"),
                Triple("Appearance", "Home layout", "settings-home-layout"),
                Triple("Appearance", "Library layout", "settings-library-layout"),
                Triple("Appearance", "Discover layout", "settings-discover-layout")
            )) {
                ui.onNodeWithText(tabName).performClick()
                ui.onNodeWithText(label).performScrollTo().performClick()
                ui.waitForIdle()
                if (name == "settings-device-storage") {
                    ui.waitUntilExactlyOneExists(hasText("Artwork cache limit"), 5_000)
                    ui.waitUntilExactlyOneExists(hasText("Lyrics cache limit"), 5_000)
                    ui.onNodeWithText("Saved downloads").assertIsDisplayed()
                    ui.onNodeWithText("Automatic downloads").assertIsDisplayed()
                    ui.onNodeWithText("Clear playback cache").assertIsNotEnabled()
                    ui.onNodeWithText("64 MiB").assertIsDisplayed()
                    ui.onNodeWithText("Sync artist artwork").assertExists()
                    ui.onNodeWithText("8 MiB").assertExists()
                }
                if (name == "settings-play-queue") {
                    val toggle = ui.onNodeWithText("Autoplay when the queue ends")
                    toggle.assertIsOff().performClick().assertIsOn().performClick().assertIsOff()
                }
                if (name == "settings-now-playing-layout") {
                    ui.onNodeWithText("Built-in playback bar").assertDoesNotExist()
                    ui.onNodeWithText("Phone portrait").assertIsDisplayed()
                    ui.onNodeWithText("Add item").performClick()
                    ui.onNodeWithText("Category").assertIsDisplayed()
                    capture("layout-add")
                    ui.onNodeWithText("Cancel").performClick()
                    ui.onNodeWithText("Edit item").performClick()
                    ui.onNodeWithText("Apply item").assertIsDisplayed()
                    capture("layout-edit")
                    ui.onNodeWithText("Cancel").performClick()
                    ui.onNodeWithText("Layout library").performClick()
                    ui.onNodeWithText("All styles").assertIsDisplayed()
                    ui.onNodeWithText("Community").assertIsDisplayed()
                    capture("layout-library")
                    ui.onNodeWithContentDescription("Back").performClick()
                }
                capture(name)
                if (name == "settings-audio-output") {
                    listOf("Current output", "No active output", "Change output").forEach {
                        ui.onNodeWithText(it).assertIsDisplayed()
                    }
                    ui.onNodeWithContentDescription("Player volume").assertIsDisplayed()
                }
                if (name == "settings-equalizer") {
                    ui.onNodeWithText("Off").performClick()
                    ui.onNodeWithText("Rock").performClick()
                    ui.onNodeWithText("Rock").performClick()
                    ui.onNodeWithText("Off").performClick()
                    val toggle = ui.onNodeWithText("Enable output EQ")
                    toggle.assertIsOff().performClick().assertIsOn()
                    ui.onNodeWithText("Output preset").assertExists()
                    toggle.performClick().assertIsOff()
                }
                if (name == "themes") {
                    ui.onNodeWithText("Dark").performScrollTo().performClick()
                    ui.onNodeWithText("Ocean").performClick()
                    ui.onNodeWithText("Follow theme").performScrollTo().performClick().assertIsSelected()
                    assertEquals(LauncherColor.Ocean, PhoneLauncher.pending)
                    ui.onNodeWithText("Custom").performClick()
                    ui.onNodeWithText("Mint").performScrollTo().performClick().assertIsSelected()
                    assertEquals(LauncherColor.Mint, PhoneLauncher.pending)
                    capture("themes-custom")
                    ui.onNodeWithText("Default").performScrollTo().performClick()
                    ui.onNodeWithText("Mint").assertDoesNotExist()
                    ui.onNodeWithContentDescription("Show theme previews").performScrollTo().performClick()
                    ui.onNodeWithContentDescription("Show theme menu").performClick()
                    ui.onNodeWithText("Ocean").performClick()
                    ui.onNodeWithText("Dark").performClick()
                    ui.onNodeWithText("Off").performClick()
                    ui.onNodeWithText("Cover colors · Now Playing").performClick()
                    ui.onNodeWithText("Cover colors · Now Playing").performClick()
                    ui.onNodeWithText("Off").performClick()
                }
                if (name == "settings-download-preferences") {
                    ui.onNodeWithText("Off").performClick()
                    ui.onNodeWithText("DN playlist").performClick()
                    ui.waitUntilExactlyOneExists(hasText("Choose playlist"), 5_000)
                    ui.onNodeWithText("Choose playlist").performClick()
                    ui.onNodeWithText("Regular list").performClick()
                    ui.onNodeWithText("Save").assertIsDisplayed()
                    ui.onNodeWithText("Cancel").performClick()
                    ui.onNodeWithText(label).performScrollTo().performClick()
                    ui.onNodeWithText("Off").assertIsDisplayed()
                }
                ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
                ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
                ui.onNodeWithText("Navigation").assertExists()
            }
        }
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneDockCustomizationKeepsSettingsReachableAndRestoresTabs() {
        lateinit var player: LibraryPlayer
        launchLibrary(false, rememberQueue = true) { player = it }
        val title = "Navigation bar and start screen"
        fun enter() {
            ui.onNodeWithContentDescription("Settings").performClick()
            ui.onNodeWithText("Appearance").performClick()
            ui.waitUntilExactlyOneExists(hasText(title), 5_000)
            ui.onNodeWithText(title).performScrollTo().performClick()
        }
        fun switch(label: String) = ui.onNode(hasText(label) and isToggleable()).performScrollTo()
        fun back() = ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        fun tab(label: String) = ui.onNode(hasText(label) and isSelectable() and hasClickAction())
        enter()
        switch("Albums").assertIsNotEnabled()
        switch("Requests").performClick()
        switch("Albums").performClick()
        ui.onNodeWithContentDescription("Move up · Albums").performScrollTo().performClick()
        ui.onNodeWithText("Floating").performScrollTo().performClick()
        ui.runOnIdle {
            val style = player.preferences.interfaceAppearance.value
            assertTrue(style.floating)
            assertEquals(listOf("home", "library", "search", "albums", "discover"), style.tabs)
        }
        back()
        back()
        back()
        tab("Albums").performClick().assertIsSelected()
        tab("Library").assertIsNotSelected()
        enter()
        for (name in listOf("Home", "Library", "Search", "Albums", "Discover")) switch(name).performClick()
        back()
        back()
        back()
        tab("Home").assertDoesNotExist()
        tab("Albums").assertDoesNotExist()
        enter()
        ui.onNodeWithText("Restore navigation defaults").performScrollTo().performClick()
        back()
        back()
        back()
        tab("Library").assertIsSelected()
        tab("Requests").assertIsDisplayed()
        ui.runOnIdle { assertFalse(player.preferences.interfaceAppearance.value.floating) }
    }

    @Test @Config(qualifiers = "w320dp-h640dp-port-mdpi")
    fun phoneDockKeepsLocalDestinationsAtLargeTextSizes() {
        var active by mutableStateOf(app.otohari.core.Destination.Home)
        ui.setContent {
            CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(1f, 1.8f),
                LocalLanguage provides InterfaceLanguage(AppLanguage.fr, null) {}
            ) {
                Column(Modifier.fillMaxSize().padding(16.dp)) {
                    PhoneNavigation(active, true, { error("No requests offline") }) { active = it }
                }
            }
        }
        ui.onNodeWithText("Téléchargements").assertDoesNotExist()
        ui.onNodeWithText("File d’attente").assertDoesNotExist()
        val firstTab = ui.onNodeWithText("Accueil").getUnclippedBoundsInRoot()
        for (label in listOf("Accueil", "Bibliothèque", "Rechercher", "Découvrir", "Demandes")) {
            val tab = ui.onNodeWithText(label)
            val bounds = tab.assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue(bounds.left >= 16.dp && bounds.right <= 304.dp && bounds.bottom - bounds.top >= 48.dp)
            assertTrue(bounds.top == firstTab.top && bounds.right - bounds.left >= 48.dp)
            tab.performTouchInput { click() }
            if (label == "Découvrir" || label == "Demandes") {
                ui.onNodeWithText("Mode hors connexion").assertIsDisplayed()
                ui.onNodeWithText("Fermer").performClick()
                ui.onNodeWithText("Rechercher").assertIsSelected()
            } else tab.assertIsSelected()
        }
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneDockBalancesNarrowPanesWithoutShrinkingTargets() {
        var active by mutableStateOf(app.otohari.core.Destination.Home)
        ui.setContent {
            CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(1f, 2f)
            ) {
                Column(Modifier.fillMaxSize().padding(horizontal = 124.dp)) {
                    PhoneNavigation(active, false, {}) { active = it }
                }
            }
        }
        val tabs = listOf("Home", "Library", "Search", "Discover", "Requests")
        val frames = tabs.map { label ->
            ui.onNode(hasText(label) and isSelectable()).assertIsDisplayed().getUnclippedBoundsInRoot()
        }
        assertEquals(listOf(2, 2, 1), frames.groupBy { it.top }.values.map { it.size })
        frames.forEach {
            assertTrue(it.left >= 124.dp && it.right <= 266.dp)
            assertTrue(it.right - it.left >= 48.dp && it.bottom - it.top >= 48.dp)
        }
        ui.onNodeWithText("Discover").performClick().assertIsSelected()
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneFadeLimitIsRememberedWhenSwitchedOff() {
        lateinit var library: LibraryPlayer
        launchLibrary(false) { library = it }
        ui.onNodeWithContentDescription("Settings").performClick()
        ui.onNodeWithText("Audio").performClick()
        ui.onNodeWithText("Track fades", substring = true).performScrollTo().performClick()
        val toggle = ui.onNodeWithContentDescription("Smart fades")
        toggle.assertIsOff().performClick()
        ui.onNodeWithText("Fallback fades").assertExists()
        ui.onNodeWithText("8 s").performClick()
        ui.onNodeWithText("12 s").performClick()
        assertEquals(12000, library.preferences.smartFade.value)
        toggle.performClick()
        ui.onNodeWithText("Maximum smart fade").assertDoesNotExist()
        assertEquals(0, library.preferences.smartFade.value)
        toggle.performClick()
        assertEquals(12000, library.preferences.smartFade.value)
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneListenBrainzDiscoveryStillOffersLastFmScrobbling() {
        capturePhone = captureDirectory != null
        server.discoveryViaListenBrainzOnly = true
        launchLibrary(false)
        fun open() {
            ui.onNode(hasSetTextAction()).performTextReplacement("scrobble")
            ui.onNodeWithText("Listening preferences").performScrollTo().performClick()
            ui.waitUntilExactlyOneExists(hasText("Scrobble to Last.fm"), 5000)
            ui.onNodeWithText("Discovery listening source").assertDoesNotExist()
            ui.onNodeWithText("Refresh personal mix").assertExists()
        }
        ui.onNodeWithContentDescription("Settings").performClick()
        open()
        if (capturePhone) capture("account-listening-35")
        ui.onNodeWithText("Scrobble to Last.fm").assertIsOff().performClick()
        ui.onNodeWithText("Save to DN").performClick()
        ui.waitUntilExactlyOneExists(hasSetTextAction(), 5000)
        assertTrue(server.lastFmEnabled)
        open()
        ui.onNodeWithText("Scrobble to Last.fm").assertIsOn()
        ui.onNodeWithText("Scrobble to ListenBrainz").assertIsOn()
        ui.onNodeWithText("Cancel").performClick()
        assertEquals(0, server.personalRefreshes)
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneAccountSettingsKeepRefreshSeparateFromSaving() {
        capturePhone = captureDirectory != null
        server.profileName = "Fixture"
        server.flameSetting = "all"
        server.discoverySource = "listenbrainz"
        launchLibrary(false)
        ui.onNodeWithContentDescription("Settings").performClick()
        ui.onNodeWithContentDescription("Profile").performClick()
        ui.waitUntilExactlyOneExists(hasText("Fixture"), 5000)
        if (capturePhone) capture("account-profile")
        ui.onNodeWithText("Popular track flames").assertDoesNotExist()
        ui.onNodeWithText("Show server QR code").assertDoesNotExist()
        ui.onNodeWithText("One rating for every copy").assertDoesNotExist()
        ui.onNodeWithText("Back").performClick()
        val field = ui.onNode(hasSetTextAction())
        field.performTextReplacement("flames")
        ui.onNodeWithText("Popular track flames").performScrollTo().performClick()
        ui.waitUntilExactlyOneExists(hasText("All flames"), 5000)
        ui.onNodeWithText("All flames").performScrollTo().performClick()
        ui.onNodeWithText("Album standouts").performClick()
        ui.waitUntil(5000) { server.flameSetting == "standouts" }
        ui.waitUntilExactlyOneExists(hasText("Settings"), 5000)
        ui.onNodeWithText("Settings").performClick()
        field.performTextReplacement("discovery source")
        ui.onNodeWithText("Listening preferences").performScrollTo().performClick()
        ui.waitUntilExactlyOneExists(hasText("ListenBrainz"), 5000)
        if (capturePhone) capture("account-listening")
        ui.onNodeWithText("ListenBrainz").performScrollTo().performClick()
        ui.onNodeWithText("Last.fm").performClick()
        ui.onNodeWithText("Refresh personal mix").performScrollTo().performClick()
        ui.waitUntilExactlyOneExists(hasText("Refreshing your personal mix in the background."), 5000)
        assertEquals(1, server.personalRefreshes)
        assertEquals("listenbrainz", server.discoverySource)
        ui.onNodeWithText("Save to DN").performClick()
        ui.waitUntil(5000) { server.discoverySource == "lastfm" }
        ui.waitUntilExactlyOneExists(hasSetTextAction(), 5000)
        ui.onNodeWithText("Listening preferences").performScrollTo().performClick()
        ui.waitUntilExactlyOneExists(hasText("Last.fm"), 5000)
        ui.onNodeWithText("Last.fm").performScrollTo().performClick()
        ui.onNodeWithText("ListenBrainz").performClick()
        ui.onNodeWithText("Cancel").performClick()
        assertEquals("lastfm", server.discoverySource)
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phonePrivacyReadsLocalPolicyAndNeverSendsAccountDetails() = checkPrivacyDialog(false)

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phonePrivacyShowsHelpWhileLoadingTheAsset() = checkPrivacyDialog(true)

    private fun checkPrivacyDialog(delayRead: Boolean) {
        val reads = AtomicInteger()
        val allowRead = java.util.concurrent.CountDownLatch(if (delayRead) 1 else 0)
        playPolicy = {
            reads.incrementAndGet()
            check(allowRead.await(10, java.util.concurrent.TimeUnit.SECONDS))
            "# Test policy\n\nScope text.\n\n## Request account deletion\n\nContact the operator.\n\n## Other\n\nOther text."
        }
        launchLibrary(false)
        ui.onNodeWithContentDescription("Settings").performClick()
        val field = ui.onNode(hasSetTextAction())
        field.performTextReplacement("deletion")
        ui.onNodeWithText("Request account deletion").performScrollTo().performClick()
        // Exercise a delayed asset read. The online help stays available while
        // loading, but opening the local dialog must never launch a browser.
        val dialog = hasAnyAncestor(isDialog())
        try {
            ui.waitUntilExactlyOneExists(hasText("Open deletion instructions online") and dialog, 5000)
            ui.waitUntil(5000) { reads.get() == 1 }
            if (delayRead) ui.onNodeWithText("Contact the operator.").assertDoesNotExist()
            assertNull(org.robolectric.Shadows.shadowOf(ui.activity).nextStartedActivity)
        } finally {
            allowRead.countDown()
        }
        ui.waitUntilExactlyOneExists(hasText("Contact the operator.") and dialog, 5000)
        ui.onNodeWithText("Other text.").assertDoesNotExist()
        val host = org.robolectric.Shadows.shadowOf(ui.activity)
        assertNull(host.nextStartedActivity)
        ui.onNodeWithText("Open deletion instructions online").performScrollTo().performClick()
        val intent = host.nextStartedActivity
        assertEquals("https://github.com/phillip9933/OtoHari/blob/main/mobile/PRIVACY-PLAY.md#request-account-deletion", intent.dataString)
        assertNull(intent.extras)
        ui.onNode(hasText("Close") and dialog).performClick()
        ui.waitUntilDoesNotExist(hasText("Open deletion instructions online"), 5000)
        field.performTextReplacement("DN version")
        ui.onNodeWithText("About").performScrollTo().performClick()
        ui.waitUntilExactlyOneExists(hasText("3.5.0-test"), 5000)
        ui.onNodeWithText("Privacy policy").performScrollTo().performClick()
        ui.waitUntilExactlyOneExists(hasText("Read the privacy policy online"), 5000)
        ui.waitUntilExactlyOneExists(hasText("Other text.") and dialog, 5000)
        assertEquals(2, reads.get())
        ui.onNodeWithText("Scope text.").assertExists()
        ui.onNodeWithText("Read the privacy policy online").performScrollTo().performClick()
        assertEquals(intent.dataString!!.substringBefore('#'), host.nextStartedActivity.dataString)
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneSwapsTitleAndArtistThenUndoesBoth() {
        launchLibrary(false)
        ui.onNodeWithContentDescription("Settings").performClick()
        ui.onNodeWithText("Appearance").performClick()
        ui.onNodeWithText("Now Playing layout").performScrollTo().performClick()
        ui.onNodeWithText("Phone portrait").assertIsDisplayed()
        val title = ui.onNodeWithContentDescription("Track title")
        val artist = ui.onNodeWithContentDescription("Artist")
        val first = title.fetchSemanticsNode().boundsInRoot.center
        val second = artist.fetchSemanticsNode().boundsInRoot.center
        assertTrue(second.y > first.y)
        title.performTouchInput {
            down(center)
            advanceEventTime(800)
            moveTo(center + (second - first))
            up()
        }
        ui.onNodeWithText("Undo").assertExists()
        assertEquals(second, title.fetchSemanticsNode().boundsInRoot.center)
        assertEquals(first, artist.fetchSemanticsNode().boundsInRoot.center)
        ui.onNodeWithText("Undo").performClick()
        assertEquals(first, title.fetchSemanticsNode().boundsInRoot.center)
        assertEquals(second, artist.fetchSemanticsNode().boundsInRoot.center)
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneAccountDevicesSeparatesSignOutFromServices() {
        server.includeTV = true
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        ui.setContent {
            CompositionLocalProvider(LocalServerScanner provides ComponentActivity::class.java) {
                ListeningTheme(null, ArtworkSurface(), true) {
                    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp)) {
                        AccountAccess(account, false, { error("Sign out") }) { error("Unexpected back") }
                    }
                }
            }
        }
        ui.waitUntilExactlyOneExists(hasText("Scan TV QR code"), 5000)
        ui.onNodeWithText("This device").assertIsDisplayed()
        ui.onNodeWithText("Sign out device").assertIsDisplayed()
        capture("account-devices")
        ui.onNodeWithText("Sign out device").performClick()
        ui.onNodeWithText("Sign out this device?").assertIsDisplayed()
        ui.onNodeWithText("Cancel").performClick()
        ui.onNodeWithText("Services").performClick()
        ui.waitUntilExactlyOneExists(hasText("ListenBrainz"), 5000)
        ui.onNodeWithText("Sign out device").assertDoesNotExist()
        capture("account-services")
        ui.onNodeWithText("Devices").performClick()
        ui.waitUntilExactlyOneExists(hasText("Living room TV"), 5000)
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneQualityRechecksServerWithoutChangingProfiles() {
        capturePhone = captureDirectory != null
        lateinit var player: LibraryPlayer
        launchLibrary(false) { player = it }
        val initial = player.preferences.values.value
        ui.onNodeWithContentDescription("Settings").performClick()
        ui.onNode(hasSetTextAction()).performTextReplacement("transcode")
        ui.onNodeWithText("Streaming quality").performScrollTo().performClick()
        ui.waitUntilExactlyOneExists(hasText("Couldn’t check server conversion support."), 5000)
        ui.onNodeWithText("Connection", substring = true).assertExists()
        fun recheck(value: String, message: String) {
            server.conversion = """{"conversion":"$value"}"""
            ui.onNodeWithText("Check conversion again").performScrollTo().performClick()
            ui.waitUntilExactlyOneExists(hasText(message, substring = true), 5000)
        }
        recheck("unavailable", "FFmpeg")
        recheck("off", "Conversion is off")
        recheck("on", "DN can convert streams")
        ui.onNodeWithText("Check conversion again").assertDoesNotExist()
        assertEquals(initial, player.preferences.values.value)

        val buffer = ui.onNodeWithText("Buffer full songs on cellular")
        buffer.performScrollTo().assertIsOn()
        assertTrue(player.preferences.bufferOnCellular.value)
        capture("cellular-buffer")
        assertEquals(initial, player.preferences.values.value)
        buffer.performClick().assertIsOff()
        assertFalse(player.preferences.bufferOnCellular.value)

        val wifi = ui.onNodeWithContentDescription("Transcode Wi-Fi and Ethernet")
        wifi.performScrollTo().assertIsOff().performClick()
        ui.onNodeWithText("MP3").performScrollTo().performClick()
        ui.onNodeWithText("Opus").performClick()
        ui.onNodeWithText("192 kbps").performScrollTo().performClick()
        ui.onNodeWithText("128 kbps").performClick()
        val expected = initial.copy(wifi = app.otohari.core.StreamQuality(app.otohari.core.Codec.Opus, 128))
        capture("quality-transcode")
        wifi.assertIsOn().performClick()
        ui.onNodeWithText("Bitrate").assertDoesNotExist()
        wifi.assertIsOff().performClick().assertIsOn()
        assertEquals(expected, player.preferences.values.value)
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneServerCategoryExplainsRevokedRoleAndCanRecover() {
        server.serverAdmin = true
        launchLibrary(false)
        ui.onNodeWithContentDescription("Settings").performClick()
        ui.waitUntilExactlyOneExists(hasText("Server"), 5000)
        ui.onNodeWithText("Server").performScrollTo().performClick()
        ui.onNodeWithText("Server diagnostics").performScrollTo().performClick()
        ui.waitUntilExactlyOneExists(hasText("Metadata"), 5000)
        server.serverAdmin = false
        ui.onNodeWithText("Close").performClick()
        ui.waitUntilExactlyOneExists(hasText("Only server administrators", substring = true), 5000)
        ui.onNodeWithText("Server diagnostics").assertDoesNotExist()
        server.serverAdmin = true
        ui.onNodeWithText("Reload permissions").performScrollTo().performClick()
        ui.waitUntilExactlyOneExists(hasText("Server diagnostics"), 5000)
        ui.onNodeWithText("Reload permissions").assertDoesNotExist()
        assertEquals(0, server.scanWrites)
    }

    private fun openServerSettings() {
        server.serverAdmin = true
        server.libraryStats = """{"total_artists":3,"total_albums":21,"total_tracks":112,"total_size_bytes":10737418240,"favorite_artists":1,"favorite_albums":4,"favorite_tracks":9,"format_breakdown":{"FLAC":112}}"""
        capturePhone = captureDirectory != null
        launchLibrary(false)
        ui.onNodeWithContentDescription("Settings").performClick()
        ui.onNode(hasSetTextAction()).performTextReplacement("administration")
        ui.waitUntilExactlyOneExists(hasText("Server diagnostics"), 5000)
        capture("admin-settings")
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneAdminScansRequireConfirmationAndRefreshRole() {
        openServerSettings()
        ui.onNodeWithText("Server diagnostics").performScrollTo().performClick()
        ui.waitUntilExactlyOneExists(hasText("Metadata"), 5000)
        ui.onNodeWithText("2 of 4 tokens available", substring = true).assertExists()
        capture("admin-diagnostics")
        ui.onNodeWithText("Refresh statistics").performClick()
        ui.onNodeWithText("Close").performClick()
        ui.waitUntilExactlyOneExists(hasText("Library health and scans"), 5000)
        ui.onNodeWithText("Library health and scans").performScrollTo().performClick()
        ui.waitUntilExactlyOneExists(hasText("No scan running."), 5000)
        ui.onNodeWithText("Incremental · Completed").assertExists()
        capture("admin-scans")
        ui.onNodeWithText("Scan for changes").performClick()
        ui.onNodeWithText("Cancel").performClick()
        assertEquals(0, server.scanWrites)
        ui.onNodeWithText("Scan for changes").performClick()
        ui.onNodeWithText("Start scan").performClick()
        ui.waitUntilExactlyOneExists(hasText("Incremental · Indexing"), 5000)
        assertEquals(1, server.scanWrites)
        server.serverAdmin = false
        ui.onNodeWithText("Scan for changes").performClick()
        ui.onNodeWithText("Start scan").performClick()
        ui.waitUntilExactlyOneExists(hasText("Couldn’t load server information.", substring = true), 5000)
        assertEquals(1, server.scanWrites)
        ui.onNodeWithText("Close").performClick()
        ui.waitUntilExactlyOneExists(hasText("No matching settings."), 5000)
        ui.onNodeWithText("Server diagnostics").assertDoesNotExist()
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneAdminReleasePreferencesPreserveWebFieldsAndConfirmEdits() {
        openServerSettings()
        ui.onNodeWithText("Release types").performScrollTo().performClick()
        ui.waitUntilExactlyOneExists(hasText("Primary types"), 5000)
        capture("admin-releases")
        ui.onNodeWithText("Single").performClick()
        ui.onNodeWithText("Save").performClick()
        ui.onNodeWithText("Cancel").performClick()
        assertEquals(0, server.preferenceWrites)
        server.releaseTypes = server.releaseTypes.replace("27", "29")
        ui.onNodeWithText("Save").performClick()
        ui.onNodeWithText("Save to server").performClick()
        ui.waitUntilExactlyOneExists(hasText("Server preferences saved."), 5000)
        assertEquals(1, server.preferenceWrites)
        assertEquals(29, org.json.JSONObject(server.releaseTypes).getInt("other"))
        assertTrue(server.releaseTypes.contains("single"))
        ui.onNodeWithText("Close").performClick()
        ui.waitUntilExactlyOneExists(hasText("Edition preferences"), 5000)
        ui.onNodeWithText("Edition preferences").performScrollTo().performClick()
        ui.waitUntilExactlyOneExists(hasContentDescription("Move Official down"), 5000)
        capture("admin-editions")
        ui.onNodeWithContentDescription("Move Official down").performClick()
        ui.onNodeWithText("Save").performClick()
        ui.onNodeWithText("Save to server").performClick()
        ui.waitUntilExactlyOneExists(hasText("Server preferences saved."), 5000)
        assertEquals(2, server.preferenceWrites)
        assertEquals("promotion", org.json.JSONObject(server.editionDefaults).getJSONArray("status_order").getString(0))
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneAdminFindsServerToolUnderProxyPath() {
        openServerSettings()
        ui.onNode(hasSetTextAction()).performTextReplacement("browser")
        ui.onNodeWithText("Open in DN web app").performScrollTo().performClick()
        val search = ui.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
        capture("admin-web")
        search.performTextReplacement("unavailable-tool")
        ui.onNodeWithText("No matching tools.").assertExists()
        search.performTextReplacement("backups")
        ui.onNodeWithText("Backups").performScrollTo().performClick()
        val intent = org.robolectric.Shadows.shadowOf(ui.activity).nextStartedActivity
        assertEquals("https://music.example/dn/settings?tab=backups", intent.dataString)
        assertNull(intent.extras)
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneSearchFiltersActualSettingsAndClearsWithoutChangingPlayback() {
        launchLibrary(false)
        ui.onNodeWithContentDescription("Settings").performClick()
        val field = ui.onNode(hasSetTextAction())
        field.performTextReplacement("privacy")
        ui.onNodeWithText("Privacy policy").assertDoesNotExist()
        field.performTextReplacement("DN version")
        ui.onNodeWithText("No matching settings.").assertDoesNotExist()
        ui.onNodeWithText("About").performScrollTo().performClick()
        ui.waitUntilExactlyOneExists(hasText("3.5.0-test"), 5000)
        ui.onNodeWithText("https://music.example/dn").assertExists()
        ui.onNodeWithText("Earlier app data").assertDoesNotExist()
        ui.onNodeWithText("Close").performClick()
        field.performTextReplacement("lossless")
        ui.onNodeWithText("Library statistics").performScrollTo().performClick()
        ui.waitUntilExactlyOneExists(hasText("Retry"), 5000)
        server.libraryStats = """{"total_artists":123,"total_albums":385,"total_tracks":4982,"total_size_bytes":10737418240,"favorite_artists":9,"favorite_albums":81,"favorite_tracks":160,"format_breakdown":{"FLAC":3215,"MP3":1767},"lossless_tracks":3215,"your_plays":12}"""
        ui.onNodeWithText("Retry").performClick()
        ui.waitUntilExactlyOneExists(hasText("Playable tracks"), 5000)
        ui.onNodeWithText("10 GiB").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Your activity").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Lossless tracks").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("FLAC").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Close").performClick()
        field.performTextReplacement("browser")
        ui.onNodeWithText("Open in DN web app").performScrollTo().performClick()
        ui.onNodeWithText("Connect apps").performScrollTo().performClick()
        val intent = org.robolectric.Shadows.shadowOf(ui.activity).nextStartedActivity
        assertEquals("https://music.example/dn/profile#connect-apps", intent.dataString)
        assertNull(intent.extras)
        ui.onNodeWithText("Close").performClick()
        field.performTextReplacement("クロスフェード")
        ui.onNodeWithText("ReplayGain").assertDoesNotExist()
        ui.onNodeWithText("Track fades", substring = true).performScrollTo().performClick()
        ui.onNodeWithText("Smart fades").assertExists()
        ui.onNodeWithText("Manual fades").assertExists()
        ui.onNodeWithText("Maximum smart fade").assertDoesNotExist()
        ui.onNodeWithText("Settings").performScrollTo().performClick()
        field.performTextReplacement("song unrelated")
        ui.onNodeWithText("No matching settings.").assertExists()
        ui.onNodeWithText("Clear").performClick()
        ui.onNodeWithText("Playback bar").assertDoesNotExist()
        ui.onNodeWithText("Sleep timer").assertDoesNotExist()
        ui.onNodeWithText("Audio").assertExists()
        ui.onNodeWithText("Appearance").assertExists()
        field.performTextReplacement("autoplay")
        ui.onNodeWithText("Playback preferences").performScrollTo().performClick()
        ui.onNodeWithText("Playback speed").assertExists()
        ui.onNodeWithText("Autoplay when the queue ends").assertExists()
        ui.onNodeWithText("Playback cache").assertDoesNotExist()
        ui.onNodeWithText("Settings").performScrollTo().performClick()
        ui.onNodeWithText("Clear").performClick()
        ui.onNodeWithText("Back").performClick()
        ui.onNodeWithContentDescription("Settings").assertExists()
        assertTrue(server.events.isEmpty())
    }

    @Test
    fun phoneBackdropOnlySamplesBehindFloatingBlurOnSupportedAndroid() {
        val style = app.otohari.core.InterfaceAppearance(surface = app.otohari.core.PanelSurface.Blur, floating = true)
        assertTrue(style.blurBehindDock(true, 31))
        assertFalse(style.blurBehindDock(true, 30))
        assertFalse(style.blurBehindDock(false, 35))
        assertFalse(style.copy(blur = 0).blurBehindDock(true, 35))
        assertFalse(style.copy(surface = app.otohari.core.PanelSurface.Glass).blurBehindDock(true, 35))
        assertFalse(style.copy(surface = app.otohari.core.PanelSurface.Solid).blurBehindDock(true, 35))
    }

    @Test @Config(qualifiers = "w390dp-h640dp-port-mdpi")
    fun phoneDockedAppearanceIsCompactFlushAndOverlaysBlurAndGlass() {
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        homeFixture(account)
        server.favorites = """{"items":[{"id":"1","title":"Northbound","artist_name":"The Slow Hours",
            "album_id":"record01","album_title":"Signals","file_format":"wav","duration_seconds":12}]}"""
        val track = app.otohari.core.Track("1", "Morning", "The Slow Hours", "Signals", "record01", 120.0)
        lateinit var library: LibraryPlayer
        launchLibrary(false, account = account, rememberQueue = true) {
            library = it
            it.load(
                app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Morning", 1),
                app.otohari.core.QueueSnapshot(listOf(track), 0, 0, 0, null)
            )
        }
        ui.waitUntilExactlyOneExists(hasText("Signals"), 5000)
        val miniMatcher = SemanticsMatcher("Expand player") {
            it.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsActions.OnClick) { null }?.label == "Expand player"
        }
        fun navBounds() = ui.onNode(hasText("Home") and isSelectable()).getUnclippedBoundsInRoot()
        fun miniBounds() = ui.onNode(miniMatcher).getUnclippedBoundsInRoot()
        fun feedNode() = ui.onNode(
            SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange) and
                hasAnyDescendant(hasText("Starboard"))
        )

        val dockedNav = navBounds()
        val dockedMini = miniBounds()
        assertTrue(dockedNav.bottom - dockedNav.top >= 48.dp)
        assertTrue(dockedNav.top >= dockedMini.bottom && (dockedNav.top - dockedMini.bottom) <= 2.dp)
        assertTrue(feedNode().fetchSemanticsNode().boundsInRoot.bottom <= ui.onNode(miniMatcher).fetchSemanticsNode().boundsInRoot.bottom)

        ui.runOnIdle {
            library.preferences.setInterface(library.preferences.interfaceAppearance.value.copy(floating = true))
        }
        ui.waitForIdle()
        val floatingNav = navBounds()
        val floatingMini = miniBounds()
        assertTrue((floatingNav.bottom - floatingMini.top) > (dockedNav.bottom - dockedMini.top))

        for (surface in listOf(app.otohari.core.PanelSurface.Glass, app.otohari.core.PanelSurface.Blur)) {
            ui.runOnIdle {
                library.preferences.setInterface(
                    library.preferences.interfaceAppearance.value.copy(floating = false, surface = surface)
                )
            }
            ui.waitForIdle()
            val mini = ui.onNode(miniMatcher).fetchSemanticsNode().boundsInRoot
            val feed = feedNode()
            assertTrue(feed.fetchSemanticsNode().boundsInRoot.bottom > mini.bottom)
            feed.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy) { it(0f, 1000f) }
            ui.waitForIdle()
            val last = ui.onAllNodes(
                hasText("Signals") and hasAnyAncestor(
                    SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange)
                )
            ).onLast().fetchSemanticsNode().boundsInRoot
            assertTrue(last.bottom <= mini.top)
            feed.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy) { it(0f, -1000f) }
            ui.waitForIdle()
        }
    }

    @Test @Config(qualifiers = "w340dp-h640dp-port-mdpi")
    fun phoneSettingsKeepMiniPlayerEditsIndependentOfStyleDefaults() {
        lateinit var player: LibraryPlayer
        launchLibrary(false, rememberQueue = true) { player = it }
        ui.onNodeWithContentDescription("Settings").performClick()
        ui.onNodeWithText("Appearance").performClick()
        ui.waitUntilExactlyOneExists(hasText("Mini-player"), 5_000)
        ui.onNodeWithText("Mini-player").performScrollTo().performClick()
        ui.onNodeWithContentDescription("Show track progress").performScrollTo().assertIsOff().performClick()
        ui.onNodeWithText("None").performScrollTo().performClick()
        ui.onNode(hasText("Next track") and hasAnyAncestor(isPopup())).performClick()
        ui.runOnIdle {
            val mini = player.preferences.mini.value
            assertEquals(app.otohari.core.MiniButton.Next, mini.before)
            assertEquals(app.otohari.core.MiniButton.None, mini.after)
            ui.activity.onBackPressedDispatcher.onBackPressed()
        }
        ui.onNodeWithText("Button style and transitions").performScrollTo().performClick()
        ui.onNodeWithText("Solid Theme Color").assertIsSelected()
        ui.onNodeWithText("Glass").performClick().assertIsSelected()
        ui.onNodeWithText("Blur strength").assertDoesNotExist()
        ui.onNodeWithText("Blur").performClick().assertIsSelected()
        ui.onNodeWithText("Blur strength").assertExists()
        ui.onNodeWithText("Glass adds a glossy edge", substring = true).assertExists()
        ui.onNodeWithText("Swipes still work", substring = true).assertExists()
        ui.onNodeWithText("Quick").performScrollTo().performClick()
        ui.onNodeWithText("Gentle").performClick()
        ui.onNodeWithText("Gentle").assertExists()
        ui.runOnIdle {
            assertEquals(280, player.preferences.interfaceAppearance.value.motion.duration)
            assertEquals(app.otohari.core.PanelSurface.Blur, player.preferences.interfaceAppearance.value.surface)
        }
        ui.onNodeWithText("Restore style defaults").performScrollTo().performClick()
        ui.onNodeWithText("Solid Theme Color").assertIsSelected()
        ui.onNodeWithText("Blur strength").assertDoesNotExist()
        ui.onNodeWithText("Quick").assertExists()
        ui.runOnIdle {
            assertTrue(player.preferences.mini.value.progress)
            assertEquals(app.otohari.core.MiniButton.Next, player.preferences.mini.value.before)
            ui.activity.onBackPressedDispatcher.onBackPressed()
        }
        ui.onNodeWithText("Mini-player").performScrollTo().performClick()
        ui.onNodeWithText("Restore mini-player defaults").performScrollTo().performClick()
        ui.runOnIdle { assertEquals(app.otohari.core.MiniLayout(), player.preferences.mini.value) }
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneSettingsCanSwitchLanguageAndReturnToDeviceChoice() {
        launchLibrary(false)
        ui.onNodeWithContentDescription("Settings").performClick()
        val field = ui.onNode(hasSetTextAction())
        field.performTextReplacement("app lang")
        ui.onNodeWithText("App language").performScrollTo().performClick()
        ui.onNodeWithText("Device language").performScrollTo().performClick()
        ui.onNodeWithText("日本語").performScrollTo().performClick()
        ui.onAllNodesWithText("アプリの言語").assertCountEquals(2)
        ui.onNodeWithText("設定").performScrollTo().performClick()
        field.performTextReplacement("About")
        ui.onNodeWithText("このアプリについて").performScrollTo().performClick()
        ui.waitUntilExactlyOneExists(hasText("3.5.0-test"), 5000)
        ui.onNodeWithText("接続先サーバー").assertExists()
        ui.onNodeWithText("閉じる").performClick()
        field.performTextReplacement("の統計")
        ui.onNodeWithText("ライブラリの統計").performScrollTo().performClick()
        ui.waitUntilExactlyOneExists(hasText("再試行"), 5000)
        ui.onNodeWithText("閉じる").performClick()
        field.performTextReplacement("再生速度")
        ui.onNodeWithText("再生設定").performScrollTo().performClick()
        ui.onNodeWithText("再生速度").assertExists()
        ui.onNodeWithText("設定").performScrollTo().performClick()
        field.performTextReplacement("language")
        ui.onNodeWithText("アプリの言語").performScrollTo().performClick()
        ui.onNodeWithText("日本語").performScrollTo().performClick()
        ui.onNodeWithText("端末に合わせる").performScrollTo().performClick()
        ui.onAllNodesWithText("App language").assertCountEquals(2)
        ui.onNodeWithText("Device language").assertIsDisplayed()
        ui.onNodeWithText("Settings").performClick()
        ui.onNodeWithText("Back").performClick()
        ui.onNodeWithContentDescription("Settings").assertExists()
        assertTrue(server.events.isEmpty())
    }

    @Test fun remoteLayoutSettingsCancelAndSaveWithDirectionalKeys() {
        val account = runBlocking { server.client("otohari-tv").link("TV") {} }
        val order = runBlocking { account.homeKey() } + ".library.order"
        val prefs = ui.activity.getSharedPreferences("home", 0)
        prefs.edit().putString(order, "favorites").apply()
        launchLibrary(true)
        repeat(5) { press(Key.DirectionRight) }
        ui.onNodeWithText("Settings").assertIsFocused()
        press(Key.DirectionCenter)

        fun open(title: String) {
            ui.waitUntilExactlyOneExists(hasText("$title layout"), 5000)
            downTo("$title layout", 7)
            press(Key.DirectionCenter)
            ui.onNodeWithText(if (title == "Home") "Edit Home" else title).assertIsDisplayed()
            ui.onNodeWithText("Cancel").assertExists()
        }
        fun restoreDefaults() {
            downTo("Restore default layout", 4)
            press(Key.DirectionCenter)
        }
        for (title in listOf("Home", "Discover", "Library")) {
            open(title)
            if (title == "Library") restoreDefaults()
            ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
            ui.onNodeWithText("$title layout").assertExists()
            assertEquals("favorites", prefs.getString(order, null))
        }

        open("Library")
        restoreDefaults()
        press(Key.DirectionUp)
        if (ui.onAllNodes(hasText("Cancel") and isFocused()).fetchSemanticsNodes().isNotEmpty()) {
            press(Key.DirectionRight)
        }
        ui.onNode(hasText("Save layout") and isFocused()).assertIsDisplayed()
        press(Key.DirectionCenter)
        ui.onNodeWithText("Library layout").assertExists()
        assertEquals(app.otohari.core.LibraryLayout().order, prefs.getString(order, null))
        assertTrue(server.events.isEmpty())
    }

    @Test fun remoteSearchFindsAudioOutputBesideVolume() {
        launchLibrary(true)
        repeat(5) { press(Key.DirectionRight) }
        ui.onNodeWithText("Settings").assertIsFocused()
        press(Key.DirectionCenter)
        val field = ui.onNode(hasSetTextAction())
        field.performTextReplacement("Audio output")
        press(Key.DirectionDown)
        ui.onNode(hasText("Audio output") and !hasSetTextAction()).assertIsFocused().assertIsDisplayed()
        press(Key.DirectionDown)
        ui.onNodeWithText("Player volume", substring = true).assertIsFocused().assertIsDisplayed()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        field.assertIsFocused()
        assertTrue(server.events.isEmpty())
    }

    @Test fun remoteSettingsBackClearsQueryThenReturnsToHome() {
        launchLibrary(true)
        repeat(5) { press(Key.DirectionRight) }
        ui.onNodeWithText("Settings").assertIsFocused()
        press(Key.DirectionCenter)
        val field = ui.onNode(hasSetTextAction())
        field.performTextReplacement("Replay Gain")
        ui.onNodeWithText("ReplayGain").assertExists()
        ui.onNodeWithText("Output EQ").assertDoesNotExist()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        field.assertIsFocused()
        ui.onNodeWithText("Output EQ").assertExists()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("Settings").assertExists()
        assertTrue(server.events.isEmpty())
    }

    @Test fun remoteSearchHintsIgnoreDelayedResultsAndKeepChosenCategory() {
        launchLibrary(true)
        repeat(2) { press(Key.DirectionRight) }
        press(Key.DirectionCenter)
        val field = ui.onNode(hasSetTextAction())
        field.performTextReplacement("Old")
        ui.mainClock.advanceTimeBy(350)
        ui.waitForIdle()
        assertEquals(listOf("Old"), server.hints)
        field.performTextReplacement("Riv")
        ui.mainClock.advanceTimeBy(350)
        ui.waitForIdle()
        server.finishHint()
        ui.waitForIdle()
        assertEquals(listOf("Old", "Riv"), server.hints)
        ui.onNodeWithText("Old match").assertDoesNotExist()
        ui.onNodeWithText("River road").assertIsDisplayed()
        press(Key.DirectionDown)
        ui.onNodeWithText("River road").assertIsFocused()
        press(Key.DirectionCenter)
        ui.onNode(hasText("Search") and isFocused()).assertIsDisplayed()
        ui.onNode(hasSetTextAction() and hasText("River road")).assertExists()
        ui.onNodeWithText("Filter and sort").assertIsDisplayed()
        field.performTextReplacement("Other")
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNode(hasSetTextAction() and hasText("River road")).assertExists()
        ui.onNode(hasText("Search") and isFocused()).assertIsDisplayed()
        ui.onNodeWithText("Albums").performClick()
        ui.onNode(hasSetTextAction() and hasText("River road")).assertExists()
        assertTrue(server.searches.isEmpty())
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneSearchHistoryReopensPerListenerAndClearsLocally() {
        launchLibrary(false)
        fun searchPage() {
            ui.onNodeWithText("Library").performClick()
            ui.onNodeWithText("Search").performClick()
        }
        searchPage()
        val field = ui.onNode(hasSetTextAction())
        field.performTextReplacement("A + Band")
        field.performImeAction()
        ui.waitUntilAtLeastOneExists(hasText("Beyond your library"), 5000)
        ui.onNodeWithText("Beyond your library").assertIsDisplayed()
        ui.onNodeWithContentDescription("Clear search").performClick()
        ui.onNodeWithText("Recent searches").assertIsDisplayed()
        ui.runOnIdle { server.listener = "other"; generation++ }
        searchPage()
        ui.onNodeWithText("Recent searches").assertDoesNotExist()
        ui.runOnIdle { server.listener = "listener"; generation++ }
        searchPage()
        ui.onNodeWithText("A + Band").performTouchInput { click() }
        ui.waitUntilAtLeastOneExists(hasText("Beyond your library"), 5000)
        ui.onNodeWithText("Beyond your library").assertIsDisplayed()
        assertTrue(server.searches.all { it == "A + Band" } && server.searches.size >= 2)
        ui.onNodeWithContentDescription("Clear search").performClick()
        ui.onNodeWithText("Clear history").performClick()
        ui.runOnIdle { generation++ }
        searchPage()
        ui.onNodeWithText("Recent searches").assertDoesNotExist()
        assertTrue(server.events.isEmpty())
    }

    private fun offlinePhone(offline: Boolean = true, index: app.otohari.core.DownloadIndex? = null,
                             television: Boolean = false, guest: Boolean = false, played: Boolean = false,
                             prepare: (app.otohari.home.HomeModel, app.otohari.core.Track) -> Unit): LibraryPlayer {
        val session = runBlocking { server.client("otohari").link("Phone") {} }
        val original = runBlocking { session.discover() }.single().tracks.first()
        val song = if (guest) original.copy(artist = "Guest", artistId = "guest",
            albumArtistId = "band", albumArtistName = "Album band") else original
        val owner = app.otohari.home.HomeModel(ui.activity.getSharedPreferences("home", 0))
        runBlocking { owner.connect(session, rememberedPhone = true) }
        prepare(owner, song)
        val directory = File(ui.activity.noBackupFilesDir, "music-" + session.offlineScope + "/song-" + song.id)
        check(directory.mkdirs())
        if (index != null) app.otohari.core.OfflineLibrary(requireNotNull(directory.parentFile)).saveIndex(index)
        val audio = wave()
        File(directory, "audio").writeBytes(audio)
        File(directory, "track.json").writeText(JSONObject().put("bytes", audio.size)
            .put("song", Pins.encode(listOf(song.pin()))).toString())
        if (played) {
            val disk = app.otohari.core.OfflineLibrary(requireNotNull(directory.parentFile))
            check(disk.savePlayed(disk.scan().associateBy { it.track.id }, mapOf(song.id to 1000.0)) == 1)
        }
        val library = LibraryPlayer(ui.activity, session, rememberQueue = true, background = true)
        library.connectQueue(requireNotNull(owner.storageKey))
        library.setOfflineOnly(offline)
        ui.setContent {
            DisposableEffect(library) { onDispose { library.release() } }
            val screen = @Composable {
                val area = Modifier.fillMaxSize()
                Column(if (capturePhone || guest) area.listeningInsets(television) { false } else area) {
                    Library(session, library, television, true, {}, launches, false, {}, { error("Unexpected sign-out") })
                }
            }
            if (capturePhone || guest) ListeningTheme(library, ArtworkSurface(), true, television, screen)
            else MaterialTheme(content = screen)
        }
        awaitPlayback(library) { library.downloads!!.status.value.ready }
        assertEquals(offline, session.offlineOnly)
        return library
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneSettingsGridShowsTwoColumnsAndHeaderAvatarOpensProfile() {
        server.profileName = "Fixture User"
        server.flameSetting = "all"
        server.discoverySource = "listenbrainz"
        server.artistCapture = mapOf(
            "/dn/api/v3/me" to """{"id":"listener","display_name":"Fixture User","username":"private-login","email":"private@dn.test","avatar_url":null,"role":"user","library_mode":"own","adds_need_approval":false}"""
        )
        launchLibrary(false)
        ui.onNodeWithContentDescription("Settings").performClick()

        val audioBounds = ui.onNodeWithText("Audio").assertIsDisplayed().getUnclippedBoundsInRoot()
        val appearanceBounds = ui.onNodeWithText("Appearance").assertIsDisplayed().getUnclippedBoundsInRoot()
        val storageBounds = ui.onNodeWithText("Storage").assertIsDisplayed().getUnclippedBoundsInRoot()
        val accountBounds = ui.onNodeWithText("Account").assertIsDisplayed().getUnclippedBoundsInRoot()
        ui.onNodeWithText("App").performScrollTo().assertIsDisplayed()
        assertEquals(audioBounds.top, appearanceBounds.top)
        assertTrue(appearanceBounds.left > audioBounds.right)
        assertEquals(storageBounds.top, accountBounds.top)
        assertTrue(accountBounds.left > storageBounds.right)
        assertTrue(storageBounds.top > audioBounds.bottom)

        val avatar = ui.onNodeWithContentDescription("Profile").assertIsDisplayed()
        ui.waitUntilExactlyOneExists(hasText("FU"), 5000)
        val avatarBounds = avatar.getUnclippedBoundsInRoot()
        val searchBounds = ui.onNode(hasSetTextAction()).getUnclippedBoundsInRoot()
        assertTrue(avatarBounds.bottom <= searchBounds.top)
        assertTrue(avatarBounds.left > audioBounds.right)

        avatar.performClick()
        ui.waitUntilExactlyOneExists(hasText("Personal library"), 5000)
        ui.onNodeWithText("Account status").assertExists()
        ui.onNodeWithText("Popular track flames").assertDoesNotExist()
        ui.onNodeWithText("Show server QR code").assertDoesNotExist()
        ui.onNodeWithText("One rating for every copy").assertDoesNotExist()
        ui.onNodeWithText("Back").performClick()

        ui.onNodeWithText("Account").performScrollTo().performClick()
        ui.onNodeWithText("Profile").assertDoesNotExist()
        ui.onNodeWithText("Show server QR code").performScrollTo().performClick()
        ui.onNodeWithText("Server address").assertIsDisplayed()
        ui.onNodeWithContentDescription("Server address QR code").assertIsDisplayed()
        ui.onNodeWithText("Close").performClick()

        ui.onNodeWithText("Listening preferences").performScrollTo().performClick()
        ui.waitUntilExactlyOneExists(hasText("One rating for every copy"), 5000)
        ui.onNodeWithText("Cancel").performClick()
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneStorageCanSwitchOfflineModeBothWaysWithoutLeavingTheTab() {
        val library = offlinePhone(offline = false) { _, _ -> }
        ui.onNodeWithContentDescription("Settings").performClick()
        ui.onNodeWithText("Storage").performScrollTo().performClick()
        val toggle = ui.onNodeWithContentDescription("Offline mode")
        toggle.performScrollTo().assertIsOff().performClick()
        toggle.performScrollTo().assertIsOn().performClick()
        toggle.performScrollTo().assertIsOff()
        assertFalse(library.preferences.offlineOnly.value)
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phonePlayerKeepsPendingSyncBelowOfflineRatingControls() {
        lateinit var song: app.otohari.core.Track
        val library = offlinePhone { _, saved -> song = saved }
        ui.runOnIdle { library.play(listOf(song), 0) }
        awaitPlayback(library) { library.player.isPlaying }
        expandPlayer()
        ui.onNodeWithContentDescription("More actions").performClick()
        ui.onNodeWithContentDescription("Rate 3 stars").performClick()
        ui.waitUntilExactlyOneExists(hasText("Retry sync"), 5000)
        val stars = ui.onNodeWithContentDescription("Clear rating").assertIsDisplayed().getUnclippedBoundsInRoot()
        val retry = ui.onNodeWithText("Retry sync").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(stars.bottom <= retry.top)
    }

    @Test @Config(qualifiers = "ja-rJP-w390dp-h840dp-port-mdpi")
    fun phoneOfflineHomeInJapaneseKeepsListenerTitles() {
        offlinePhone(false) { owner, song ->
            owner.toggle(song.pin())
            server.disconnectProfile()
        }
        ui.waitUntilExactlyOneExists(hasText("オフラインの音楽のみ"), 5000)
        ui.waitUntilExactlyOneExists(hasText("ピン留め"), 5000)
        ui.waitUntilExactlyOneExists(hasText("Morning song"), 5000)
        ui.onNodeWithText("すべての音楽を表示").performClick()
        ui.waitUntilDoesNotExist(hasText("オフラインの音楽のみ"), 5000)
    }

    @Test @Config(qualifiers = "ja-rJP-w960dp-h540dp-land-mdpi")
    fun remoteOfflineAlbumBrowserInJapanese() {
        offlinePhone(television = true) { _, _ -> }
        ui.waitUntilExactlyOneExists(hasText("アルバム  ›"), 5000)
        ui.onNodeWithText("アルバム  ›").requestFocus()
        press(Key.DirectionCenter)
        ui.onNodeWithText("戻る").assertIsDisplayed()
        ui.onNodeWithText("アルバム").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneOfflineArtistScopeKeepsGuestAndAlbumCreditsSeparate() = offlineArtistScope(false)

    @Test @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun remoteOfflineArtistScopeKeepsGuestAndAlbumCreditsSeparate() = offlineArtistScope(true)

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneOfflineMixBuilderPlaysSavedUnpinnedMixAndExplainsMissingDownloads() = savedMixBuilder(true)

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneOfflineMixBuilderRespectsLibraryFilterWhileConnected() = savedMixBuilder(false)

    private fun savedMixBuilder(offline: Boolean) {
        capturePhone = captureDirectory != null
        val band = "11111111-1111-4111-8111-111111111111"
        server.discoverDocument = """{"sections":[{"key":"daily_mixes","content":{"shape":"mixes","mixes":[
            {"id":"daily-1","name":"Morning","tracks":[{"local_track_id":"1","title":"Morning song",
            "artist_name":"Band","artist_mbid":"$band","file_format":"wav","duration_seconds":12}]}]}}]}"""
        val library = offlinePhone(offline) { owner, _ ->
            fun save(title: String, id: String) = owner.saveMix(app.otohari.core.LibraryMix(title,
                app.otohari.core.MixMode.Artists, listOf(app.otohari.core.MixSeed(id, "Band", "Band", id))))
            save("Late night", "22222222-2222-4222-8222-222222222222")
            save("On the train", band)
        }
        fun tap(label: String) {
            ui.waitUntilExactlyOneExists(hasText(label), 5000)
            ui.onNodeWithText(label).performClick()
        }
        tap("Library")
        if (!offline) {
            tap("Library filters")
            tap("Show offline music")
        }
        tap("Mix Builder")
        ui.onNodeWithContentDescription("Find artists").assertDoesNotExist()
        tap("Late night")
        ui.onNodeWithText("No matches in downloaded music.").assertIsDisplayed()
        ui.onNodeWithText("View songs").assertDoesNotExist()
        tap("Back to mixes")
        tap("On the train")
        ui.onNodeWithText("Play mix").assertDoesNotExist()
        if (offline) capture("offline-mix")
        tap("Play downloaded (1)")
        awaitPlayback(library) { library.player.isPlaying }
        assertEquals(listOf("Morning song"), library.queue.map { it.title })
        if (offline) assertTrue(server.events.isEmpty())
        assertEquals(0, server.plans.get())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneOfflinePlaylistFindsLocalRulesWithoutPriorNetworkPreview() {
        val library = offlinePhone { owner, _ ->
            owner.saveSmart(app.otohari.core.DeviceList("Offline picks", app.otohari.core.SmartRules(limit = 1)))
        }
        for (label in listOf("Library", "Playlists", "Offline picks")) {
            ui.waitUntilExactlyOneExists(hasText(label), 5000)
            ui.onNodeWithText(label).performClick()
        }
        ui.waitUntilExactlyOneExists(hasText("Morning song"), 5000)
        assertFalse(library.player.playWhenReady)
        assertEquals(0, server.plans.get())
        assertTrue(server.events.isEmpty())
    }

    private fun offlineArtistScope(television: Boolean) {
        val library = offlinePhone(television = television, guest = true) { _, _ -> }
        fun activate(text: String) {
            ui.waitUntilExactlyOneExists(hasText(text), 5000)
            val item = ui.onNodeWithText(text)
            if (television) {
                item.requestFocus()
                press(Key.DirectionCenter)
            } else item.performClick()
        }
        if (television) {
            ui.waitUntilExactlyOneExists(hasText("Albums  ›"), 5000)
            ui.onNodeWithText("Albums  ›").requestFocus()
            repeat(4) {
                if (ui.onAllNodes(hasText("Artists  ›") and isFocused()).fetchSemanticsNodes().isEmpty()) {
                    press(Key.DirectionDown)
                }
            }
            ui.onNodeWithText("Artists  ›").assertIsFocused()
            press(Key.DirectionCenter)
        } else {
            activate("Library")
            activate("Artists")
        }
        ui.waitUntilExactlyOneExists(hasText("Album band"), 5000)
        ui.onNodeWithText("Guest").assertDoesNotExist()
        activate("Contributors")
        ui.waitUntilExactlyOneExists(hasText("Guest"), 5000)
        ui.onNodeWithText("Album band").assertDoesNotExist()
        activate("Guest")
        ui.waitUntilExactlyOneExists(hasText("Morning song"), 5000)
        activate("Back")
        activate("All")
        ui.waitUntilExactlyOneExists(hasText("Album band"), 5000)
        ui.onNodeWithText("Guest").assertIsDisplayed()
        capture(if (television) "remote-downloaded-artists" else "phone-downloaded-artists")
        assertFalse(library.player.playWhenReady)
        assertTrue(server.events.isEmpty())
        assertEquals(0, server.plans.get())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneOfflineAlbumFilterBrowsesBeforePlaying() = offlineAlbumFilter(false)

    @Test @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun remoteOfflineAlbumFilterBrowsesBeforePlaying() = offlineAlbumFilter(true)

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneOfflineAlbumPinPlaysByReleaseGroup() = offlineAlbumPin(false)

    @Test @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun remoteOfflineAlbumPinPlaysByReleaseGroup() = offlineAlbumPin(true)

    private fun offlineAlbumPin(television: Boolean) {
        server.discoverDocument = """{"sections":[{"key":"daily_mixes","content":{"shape":"mixes","mixes":[
            {"id":"daily-1","name":"Morning","tracks":[{"local_track_id":"1","title":"First light",
            "artist_name":"Band","album":{"musicbrainz_id":"414914c2-19cb-4909-930b-c271b6d672af","title":"Daybreak"},
            "file_format":"wav","duration_seconds":12}]}]}}]}"""
        val library = offlinePhone(television = television) { owner, song ->
            check(song.albumId.isEmpty() && song.seed?.album != null)
            owner.toggle(app.otohari.core.Pin(app.otohari.core.Kind.Album, "record", "Daybreak", seed = song.seed))
        }
        if (television) {
            // Offline TV opens Library. An album there browses its tracks,
            // whereas the Home pin starts playback directly.
            ui.waitUntilExactlyOneExists(hasText("Albums  ›"), 5000)
            ui.onNodeWithText("Home").requestFocus()
            press(Key.DirectionCenter)
        }
        ui.waitUntilExactlyOneExists(hasText("Daybreak"), 5000)
        if (television) {
            downTo("Daybreak", 8)
            press(Key.DirectionCenter)
        } else ui.onNodeWithText("Daybreak").performClick()
        assertEquals(listOf("First light"), library.queue.map { it.title })
        awaitPlayback(library) { library.player.isPlaying }
        assertTrue(server.events.isEmpty())
        assertEquals(0, server.plans.get())
    }

    private fun offlineAlbumFilter(television: Boolean) {
        server.discoverDocument = """{"sections":[{"key":"daily_mixes","content":{"shape":"mixes","mixes":[
            {"id":"daily-1","name":"Morning","tracks":[{"local_track_id":"1","title":"First light",
            "artist_name":"Band","album":{"local_id":"record","title":"Daybreak"},
            "file_format":"wav","duration_seconds":12}]}]}}]}"""
        val library = offlinePhone(television = television) { owner, _ ->
            val section = app.otohari.core.FilteredSection(name = "Saved records",
                kind = app.otohari.core.SectionKind.Albums, query = "break", home = app.otohari.core.SectionSlot())
            check(owner.saveFilters(listOf(section)))
        }
        fun activate(label: String) {
            ui.waitUntilExactlyOneExists(hasText(label), 5000)
            val entry = ui.onNodeWithText(label)
            if (television) {
                entry.requestFocus()
                press(Key.DirectionCenter)
            } else entry.performClick()
        }
        activate(if (television) "Saved records  ›" else "Saved records")
        activate("Daybreak")
        ui.onNodeWithText("First light").assertIsDisplayed()
        assertFalse(library.player.playWhenReady)
        activate("Back")
        ui.onNodeWithText("First light").assertDoesNotExist()
        activate("Daybreak")
        activate("First light")
        awaitPlayback(library) { library.player.isPlaying }
        assertEquals(listOf("First light"), library.queue.map { it.title })
        assertTrue(server.events.isEmpty())
        assertEquals(0, server.plans.get())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneLyricRefreshUpdatesOnlyTheSavedSheetAndRespectsOfflineMode() {
        val library = offlinePhone(false) { _, _ -> }
        val downloads = requireNotNull(library.downloads)
        val saved = downloads.status.value.songs.single()
        val audio = saved.file.readBytes()
        server.lyricSheet = """{"text":"New sheet"}"""
        runBlocking {
            assertEquals("New sheet", downloads.refreshLyrics(saved.track).single().text)
            assertEquals("New sheet", downloads.lyrics(saved.track)?.single()?.text)
            server.lyricStatus = 502
            assertTrue(runCatching { downloads.refreshLyrics(saved.track) }.isFailure)
            assertEquals("New sheet", downloads.lyrics(saved.track)?.single()?.text)
        }
        ui.runOnIdle { library.setOfflineOnly(true) }
        runBlocking {
            assertTrue(runCatching { downloads.refreshLyrics(saved.track) }.isFailure)
            assertEquals("New sheet", downloads.lyrics(saved.track)?.single()?.text)
        }
        assertEquals(2, server.lyricReads.size)
        ui.runOnIdle { library.setOfflineOnly(false) }
        server.lyricStatus = 404
        runBlocking {
            assertTrue(downloads.refreshLyrics(saved.track).isEmpty())
            assertNull(downloads.lyrics(saved.track))
        }
        assertTrue(audio.contentEquals(saved.file.readBytes()))
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneTrackDetailsShowSavedCopyWithoutStartingAudio() = offlineTrackFacts(false)

    @Test @Config(qualifiers = "ja-rJP-w360dp-h720dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneTrackDetailsShowSavedCopyInJapanese() = offlineTrackFacts(true)

    private fun offlineTrackFacts(japanese: Boolean) {
        capturePhone = captureDirectory != null
        val library = offlinePhone { _, _ -> }
        val song = library.downloads!!.status.value.songs.single().track
        ui.runOnIdle {
            library.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Saved", 1),
                app.otohari.core.QueueSnapshot(listOf(song), 0, 2400, 0, null))
        }
        ui.mainClock.advanceTimeBy(400)
        expandPlayer(if (japanese) "プレーヤーを拡大" else "Expand player")
        ui.onNodeWithContentDescription(if (japanese) "その他の操作" else "More actions").performTouchInput { click() }
        ui.onNodeWithText(if (japanese) "曲の詳細" else "Track details").performScrollTo().performTouchInput { click() }
        ui.onAllNodesWithText(if (japanese) "曲の詳細" else "Track details").onLast().assertIsDisplayed()
        ui.onNodeWithText(if (japanese) "オフライン · 端末上の情報を表示中" else "Offline · Showing details on this device").assertIsDisplayed()
        ui.onNodeWithText(if (japanese) "端末上のサイズ" else "Size on device").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText(if (japanese) "手動ダウンロード" else "Manual download").assertIsDisplayed()
        capture(if (japanese) "phone-track-facts-ja" else "phone-track-facts")
        ui.onNodeWithText(if (japanese) "楽曲情報" else "Music metadata").performScrollTo().assertIsDisplayed()
        ui.onAllNodesWithText(if (japanese) "閉じる" else "Close").onLast().performTouchInput { click() }
        ui.onNodeWithText(if (japanese) "楽曲情報" else "Music metadata").assertDoesNotExist()
        assertFalse(library.player.playWhenReady)
        assertEquals(2400L, library.player.currentPosition)
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun nowPlayingTitleOpensAlbumAndArtistOpensArtist() {
        val song = app.otohari.core.Track("1", "Northbound", "The Slow Hours", "Signals", "record01", 180.0, artistId = "artist01")
        lateinit var library: LibraryPlayer
        launchLibrary(false, rememberQueue = true) {
            library = it
            it.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Now", 1),
                app.otohari.core.QueueSnapshot(listOf(song), 0, 0, 0, null))
        }
        expandPlayer("Expand player")
        ui.onNodeWithText("Northbound").performTouchInput { click() }
        ui.waitUntilExactlyOneExists(hasText("Signals"), 5_000)
        expandPlayer("Expand player")
        ui.onNodeWithText("The Slow Hours").performTouchInput { click() }
        ui.waitUntilExactlyOneExists(hasText("In your library"), 5_000)
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneSavedBatchPlaysWhilePinnedDailyMixIsWaitingAndAfterFailure() = savedBatchWhileLoading(false)

    @Test @Config(qualifiers = "ja-rJP-w390dp-h840dp-port-mdpi")
    fun japanesePhoneSavedBatchPlaysWhilePinnedDailyMixIsWaitingAndAfterFailure() = savedBatchWhileLoading(true)

    private fun savedBatchWhileLoading(japanese: Boolean) {
        val library = offlinePhone(offline = false) { owner, song ->
            val pin = app.otohari.core.Pin(app.otohari.core.Kind.Mix, "daily-1", "Morning")
            owner.toggle(pin)
            owner.rememberBatch(pin, listOf(song, song.copy(id = "missing"), song))
        }
        ui.onNodeWithText("Morning").assertExists()
        server.holdDiscover = true
        ui.onNodeWithText("Morning").performTouchInput { click() }
        ui.onNodeWithText(if (japanese) "読み込み中…" else "Loading…").assertIsDisplayed()
        ui.onNodeWithText(if (japanese) "ダウンロード済みの曲を再生（2曲）" else "Play downloaded (2)").performScrollTo().performTouchInput { click() }
        awaitPlayback(library) { library.player.isPlaying }
        assertEquals(listOf("1", "1"), library.queue.map { it.id })
        ui.runOnIdle { library.player.pause(); server.failDiscoverRead() }
        ui.onNodeWithText(if (japanese) "読み込みに失敗しました · 再試行" else "Couldn’t load · Retry").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText(if (japanese) "ダウンロード済みの曲を再生（2曲）" else "Play downloaded (2)").performScrollTo().assertIsDisplayed()
        assertFalse(library.player.playWhenReady)
        server.mix = "Evening"
        ui.onNodeWithText(if (japanese) "読み込みに失敗しました · 再試行" else "Couldn’t load · Retry").performTouchInput { click() }
        ui.onNodeWithText("Evening song").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText(if (japanese) "ダウンロード済みの曲を再生（2曲）" else "Play downloaded (2)").assertDoesNotExist()
        assertEquals(listOf("Morning song", "Morning song"), library.queue.map { it.title })
        assertFalse(library.player.playWhenReady)
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneDownloadedPlaylistPlaysWhileWaitingAndAfterFailure() = savedPlaylist(false)

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneDownloadedSmartPlaylistPlaysWhileWaitingAndAfterFailure() = savedPlaylist(true)

    private fun savedPlaylist(smart: Boolean) {
        capturePhone = captureDirectory != null
        val kind = if (smart) app.otohari.core.Kind.Smart else app.otohari.core.Kind.Playlist
        val pin = app.otohari.core.Pin(kind, "list1", "Road trip")
        val source = requireNotNull(app.otohari.core.DownloadCollection.from(pin))
        val index = app.otohari.core.DownloadIndex(app.otohari.core.DownloadPolicy(listOf(source)),
            members = mapOf(source.key to listOf("1", "not-saved", "1")))
        val library = offlinePhone(false, index) { owner, _ -> owner.toggle(pin) }
        server.waitingListPath = if (smart) "/dn/api/v3/smart-playlists/list1/tracks" else "/dn/api/v3/playlists/list1"
        ui.onNodeWithText("Road trip").performTouchInput { click() }
        ui.onNodeWithText("Loading…").assertIsDisplayed()
        ui.onNodeWithText("Play downloaded (2)").performScrollTo().performTouchInput { click() }
        awaitPlayback(library) { library.player.isPlaying }
        assertEquals(listOf("1", "1"), library.queue.map { it.id })
        ui.runOnIdle { library.player.pause(); server.failPlaylistRead() }
        ui.waitUntilExactlyOneExists(hasText("Couldn’t load · Retry"), 5000)
        ui.onNodeWithText("Couldn’t load · Retry").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Play downloaded (2)").assertIsDisplayed()
        ui.onNodeWithText("Open downloads").assertIsDisplayed()
        val downloaded = ui.onAllNodes(hasText("Morning song") and hasText("Available offline") and hasClickAction())
        downloaded.assertCountEquals(2)
        downloaded[0].assertIsSelected()
        downloaded[1].assertIsNotSelected().performClick()
        awaitPlayback(library) { library.player.currentMediaItemIndex == 1 && library.player.isPlaying }
        downloaded[0].assertIsNotSelected()
        downloaded[1].assertIsSelected()
        ui.onNodeWithContentDescription("More for Morning song").assertDoesNotExist()
        ui.runOnIdle { library.player.pause() }
        if (capturePhone) capture(if (smart) "smart-playlist-downloaded" else "playlist-downloaded")
        if (!smart) {
            server.artistCapture = mapOf("/dn/api/v3/playlists/list1" to """{"id":"list1","name":"Road trip",
                "tracks":[{"id":"entry","source_type":"local","library_file_id":"other","track_name":"New from DN",
                "artist_name":"Band","album_id":"record01","album_name":"Signals","duration_seconds":12}]}""")
            ui.onNodeWithText("Couldn’t load · Retry").performTouchInput { click() }
            ui.waitUntilExactlyOneExists(hasText("New from DN"), 5000)
            ui.onNodeWithText("New from DN").performScrollTo().assertIsDisplayed()
            downloaded.assertCountEquals(0)
            ui.onNodeWithText("Play downloaded (2)").assertDoesNotExist()
            assertEquals(listOf("1", "1"), library.queue.map { it.id })
        }
        assertFalse(library.player.playWhenReady)
        assertEquals(0, server.plans.get())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneDownloadedMixPlaysByArtistWithoutAPlanAndCanBrowseWithoutRestart() {
        capturePhone = captureDirectory != null
        val band = "11111111-1111-4111-8111-111111111111"
        server.discoverDocument = """{"sections":[{"key":"daily_mixes","content":{"shape":"mixes","mixes":[
            {"id":"daily-1","name":"Morning","tracks":[{"local_track_id":"1","title":"Morning song",
            "artist_name":"Band","artist_mbid":"$band","file_format":"wav","duration_seconds":12}]}]}}]}"""
        val library = offlinePhone { owner, _ ->
            val mix = app.otohari.core.LibraryMix("On the train", app.otohari.core.MixMode.Artists,
                listOf(app.otohari.core.MixSeed(band, "Band", "Band", band)))
            owner.saveMix(mix)
            owner.toggle(mix.pin)
        }
        ui.onNode(hasText("Home") and isSelectable()).assertIsSelected()
        ui.waitUntil(5000) { ui.onAllNodesWithText("On the train").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("On the train").performTouchInput { click() }
        awaitPlayback(library) { library.player.isPlaying }
        assertEquals(listOf("Morning song"), library.queue.map { it.title })
        ui.onNodeWithText("View tracks").assertIsDisplayed()
        if (capturePhone) {
            ui.mainClock.advanceTimeBy(400)
            capture("home-mix-downloads")
        }
        ui.runOnIdle { library.toggle() }
        awaitPlayback(library) { !library.player.playWhenReady }
        ui.onNodeWithText("View tracks").performClick()
        ui.onNodeWithText("Shuffle").assertIsDisplayed()
        assertFalse(library.player.playWhenReady)
        assertTrue(server.events.isEmpty())
        assertEquals(0, server.plans.get())
    }

    @Test fun phoneOfflineCategoriesKeepEachFileInExactlyOneList() {
        val song = app.otohari.core.Track("one", "Morning", "Band", "Dawn", "record01", 123.0)
        val saved = app.otohari.core.SavedTrack(song, File("test-song"), 8)
        for ((item, expected) in listOf(
            saved to OfflineShelf.Saved,
            saved.copy(automatic = true) to OfflineShelf.Automatic,
            saved.copy(cached = true) to OfflineShelf.Cache,
            saved.copy(automatic = true, cached = true) to OfflineShelf.Automatic
        )) assertEquals(listOf(expected), OfflineShelf.entries.filter { it.includes(item) })
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneDisconnectedHomeKeepsTabsAndOffersRecoveryWithoutEnablingOfflineMode() {
        val library = offlinePhone(false) { owner, song ->
            owner.toggle(song.pin())
            server.disconnectProfile()
        }
        ui.waitUntilExactlyOneExists(hasText("Show all music"), 5000)
        ui.onNode(hasText("Home") and isSelectable()).assertIsSelected()
        ui.waitUntilExactlyOneExists(hasText("Morning song"), 5000)
        ui.onNodeWithText("Offline music only").assertIsDisplayed()
        ui.onNodeWithText("Show all music").performClick()
        ui.waitUntilDoesNotExist(hasText("Offline music only"), 5000)
        ui.onNode(hasText("Home") and isSelectable()).assertIsSelected()
        assertFalse(library.preferences.offlineOnly.value)
        assertFalse(library.player.playWhenReady)
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneDownloadToolsClearOnlyLocalOrderAfterConfirmationOffline() {
        val library = offlinePhone(played = true) { _, _ -> }
        val downloads = requireNotNull(library.downloads)
        val saved = downloads.status.value
        assertEquals(listOf(saved.songs.single().track.id), saved.played)
        ui.onNode(hasText("Library") and isSelectable()).performClick()
        ui.onNodeWithText("Offline music").performScrollTo().performClick()
        ui.onNodeWithContentDescription("Download tools").performClick()
        ui.onNodeWithText("Song details and play history").performScrollTo().performClick()
        ui.onNodeWithText("Refresh recent plays").assertDoesNotExist()
        ui.onNodeWithText("Refresh song details").assertDoesNotExist()
        ui.onNodeWithText("Clear saved play order").performScrollTo().performClick()
        ui.onNode(hasText("Cancel") and hasAnyAncestor(isDialog())).performClick()
        assertEquals(saved.played, downloads.status.value.played)
        ui.onNodeWithText("Clear saved play order").performClick()
        ui.onNode(hasText("Clear") and hasAnyAncestor(isDialog())).performClick()
        awaitPlayback(library) { downloads.status.value.played == null && !downloads.status.value.busy }
        assertEquals(saved.songs.map { it.track.id }, downloads.status.value.songs.map { it.track.id })
        ui.onNodeWithText("Morning song").assertExists()
        assertFalse(library.player.playWhenReady)
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneDiscoverTuneChoicesRequireExplicitConfirmation() {
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        server.artistCapture = mapOf(
            "/dn/api/v3/discover/tunings" to """{"items":[]}""",
            "/dn/api/v3/discover/taste" to """{"updating":false,"groups":[{"anchor_name":"Road songs","share":0.72,
              "group_no":1,"anchor_artist_mbid":"11111111-1111-4111-8111-111111111111","artists":[
              {"artist_mbid":"11111111-1111-4111-8111-111111111111","name":"Band"},
              {"artist_mbid":"22222222-2222-4222-8222-222222222222","name":"Signal"}]}]}""")
        val player = LibraryPlayer(ui.activity, account, rememberQueue = false)
        ui.setContent {
            DisposableEffect(player) { onDispose { player.release() } }
            ListeningTheme(player, ArtworkSurface(), true, false) {
                Column(Modifier.fillMaxSize()) { Taste(account, emptyList(), false, {}) {} }
            }
        }
        awaitPlayback(player) { ui.onAllNodesWithText("Tune group").fetchSemanticsNodes().isNotEmpty() }
        ui.onAllNodesWithText("Tune")[0].performScrollTo().performClick()
        ui.onNodeWithText("Tune artist").assertIsDisplayed()
        ui.onNodeWithText("Save").assertIsNotEnabled()
        ui.onNodeWithText("It was a phase").performClick()
        ui.onNodeWithText("Save").assertIsEnabled()
        ui.onNodeWithText("Cancel").performClick()
        ui.onNodeWithText("Tune group").performScrollTo().performClick()
        ui.onNodeWithText("Save").assertIsNotEnabled()
        ui.onNodeWithText("Less like this").performClick()
        ui.onNodeWithText("Save").assertIsEnabled()
        capture("tune-group")
        ui.onNodeWithText("Cancel").performClick()
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneDownloadRetryLeavesOtherPausedSongsAlone() {
        val song = app.otohari.core.Track("one", "Morning", "Band", "Album", "A")
        val paused = song.copy(id = "two", title = "Night")
        var state by mutableStateOf(app.otohari.playback.DownloadState(ready = true,
            unfinished = listOf(paused, song), retryable = listOf(song)))
        var saved = emptyList<app.otohari.core.Track>()
        var offline by mutableStateOf(false)
        ui.setContent {
            CompositionLocalProvider(LocalTelevision provides false) {
                Column {
                    UnfinishedActions(state, offline, { saved = it }, { error("Unexpected clear") })
                }
            }
        }
        ui.onNodeWithText("Morning · Band").assertExists()
        ui.onNodeWithText("Retry failed").performClick()
        ui.runOnIdle { assertEquals(listOf(song), saved) }
        ui.onNodeWithText("Resume all").performClick()
        ui.runOnIdle {
            assertEquals(listOf(paused, song), saved)
            state = state.copy(unfinished = listOf(song))
        }
        ui.onNodeWithText("Resume all").assertDoesNotExist()
        ui.runOnIdle { offline = true }
        ui.onNodeWithText("Retry failed").assertDoesNotExist()
        ui.onNodeWithText("Clear unfinished").performClick()
        ui.onNodeWithText("Cancel").performClick()
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneDownloadToolsSeparateMaintenanceFromSavedMusic() {
        capturePhone = true
        val library = offlinePhone(offline = false) { _, _ -> }
        ui.onNode(hasText("Library") and isSelectable()).performClick()
        ui.onNodeWithText("Offline music").performScrollTo().performClick()
        ui.onNodeWithText("Morning song").assertExists()
        ui.onNodeWithContentDescription("Download tools").performClick()
        ui.onNodeWithText("Search downloads").assertIsDisplayed()
        ui.onNodeWithText("Download settings").assertIsDisplayed()
        ui.onNodeWithText("Refresh song details").assertDoesNotExist()
        ui.onNodeWithText("Morning song").assertIsDisplayed()
        capture("download-tools")
        ui.onNodeWithText("Song details and play history").performClick()
        ui.onNodeWithText("Refresh favorites and ratings").assertExists()
        ui.onNodeWithText("Refresh song details").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Save recent plays").performScrollTo().assertIsDisplayed()
        capture("download-tools-expanded")
        ui.onNodeWithText("Song details and play history").performScrollTo().performClick()
        ui.onNodeWithText("Save recent plays").assertDoesNotExist()
        assertFalse(library.player.playWhenReady)
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneDownloadedStationPlaysSavedOrderWithoutStartingLiveRadio() {
        capturePhone = captureDirectory != null
        val library = offlinePhone { owner, song ->
            val pin = app.otohari.core.Pin(app.otohari.core.Kind.Radio, "genre:Jazz", "Midnight radio")
            owner.toggle(pin)
            owner.rememberBatch(pin, listOf(song, song.copy(id = "missing"), song))
        }
        fun tab(label: String) = ui.onNode(hasText(label) and isSelectable())
        tab("Home").assertIsSelected()
        ui.onNodeWithText("Offline mode").assertIsDisplayed()
        ui.onNodeWithText("Home · Downloaded only").assertDoesNotExist()
        ui.onNodeWithText("Edit Home").assertDoesNotExist()
        ui.onNodeWithContentDescription("Play queue").assertDoesNotExist()
        if (capturePhone) {
            ui.waitUntil(5000) { ui.onAllNodesWithText("Midnight radio").fetchSemanticsNodes().isNotEmpty() }
            capture("offline-home")
        }
        for (label in listOf("Discover", "Requests")) {
            tab(label).performClick()
            ui.onNodeWithText("Discover and Requests need", substring = true).assertIsDisplayed()
            ui.onNodeWithText("Close").performClick()
            tab("Home").assertIsSelected()
        }
        tab("Library").performClick()
        ui.onNodeWithContentDescription("Search downloads").assertIsDisplayed()
        ui.onNodeWithText("Play queue").assertIsDisplayed()
        ui.onNodeWithText("Shared play queue").assertDoesNotExist()
        ui.onNodeWithText("Jams").assertDoesNotExist()
        ui.onNodeWithText("Offline music").performScrollTo().performClick()
        ui.onNodeWithText("Saved downloads").assertIsSelected()
        ui.onNodeWithText("1 song saved by you").assertIsDisplayed()
        ui.onNodeWithText("Morning song").assertExists()
        ui.onNodeWithText("Automatic downloads").performClick()
        ui.onNodeWithText("0 songs saved from your collections").assertIsDisplayed()
        ui.onNodeWithText("Morning song").assertDoesNotExist()
        ui.onNodeWithText("Playback cache").performClick()
        ui.onNodeWithText("0 songs kept temporarily after playback").assertIsDisplayed()
        ui.onNodeWithText("Morning song").assertDoesNotExist()
        ui.onNodeWithText("Saved downloads").performClick()
        ui.onNode(hasSetTextAction()).performTextReplacement("absent")
        ui.waitUntilExactlyOneExists(hasText("No matching songs."), 5000)
        ui.onNodeWithContentDescription("Clear filter").performClick()
        ui.onNodeWithText("Morning song").assertExists()
        ui.onNodeWithContentDescription("Download tools").performClick()
        ui.onNodeWithText("Search downloads").assertExists()
        ui.onNodeWithText("Song details and play history").assertDoesNotExist()
        ui.onNodeWithText("Refresh song details").assertDoesNotExist()
        ui.onNodeWithText("Save recent plays").assertDoesNotExist()
        assertFalse(library.player.playWhenReady)
        tab("Home").performClick()
        tab("Home").assertIsSelected()
        ui.onNodeWithText("Offline mode").assertIsDisplayed()
        ui.waitUntil(5000) { ui.onAllNodesWithText("Midnight radio").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Midnight radio").performTouchInput { click() }
        awaitPlayback(library) { library.player.isPlaying }
        assertEquals(listOf("Morning song", "Morning song"), library.queue.map { it.title })
        assertEquals(0, server.plans.get())
        ui.onNodeWithText("View tracks").performClick()
        ui.onNodeWithText("Downloaded songs only.", substring = true).assertIsDisplayed()
        val occurrences = ui.onAllNodes(hasText("Morning song") and hasClickAction() and
            SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.Selected))
        occurrences.assertCountEquals(2)
        occurrences[0].assertIsSelected()
        occurrences[1].assertIsNotSelected().performClick()
        awaitPlayback(library) { library.player.currentMediaItemIndex == 1 && library.player.isPlaying }
        occurrences[0].assertIsNotSelected()
        occurrences[1].assertIsSelected()
        if (capturePhone) capture("downloaded-repeat")
        ui.onNodeWithText("Play").performClick()
        awaitPlayback(library) { library.player.currentMediaItemIndex == 0 }
        occurrences[0].assertIsSelected()
        occurrences[1].assertIsNotSelected()
        awaitPlayback(library) { library.player.isPlaying }
        assertEquals(listOf("Morning song", "Morning song"), library.queue.map { it.title })
        assertTrue(server.events.isEmpty())
    }

    @Test fun accountQueueFromWorkerLoadsPausedOnPlayerThread() {
        val account = runBlocking { server.client().link("TV") {} }
        server.sharedQueue = """{"tracks":[{"id":"2","title":"Elsewhere","artist_name":"Band","album_id":"record","album_title":"Record"}],
            "current_index":0,"position_ms":3200,"changed_at":7,"changed_by":"Web"}"""
        val before = runBlocking { requireNotNull(account.accountQueue()) }
        ui.setContent { }
        val library = ui.runOnIdle { LibraryPlayer(ui.activity, account, rememberQueue = false) }
        val loaded = CoroutineScope(Dispatchers.IO).async { library.resumeAccountQueue(before) }
        try {
            awaitPlayback(library) { loaded.isCompleted }
            runBlocking { loaded.await() }
            ui.runOnIdle {
                assertEquals("Elsewhere", library.current?.title)
                assertEquals(3200L, library.player.currentPosition)
                assertFalse(library.player.playWhenReady)
            }
            assertTrue(server.events.isEmpty())
            assertEquals(0, server.queueWrites.get())
        } finally {
            loaded.cancel()
            ui.runOnIdle { library.release() }
        }
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneLibrarySavedQueuesReviewsMissingTracksBeforeLoadingOffline() = savedQueueOffline(false)

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneLibrarySavedQueuesOfflineMissingEndResumesLastCopy() = savedQueueOffline(true)

    @Test @Config(qualifiers = "ja-rJP-w390dp-h840dp-port-mdpi")
    fun phoneJapaneseSavedQueueReviewKeepsTheOriginalWhenTracksAreMissing() {
        lateinit var downloaded: app.otohari.core.Track
        val library = offlinePhone { _, song -> downloaded = song }
        ui.onNode(hasText("ライブラリ") and isSelectable()).performClick()
        val queues = requireNotNull(library.savedQueues.value)
        val songs = listOf(downloaded, downloaded.copy(id = "missing"), downloaded.copy(id = "absent"))
        val row = queues.save("Train", app.otohari.core.QueueSnapshot(songs, 0, 4000, 0, null))
        ui.onNodeWithText("保存済みキュー").performTouchInput { click() }
        ui.waitUntilExactlyOneExists(hasText("Train"), 5000)
        ui.onNodeWithText("3曲").assertIsDisplayed()
        ui.onNodeWithText("一時停止で読み込む").performTouchInput { click() }
        ui.waitUntilExactlyOneExists(hasText("0:04 から再開 · Morning song"), 5000)
        ui.onNodeWithText("再生できない2曲をスキップします。保存したキューは変更されません。").assertIsDisplayed()
        ui.onNodeWithText("戻る").performClick()
        ui.runOnIdle { assertNull(library.current) }
        assertEquals(songs.map { it.id }, queues.load(row.id).tracks.map { it.id })
        assertTrue(server.events.isEmpty())
    }

    @Test fun remoteOfflineQueueKeepsOnlyDownloadsAndRestoresTheFullQueue() = offlineQueueUndo(true)

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneOfflineQueueKeepsOnlyDownloadsAndRestoresTheFullQueue() = offlineQueueUndo(false)

    @Test @Config(qualifiers = "ja-rJP-w390dp-h840dp-port-mdpi")
    fun phoneJapaneseOfflineQueueKeepsOnlyDownloadsAndRestoresTheFullQueue() =
        offlineQueueUndo(tv = false, japanese = true)

    private fun offlineQueueUndo(tv: Boolean, japanese: Boolean = false) {
        fun label(en: String, ja: String) = if (japanese) ja else en
        lateinit var downloaded: app.otohari.core.Track
        val library = offlinePhone(television = tv) { _, song -> downloaded = song }
        val missing = downloaded.copy(id = "missing", title = "Cloud song")
        val songs = listOf(downloaded, missing, downloaded)
        val name = app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Train", songs.size)
        ui.runOnIdle { library.load(name, app.otohari.core.QueueSnapshot(songs, 1, 4300, 0, null)) }
        if (tv) {
            ui.onNode(hasText("Queue") and hasClickAction()).requestFocus()
            press(Key.DirectionCenter)
        } else {
            ui.onNode(hasText(label("Library", "ライブラリ")) and isSelectable()).performClick()
            ui.onNodeWithText(label("Play queue", "再生キュー")).performTouchInput { click() }
        }
        fun options() {
            ui.waitUntilExactlyOneExists(hasText(label("Options", "オプション")) and hasClickAction(), 5000)
            val open = ui.onNode(hasText(label("Options", "オプション")) and hasClickAction())
            if (tv) { open.requestFocus(); press(Key.DirectionCenter) } else open.performClick()
        }
        fun choose(label: String) {
            ui.waitUntilExactlyOneExists(hasText(label) and hasClickAction(), 5000)
            val action = ui.onNode(hasText(label) and hasClickAction())
            if (tv) {
                val dialog = ui.onNode(isDialog())
                when (label) {
                    "Keep downloaded tracks", "Restore previous queue" -> {
                        ui.onNodeWithText("Find in queue").assertIsFocused()
                        dialog.performKeyInput { pressKey(Key.DirectionDown) }
                    }
                    "Keep downloads" -> {
                        ui.onNodeWithText("Cancel").assertIsFocused()
                        dialog.performKeyInput { pressKey(Key.DirectionRight) }
                    }
                }
                action.assertIsFocused()
                dialog.performKeyInput { pressKey(Key.DirectionCenter) }
            } else action.performClick()
        }
        fun checkOriginal() {
            ui.runOnIdle {
                assertEquals(songs.map { it.id }, library.queue.map { it.id })
                assertEquals(1, library.player.currentMediaItemIndex)
                assertEquals(4300L, library.player.currentPosition)
                assertEquals(name, library.queueName.value)
                assertFalse(library.player.playWhenReady)
            }
        }
        options()
        choose(label("Keep downloaded tracks", "ダウンロード済みの曲を残す"))
        ui.onNodeWithText(label("Keep 2 of 3 tracks?", "3曲のうち2曲を残しますか？")).assertIsDisplayed()
        ui.onNodeWithText(label("Queue will pause on Morning song · 0:00", "「Morning song」で一時停止します · 0:00")).assertIsDisplayed()
        choose(label("Cancel", "キャンセル"))
        checkOriginal()
        options()
        choose(label("Keep downloaded tracks", "ダウンロード済みの曲を残す"))
        choose(label("Keep downloads", "ダウンロード済みのみ残す"))
        ui.runOnIdle {
            assertEquals(listOf(downloaded.id, downloaded.id), library.queue.map { it.id })
            assertEquals(1, library.player.currentMediaItemIndex)
            assertEquals(0L, library.player.currentPosition)
            assertFalse(library.player.playWhenReady)
        }
        options()
        choose(label("Restore previous queue", "前のキューを復元"))
        checkOriginal()

        // A later selection must win even if the old review is still on screen.
        options()
        choose(label("Keep downloaded tracks", "ダウンロード済みの曲を残す"))
        ui.onNodeWithText(label("Keep 2 of 3 tracks?", "3曲のうち2曲を残しますか？")).assertIsDisplayed()
        val replacement = app.otohari.core.QueueName(java.util.UUID.randomUUID(), "New selection", 1)
        ui.runOnIdle {
            library.load(replacement, app.otohari.core.QueueSnapshot(listOf(downloaded), 0, 1700, 0, null))
        }
        choose(label("Keep downloads", "ダウンロード済みのみ残す"))
        ui.onNodeWithText(label("Queue or downloads changed", "キューまたはダウンロード内容が変わりました")).assertIsDisplayed()
        choose(label("Close", "閉じる"))
        ui.runOnIdle {
            assertEquals(1700L, library.player.currentPosition)
            assertEquals(replacement, library.queueName.value)
            assertEquals(listOf(downloaded.id), library.queue.map { it.id })
            assertFalse(library.player.playWhenReady)
        }
        assertTrue(server.events.isEmpty())
    }

    private fun savedQueueOffline(missingEnd: Boolean) {
        lateinit var downloaded: app.otohari.core.Track
        val library = offlinePhone { _, song -> downloaded = song }
        if (missingEnd) {
            val saved = library.downloads!!.status.value.songs.single()
            File(saved.file.parentFile, "cover").writeBytes(sampleCover(1))
        }
        ui.onNode(hasText("Library") and isSelectable()).performClick()
        val queues = requireNotNull(library.savedQueues.value)
        val missing = downloaded.copy(id = "missing")
        val songs = if (missingEnd) listOf(downloaded, downloaded, missing) else listOf(downloaded, missing, downloaded)
        val row = queues.save("Train", app.otohari.core.QueueSnapshot(songs, 2, 4000, 0, null))
        ui.onNodeWithText("Saved queues").performTouchInput { click() }
        ui.waitUntil(5000) { ui.onAllNodesWithText("Train").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Offline mode · Downloaded songs only").assertIsDisplayed()
        ui.onNodeWithText("Load paused").performTouchInput { click() }
        ui.waitUntil(5000) { ui.onAllNodesWithText("Skipping 1 unavailable track.", substring = true).fetchSemanticsNodes().isNotEmpty() }
        ui.runOnIdle { assertNull(library.current) }
        ui.onNodeWithText("Back").performClick()
        ui.runOnIdle { assertNull(library.current) }
        ui.onNodeWithText("Review").performClick()
        val resume = if (missingEnd) "0:00" else "0:04"
        ui.waitUntil(5000) { ui.onAllNodesWithText("Resume at $resume · Morning song").fetchSemanticsNodes().isNotEmpty() }
        if (missingEnd) ui.waitUntil(5000) {
            ui.onAllNodesWithTag("queue-cover", useUnmergedTree = true).fetchSemanticsNodes().size == 2
        }
        ui.onNodeWithText("Load paused").performClick()
        awaitPlayback(library) { library.current != null }
        ui.runOnIdle {
            assertEquals(listOf(downloaded.id, downloaded.id), library.queue.map { it.id })
            assertEquals(1, library.player.currentMediaItemIndex)
            assertEquals(if (missingEnd) 0L else 4000L, library.player.currentPosition)
            assertFalse(library.player.playWhenReady)
        }
        assertEquals(3, queues.load(row.id).tracks.size)
        assertEquals(4000L, queues.load(row.id).offsetMs)
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneRecentSearchFindsAndPlaysDownloadsWithoutContactingDN() {
        lateinit var songId: String
        val library = offlinePhone { owner, song ->
            songId = song.id
            owner.rememberSearch("Morning", app.otohari.core.Destination.Tracks)
        }
        ui.onNode(hasText("Search") and isSelectable()).performClick()
        ui.onNode(hasText("Search") and isSelectable()).assertIsSelected()
        ui.onNodeWithText("Morning").performTouchInput { click() }
        ui.mainClock.advanceTimeBy(250)
        ui.waitUntil(5000) { ui.onAllNodesWithText("Morning song").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Morning song").performTouchInput { click() }
        awaitPlayback(library) { library.player.isPlaying }
        assertEquals(songId, library.current?.id)
        assertTrue(library.preferences.offlineOnly.value)
        assertTrue(server.hints.isEmpty())
        assertTrue(server.searches.isEmpty())
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneCatalogReturnKeepsApprovedSongLinkAndTransport() = catalogSongReturn(false)

    @Test fun remoteCatalogReturnKeepsApprovedSongLinkAndFocus() = catalogSongReturn(true)

    private fun catalogSongReturn(tv: Boolean) {
        lateinit var player: LibraryPlayer
        val link = "https://music.apple.com/jp/song/407"
        launchLibrary(tv) {
            player = it
            serveAudio(it, wave(seconds = 60), java.util.concurrent.CopyOnWriteArrayList(),
                extraStreams = setOf("/dn/api/v3/stream/local/track01"))
        }
        if (tv) {
            press(Key.DirectionRight)
            press(Key.DirectionRight)
            press(Key.DirectionCenter)
            ui.onNode(hasSetTextAction()).performTextReplacement(link)
            ui.onNode(hasSetTextAction()).performImeAction()
        } else ui.runOnIdle { launches.restore(null, shared = link) }
        ui.onNodeWithText("Look up song?").assertIsDisplayed()
        assertTrue(server.searches.isEmpty())
        ui.onNodeWithText("Look up").performClick()
        ui.onNodeWithText("Missing").assertIsDisplayed()
        if (tv) {
            downTo("Play", 2)
            press(Key.DirectionCenter)
        } else ui.onNodeWithText("Play").performClick()
        awaitPlayback(player) { player.player.isPlaying && "start:track01" in server.events }
        val queue = player.queueID
        fun back() {
            ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
            ui.mainClock.advanceTimeBy(500)
        }
        if (tv) ui.onNodeWithText("Back to music").assertIsDisplayed()
        else ui.onNodeWithContentDescription("Back to music").assertIsDisplayed()
        back()
        ui.onNodeWithText("Song matches").assertIsDisplayed()
        ui.onNodeWithText("Missing").assertIsDisplayed()
        if (tv) {
            ui.onNodeWithText("Play").assertIsFocused()
            back()
            ui.onNode(hasText("Search") and isFocused()).assertIsDisplayed()
        } else {
            ui.onNode(hasText("Here") and !hasAnyAncestor(hasScrollAction())).assertIsDisplayed().performClick()
            ui.onNodeWithContentDescription("Back to music").assertIsDisplayed().performClick()
            ui.mainClock.advanceTimeBy(500)
            ui.onNodeWithText("Missing").assertIsDisplayed()
            ui.onNode(hasText("Library") and isSelectable()).performClick()
            ui.onNode(hasText("Library") and isSelectable()).assertIsSelected()
        }
        ui.onNodeWithText("Song matches").assertDoesNotExist()
        assertEquals(listOf(link), server.searches)
        assertEquals(queue, player.queueID)
        assertEquals(listOf("track01"), player.queue.map { it.id })
        assertEquals(1, server.events.count { it == "start:track01" })
    }

    @Test fun remoteSongLookupNeedsConsentAndDoesNotAutoplay() {
        launchLibrary(television = true)
        press(Key.DirectionRight)
        press(Key.DirectionRight)
        ui.onNodeWithText("Search").assertIsFocused()
        press(Key.DirectionCenter)
        val input = ui.onNode(hasSetTextAction())
        input.performTextReplacement("Private caption https://music.apple.com/JP/album/a/201?i=407&share=secret#test")
        input.performImeAction()
        ui.onNodeWithText("Look up song?").assertIsDisplayed()
        fun dialogKey(key: Key) {
            ui.onNode(isDialog()).performKeyInput { pressKey(key) }
            ui.waitForIdle()
        }
        ui.onNodeWithText("Cancel").assertIsFocused()
        dialogKey(Key.DirectionCenter)
        ui.mainClock.advanceTimeBy(350)
        assertTrue(server.searches.isEmpty())
        assertTrue(server.hints.isEmpty())
        input.performImeAction()
        ui.onNodeWithText("Cancel").assertIsFocused()
        dialogKey(Key.DirectionRight)
        ui.onNodeWithText("Look up").assertIsFocused()
        dialogKey(Key.DirectionCenter)
        ui.onNodeWithText("Here").assertIsDisplayed()
        ui.onNodeWithText("Back").assertIsFocused()
        downTo("Play", 2)
        assertTrue(server.previews.isEmpty())
        downTo("Preview", 4)
        press(Key.DirectionCenter)
        ui.onNodeWithText("Close").assertIsFocused()
        ui.onNodeWithText("No sample available for this selection.").assertExists()
        dismissDialogWithBack()
        ui.onNodeWithContentDescription("Preview Missing").assertIsFocused()
        assertEquals(listOf("Band/Missing"), server.previews)
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNode(hasText("Search") and isFocused()).assertIsDisplayed()
        assertEquals(listOf("https://music.apple.com/jp/song/407"), server.searches)
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w411dp-h839dp-port-mdpi")
    fun phoneShareIsConsumedOnceAndRejectsHistoryAndNonText() {
        launchLibrary(television = false)
        val intent = android.content.Intent(android.content.Intent.ACTION_SEND)
            .putExtra(android.content.Intent.EXTRA_TEXT, "Private caption https://music.apple.com/JP/album/a/201?i=407&share=secret#test")
        ui.runOnIdle {
            assertFalse(launches.receive(ui.activity, intent.setType("image/jpeg")))
            intent.type = "text/plain"
            intent.flags = android.content.Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY
            assertFalse(launches.receive(ui.activity, intent))
            intent.flags = 0
            assertTrue(launches.receive(ui.activity, intent))
            assertEquals("https://music.apple.com/jp/song/407", launches.sharedSong)
            val restored = PlaylistLaunch()
            restored.restore(null, shared = launches.sharedSong)
            assertEquals(launches.sharedSong, restored.sharedSong)
            restored.restore(null, shared = "https://untrusted.invalid/?secret=test")
            assertEquals("", restored.sharedSong)
        }
        ui.onNodeWithText("Look up song?").assertIsDisplayed()
        assertTrue(server.searches.isEmpty())
        ui.onNodeWithText("Look up").performClick()
        ui.onNodeWithText("Missing").assertIsDisplayed()
        ui.onNodeWithText("Request song").performScrollTo().performClick()
        ui.onNodeWithText("Cancel").performClick()
        ui.onNodeWithText("Back").performClick()
        ui.runOnIdle { generation++ }
        ui.onNodeWithText("Look up song?").assertDoesNotExist()
        assertEquals(listOf("https://music.apple.com/jp/song/407"), server.searches)
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w360dp-h640dp-port-mdpi")
    fun incompleteAddressStaysEditableForEveryPhoneMethod() {
        val address = "https://music.example/dn"
        ui.setContent {
            MaterialTheme {
                PairDevice("Fixture", false, "otohari", { error("Unexpected browser") },
                    clientFor = { base, id -> require(base == address); server.client(id) }) { error("Unexpected login") }
            }
        }
        val input = ui.onNode(hasSetTextAction())
        input.performTextReplacement("http://music.example/dn")
        ui.onNodeWithText("Continue").performScrollTo().performClick()
        input.assertIsFocused().assertTextContains("http://music.example/dn")
        ui.onNodeWithText("Enter your DN HTTPS address.").assertExists()
        input.performTextReplacement(address)
        for (option in listOf("Check code sign-in", "Use a password", "Use a device token", "Proxy authentication",
                "Stay signed in on this device")) ui.onNodeWithText(option).assertDoesNotExist()
        ui.onNodeWithText("Continue").performClick()
        ui.onNodeWithText("Sign in with a code").assertExists()
        assertEquals(0, server.exchanges.get())
        ui.onNodeWithText("Other sign-in methods").performClick()
        ui.onNodeWithText("Use a password").assertDoesNotExist()
        ui.onNodeWithText("Use a device token").performScrollTo().performClick()
        ui.onNodeWithText("Device token").assertExists()
        ui.onNodeWithText("Back").performClick()
        ui.onNodeWithText("Change server").performScrollTo().performClick()
        input.assertTextContains(address)
        assertEquals(0, server.exchanges.get())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneLoginOffersOnlyTheCurrentServersOptions() {
        server.signInProviders = """{"device_authorization":false,"oidc":true,"plex":true,"jellyfin":true,"local":false}"""
        ui.setContent {
            CompositionLocalProvider(LocalServerScanner provides ComponentActivity::class.java) {
                ListeningTheme(null, ArtworkSurface(), true) {
                    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp)) {
                        PairDevice("Fixture", false, "otohari", { error("Unexpected browser") },
                            clientFor = { base, id -> require(base.startsWith("https://music.example/")); server.client(id) }
                        ) { error("Unexpected login") }
                    }
                }
            }
        }
        ui.onNodeWithText("Connect your server").assertIsDisplayed()
        ui.onNodeWithText("Scan server QR code").assertIsDisplayed()
        capture("signin")
        val input = ui.onNode(hasSetTextAction())
        input.performTextReplacement("https://music.example/dn")
        ui.onNodeWithText("Continue").performClick()
        ui.onNodeWithText("Continue in browser").assertIsDisplayed()
        ui.onNodeWithText("Continue with Plex").assertDoesNotExist()
        ui.onNodeWithText("Other sign-in methods").performClick()
        ui.onNodeWithText("Continue with Plex").assertExists()
        ui.onNodeWithText("Sign in with a code").assertDoesNotExist()
        ui.onNodeWithText("Sign in with Jellyfin").performClick()
        ui.onNodeWithText("Jellyfin").assertExists()
        ui.onNodeWithText("DroppedNeedle").assertDoesNotExist()
        ui.onNodeWithText("Back").performClick()
        ui.onNodeWithText("Change server").performScrollTo().performClick()
        server.signInProviders = """{"device_authorization":false,"oidc":false,"local":true}"""
        input.performTextReplacement("https://music.example/other")
        ui.onNodeWithText("Continue").performClick()
        ui.onNodeWithText("Use a password").assertExists()
        ui.onNodeWithText("Other sign-in methods").performClick()
        for (label in listOf("Continue in browser", "Sign in with Jellyfin", "Continue with Plex"))
            ui.onNodeWithText(label).assertDoesNotExist()
        assertEquals(0, server.exchanges.get())
    }

    @Test fun checkCodeSignInWithRemote() = checkSignIn(true)

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun checkCodeSignInWithTouch() = checkSignIn(false)

    private fun checkSignIn(tv: Boolean) {
        val address = "https://music.example/dn"
        server.phoneOnly = true
        ui.setContent {
            MaterialTheme {
                PairDevice("Fixture", tv, if (tv) "otohari-tv" else "otohari", { error("Unexpected browser") },
                    clientFor = { base, id -> require(base == address); server.client(id) }) { error("Unexpected login") }
            }
        }
        val input = ui.onNode(hasSetTextAction())
        input.performTextReplacement(address)
        if (tv) {
            input.performImeAction()
            downTo("Advanced settings", 2)
            press(Key.DirectionCenter)
            downTo("Check code sign-in", 3)
            press(Key.DirectionCenter)
        } else {
            ui.onNodeWithText("Advanced settings").performClick()
            ui.onNodeWithText("Check code sign-in").performScrollTo().performClick()
        }
        ui.onNodeWithText("Phone (otohari) · Available").assertIsDisplayed()
        ui.onNodeWithText("TV (otohari-tv) · Off").assertIsDisplayed()
        ui.onNodeWithText(if (tv) "check that otohari-tv" else "select Continue", substring = true).assertIsDisplayed()
        server.phoneOnly = false
        if (tv) {
            ui.onNodeWithText("Back").assertIsFocused()
            press(Key.DirectionRight)
            press(Key.DirectionCenter)
        } else ui.onNodeWithText("Check again").performClick()
        ui.onNodeWithText("TV (otohari-tv) · Available").assertIsDisplayed()
        if (tv) {
            press(Key.DirectionCenter)
            ui.onNodeWithText("Continue").assertIsFocused()
        } else ui.onNodeWithText("Back").performClick()
        input.assertTextContains(address)
        assertEquals(0, server.exchanges.get())
    }

    @Test fun pairWithRemoteCancelAndRetry() {
        val address = "https://music.example/dn"
        val first = CompletableDeferred<Unit>()
        server.approval = first
        server.legacy = true
        var linked by mutableStateOf<DroppedNeedle.Session?>(null)
        ui.setContent {
            MaterialTheme {
                if (linked == null) PairDevice("TV", true, "otohari-tv", { error("Browser opened on TV") },
                    clientFor = { base, id ->
                        require(base == address && id == "otohari-tv")
                        server.client()
                    }) { account ->
                        linked = account
                    }
            }
        }
        val input = ui.onNode(hasSetTextAction())
        input.assertIsFocused().performTextReplacement(address)
        input.performImeAction()
        ui.onNodeWithText("Continue").assertIsFocused()
        press(Key.DirectionCenter)
        ui.onNodeWithText("Code unavailable. In DN, check Sign in with a code for otohari-tv (Device session) and the HTTPS public address under Security.").assertIsDisplayed()
        ui.onNodeWithContentDescription("Pair this TV").assertDoesNotExist()
        ui.onNodeWithText("Continue").assertIsFocused()
        server.legacy = false
        press(Key.DirectionCenter)
        ui.onNodeWithContentDescription("Pair this TV").assertIsDisplayed()
        ui.onNodeWithText("ABC-234").assertIsDisplayed()
        ui.onNodeWithText("$address/connect/device").assertIsDisplayed()
        ui.onNodeWithText("Cancel").assertIsFocused()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("ABC-234").assertDoesNotExist()
        ui.onNodeWithText("Continue").assertIsFocused()
        first.complete(Unit)
        ui.waitForIdle()
        assertNull(linked)
        assertEquals(0, server.exchanges.get())
        val second = CompletableDeferred<Unit>()
        server.approval = second
        press(Key.DirectionCenter)
        ui.onNodeWithText("ABC-234").assertIsDisplayed()
        second.complete(Unit)
        ui.waitForIdle()
        assertNotNull(linked)
        assertEquals(1, server.exchanges.get())
    }

    @Test fun pairWithRemoteAfterDismissingKeyboard() = rememberDevice(television = true)

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun pairWithPhoneWithoutTemporarySessionChoice() = rememberDevice(television = false)

    private fun rememberDevice(television: Boolean) {
        val address = "https://music.example/dn"
        val id = if (television) "otohari-tv" else "otohari"
        var paired: DroppedNeedle.Session? = null
        ui.setContent {
            MaterialTheme {
                PairDevice("Fixture", television, id, { error("Unexpected browser") },
                    clientFor = { base, client ->
                        require(base == address && client == id)
                        server.client(client)
                    }) { paired = it }
            }
        }
        val input = ui.onNode(hasSetTextAction())
        input.performTextReplacement(address)
        if (television) {
            input.performImeAction()
            ui.onNodeWithText("Continue").assertIsFocused()
            ui.onNodeWithText("Stay signed in", substring = true).assertDoesNotExist()
            press(Key.DirectionCenter)
        } else {
            ui.onNodeWithText("Continue").performTouchInput { click() }
            ui.onNodeWithText("Stay signed in on this device").assertDoesNotExist()
            ui.onNodeWithText("Sign in with a code").performTouchInput { click() }
        }
        ui.waitForIdle()
        assertNotNull(paired)
        assertEquals(1, server.exchanges.get())
    }

    @Test fun retryingServerSignOutKeepsNewAddressAndRemoteFocus() {
        val pending = mutableStateOf(listOf("https://old.example/music/profile#sessions"))
        val other = "https://new.example/dn"
        ui.setContent {
            MaterialTheme {
                PairDevice("TV", true, "otohari-tv", { error("Unexpected browser") },
                    pendingPages = pending.value, retrySignOut = { pending.value = emptyList() }) {
                    error("Unexpected login")
                }
            }
        }
        val input = ui.onNode(hasSetTextAction())
        input.assertIsFocused().performTextReplacement(other)
        input.performImeAction()
        ui.onNodeWithText("Continue").assertIsFocused()
        downTo("Retry server sign-out", 3)
        ui.onNodeWithText("https://old.example/music").assertIsDisplayed()
        press(Key.DirectionCenter)
        ui.onNodeWithText("Retry server sign-out").assertDoesNotExist()
        input.assertTextContains(other).assertIsFocused()
    }

    @Test fun approvalBarcodeRoundTripsOnlyThePublicLink() {
        var code = ""
        runBlocking { server.client().link("TV") { code = it.qr } }
        val image = checkNotNull(linkQR(code))
        val pixels = IntArray(image.width * image.height)
        image.readPixels(pixels)
        assertEquals("https://music.example/dn/connect/device#code=ABC-234",
            LayoutBarcode.decode(image.width, image.height, pixels))
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneMatchedTracksKeepSelectionAndPreserveRepeatedRows() {
        capturePhone = captureDirectory != null
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        val library = LibraryPlayer(ui.activity, account, rememberQueue = false)
        val songs = listOf("First signal","Second chance","Night lights").mapIndexed { i,t ->
            app.otohari.core.Track((i+1).toString(), t, "Band", "Morning", "album", 12.0)
        }
        val draft = app.otohari.core.TrackSelection(songs + songs.first()).all()
        var added = emptyList<app.otohari.core.Track>()
        var closed = false
        ui.setContent {
            DisposableEffect(library) { onDispose { library.release() } }
            ListeningTheme(library, ArtworkSurface(), true, false) {
                androidx.compose.material3.Surface {
                    Column(Modifier.fillMaxSize()) {
                        TrackPicker(draft, library, false, { added = it }, close = { closed = true })
                    }
                }
            }
        }
        ui.onNodeWithText("Actions").assertDoesNotExist()
        ui.onNodeWithText("4 selected").assertIsDisplayed()
        ui.onNodeWithText("Clear").performClick()
        ui.onNodeWithText("Play").assertIsNotEnabled()
        ui.onNodeWithContentDescription("More selection actions").assertIsNotEnabled()
        ui.onNodeWithText("Select loaded").performClick()
        ui.onNodeWithText("Second chance").performClick()
        ui.onNodeWithText("3 selected").assertIsDisplayed()
        ui.onNodeWithContentDescription("Play next").assertIsDisplayed()
        ui.onNodeWithContentDescription("Shuffle").assertIsDisplayed()
        capture("matched-tracks")
        ui.onNodeWithContentDescription("More selection actions").performClick()
        ui.onNodeWithText("Add to Up Next").assertIsDisplayed()
        ui.onNodeWithText("Add to queue").assertIsDisplayed()
        ui.onNodeWithText("Add to playlist").performClick()
        ui.waitForIdle()
        assertEquals(listOf(songs.first(), songs.last(), songs.first()), added)
        assertFalse(closed)
        ui.onNodeWithText("Night lights").assertIsDisplayed()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        assertTrue(closed)
    }

    private fun catalogPages(television: Boolean): LibraryPlayer {
        val account = runBlocking { server.client().link(if (television) "TV" else "Phone") {} }
        val library = LibraryPlayer(ui.activity, account, rememberQueue = false)
        serveAudio(library, wave(), java.util.concurrent.CopyOnWriteArrayList())
        ui.setContent {
            DisposableEffect(library) { onDispose { library.release() } }
            MaterialTheme {
                Column(Modifier.fillMaxSize()) {
                    val scope = androidx.compose.runtime.rememberCoroutineScope()
                    val visit = remember { CatalogVisit(null, scope) }
                    CatalogSearch(account, library, "River", null, television, { error("Signed out") },
                        { error("Opened a collection") }, { songs, index -> library.play(songs, index) },
                        { error("Added a recording") }, ArtistSelectionActions(HomeLayout.restore()) { error("Added songs") }, visit) { error("Unexpected exit") }
                }
            }
        }
        ui.onNodeWithText("New song").assertIsDisplayed()
        return library
    }

    private fun awaitSecondPage() {
        try {
            ui.waitUntil(5000) { ui.onAllNodesWithText("Second page").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("Second page").assertIsDisplayed()
        } catch (e: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError("Offsets ${server.catalogOffsets} " + ui.onRoot().printToString(), e)
        }
    }

    @Test fun catalogPagesRemoteOpensTracksAndKeepsResultsDuringFailure() {
        catalogPages(true)
        downTo("Top", 2)
        repeat(3) { press(Key.DirectionRight) }
        ui.onNode(hasText("Tracks") and isFocused()).assertExists()
        press(Key.DirectionCenter)
        ui.onNodeWithText("River road").assertIsDisplayed()
        ui.onNodeWithText("Some results are unavailable", substring = true).assertIsDisplayed()
        downTo("Next", 2)
        press(Key.DirectionCenter)
        ui.onNodeWithText("Retry").assertIsDisplayed()
        ui.onNodeWithText("River road").assertIsDisplayed()
        ui.onNodeWithText("Next").assertIsFocused()
        press(Key.DirectionCenter)
        awaitSecondPage()
        ui.onNodeWithText("Page 2").assertIsDisplayed()
        ui.onNodeWithText("Previous").assertIsFocused()
        press(Key.DirectionCenter)
        ui.onNodeWithText("Next").assertIsFocused()
        assertEquals(listOf("0", "24", "24", "0"), server.catalogOffsets)
        assertTrue(server.events.isEmpty() && server.previews.isEmpty())
    }

    @Test
    @Config(qualifiers = "w390dp-h844dp-port-mdpi")
    fun catalogPagesPhoneRetriesThenPlaysOnlyLocalResults() {
        val library = catalogPages(false)
        ui.onAllNodes(hasText("Tracks") and hasClickAction()).onFirst().performScrollTo().performClick()
        ui.onNodeWithText("Next").performClick()
        ui.onNodeWithText("River road").assertIsDisplayed()
        ui.onNodeWithContentDescription("Retry").assertHasClickAction().performClick()
        awaitSecondPage()
        ui.onNodeWithText("Previous").performClick()
        ui.onNodeWithText("River road").assertIsDisplayed()
        ui.onNodeWithText("Next").performClick()
        awaitSecondPage()
        assertEquals(listOf("0", "24", "24", "0", "24"), server.catalogOffsets)
        ui.onNodeWithText("Play").performClick()
        awaitPlayback(library) { library.player.isPlaying && "start:2" in server.events }
        assertEquals(listOf("2"), library.queue.map { it.id })
        assertTrue(server.previews.isEmpty())
    }

    @Test fun artworkCatalogRequiresAnExplicitActionAndPreservesPausedPlaybackAndBackFocus() {
        server.offerSample = true
        val account = runBlocking { server.client().link("TV") {} }
        val home = app.otohari.home.HomeModel(ui.activity.getSharedPreferences("artwork-catalog", 0))
        val song = runBlocking { home.connect(account); account.discover() }.single().tracks.first()
        val library = LibraryPlayer(ui.activity, account, rememberQueue = false)
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        serveAudio(library, wave(), requests)
        library.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Original", 1),
            app.otohari.core.QueueSnapshot(listOf(song), 0, 2000, 0, null))
        val state = mutableStateOf(app.otohari.core.QuickHistory().beginSearch())
        ui.setContent {
            DisposableEffect(library) { onDispose { library.release() } }
            MaterialTheme {
                QuickBrowser(account, library, song, home, state, { error("Sign-out") }) { error("Unexpected exit") }
            }
        }
        fun back() {
            ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
            ui.waitForIdle()
        }
        val input = ui.onNode(hasSetTextAction())
        input.assertIsFocused().performTextReplacement("River")
        downTo("Search beyond library", 7)
        assertTrue(server.searches.isEmpty())
        press(Key.DirectionCenter)
        ui.onNodeWithText("Tracks").assertIsFocused()
        press(Key.DirectionCenter)
        ui.onNode(hasText("New song") and hasText("Preview")).assertIsFocused()
        ui.onNodeWithText("+ Queue").assertDoesNotExist()
        assertTrue(server.previews.isEmpty())
        press(Key.DirectionCenter)
        awaitPlayback(library) { server.sampleRequests.get() == 1 }
        server.finishSample(wave())
        awaitPlayback(library) { library.preview.status.value?.playing == true }
        dismissDialogWithBack()
        ui.onNode(hasText("New song") and hasText("Preview")).assertIsFocused()
        back()
        ui.onNodeWithText("Tracks").assertIsFocused()
        downTo("All tracks", 2)
        press(Key.DirectionCenter)
        ui.onNodeWithText("River road").assertIsFocused()
        downTo("Next page", 2)
        press(Key.DirectionCenter)
        ui.onNodeWithText("Retry").assertIsFocused()
        press(Key.DirectionCenter)
        ui.onNodeWithText("Second page").assertIsFocused()
        downTo("Preview track", 2)
        ui.onNode(hasText("Preview track") and hasText("Preview")).assertIsFocused()
        downTo("Previous page", 2)
        press(Key.DirectionCenter)
        ui.onNodeWithText("River road").assertIsFocused()
        assertEquals(listOf("0", "24", "24", "0"), server.catalogOffsets)
        back()
        ui.onNodeWithText("All tracks").assertIsFocused()
        back()
        ui.onNodeWithText("Search beyond library").assertIsFocused()
        input.performClick().performTextReplacement("https://example.invalid/song")
        ui.onNodeWithText("Look up song").assertDoesNotExist()
        ui.onNodeWithText("Search beyond library").assertDoesNotExist()
        input.performTextReplacement("https://music.apple.com/JP/album/a/201?i=407&share=secret")
        input.performImeAction()
        assertEquals(listOf("River"), server.searches)
        downTo("Look up song", 2)
        press(Key.DirectionCenter)
        ui.onNodeWithText("Here").assertIsFocused()
        assertEquals(listOf("River", "https://music.apple.com/jp/song/407"), server.searches)
        back()
        ui.onNodeWithText("Look up song").assertIsFocused()
        assertEquals(listOf("River/New song"), server.previews)
        assertTrue(home.searches.rows.isEmpty())
        assertFalse(library.player.playWhenReady)
        assertEquals(2000L, library.player.currentPosition)
        assertEquals(listOf(song), library.queue)
        assertTrue(server.events.isEmpty() && requests.isEmpty())
    }

    @Test fun artworkSearchRepeatsTheLibraryQueryAndClearsHistoryWithoutChangingPlayback() {
        val account = runBlocking { server.client().link("TV") {} }
        val home = app.otohari.home.HomeModel(ui.activity.getSharedPreferences("artwork-search", 0))
        val song = runBlocking { home.connect(account); account.discover() }.single().tracks.first()
        val library = LibraryPlayer(ui.activity, account, rememberQueue = false)
        library.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Original", 1),
            app.otohari.core.QueueSnapshot(listOf(song), 0, 2000, 0, null))
        val state = mutableStateOf(app.otohari.core.QuickHistory().beginSearch())
        ui.setContent {
            DisposableEffect(library) { onDispose { library.release() } }
            MaterialTheme {
                QuickBrowser(account, library, song, home, state, { error("Sign-out") }) { error("Unexpected exit") }
            }
        }
        val input = ui.onNode(hasSetTextAction())
        input.assertIsFocused().performTextReplacement("River")
        downTo("Artists, albums and tracks", 2)
        assertTrue(home.searches.rows.isEmpty())
        assertTrue(server.searches.isEmpty())
        press(Key.DirectionCenter)
        ui.onNodeWithText("River road").assertIsFocused()
        assertEquals("River", home.searches.rows.single().term)
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("Artists, albums and tracks").assertIsFocused()
        press(Key.DirectionUp)
        input.assertIsFocused().performImeAction()
        ui.onNodeWithText("River road").assertIsFocused()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("Artists, albums and tracks").assertIsFocused()
        press(Key.DirectionUp)
        input.assertIsFocused().performTextClearance()
        downTo("All · River", 2)
        press(Key.DirectionCenter)
        ui.onNodeWithText("River road").assertIsFocused()
        assertEquals(listOf("River", "River", "River"), server.searches)
        assertEquals(1, home.searches.rows.size)
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("All · River").assertIsFocused()
        press(Key.DirectionDown)
        ui.onNodeWithText("Clear history").assertIsFocused()
        press(Key.DirectionCenter)
        input.assertIsFocused()
        assertTrue(home.searches.rows.isEmpty())
        assertTrue(server.events.isEmpty())
        assertEquals(listOf(song.id), library.queue.map { it.id })
        assertEquals(2000L, library.player.currentPosition)
    }

    @Test
    fun quickPinnedMixGetsTodaysTitleAndReturnsToTheCurrentPinsWithoutReplacingPlayback() {
        val account = runBlocking { server.client().link("TV") {} }
        val home = app.otohari.home.HomeModel(ui.activity.getSharedPreferences("quick-pins", 0))
        val song = runBlocking { home.connect(account); account.discover() }.single().tracks.first()
        val pin = app.otohari.core.Pin(app.otohari.core.Kind.Mix, "daily-1", "Morning")
        home.toggle(pin)
        home.rememberBatch(pin, listOf(song))
        val rows = runBlocking { QuickMusic.Pins.load(account, home.layout, includeSamples = true) }
        val state = mutableStateOf(app.otohari.core.QuickHistory().open(QuickMusic.Pins, rows))
        val library = LibraryPlayer(ui.activity, account, rememberQueue = false)
        library.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Original", 1),
            app.otohari.core.QueueSnapshot(listOf(song), 0, 2000, 0, null))
        server.mix = "Evening"
        ui.setContent {
            DisposableEffect(library) { onDispose { library.release() } }
            MaterialTheme {
                QuickBrowser(account, library, song, home, state, { error("Sign-out") }) { error("Unexpected exit") }
            }
        }
        ui.onNodeWithText("Morning").assertIsFocused()
        press(Key.DirectionCenter)
        ui.waitUntilExactlyOneExists(hasText("Evening song"), 5000)
        ui.onNodeWithText("Evening").assertIsDisplayed()
        assertEquals("Evening", home.layout.pins.single().title)
        assertTrue(home.layout.savedBatch(pin).isEmpty())
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("Evening").assertIsFocused()
        ui.runOnIdle {
            home.toggle(app.otohari.core.Pin(app.otohari.core.Kind.Mix, "middle", "Middle list"))
            home.toggle(app.otohari.core.Pin(app.otohari.core.Kind.Mix, "last", "Last list"))
        }
        press(Key.DirectionDown)
        ui.onNodeWithText("Middle list").assertIsFocused()
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        ui.onNodeWithText("Middle list").assertDoesNotExist()
        ui.onNodeWithText("Last list").assertIsFocused()
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        ui.onNodeWithText("Evening").assertIsFocused()
        press(Key.DirectionRight)
        ui.onNodeWithText("Unpin").assertIsFocused()
        press(Key.DirectionCenter)
        ui.onNodeWithText("Evening").assertDoesNotExist()
        ui.onNodeWithText("Go back").assertIsFocused()
        press(Key.DirectionCenter)
        ui.onNodeWithText("Pinned to Home").assertDoesNotExist()
        ui.runOnIdle {
            assertTrue(home.layout.pins.isEmpty())
            assertEquals(listOf(song), library.queue)
            assertEquals(2000L, library.player.currentPosition)
            assertFalse(library.player.playWhenReady)
        }
    }

    @Test
    fun quickMixPreviewReturnsFocusAndPlaysTheSelectedLibraryOccurrence() {
        server.includeSuggestion = true
        server.offerSample = true
        server.twoTracks = true
        val account = runBlocking { server.client().link("TV") {} }
        val home = app.otohari.home.HomeModel(ui.activity.getSharedPreferences("test-preview", 0))
        val shelf = QuickMusic.Shelf(app.otohari.core.HomeShelf.Mixes)
        val lists = runBlocking { home.connect(account); shelf.load(account, home.layout, includeSamples = true) }
        val song = runBlocking { account.discover() }.single().tracks.first()
        val library = LibraryPlayer(ui.activity, account, rememberQueue = false)
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        serveAudio(library, wave(), requests)
        library.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Original", 1),
            app.otohari.core.QueueSnapshot(listOf(song), 0, 2000, 0, null))
        val state = mutableStateOf(app.otohari.core.QuickHistory().open(shelf, lists))
        var selected = false
        ui.setContent {
            DisposableEffect(library) { onDispose { library.release() } }
            MaterialTheme {
                QuickBrowser(account, library, song, home, state, { error("Sign-out") }) { selected = it }
            }
        }
        ui.onNodeWithText("Morning").assertIsFocused()
        press(Key.DirectionCenter)
        ui.onNodeWithText("Play 2").assertIsDisplayed()
        ui.onNode(hasText("Morning song") and isFocused()).assertExists()
        press(Key.DirectionDown)
        ui.onNode(hasText("New song") and hasText("Preview")).assertIsFocused()
        assertTrue(server.previews.isEmpty())
        press(Key.DirectionCenter)
        awaitPlayback(library) { server.sampleRequests.get() == 1 }
        server.finishSample(wave())
        awaitPlayback(library) { library.preview.status.value?.playing == true }
        assertTrue(server.events.isEmpty())
        assertFalse(library.player.playWhenReady)
        assertEquals(listOf("Another band/New song"), server.previews)
        ui.onNodeWithText("Close").assertIsFocused()
        ui.onNode(isDialog()).performKeyInput { pressKey(Key.DirectionCenter) }
        ui.waitForIdle()
        ui.onNode(hasText("New song") and hasText("Preview")).assertIsFocused()
        assertNull(library.preview.status.value)
        assertEquals(2000L, library.player.currentPosition)
        assertTrue(requests.isEmpty())
        assertFalse(selected)
        press(Key.DirectionDown)
        ui.onNodeWithText("Next").assertIsFocused()
        press(Key.DirectionCenter)
        awaitPlayback(library) { library.player.isPlaying && "start:2" in server.events }
        assertTrue(selected)
        assertEquals(listOf("1", "2"), library.queue.map { it.id })
        assertEquals(1, library.player.currentMediaItemIndex)
    }

    @Test fun quickMoreRetainsPreviousSongThroughRetryAndActualPlayback() {
        val account = runBlocking { server.client().link("TV") {} }
        val prefs = ui.activity.getSharedPreferences("quick-more", 0)
        val home = app.otohari.home.HomeModel(prefs)
        val owner = runBlocking { account.homeKey() }
        prefs.edit().putString("$owner.shelves", "favorite_tracks").putBoolean("$owner.recent", false).apply()
        server.favorites = """{"items":[{"id":"1","title":"Rivers","artist_name":"Band","album_id":"record01",
            "album_title":"Album","file_format":"wav","duration_seconds":12}],"next":"page-two"}"""
        val song = runBlocking { home.connect(account); account.discover() }.single().tracks.first()
        val library = LibraryPlayer(ui.activity, account, rememberQueue = false)
        serveAudio(library, wave(), java.util.concurrent.CopyOnWriteArrayList())
        val state = mutableStateOf(app.otohari.core.QuickHistory())
        var closed = false
        ui.setContent {
            DisposableEffect(library) { onDispose { library.release() } }
            MaterialTheme {
                QuickBrowser(account, library, song, home, state, { error("Sign-out") }) { closed = it }
            }
        }
        downTo("Favorite songs", 4)
        press(Key.DirectionCenter)
        downTo("More", 5)
        press(Key.DirectionCenter)
        ui.onNodeWithText("Retry").assertIsFocused()
        press(Key.DirectionCenter)
        assertTrue(server.events.isEmpty())
        server.finishRefill()
        ui.waitForIdle()
        ui.onNodeWithText("Next song").assertIsFocused()
        ui.onNodeWithText("Rivers").assertDoesNotExist()
        press(Key.DirectionCenter)
        awaitPlayback(library) { library.player.isPlaying && "start:2" in server.events }
        assertTrue(closed)
        assertEquals(listOf("1", "2"), library.queue.map { it.id })
        assertFalse("start:1" in server.events)
        ui.runOnIdle { library.player.seekToPreviousMediaItem() }
        awaitPlayback(library) { library.player.isPlaying && "start:1" in server.events }
        assertEquals("1", library.current?.id)
        assertEquals(2, server.pageReads.size)
    }

    @Test fun quickArtistChartStartsOnlyTheResolvedSongWithTheRemote() {
        playArtistChartFrom("stated_artists", "Artists you love")
    }

    @Test fun remoteGenreDiscoveryPagesAndRestoresFocusWithoutChangingTheSong() {
        val account = runBlocking { server.client().link("TV") {} }
        val home = app.otohari.home.HomeModel(ui.activity.getSharedPreferences("quick-genre", 0))
        server.favorites = """{"items":[{"id":"seed","title":"Starting song","artist_name":"Band","genre":"Jazz","album_id":"record01","album_title":"Album"}]}"""
        val seed = runBlocking { home.connect(account); account.tracks(favorites = true).tracks.single() }
        val library = LibraryPlayer(ui.activity, account, rememberQueue = false)
        val state = mutableStateOf(app.otohari.core.QuickHistory())
        ui.setContent {
            DisposableEffect(library) { onDispose { library.release() } }
            MaterialTheme {
                QuickBrowser(account, library, seed, home, state, { error("Sign-out") }) { error("Left browser") }
            }
        }
        ui.runOnIdle {
            library.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Saved", 1),
                app.otohari.core.QueueSnapshot(listOf(seed), 0, 2000, 0, null))
        }
        ui.onNodeWithText("Explore this song").assertIsFocused()
        press(Key.DirectionCenter)
        downTo("Genre", 3)
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        downTo("Discover genre", 3)
        press(Key.DirectionCenter)
        ui.onNodeWithText("In your library").assertIsFocused()
        downTo("Popular artists", 2)
        press(Key.DirectionCenter)
        ui.onNodeWithText("First artist").assertIsFocused()
        fun back() = ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        back()
        ui.onNodeWithText("Popular artists").assertIsFocused()
        downTo("More", 2)
        press(Key.DirectionCenter)
        ui.onNodeWithText("Popular artists").assertIsFocused()
        press(Key.DirectionCenter)
        ui.onNodeWithText("Second artist").assertIsFocused()
        back()
        back()
        ui.onNodeWithText("More").assertIsFocused()
        back()
        ui.onNodeWithText("Discover genre").assertIsFocused()
        assertEquals("seed", library.current?.id)
        assertEquals(1, library.queue.size)
    }

    @Test fun quickSoundMixBrowsesAndQueuesFreshSongsBeforeStartingAStation() {
        val account = runBlocking { server.client().link("TV") {} }
        val prefs = ui.activity.getSharedPreferences("quick-sound", 0)
        val home = app.otohari.home.HomeModel(prefs)
        val owner = runBlocking { account.homeKey() }
        prefs.edit().putString("$owner.shelves", "sound_bench").putBoolean("$owner.recent", false).apply()
        runBlocking { home.connect(account) }
        val seed = app.otohari.core.Track("seed", "Starting song", "Band", "", "", 12.0)
        val library = LibraryPlayer(ui.activity, account, rememberQueue = false)
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        serveAudio(library, wave(), requests)
        val state = mutableStateOf(app.otohari.core.QuickHistory())
        val selected = mutableStateOf<List<app.otohari.core.Track>?>(null)
        var closed = false
        ui.setContent {
            DisposableEffect(library) { onDispose { library.release() } }
            MaterialTheme {
                if (selected.value == null) QuickBrowser(account, library, seed, home, state, { error("Sign-out") },
                    savePlaylist = { selected.value = it }) { closed = it }
            }
        }
        ui.runOnIdle {
            library.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Saved", 1),
                app.otohari.core.QueueSnapshot(listOf(seed), 0, 2000, 0, null))
        }
        downTo("By ear", 4)
        press(Key.DirectionCenter)
        ui.onNodeWithText("Now playing").assertIsFocused()
        press(Key.DirectionRight)
        ui.onNodeWithText("Sound mix").assertIsFocused()
        press(Key.DirectionCenter)
        ui.onNodeWithText("Stay close").assertIsFocused()
        downTo("Artist rotation", 3)
        press(Key.DirectionCenter)
        ui.onNodeWithText("Start mix").assertIsFocused()
        ui.onNodeWithText("Sunrise").assertIsDisplayed()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("Artist rotation").assertIsFocused()
        press(Key.DirectionCenter)
        press(Key.DirectionRight)
        ui.onNodeWithText("Add mix").assertIsFocused()
        press(Key.DirectionCenter)
        ui.onNodeWithText("Play next").assertIsFocused()
        press(Key.DirectionCenter)
        ui.onNodeWithText("Add mix").assertIsFocused()
        ui.runOnIdle {
            assertEquals(listOf("seed", "match", "other"), library.queue.map { it.id })
            assertEquals(2000L, library.player.currentPosition)
            assertFalse(library.player.playWhenReady)
            assertNull(library.stationStatus.value)
            assertTrue(requests.isEmpty())
            assertTrue(server.events.isEmpty())
        }
        press(Key.DirectionCenter)
        press(Key.DirectionCenter)
        ui.onNodeWithText("These songs are already in the queue.").assertIsDisplayed()
        press(Key.DirectionCenter)
        downTo("Add to playlist", 4)
        press(Key.DirectionCenter)
        ui.runOnIdle {
            assertEquals(listOf("seed", "match", "other"), selected.value?.map { it.id })
            assertEquals(2000L, library.player.currentPosition)
            assertFalse(library.player.playWhenReady)
            selected.value = null
        }
        ui.mainClock.advanceTimeBy(400)
        ui.onNodeWithText("Add mix").assertIsFocused()
        press(Key.DirectionLeft)
        ui.onNodeWithText("Start mix").assertIsFocused()
        press(Key.DirectionCenter)
        awaitPlayback(library) { library.player.isPlaying && "start:seed" in server.events }
        ui.runOnIdle {
            assertTrue(closed)
            assertEquals(app.otohari.core.SoundPattern.Artists, library.stationStatus.value?.station?.pattern)
            assertEquals(listOf("seed", "match", "other"), library.queue.map { it.id })
        }
    }

    @Test fun quickPanelsRestoreFocusAndCancelEditsWithoutChangingPlayback() {
        server.quickPanels = true
        val account = runBlocking { server.client().link("TV") {} }
        val prefs = ui.activity.getSharedPreferences("quick-panels", 0)
        val home = app.otohari.home.HomeModel(prefs)
        val owner = runBlocking { account.homeKey() }
        prefs.edit().putString("$owner.shelves", "requests").putBoolean("$owner.recent", false)
            .putString("$owner.discover.order", "weekly_settings,year,requests,top_picks").apply()
        val song = runBlocking { home.connect(account); account.discover() }.single().tracks.first()
        val library = LibraryPlayer(ui.activity, account, rememberQueue = false)
        val state = mutableStateOf(app.otohari.core.QuickHistory())
        ui.setContent {
            DisposableEffect(library) { onDispose { library.release() } }
            MaterialTheme {
                QuickBrowser(account, library, song, home, state, { error("Sign-out") }) { error("Left browser") }
            }
        }
        ui.runOnIdle {
            library.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Saved", 1),
                app.otohari.core.QueueSnapshot(listOf(song), 0, 2500, 0, null))
        }
        fun enter(title: String) {
            downTo(title, 16)
            press(Key.DirectionCenter)
        }
        fun waitFor(title: String) {
            ui.waitUntil(5000) { ui.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty() }
        }
        fun backTo(title: String) {
            ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
            ui.onNodeWithText(title).assertIsFocused()
        }
        enter("Requests")
        waitFor("Waiting for morning")
        ui.onNodeWithText("Back").assertIsFocused()
        backTo("Requests")
        server.discoverDocument = "invalid"
        enter("Discover")
        waitFor("My Discover")
        enter("Weekly picks")
        waitFor("Night & Day")
        downTo("Details", 5)
        press(Key.DirectionRight)
        ui.onNodeWithText("Preview").assertIsFocused()
        press(Key.DirectionRight)
        ui.onNodeWithText("Artist").assertIsFocused()
        press(Key.DirectionRight)
        ui.onNodeWithText("Why?").assertIsFocused()
        press(Key.DirectionCenter)
        waitFor("Similar sound")
        ui.onNodeWithText("Less").assertIsFocused()
        press(Key.DirectionRight)
        if (ui.onAllNodes(hasText("More") and isFocused()).fetchSemanticsNodes().isNotEmpty()) press(Key.DirectionRight)
        ui.onNodeWithText("Save for later").assertIsFocused()
        press(Key.DirectionCenter)
        waitFor("Saved to Later.")
        ui.onNodeWithText("Remove from Later").assertIsFocused()
        press(Key.DirectionCenter)
        waitFor("Removed from Later.")
        assertEquals(listOf("PUT", "DELETE"), server.laterEdits)
        assertTrue(server.previews.isEmpty())
        backTo("Weekly picks")
        repeat(3) { press(Key.DirectionUp) }
        enter("My Discover")
        waitFor("Weekly settings")
        enter("Weekly settings")
        waitFor("Monday")
        ui.onNodeWithText("Cancel").assertIsFocused()
        enter("Monday")
        ui.onNodeWithText("Save").assertExists()
        backTo("Weekly settings")
        enter("Weekly settings")
        waitFor("Monday")
        ui.onNodeWithText("Save").assertDoesNotExist()
        backTo("Weekly settings")
        enter("Your Year")
        waitFor("2025")
        ui.onNodeWithText("Close").assertIsFocused()
        backTo("Your Year")
        enter("Requests")
        waitFor("Waiting for morning")
        backTo("Requests")
        server.discoverDocument = """{"refreshing":true,"sections":[]}"""
        enter("Retry recommendations")
        waitFor("Check again")
        server.discoverDocument = "invalid"
        enter("Check again")
        waitFor("Couldn’t load music.")
        backTo("Check again")
        server.discoverDocument = """{"refreshing":false,"sections":[]}"""
        enter("Check again")
        waitFor("Weekly settings")
        ui.onNodeWithText("Check again").assertDoesNotExist()
        assertEquals(0, server.rebuilds.get())
        backTo("My Discover")
        backTo("Discover")
        ui.runOnIdle {
            assertEquals(listOf(song.id), library.queue.map { it.id })
            assertEquals(2500L, library.player.currentPosition)
            assertFalse(library.player.playWhenReady)
            assertTrue(server.events.isEmpty())
        }
    }

    @Test fun quickDiscoverChoicesReturnsToShortcutWithoutReplacingPlayback() {
        val account = runBlocking { server.client().link("TV") {} }
        val prefs = ui.activity.getSharedPreferences("quick-choices", 0)
        val home = app.otohari.home.HomeModel(prefs)
        val owner = runBlocking { account.homeKey() }
        prefs.edit().putString("$owner.shelves", "told").putBoolean("$owner.recent", false).apply()
        val song = runBlocking { home.connect(account); account.discover() }.single().tracks.first()
        val library = LibraryPlayer(ui.activity, account, rememberQueue = false)
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        serveAudio(library, wave(), requests)
        val state = mutableStateOf(app.otohari.core.QuickHistory())
        ui.setContent {
            DisposableEffect(library) { onDispose { library.release() } }
            MaterialTheme {
                QuickBrowser(account, library, song, home, state, { error("Sign-out") }) { error("Unexpected exit") }
            }
        }
        ui.runOnIdle {
            library.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Saved", 1),
                app.otohari.core.QueueSnapshot(listOf(song), 0, 2000, 0, null))
        }
        val label = "What you told Discover"
        downTo(label, 4)
        press(Key.DirectionCenter)
        ui.onNodeWithText("Back").assertIsFocused()
        ui.onNodeWithText("Artists you love · 1 / 10").assertExists()
        downTo("Add artist", 3)
        press(Key.DirectionCenter)
        ui.onNodeWithText("Add artist").assertDoesNotExist()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("Back").assertIsFocused()
        press(Key.DirectionCenter)
        ui.onNodeWithText(label).assertIsFocused()
        ui.runOnIdle {
            assertEquals(listOf(song.id), library.queue.map { it.id })
            assertEquals(2000L, library.player.currentPosition)
            assertFalse(library.player.playWhenReady)
            assertTrue(requests.isEmpty() && server.events.isEmpty())
        }
    }

    @Test fun quickTasteGroupReturnsFocusThenPlaysTheLibrarySong() {
        playArtistChartFrom("taste_groups", "My scenes", custom = true) {
            ui.onNodeWithText("My scenes").assertIsDisplayed()
            ui.onNodeWithText("Listening groups").assertDoesNotExist()
            ui.onNode(hasText("Road songs") and hasText("72% of picks")).assertIsFocused()
            press(Key.DirectionCenter)
            ui.onNode(hasText("Band") and hasText("1 play · 4 imported")).assertIsFocused()
            press(Key.DirectionCenter)
            ui.onNodeWithText("Artist radio").assertIsFocused()
            press(Key.DirectionRight)
            ui.onNodeWithText("Pin").assertIsFocused()
            press(Key.DirectionCenter)
            ui.onNodeWithText("Unpin").assertIsFocused()
            for (item in listOf("Band", "Road songs", "My scenes")) {
                ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
                ui.onNode(hasText(item) and isFocused()).assertExists()
            }
            ui.onNodeWithText("Pinned to Home").assertExists()
            press(Key.DirectionCenter)
            press(Key.DirectionCenter)
        }
    }

    private fun playArtistChartFrom(key: String, label: String, custom: Boolean = false, openGroup: () -> Unit = {}) {
        val account = runBlocking { server.client().link("TV") {} }
        val prefs = ui.activity.getSharedPreferences("quick-artist", 0)
        val home = app.otohari.home.HomeModel(prefs)
        val owner = runBlocking { account.homeKey() }
        prefs.edit().putString("$owner.shelves", key).putBoolean("$owner.recent", false)
            .putString("$owner.title.$key", label.takeIf { custom }).apply()
        val song = runBlocking { home.connect(account); account.discover() }.single().tracks.first()
        val library = LibraryPlayer(ui.activity, account, rememberQueue = false)
        serveAudio(library, wave(), java.util.concurrent.CopyOnWriteArrayList())
        val state = mutableStateOf(app.otohari.core.QuickHistory())
        var closed = false
        ui.setContent {
            DisposableEffect(library) { onDispose { library.release() } }
            MaterialTheme {
                QuickBrowser(account, library, song, home, state, { error("Sign-out") }) { closed = it }
            }
        }
        downTo(label, 4)
        press(Key.DirectionCenter)
        openGroup()
        ui.onNode(hasText("Band") and isFocused()).assertExists()
        press(Key.DirectionCenter)
        downTo("Top songs", 4)
        press(Key.DirectionCenter)
        ui.onNode(hasText("Sample only") and hasText("Preview")).assertIsFocused()
        assertTrue(server.events.isEmpty())
        downTo("Local hit", 3)
        press(Key.DirectionCenter)
        awaitPlayback(library) { library.player.isPlaying && "start:2" in server.events }
        assertTrue(closed)
        assertEquals(listOf("2"), library.queue.map { it.id })
        assertEquals("/art/group:22222222-2222-4222-8222-222222222222", library.queue.single().artworkId)
        assertEquals(1, library.queue.single().trackNumber)
        assertTrue(server.previews.isEmpty())
    }

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun remoteHomeCardPreviewKeepsPausedQueueAndFocus() = homeCardPreview(true)

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneHomeCardPreviewKeepsPausedQueue() = homeCardPreview(false)

    private fun homeCardPreview(television: Boolean) {
        server.offerSample = true
        server.homeDocument = """{"sections":[],"discover_preview":{"next":{"pick_no":1,
            "album":{"title":"Night & Day","artist_name":"First + Last","musicbrainz_id":"22222222-2222-4222-8222-222222222222"}}}}"""
        val account = runBlocking { server.client(if (television) "otohari-tv" else "otohari").link("Test") {} }
        val owner = runBlocking { account.homeKey() }
        ui.activity.getSharedPreferences("home", 0).edit().putString("$owner.shelves", "discover_preview").apply()
        capturePhone = television
        val library = pausedPagedQueue(television)
        val preview = ui.onNodeWithContentDescription("Preview Night & Day")
        if (television) {
            downTo("Night & Day", 7)
            press(Key.DirectionDown)
            preview.assertIsFocused()
            capture("preview-tv")
        } else preview.assertIsDisplayed()
        // Rendering the card can report "shown". Only actual playback can report "sampled".
        assertTrue(server.previews.isEmpty() && server.picks.all { it == "shown" })
        if (television) press(Key.DirectionCenter) else preview.performClick()
        awaitPlayback(library) { server.sampleRequests.get() == 1 }
        assertTrue(server.picks.all { it == "shown" })
        server.finishSample(wave())
        awaitPlayback(library) { library.preview.status.value?.playing == true && "sampled" in server.picks }
        dismissDialogWithBack()
        if (television) preview.assertIsFocused() else preview.assertIsDisplayed()
        assertEquals(listOf("sampled"), server.picks.filterNot { it == "shown" })
        assertNull(library.preview.status.value)
        ui.runOnIdle {
            assertFalse(library.player.playWhenReady)
            assertEquals(2400L, library.player.currentPosition)
            assertEquals(8, library.queue.size)
        }
        assertTrue(server.events.isEmpty() && server.pageReads.isEmpty())
    }

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun remoteWeeklyHeadingOpensFullListFromHomeAndRestoresFocus() {
        weeklyShelf(true, preview = false)
        val library = pausedPagedQueue(true)
        ui.onNodeWithText("Night & Day").assertDoesNotExist()
        downTo("Weekly highlights", 6)
        capture("weekly-heading-tv")
        press(Key.DirectionCenter)
        ui.waitUntilAtLeastOneExists(hasText("My answers"), 5000)
        ui.onNodeWithText("Night & Day", substring = true).assertExists()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.waitForIdle()
        ui.onNodeWithText("Weekly highlights").assertIsFocused()
        ui.onNodeWithText("Night & Day").assertDoesNotExist()
        assertFalse(library.player.playWhenReady)
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneWeeklyCancelsPendingHomePin() = weeklyCancelsPin(false)

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun remoteWeeklyCancelsPendingHomePin() = weeklyCancelsPin(true)

    private fun weeklyCancelsPin(tv: Boolean) {
        weeklyShelf(tv, preview = false)
        val session = runBlocking { server.client(if (tv) "otohari-tv" else "otohari").link("Test") {} }
        val model = app.otohari.home.HomeModel(ui.activity.getSharedPreferences("home", 0))
        runBlocking { model.connect(session) }
        val station = app.otohari.core.Pin(app.otohari.core.Kind.Radio, "genre:Jazz", "Midnight radio")
        model.toggle(station)
        val library = pausedPagedQueue(tv)
        fun select(title: String) {
            if (tv) {
                downTo(title, 8)
                press(Key.DirectionCenter)
            } else ui.onNodeWithText(title).performScrollTo().performTouchInput { click() }
        }
        server.radioReply = null
        select(station.title)
        ui.onNodeWithText("Preparing Midnight radio…").assertExists()
        awaitPlayback(library) { server.plans.get() == 1 }
        select("Weekly highlights")
        ui.waitUntilAtLeastOneExists(hasText("My answers"), 5_000)
        // Exercise both orders: reply while the board is covered, or after Back.
        if (!tv) server.finishMix()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.waitForIdle()
        if (tv) {
            ui.onNodeWithText("Weekly highlights").assertIsFocused()
            server.finishMix()
        }
        ui.waitForIdle()
        ui.onNodeWithText("Preparing Midnight radio…").assertDoesNotExist()
        ui.onNodeWithText("View tracks").assertDoesNotExist()
        ui.runOnIdle {
            assertEquals("Rivers", library.current?.title)
            assertEquals(8, library.queue.size)
            assertEquals(2400L, library.player.currentPosition)
            assertFalse(library.player.playWhenReady)
        }
        assertTrue(server.events.isEmpty())
    }

    private fun weeklyShelf(tv: Boolean, preview: Boolean = true) {
        val session = runBlocking { server.client(if (tv) "otohari-tv" else "otohari").link("Test") {} }
        val owner = runBlocking { session.homeKey() }
        ui.activity.getSharedPreferences("home", 0).edit()
            .putString("$owner.shelves", "weekly_set")
            .apply {
                if (!preview) {
                    putString("$owner.title.weekly_set", "Weekly highlights")
                    putString("$owner.display.weekly_set", app.otohari.core.ShelfDisplay(false, preview = false).encode())
                }
            }
            .putString("$owner.discover.order", "preview_week").apply()
        server.artistCapture = mapOf("/dn/api/v3/discover/week" to """
            {"status":"ready","set":{"short_line":"From your library","picks":[
                {"state":"open","reason":{"line":"Near The Harbour"},"album":{"title":"Night & Day",
                    "artist_name":"First + Last","musicbrainz_id":"22222222-2222-4222-8222-222222222222","in_library":false}},
                {"state":"arrived","reason":{"line":"Similar to Sunset"},"album":{"title":"Milestone record",
                    "artist_name":"Band","local_id":"record01","in_library":true}}
            ]}}
        """)
        capturePhone = captureDirectory != null
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneWeeklyShelfPlaysOwnedAlbumFromDiscoverAndReturnsToProgress() {
        weeklyShelf(false)
        lateinit var library: LibraryPlayer
        launchLibrary(false) { library = it }
        serveAudio(library, wave(), java.util.concurrent.CopyOnWriteArrayList())
        fun tap(text: String) = ui.onNodeWithText(text).performClick()
        val summary = "1/2 answered · From your library"
        ui.onNodeWithText(summary).assertIsDisplayed()
        tap("Discover")
        ui.onNodeWithText(summary).assertIsDisplayed()
        ui.onNodeWithText("Near The Harbour").assertIsDisplayed()
        ui.onNodeWithText("Similar to Sunset").assertIsDisplayed()
        capture("weekly-shelf")
        tap("Milestone record")
        ui.onNodeWithText(summary).assertDoesNotExist()
        ui.onNodeWithText("Night & Day").assertDoesNotExist()
        ui.onNodeWithText("Similar to Sunset").assertIsDisplayed()
        assertTrue(server.events.isEmpty())
        tap("Play album")
        awaitPlayback(library) { library.player.isPlaying && "start:1" in server.events }
        ui.onNodeWithText(summary).assertIsDisplayed()
        assertEquals(listOf("Birthday song"), library.queue.map { it.title })
        assertEquals(listOf("start:1"), server.events.filter { it.startsWith("start:") })
        assertTrue(server.previews.isEmpty())
    }

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun remoteWeeklyShelfReturnsToSameAlbumAndKeepsPausedPosition() = weeklyShelfReturn(false)

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun remoteWeeklyShelfDelayedRefreshRespectsNewFocus() = weeklyShelfReturn(true)

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun remoteWeeklyShelfDelayedRefreshFollowsTheAlbum() = weeklyShelfReturn(false, delayed = true)

    private fun weeklyShelfReturn(moveAway: Boolean, delayed: Boolean = moveAway) {
        weeklyShelf(true)
        val library = pausedPagedQueue(true)
        // The second card is directly below the Home button in the TV grid.
        downTo("Milestone record", 5)
        press(Key.DirectionLeft)
        ui.onNodeWithText("Night & Day").assertIsFocused()
        press(Key.DirectionRight)
        ui.onNodeWithText("Milestone record").assertIsFocused()
        val summary = "1/2 answered · From your library"
        ui.onNodeWithText(summary).assertIsDisplayed()
        capture("weekly-shelf-tv")
        press(Key.DirectionCenter)
        ui.onNodeWithText("Play album").assertIsDisplayed()
        ui.onNodeWithText(summary).assertDoesNotExist()
        ui.onNodeWithText("Queue album").assertIsDisplayed()
        // A new weekly set can arrive while the detail is open.
        val updated = """
            {"status":"ready","set":{"short_line":"A fresh set","picks":[
                {"state":"arrived","album":{"title":"Milestone record","artist_name":"Band","local_id":"record01","in_library":true}},
                {"state":"open","album":{"title":"Different record","artist_name":"Other","in_library":false}}
            ]}}
        """
        server.holdWeekly = delayed
        server.artistCapture = mapOf("/dn/api/v3/discover/week" to updated)
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.mainClock.advanceTimeBy(500)
        if (moveAway) {
            ui.onNodeWithText("Milestone record").assertIsFocused()
            press(Key.DirectionLeft)
            ui.onNodeWithText("Night & Day").assertIsFocused()
            // From the card, go through the full-width shelf heading to the Home actions.
            press(Key.DirectionUp)
            ui.onNodeWithText("This week").assertIsFocused()
            press(Key.DirectionUp)
            ui.onNodeWithText("Edit Home").assertIsFocused()
            press(Key.DirectionLeft)
            ui.onNodeWithText("Refreshing…").assertIsFocused()
            server.finishWeekly(updated)
            ui.mainClock.advanceTimeBy(500)
            ui.onNodeWithText("Refresh").assertIsFocused()
        } else {
            if (delayed) {
                ui.onNodeWithText("Milestone record").assertIsFocused()
                server.finishWeekly(updated)
                ui.mainClock.advanceTimeBy(500)
            }
            ui.onNodeWithText("Milestone record").assertIsFocused()
        }
        ui.onNodeWithText("Different record").assertExists()
        ui.onNodeWithText("1/2 answered · A fresh set").assertIsDisplayed()
        assertEquals(2400L, library.player.currentPosition)
        assertEquals(8, library.queue.size)
        assertTrue(server.previews.isEmpty() && server.events.isEmpty())
    }

    @Test fun remoteDiscoverCardPreviewReturnsToWeeklySong() {
        weeklySongSetup(true)
        lateinit var library: LibraryPlayer
        launchLibrary(television = true) { library = it }
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        downTo("Rivers", 7)
        press(Key.DirectionDown)
        val preview = ui.onNodeWithContentDescription("Preview Rivers")
        preview.assertIsFocused()
        press(Key.DirectionCenter)
        awaitPlayback(library) { library.preview.status.value != null }
        dismissDialogWithBack()
        preview.assertIsFocused()
        assertTrue(server.picks.isEmpty() && server.events.isEmpty())
    }

    @Test fun quickNextDiscoverPickPreviewsAndKeepsPausedQueueAndFocus() {
        server.offerSample = true
        server.homeDocument = """{"sections":[],"discover_preview":{"next":{"pick_no":1,
            "album":{"title":"Night & Day","artist_name":"First + Last","musicbrainz_id":"22222222-2222-4222-8222-222222222222"}}}}"""
        val account = runBlocking { server.client().link("TV") {} }
        val prefs = ui.activity.getSharedPreferences("test-next-pick", 0)
        val home = app.otohari.home.HomeModel(prefs)
        val owner = runBlocking { account.homeKey() }
        prefs.edit().putString("$owner.shelves", "discover_preview").apply()
        val song = runBlocking { home.connect(account); account.discover() }.single().tracks.first()
        val library = LibraryPlayer(ui.activity, account, rememberQueue = false)
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        serveAudio(library, wave(), requests)
        library.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Original", 1),
            app.otohari.core.QueueSnapshot(listOf(song), 0, 2000, 0, null))
        val state = mutableStateOf(app.otohari.core.QuickHistory())
        ui.setContent {
            DisposableEffect(library) { onDispose { library.release() } }
            MaterialTheme {
                QuickBrowser(account, library, song, home, state, { error("Sign-out") }) { error("Unexpected exit") }
            }
        }
        downTo("Next Discover pick", 3)
        assertEquals(0, server.homeReads.get())
        press(Key.DirectionCenter)
        ui.onNode(hasText("Night & Day") and hasText("Preview")).assertIsFocused()
        ui.onNodeWithText("+ Queue").assertDoesNotExist()
        assertTrue(server.previews.isEmpty())
        press(Key.DirectionRight)
        ui.onNodeWithText("Artist").assertIsFocused()
        press(Key.DirectionCenter)
        ui.onNodeWithText("Artist radio").assertIsFocused()
        downTo("Top songs", 3)
        press(Key.DirectionCenter)
        ui.onNodeWithText("Local hit").assertIsDisplayed()
        repeat(2) { ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }; ui.waitForIdle() }
        ui.onNodeWithText("Artist").assertIsFocused()
        assertTrue(server.previews.isEmpty() && server.picks.isEmpty())
        press(Key.DirectionLeft)
        ui.onNode(hasText("Night & Day") and hasText("Preview")).assertIsFocused()
        press(Key.DirectionCenter)
        awaitPlayback(library) { server.sampleRequests.get() == 1 }
        assertTrue(server.picks.isEmpty())
        server.finishSample(wave())
        awaitPlayback(library) { library.preview.status.value?.playing == true && "sampled" in server.picks }
        assertEquals(listOf("First + Last/Night & Day"), server.previews)
        assertEquals(listOf("sampled"), server.picks)
        dismissDialogWithBack()
        ui.onNode(hasText("Night & Day") and hasText("Preview")).assertIsFocused()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.waitForIdle()
        ui.onNodeWithText("Next Discover pick").assertIsFocused()
        assertNull(library.preview.status.value)
        assertFalse(library.player.playWhenReady)
        assertEquals(2000L, library.player.currentPosition)
        assertEquals(listOf(song), library.queue)
        assertTrue(server.events.isEmpty() && requests.isEmpty())
    }

    // Native-graphics hosts start in touch mode before the first D-pad event.
    private fun startPreviewRemote() {
        ui.runOnIdle {
            val host = ui.activity.findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0)
            check((host as androidx.compose.ui.platform.ComposeView).getChildAt(0).requestFocusFromTouch())
        }
    }

    private val feedbackPath = "/dn/api/v3/discover/feedback"
    private val answerID = "22222222-2222-4222-8222-222222222222"
    private fun feedback(kind: String) = """{"items":[{
        "target":"album","target_mbid":"$answerID","kind":"$kind","created_at":99,
        "artist_name":"Sunset","release_name":"Velvet","artist_mbid":"","release_group_mbid":"$answerID"}]}"""

    @Test @Config(qualifiers = "w360dp-h800dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneWeeklyAnswersRechecksBeforeUndoAndRefreshesEarlierWeeks() {
        capturePhone = captureDirectory != null
        server.artistCapture = mapOf(weekArchive to earlierPicks, feedbackPath to feedback("no"))
        val library = weeklyPreview(false)
        ui.onNodeWithText("This week").performClick()
        ui.onNodeWithText("Past weeks").performClick()
        ui.waitUntilAtLeastOneExists(hasText("Sunset · Passed"), 5_000)
        ui.onNodeWithText("My answers").performClick()
        ui.waitUntilAtLeastOneExists(hasText("Pass on this album"), 5_000)
        ui.onNodeWithContentDescription("Undo · Velvet").performClick()
        ui.onNodeWithText("Velvet · Sunset · Pass on this album").assertIsDisplayed()
        server.artistCapture = mapOf(weekArchive to earlierPicks, feedbackPath to feedback("not_now"))
        ui.onNode(hasText("Undo") and hasAnyAncestor(isDialog())).performClick()
        ui.waitUntilAtLeastOneExists(hasText("Your answers changed.", substring = true), 5_000)
        assertTrue(server.feedbackRemovals.isEmpty())
        ui.onNodeWithContentDescription("Refresh").performClick()
        ui.waitUntilAtLeastOneExists(hasText("Not now"), 5_000)
        ui.onNodeWithContentDescription("Undo · Velvet").performClick()
        ui.onNodeWithText("Velvet · Sunset · Not now").assertIsDisplayed()
        capture("history-undo")
        ui.onNode(hasText("Undo") and hasAnyAncestor(isDialog())).performClick()
        ui.waitUntilAtLeastOneExists(hasText("Answer removed."), 5_000)
        assertEquals(listOf("$feedbackPath/album/$answerID"), server.feedbackRemovals)
        server.artistCapture = mapOf(weekArchive to earlierPicks.replace("\"no\"", "\"open\""))
        ui.onNodeWithText("Back").performClick()
        ui.waitUntilAtLeastOneExists(hasText("Sunset"), 5_000)
        ui.onNodeWithText("Sunset · Passed").assertDoesNotExist()
        assertEquals(2000L, library.player.currentPosition)
        assertTrue(server.events.isEmpty())
    }

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun remoteWeeklyAnswersStartOnCancelAndRestoreTheSectionButton() {
        capturePhone = captureDirectory != null
        server.artistCapture = mapOf(feedbackPath to feedback("not_now"))
        val library = weeklyPreview(true)
        startPreviewRemote()
        downTo("This week", 3)
        moveTo("My answers", Key.DirectionRight)
        press(Key.DirectionCenter)
        ui.waitUntilAtLeastOneExists(hasText("Not now"), 5_000)
        downTo("Undo", 3)
        press(Key.DirectionCenter)
        ui.onNodeWithText("Cancel").assertIsFocused()
        capture("history-undo-tv")
        ui.onNode(isDialog()).performKeyInput { pressKey(Key.DirectionCenter) }
        ui.onNode(isDialog()).assertDoesNotExist()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("My answers").assertIsFocused()
        assertTrue(server.feedbackRemovals.isEmpty())
        assertEquals(2000L, library.player.currentPosition)
        assertTrue(server.events.isEmpty())
    }

    private val weekArchive = "/dn/api/v3/discover/weeks"
    private val earlierPicks = """{"items":[{"week_start_at":1700000000000,"picks":[
        {"state":"no","album":{"title":"Velvet","artist_name":"Sunset"}},
        {"state":"asked","album":{"title":"R+B","artist_name":"On Air"}}]}],
        "record":{"picked":2,"sampled":1,"answers":{"kept":1}}}"""

    @Test @Config(qualifiers = "w360dp-h800dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneWeeklyHistoryKeepsDraftAndPriorListWhenFilteringFails() {
        capturePhone = captureDirectory != null
        server.artistCapture = mapOf(weekArchive to earlierPicks)
        val library = weeklyPreview(false)
        ui.onNodeWithText("This week").performClick()
        ui.onNodeWithText("Past weeks").performClick()
        ui.waitUntilAtLeastOneExists(hasText("Velvet"), 5_000)
        ui.onNodeWithText("Filter").performClick()
        ui.onNode(hasSetTextAction()).performTextInput("R+B")
        ui.onNodeWithText("Kept").performClick()
        server.artistCapture = mapOf(weekArchive to "{}")
        ui.onNodeWithText("Apply").performClick()
        val failure = hasText("Couldn’t filter past weeks.", substring = true)
        ui.waitUntilAtLeastOneExists(failure, 5_000)
        ui.onNodeWithText("✓ Kept").assertIsDisplayed()
        ui.onNode(hasSetTextAction() and hasText("R+B")).assertIsDisplayed()
        capture("history-failed")
        ui.onNodeWithText("Cancel").performClick()
        ui.onNodeWithText("All answers").assertIsDisplayed()
        ui.onNodeWithText("Velvet").assertIsDisplayed()
        ui.onNodeWithText("Filter").performClick()
        ui.onNodeWithText("✓ All answers").assertIsDisplayed()
        ui.onNode(hasSetTextAction()).performTextInput("R+B")
        ui.onNodeWithText("Kept").performClick()
        ui.onNodeWithText("Apply").performClick()
        ui.waitUntilAtLeastOneExists(failure, 5_000)
        server.artistCapture = mapOf(weekArchive to earlierPicks)
        ui.onNodeWithText("Apply").performClick()
        ui.waitUntilAtLeastOneExists(hasText("Kept · R+B"), 5_000)
        ui.onNodeWithText("Velvet").assertDoesNotExist()
        ui.onNodeWithText("R+B").assertIsDisplayed()
        capture("history-kept")
        // Cancelling a delayed reset must not discard a successful earlier search.
        ui.onNodeWithText("Filter").performClick()
        server.holdWeekly = true
        ui.onNodeWithText("Reset").performClick()
        ui.waitUntil(5_000) { server.waitingForPastFilter }
        ui.onNodeWithText("Cancel").performClick()
        ui.onNodeWithText("Kept · R+B").assertIsDisplayed()
        server.finishWeekly(earlierPicks)
        ui.mainClock.advanceTimeBy(500)
        ui.onNodeWithText("Velvet").assertDoesNotExist()
        ui.onNodeWithText("Filter").performClick()
        ui.onNodeWithText("✓ Kept").assertIsDisplayed()
        ui.onNode(hasSetTextAction() and hasText("R+B")).assertIsDisplayed()
        ui.onNodeWithText("Reset").performClick()
        ui.waitUntilAtLeastOneExists(hasText("Velvet"), 5_000)
        assertEquals(2000L, library.player.currentPosition)
        assertTrue(server.events.isEmpty())
    }

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun remoteWeeklyHistoryRestoresFilterFocusAfterApplyAndBack() {
        capturePhone = captureDirectory != null
        server.artistCapture = mapOf(weekArchive to earlierPicks)
        val library = weeklyPreview(true)
        startPreviewRemote()
        downTo("This week", 3)
        moveTo("Past weeks", Key.DirectionRight)
        press(Key.DirectionCenter)
        ui.waitUntilAtLeastOneExists(hasText("Velvet"), 5_000)
        downTo("Filter", 3)
        press(Key.DirectionCenter)
        ui.onNodeWithText("✓ All answers").assertIsFocused()
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        ui.onNodeWithText("✓ Kept").assertIsFocused()
        capture("history-filter-tv")
        press(Key.DirectionDown)
        if (ui.onAllNodes(hasText("Apply") and isFocused()).fetchSemanticsNodes().isEmpty()) moveTo("Apply", Key.DirectionLeft)
        press(Key.DirectionCenter)
        ui.waitUntilAtLeastOneExists(hasText("Filter") and isFocused(), 5_000)
        ui.onNodeWithText("Kept").assertIsDisplayed()
        ui.onNodeWithText("Velvet").assertDoesNotExist()
        press(Key.DirectionCenter)
        ui.onNodeWithText("✓ Kept").assertIsFocused()
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("Filter").assertIsFocused()
        ui.onNodeWithText("Kept").assertIsDisplayed()
        assertEquals(2000L, library.player.currentPosition)
        assertTrue(server.events.isEmpty())
    }

    private fun openWeeklyMenu() {
        ui.onNodeWithContentDescription("More actions · Night & Day · First + Last").performClick()
        ui.waitUntilAtLeastOneExists(hasText("Details"), 5_000)
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneWeeklyCardsKeepPreviewAndLaterAtHandAndGroupOtherActions() {
        capturePhone = captureDirectory != null
        server.quickPanels = true
        server.weeklyGroups = setOf(answerID, "33333333-3333-4333-8333-333333333333")
        server.sampleCovers[answerID] = sampleCover(0)
        server.sampleCovers["record01"] = sampleCover(1)
        server.sampleCovers["33333333-3333-4333-8333-333333333333"] = sampleCover(2)
        val library = weeklyPreview(false)
        server.artistCapture = mapOf("/dn/api/v3/discover/week" to """
            {"status":"ready","set":{"picks":[
                {"state":"open","reason":{"line":"Similar to The Harbour"},"album":{"title":"Night & Day",
                    "artist_name":"First + Last","artist_id":"11111111-1111-4111-8111-111111111111",
                    "musicbrainz_id":"$answerID","in_library":false,"requested":false}},
                {"state":"open","reason":{"line":"Because you listen to Sunset"},"album":{"title":"Blue Lantern",
                    "artist_name":"The Harbour","musicbrainz_id":"33333333-3333-4333-8333-333333333333","in_library":false}},
                {"state":"arrived","album":{"title":"Milestone record","artist_name":"Band","local_id":"record01","in_library":true}}
            ]}}
        """)
        ui.onNodeWithContentDescription("Refresh").performClick()
        ui.waitUntilAtLeastOneExists(hasText("Blue Lantern"), 5_000)
        ui.onNodeWithContentDescription("Preview Night & Day · First + Last").assertIsDisplayed()
        ui.onNodeWithText("Play album").assertIsDisplayed()
        ui.onNodeWithText("Artist").assertDoesNotExist()
        ui.onNodeWithText("Know it already").assertDoesNotExist()
        capture("weekly-cards")
        openWeeklyMenu()
        ui.onNodeWithText("Artist").assertIsDisplayed()
        ui.onNodeWithText("Know it already").assertIsDisplayed()
        capture("weekly-options")
        ui.onNodeWithText("Close").performClick()
        assertTrue(server.laterEdits.isEmpty())
        val save = "Save for later · Night & Day · First + Last"
        val remove = "Remove from Later · Night & Day · First + Last"
        ui.onNodeWithContentDescription(save).performClick()
        ui.waitUntilAtLeastOneExists(hasContentDescription(remove), 5_000)
        ui.onNodeWithContentDescription(remove).performClick()
        ui.waitUntilAtLeastOneExists(hasContentDescription(save), 5_000)
        assertEquals(listOf("PUT", "DELETE"), server.laterEdits.toList())
        openWeeklyMenu()
        ui.onNodeWithText("Why this album?").performClick()
        ui.waitUntilAtLeastOneExists(hasText("Similar sound"), 5_000)
        assertTrue(server.feedbackWrites.isEmpty())
        server.artistCapture = server.artistCapture + (feedbackPath to """{"items":[]}""")
        openWeeklyMenu()
        ui.onNodeWithText("Know it already").performClick()
        ui.waitUntilAtLeastOneExists(hasText("2/3 answered"), 5_000)
        assertEquals(listOf("$answerID:know_it:weekly_set"), server.feedbackWrites.toList())
        ui.onNodeWithContentDescription(save).assertDoesNotExist()
        ui.onNodeWithContentDescription("Save for later · Blue Lantern · The Harbour").assertIsDisplayed()
        openWeeklyMenu()
        ui.onNodeWithText("Know it already").assertDoesNotExist()
        assertTrue(server.previews.isEmpty())
        ui.runOnIdle { assertFalse(library.player.playWhenReady) }
    }

    @Test @Config(qualifiers = "w320dp-h700dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneWeeklyLargeTextKeepsAllActionsOnOneLine() {
        capturePhone = true
        testFontScale = 1.8f
        server.quickPanels = true
        server.sampleCovers[answerID] = sampleCover(0)
        weeklyPreview(false)
        val controls = listOf("Preview Night & Day", "Save for later · Night & Day", "More actions · Night & Day")
        val bounds = controls.map {
            ui.onNodeWithContentDescription(it + " · First + Last").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        }
        capture("weekly-large")
        assertTrue(bounds.toString(), bounds.all {
            it.width >= 48 && it.height >= 48 && kotlin.math.abs(it.center.y - bounds.first().center.y) <= 1f
        })
        assertTrue(bounds.zipWithNext().all { (left, right) -> left.right <= right.left })
    }

    private val weeklyEndpoint = "/dn/api/v3/discover/week"
    private val waitingWeek = """{"status":"being_set_out","set":null}"""
    private val preparing = "Your weekly picks are being prepared."

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneWeeklyRefreshResumesWhenVisibleAndStopsOnReady() {
        weeklyShelf(false)
        val ready = server.artistCapture
        server.artistCapture = mapOf(weeklyEndpoint to waitingWeek)
        var visible by mutableStateOf(false)
        val library = weeklyPreview(false, preparingWeek = true, visible = { visible })
        ui.onNodeWithText("Add to artists you love").assertDoesNotExist()
        server.artistCapture = ready
        ui.mainClock.advanceTimeBy(16_000)
        assertEquals(1, server.weeklyReads.get())
        ui.runOnIdle { visible = true }
        ui.waitForIdle()
        ui.mainClock.advanceTimeBy(15_100)
        ui.waitUntilAtLeastOneExists(hasText("Night & Day"), 5_000)
        ui.mainClock.advanceTimeBy(16_000)
        assertEquals(2, server.weeklyReads.get())
        ui.onNodeWithText(preparing).assertDoesNotExist()
        ui.runOnIdle { assertFalse(library.player.playWhenReady) }
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneWeeklyRefreshKeepsExistingPicksUntilExplicitSwitchAndSurvivesFailure() {
        capturePhone = captureDirectory != null
        server.sampleCovers[answerID] = sampleCover(0)
        server.artistCapture = mapOf(weeklyEndpoint to """{"status":"kept_last_week","set":{"picks":[
            {"state":"open","album":{"title":"Night & Day","artist_name":"First + Last","musicbrainz_id":"$answerID"}}]}}""")
        val library = weeklyPreview(false, priorWeek = true)
        server.artistCapture = mapOf(weeklyEndpoint to """{"status":"ready","set":{"picks":[
            {"state":"open","album":{"title":"New week","artist_name":"Sunset","musicbrainz_id":"$answerID"}}]}}""")
        ui.mainClock.advanceTimeBy(15_100)
        ui.waitUntilAtLeastOneExists(hasText("Show new picks"), 5_000)
        ui.onNodeWithText("Night & Day").assertIsDisplayed()
        ui.onNodeWithText("New week").assertDoesNotExist()
        ui.onNodeWithContentDescription("Save for later · Night & Day · First + Last").assertDoesNotExist()
        capture("weekly-ready")
        val fresh = server.artistCapture
        server.artistCapture = mapOf(weeklyEndpoint to """{"status":"ready"}""")
        ui.onNodeWithText("Show new picks").performClick()
        ui.waitUntilAtLeastOneExists(hasText("Couldn’t refresh. Showing previous results."), 5_000)
        ui.onNodeWithText("Night & Day").assertIsDisplayed()
        server.artistCapture = fresh
        ui.onNodeWithText("Show new picks").performClick()
        ui.waitUntilAtLeastOneExists(hasText("New week"), 5_000)
        ui.onNodeWithText("Night & Day").assertDoesNotExist()
        ui.onNodeWithText("Show new picks").assertDoesNotExist()
        ui.runOnIdle { assertFalse(library.player.playWhenReady) }
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneWeeklyRefreshFillsHomeAndDiscoverWithoutRebuilding() {
        weeklyShelf(false)
        val ready = server.artistCapture
        server.artistCapture = mapOf(weeklyEndpoint to waitingWeek)
        launchLibrary(false)
        fun finishWeek() {
            ui.onNodeWithText(preparing).assertIsDisplayed()
            server.artistCapture = ready
            ui.mainClock.advanceTimeBy(15_100)
            ui.waitUntilAtLeastOneExists(hasText("Night & Day"), 5_000)
            ui.onNodeWithText("1/2 answered · From your library").assertIsDisplayed()
        }
        finishWeek()
        server.artistCapture = mapOf(weeklyEndpoint to waitingWeek)
        ui.onNodeWithText("Discover").performClick()
        finishWeek()
        assertEquals(4, server.weeklyReads.get())
        assertTrue(server.events.isEmpty() && server.previews.isEmpty())
    }

    @Test fun remoteWeeklyRefreshKeepsSectionFocusUntilReady() {
        weeklyShelf(true)
        val ready = server.artistCapture
        server.artistCapture = mapOf(weeklyEndpoint to waitingWeek)
        weeklyPreview(true, preparingWeek = true)
        ui.onNodeWithText("This week").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.RequestFocus)
        ui.onNodeWithText("This week").assertIsFocused()
        server.artistCapture = ready
        ui.mainClock.advanceTimeBy(15_100)
        ui.waitUntilAtLeastOneExists(hasText("Night & Day"), 5_000)
        ui.onNodeWithText("This week").assertIsFocused()
        assertEquals(2, server.weeklyReads.get())
    }

    private fun weeklyPreview(tv: Boolean, empty: Boolean = false, language: AppLanguage = AppLanguage.en,
                              preparingWeek: Boolean = false, priorWeek: Boolean = false, visible: () -> Boolean = { true },
                              addSongs: (List<app.otohari.core.Track>) -> Unit = { error("Unexpected playlist") },
                              open: (app.otohari.core.Pin) -> Unit = { error("Unexpected navigation") },
                              close: () -> Unit = { error("Unexpected exit") }): LibraryPlayer {
        server.offerSample = true
        val account = runBlocking { server.client(if (tv) "otohari-tv" else "otohari").link(if (tv) "TV" else "Phone") {} }
        val song = runBlocking { account.discover() }.single().tracks.first()
        val library = LibraryPlayer(ui.activity, account, rememberQueue = false)
        serveAudio(library, wave(), java.util.concurrent.CopyOnWriteArrayList())
        library.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Original", 1),
            app.otohari.core.QueueSnapshot(listOf(song), 0, 2000, 0, null))
        ui.setContent {
            DisposableEffect(library) { onDispose { library.release() } }
            val screen: @Composable () -> Unit = {
                val area = Modifier.fillMaxSize()
                Column(when {
                    capturePhone && tv -> area.padding(horizontal = 42.dp, vertical = 26.dp)
                    capturePhone -> area.padding(horizontal = 16.dp, vertical = 8.dp)
                    else -> area
                }) {
                    WeeklyPicks(account, library, tv, visible(), app.otohari.core.WeeklyTab.Week, null,
                        { error("Sign-out") }, open, actions = ArtistSelectionActions(HomeLayout.restore(), addSongs), close = close)
                }
            }
            val density = androidx.compose.ui.platform.LocalDensity.current
            CompositionLocalProvider(
                LocalLanguage provides InterfaceLanguage(language, language) {},
                androidx.compose.ui.platform.LocalDensity provides (testFontScale?.let {
                    androidx.compose.ui.unit.Density(density.density, it)
                } ?: density)
            ) {
                if (capturePhone) ListeningTheme(library, ArtworkSurface(), true, screen)
                else MaterialTheme(content = screen)
            }
        }
        if (preparingWeek || priorWeek) {
            ui.onNodeWithText(if (preparingWeek) preparing else "Night & Day").assertIsDisplayed()
            return library
        }
        ui.onNodeWithText(if (empty) "No weekly picks yet." else "Night & Day").assertIsDisplayed()
        if (!empty) ui.onNodeWithText(language[app.otohari.core.InterfaceLabel.WeekAnswered].replace("{count}", "0/1")).assertIsDisplayed()
        assertTrue(server.previews.isEmpty())
        return library
    }

    private val harbour = "22222222-2222-4222-8222-222222222222"
    private val artistShortcut = "Add to artists you love"

    private fun emptyWeek() {
        capturePhone = captureDirectory != null
        server.artistCapture = mapOf(
            "/dn/api/v3/discover/week" to """{"status":"nothing_yet","set":null}""",
            "/dn/api/v3/search/suggest" to """{"status":"ok","results":[
                {"kind":"artist","title":"The Harbour","musicbrainz_id":"$harbour"}]}"""
        )
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneWeeklyArtistShortcutConfirmsAndRechecksBeforeWriting() {
        emptyWeek()
        val library = weeklyPreview(false, empty = true)
        fun tap(label: String) = ui.onNodeWithText(label).performClick()
        fun search() {
            tap(artistShortcut)
            ui.onNode(hasSetTextAction()).performTextInput("Harbour")
            tap("Search")
            ui.onNodeWithText("The Harbour").assertIsDisplayed()
        }
        fun confirm() {
            tap("Love for Discover")
            ui.onNode(hasText("Love for Discover") and hasAnyAncestor(isDialog()) and hasClickAction()).performClick()
        }
        capture("weekly-empty")
        search()
        capture("weekly-add-artist")
        tap("Love for Discover")
        tap("Cancel")
        assertTrue(server.lovedWrites.isEmpty())
        val previous = server.artistCapture
        server.artistCapture = previous + ("/dn/api/v3/discover/stated-artists" to """{"items":[],"limit":0}""")
        confirm()
        ui.onNodeWithText("Artists you love is full · 0").assertIsDisplayed()
        assertTrue(server.lovedWrites.isEmpty())
        tap("Back")
        server.artistCapture = previous
        search()
        confirm()
        ui.onNodeWithText("Saved to your DroppedNeedle account.").assertIsDisplayed()
        assertEquals(listOf(harbour), server.lovedWrites)
        tap("Back")
        ui.onNodeWithText(artistShortcut).assertIsDisplayed()
        assertEquals(2000L, library.player.currentPosition)
        assertTrue(server.previews.isEmpty() && server.events.isEmpty())
    }

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun remoteWeeklyArtistShortcutRestoresFocusAndKeepsTheQueue() {
        emptyWeek()
        val library = weeklyPreview(true, empty = true)
        ui.runOnIdle {
            val content = ui.activity.findViewById<android.view.ViewGroup>(android.R.id.content)
            val host = content.getChildAt(0) as androidx.compose.ui.platform.ComposeView
            check(host.getChildAt(0).requestFocusFromTouch())
        }
        downTo(artistShortcut, 5)
        capture("weekly-empty-tv")
        press(Key.DirectionCenter)
        ui.onNodeWithText("Back").assertIsFocused()
        press(Key.DirectionDown)
        ui.onNode(hasSetTextAction()).assertIsFocused()
        press(Key.DirectionUp)
        ui.onNodeWithText("Back").assertIsFocused()
        press(Key.DirectionCenter)
        ui.onNodeWithText(artistShortcut).assertIsFocused()
        assertTrue(server.lovedWrites.isEmpty())
        assertEquals(2000L, library.player.currentPosition)
    }

    private fun dismissDialogWithBack() {
        // Dispatch system Back through the dialog window, as the Activity does for a full screen.
        ui.runOnIdle {
            val dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog
            dialog.onBackPressedDispatcher.onBackPressed()
        }
        ui.waitForIdle()
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneWeeklyArtistPlaysOnlyTheLibraryMatchOnExplicitSelection() {
        var closed = false
        val library = weeklyPreview(false) { closed = true }
        openWeeklyMenu()
        ui.onNodeWithText("Artist").performClick()
        ui.onNodeWithText("See all").assertDoesNotExist()
        ui.onNodeWithText("Releases").performScrollTo().performTouchInput { click() }
        ui.onNodeWithText("Top songs").performTouchInput { click() }
        ui.onNodeWithText("Sample only").assertExists()
        assertFalse(library.player.playWhenReady)
        assertTrue(server.previews.isEmpty() && server.events.isEmpty())
        ui.onNodeWithContentDescription("Play ", substring = true).performScrollTo().performTouchInput { click() }
        awaitPlayback(library) { library.player.isPlaying && "start:2" in server.events }
        assertTrue(closed)
        assertEquals(listOf("2"), library.queue.map { it.id })
        assertEquals("/art/group:22222222-2222-4222-8222-222222222222", library.queue.single().artworkId)
        assertEquals(1, library.queue.single().trackNumber)
        assertTrue(server.previews.isEmpty())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneWeeklyArtistSelectsOnlyPlayableChartOccurrences() {
        capturePhone = captureDirectory != null
        val group = "22222222-2222-4222-8222-222222222222"
        server.sampleCovers[group] = sampleCover(2)
        server.artistCapture = mapOf("/dn/api/v3/artists/11111111-1111-4111-8111-111111111111/top-songs" to """
            {"songs":[{"title":"First hit","release_group_mbid":"$group","track_number":1},
                       {"title":"Preview only"},{"title":"Encore","release_group_mbid":"$group","track_number":1}]}""")
        var added = emptyList<String>()
        val library = weeklyPreview(false, addSongs = { added = it.map { song -> song.title } })
        val original = library.queue.toList()
        openWeeklyMenu()
        ui.onNodeWithText("Artist").performClick()
        ui.onNodeWithText("Releases").performScrollTo().performTouchInput { click() }
        ui.onNodeWithText("Top songs").performTouchInput { click() }
        ui.onNodeWithText("Preview only").assertExists()
        ui.onNodeWithText("Encore").performScrollTo().performTouchInput { longClick() }
        ui.onNodeWithText("1 selected").assertIsDisplayed()
        ui.onNodeWithText("Select loaded").performTouchInput { click() }
        ui.onNodeWithText("2 selected").assertIsDisplayed()
        ui.onNodeWithContentDescription("Encore").performScrollTo()
        capture("phone-chart-selection")
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("2 selected").assertDoesNotExist()
        val first = ui.onNodeWithText("First hit").performScrollTo()
        val distance = ui.onNodeWithText("Encore").fetchSemanticsNode().boundsInRoot.center -
            first.fetchSemanticsNode().boundsInRoot.center
        first.performTouchInput {
            down(center)
            advanceEventTime(800)
            moveTo(center + distance / 2f)
            moveTo(center + distance)
            up()
        }
        ui.onNodeWithText("2 selected").assertIsDisplayed()
        ui.onNodeWithContentDescription("More selection actions").performClick()
        ui.onNodeWithText("Add to playlist").performClick()
        ui.waitForIdle()
        assertEquals(listOf("First hit", "Encore"), added)
        assertEquals(original, library.queue)
        assertFalse(library.player.playWhenReady)
        assertTrue(server.previews.isEmpty() && server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneCatalogPinsOpenAndToggleWithoutStartingPlayback() = catalogPins(false)

    @Test @Config(qualifiers = "w1280dp-h720dp-land-television-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun remoteCatalogPinsOpenAndToggleWithoutStartingPlayback() = catalogPins(true)

    private fun catalogPins(tv: Boolean) {
        editionFixture()
        val edition = server.artistCapture
        highlightFixture()
        server.artistCapture = edition + server.artistCapture
        val account = runBlocking { server.client(if (tv) "otohari-tv" else "otohari").link("Test") {} }
        val home = app.otohari.home.HomeModel(ui.activity.getSharedPreferences("home", 0))
        runBlocking { home.connect(account) }
        val album = app.otohari.core.Pin(app.otohari.core.Kind.CatalogAlbum,
            "22222222-2222-4222-8222-222222222222", "Night service", "Westbound")
        val artist = app.otohari.core.Pin(app.otohari.core.Kind.CatalogArtist,
            "11111111-1111-4111-8111-111111111111", "Night express")
        home.toggle(album)
        home.toggle(artist)
        lateinit var library: LibraryPlayer
        launchLibrary(tv, account = account) { library = it }
        fun choose(label: String) {
            val target = ui.onNodeWithText(label)
            if (tv) target.requestFocus().assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
            else target.performClick()
            ui.waitForIdle()
        }
        for (pin in listOf(album, artist)) {
            ui.waitUntilExactlyOneExists(hasText(pin.title), 5000)
            choose(pin.title)
            ui.waitUntilExactlyOneExists(hasText("Unpin from Home"), 5000)
            if (pin == artist) ui.waitUntilExactlyOneExists(hasText("After Hours"), 5000)
            if (pin == album && !tv) ui.waitUntilExactlyOneExists(hasText("A & B"), 5000)
            capture("catalog-pin-" + (if (tv) "tv-" else "phone-") + pin.kind.name)
            choose("Unpin from Home")
            choose("Pin to Home")
            ui.onNodeWithText("Unpin from Home").assertIsDisplayed()
            choose("Back")
            ui.waitUntilExactlyOneExists(hasText(pin.title), 5000)
            ui.onNodeWithText(pin.title).assertIsDisplayed()
            if (tv && pin == artist) ui.onNodeWithText(pin.title).assertIsFocused()
            assertTrue(library.queue.isEmpty())
            assertTrue(server.previews.isEmpty())
        }
    }

    private fun editionFixture(empty: Boolean = false) {
        capturePhone = true
        server.sampleCovers["22222222-2222-4222-8222-222222222222"] = sampleCover(2)
        val root = "/dn/api/v3/albums/22222222-2222-4222-8222-222222222222/editions"
        val release = "33333333-3333-4333-8333-333333333333"
        server.artistCapture = mapOf(
            "/dn/api/v3/me/appearance" to """{"track_popularity_flames":"all"}""",
            root to """{"items":[{"release_mbid":"$release","title":"Deluxe","country":"CA","date":"2026","is_owned":false}]}""",
            "$root/$release/tracks" to if (empty) """{"tracks":[]}""" else """{"tracks":[
                {"title":"Night train","disc_number":1,"position":1,"length":123000,"recording_id":"11111111-1111-4111-8111-111111111111"},
                {"title":"A & B","disc_number":1,"position":2,"length":198000,"recording_id":"22222222-2222-4222-8222-222222222222"},
                {"title":"Sunrise at the station (alternate take)","disc_number":1,"position":3,"length":218000}]}""")
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneWeeklyEditionSamplesOneSongAndReturnsToTheSameTrackList() {
        editionFixture()
        val library = weeklyPreview(false)
        openWeeklyMenu()
        ui.onNodeWithText("Details").performClick()
        ui.onNodeWithText("Tracks").performScrollTo().performClick()
        ui.onNodeWithText("A & B").performScrollTo().assertIsDisplayed()
        assertTrue(server.previews.isEmpty())
        ui.onNodeWithContentDescription("Album standout").assertIsDisplayed()
        capture("phone-edition")
        ui.onNodeWithContentDescription("Preview A & B").performTouchInput { click() }
        awaitPlayback(library) { server.sampleRequests.get() == 1 }
        assertEquals(listOf("First + Last/A & B"), server.previews)
        assertFalse("sampled" in server.picks)
        server.finishSample(wave())
        awaitPlayback(library) { library.preview.status.value?.playing == true && "sampled" in server.picks }
        dismissDialogWithBack()
        ui.onNodeWithText("A & B").assertIsDisplayed()
        assertNull(library.preview.status.value)
        assertTrue(server.events.isEmpty())
        assertFalse(library.player.playWhenReady)
        assertEquals(2000L, library.player.currentPosition)
    }

    @Test fun phoneWeeklyEditionFallsBackToTheAlbumOnlyWhenEmpty() {
        editionFixture(empty = true)
        val library = weeklyPreview(false)
        openWeeklyMenu()
        ui.onNodeWithText("Details").performClick()
        ui.onAllNodes(hasScrollToNodeAction()).onLast().performScrollToNode(hasText("No tracks listed."))
        ui.onNodeWithText("No tracks listed.").assertIsDisplayed()
        assertTrue(server.previews.isEmpty())
        ui.onAllNodesWithContentDescription("Preview Night & Day").onFirst().performClick()
        awaitPlayback(library) { server.sampleRequests.get() == 1 }
        assertEquals(listOf("First + Last/Night & Day"), server.previews)
        dismissDialogWithBack()
        server.finishSample(wave())
        assertFalse("sampled" in server.picks)
    }

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun remoteWeeklyEditionCanPreviewWithTheDpadAndReturnToTheSameSong() {
        editionFixture()
        val library = weeklyPreview(true)
        ui.runOnIdle {
            val host = ui.activity.findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0)
            check((host as androidx.compose.ui.platform.ComposeView).getChildAt(0).requestFocusFromTouch())
        }
        downTo("Details", 4)
        press(Key.DirectionCenter)
        fun remote(key: Key) {
            ui.onNode(isDialog()).performKeyInput { pressKey(key) }
            ui.waitForIdle()
        }
        // The simulated Activity and Dialog have separate AndroidComposeView hosts.
        ui.runOnIdle {
            fun findHost(view: android.view.View): android.view.View? {
                if (view is androidx.compose.ui.platform.AbstractComposeView) return view.getChildAt(0)
                if (view is android.view.ViewGroup) for (i in 0 until view.childCount) {
                    findHost(view.getChildAt(i))?.let { return it }
                }
                return null
            }
            val window = requireNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog().window)
            check(requireNotNull(findHost(window.decorView)).requestFocusFromTouch())
        }
        repeat(5) {
            if (ui.onAllNodes(hasText("Tracks") and isFocused()).fetchSemanticsNodes().isEmpty()) remote(Key.DirectionDown)
        }
        ui.onNodeWithText("Tracks").assertIsFocused()
        remote(Key.DirectionCenter)
        remote(Key.DirectionDown)
        ui.onNodeWithContentDescription("Preview Night train").assertIsFocused()
        capture("tv-edition")
        remote(Key.DirectionCenter)
        awaitPlayback(library) { server.sampleRequests.get() == 1 }
        server.finishSample(wave())
        awaitPlayback(library) { library.preview.status.value?.playing == true }
        dismissDialogWithBack()
        ui.onNodeWithContentDescription("Preview Night train").assertIsFocused()
        assertEquals(listOf("First + Last/Night train"), server.previews)
        assertTrue(server.events.isEmpty())
        assertEquals(2000L, library.player.currentPosition)
    }

    private fun highlightFixture() {
        capturePhone = true
        val root = "/dn/api/v3/artists/11111111-1111-4111-8111-111111111111"
        val albums = albumTitles.mapIndexed { index, name ->
            val id = "22222222-2222-4222-8222-22222222222$index"
            server.sampleCovers[id] = sampleCover(index)
            val owned = index == 0
            val year = 2024 - index
            """{"title":"$name","year":$year,"musicbrainz_id":"$id","local_id":"record0$index","in_library":$owned,"requested":false}"""
        }
        server.sampleCovers[root.substringAfterLast('/')] = sampleCover(3)
        server.sampleCovers["33333333-3333-4333-8333-333333333333"] = sampleCover(3)
        server.artistCapture = mapOf(
            root to """{"type":"Duo","country":"Canada","tags":["Indie pop","Electronic"]}""",
            "$root/top-albums" to """{"albums":$albums}""",
            "$root/releases" to """{"albums":[{"id":"33333333-3333-4333-8333-333333333333","title":"After Hours","year":2026}],
                "eps":[{"title":"Lakeside","year":2024}],"singles":[],"has_more":false}""")
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneWeeklyArtistHighlightsOpenTheRightAlbumAndKeepTheReleaseFilter() {
        highlightFixture()
        var opened: String? = null
        var closed = false
        val player = weeklyPreview(false, open = { opened = it.id }) { closed = true }
        fun tap(label: String) = ui.onNodeWithText(label).performTouchInput { click() }
        openWeeklyMenu()
        ui.onNodeWithText("Artist").performClick()
        ui.onNodeWithText("Signals").assertIsDisplayed()
        ui.onNodeWithContentDescription("In library").assertIsDisplayed()
        ui.onNodeWithText("Last Train").assertIsDisplayed()
        ui.onNodeWithText("Starboard").assertDoesNotExist()
        ui.onNodeWithText("After Hours").assertExists()
        capture("weekly-artist-highlights")
        tap("Return Trip")
        ui.onNode(isDialog()).assertExists()
        dismissDialogWithBack()
        assertNull(opened)
        tap("All releases")
        tap("EPs")
        ui.onNodeWithText("After Hours").assertDoesNotExist()
        ui.onNodeWithText("Lakeside").assertExists()
        tap("See all")
        ui.onNodeWithText("Starboard").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Top albums").performScrollTo()
        tap("Top albums")
        tap("Releases")
        ui.onNodeWithText("EPs").assertExists()
        ui.onNodeWithText("Lakeside").assertExists()
        ui.onNodeWithText("Signals").performScrollTo().assertIsDisplayed()
        tap("Signals")
        ui.waitForIdle()
        assertTrue(closed)
        assertEquals("record00", opened)
        assertFalse(player.player.playWhenReady)
        assertEquals(2000L, player.player.currentPosition)
        assertTrue(server.previews.isEmpty() && server.events.isEmpty())
    }

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun remoteWeeklyArtistHighlightsLeadToFullChartAndBackToSamePick() {
        highlightFixture()
        val library = weeklyPreview(true)
        // Give the simulated TV window input focus before dispatching remote keys.
        ui.runOnIdle {
            val content = ui.activity.findViewById<android.view.ViewGroup>(android.R.id.content)
            val host = content.getChildAt(0) as androidx.compose.ui.platform.ComposeView
            check(host.getChildAt(0).requestFocusFromTouch())
        }
        downTo("Details", 4)
        repeat(2) { press(Key.DirectionRight) }
        ui.onNodeWithText("Artist").assertIsFocused()
        press(Key.DirectionCenter)
        ui.mainClock.advanceTimeBy(400)
        ui.onNodeWithText("Signals").assertExists()
        moveTo("Signals", Key.DirectionDown)
        moveTo("Return Trip", Key.DirectionRight)
        press(Key.DirectionCenter)
        ui.onNode(isDialog()).assertExists()
        dismissDialogWithBack()
        ui.onNodeWithText("Return Trip").assertIsFocused()
        moveTo("Last Train", Key.DirectionRight)
        capture("weekly-artist-tv")
        moveTo("See all", Key.DirectionUp)
        press(Key.DirectionCenter)
        ui.mainClock.advanceTimeBy(450)
        ui.onNodeWithText("Top albums").assertIsFocused()
        repeat(6) {
            if (ui.onAllNodesWithText("Starboard").fetchSemanticsNodes().isEmpty()) press(Key.DirectionDown)
        }
        ui.onNodeWithText("Starboard").assertIsDisplayed()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("Artist").assertIsFocused()
        assertTrue(server.previews.isEmpty() && server.events.isEmpty())
        assertFalse(library.player.playWhenReady)
        assertEquals(2000L, library.player.currentPosition)
    }

    private fun followStatusFixture(approval: String?) {
        val artist = "11111111-1111-4111-8111-111111111111"
        server.artistCapture = mapOf("/dn/api/v3/artists/$artist/follow-status" to
            if (approval == null) "{}" else
                """{"artist_mbid":"$artist","followed":true,"auto_download":true,"auto_download_state":"$approval"}""")
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneWeeklyArtistRecoversFollowWithoutReloadingTheChart() {
        capturePhone = captureDirectory != null
        followStatusFixture(null)
        val library = weeklyPreview(false)
        openWeeklyMenu()
        ui.onNodeWithText("Artist").performClick()
        ui.onNodeWithText("Releases").performScrollTo().performTouchInput { click() }
        ui.onNodeWithText("Top songs").performTouchInput { click() }
        ui.onNodeWithText("Sample only").assertExists()
        val retry = ui.onNodeWithText("Reload follow status")
        retry.performScrollTo()
        capture("artist-follow-retry")
        followStatusFixture("pending")
        retry.performTouchInput { click() }
        val following = ui.onNodeWithText("Following on DN")
        following.performScrollTo().performTouchInput { click() }
        ui.onNodeWithText("Unfollowing also cancels the pending request for automatic downloads on DN.").assertIsDisplayed()
        followStatusFixture("approved")
        ui.onNodeWithText("Unfollow").performClick()
        ui.onNodeWithText("Couldn’t confirm the change. Check your follow status.").assertExists()
        retry.performScrollTo().performTouchInput { click() }
        following.performScrollTo().performTouchInput { click() }
        ui.onNodeWithText("Unfollowing also turns off automatic downloads for this artist on DN.").assertIsDisplayed()
        ui.onNodeWithText("Cancel").performClick()
        ui.onNodeWithText("Sample only").assertExists()
        assertTrue(server.previews.isEmpty() && server.events.isEmpty())
        assertFalse(library.player.playWhenReady)
        assertEquals(2000L, library.player.currentPosition)
    }

    @Test fun remoteWeeklyArtistFollowRetryKeepsFocus() {
        followStatusFixture(null)
        val library = weeklyPreview(true)
        downTo("Details", 4)
        repeat(2) { press(Key.DirectionRight) }
        press(Key.DirectionCenter)
        ui.onNodeWithText("Reload follow status").performScrollTo().performSemanticsAction(
            androidx.compose.ui.semantics.SemanticsActions.RequestFocus)
        followStatusFixture("approved")
        press(Key.DirectionCenter)
        ui.onNodeWithText("Unfollow on DN").assertIsFocused()
        assertTrue(server.previews.isEmpty() && server.events.isEmpty())
        assertFalse(library.player.playWhenReady)
    }

    @Test fun remoteWeeklyArtistReturnsToTheSamePickWithoutPlaying() {
        val library = weeklyPreview(true)
        downTo("Details", 4)
        repeat(2) { press(Key.DirectionRight) }
        ui.onNodeWithText("Artist").assertIsFocused()
        press(Key.DirectionCenter)
        ui.onNodeWithText("Artist radio").assertIsDisplayed()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.waitForIdle()
        ui.onNodeWithText("Artist").assertIsFocused()
        assertTrue(server.previews.isEmpty() && server.events.isEmpty())
        assertFalse(library.player.playWhenReady)
        assertEquals(2000L, library.player.currentPosition)
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneUnsupportedPreviewKeepsQueueAudible() = unsupportedPreview(false)

    @Test fun remoteUnsupportedPreviewKeepsQueueAudible() = unsupportedPreview(true)

    private fun unsupportedPreview(tv: Boolean) {
        val library = weeklyPreview(tv)
        ui.runOnIdle { library.resume() }
        awaitPlayback(library) { library.player.isPlaying && "start:1" in server.events }
        if (tv) {
            downTo("Details", 4)
            press(Key.DirectionRight)
            press(Key.DirectionCenter)
        } else ui.onNodeWithText("Preview").performTouchInput { click() }
        awaitPlayback(library) { server.sampleRequests.get() == 1 }
        // Media3 can demux this container, but the host has no Android ALAC decoder.
        server.finishSample(checkNotNull(javaClass.getResourceAsStream("/tone-alac-16.m4a")).use { it.readBytes() })
        awaitPlayback(library) { library.preview.status.value?.loading == false }
        assertTrue("An unsupported clip must not pause a playing song", library.player.isPlaying)
        assertTrue(library.preview.status.value?.failed == true)
        ui.onNodeWithText("Couldn’t play this sample.").assertIsDisplayed()
        if (tv) {
            ui.onNode(isDialog()).performKeyInput { pressKey(Key.DirectionDown) }
            ui.onNodeWithText("Try again").assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        } else ui.onNodeWithText("Try again").performTouchInput { click() }
        awaitPlayback(library) { server.sampleRequests.get() == 2 && library.preview.status.value?.failed == true }
        assertTrue("Retry must leave the main player audible on failure", library.player.isPlaying)
        ui.onNodeWithText("Resume queue").assertDoesNotExist()
        ui.onNode(isDialog()).performKeyInput { pressKey(Key.MediaPlayPause) }
        awaitPlayback(library) { !library.player.playWhenReady }
        ui.onNodeWithText("Resume queue").assertIsDisplayed().performClick()
        awaitPlayback(library) { library.player.isPlaying }
        assertNull(library.preview.status.value)
        assertTrue("sampled" !in server.picks)
        assertEquals(listOf("start:1"), server.events.filter { it.startsWith("start:") })
    }

    @Test fun remoteWeeklyPreviewDismissedDuringLoadingStaysClosed() {
        val library = weeklyPreview(true)
        downTo("Details", 4)
        press(Key.DirectionRight)
        ui.onNodeWithContentDescription("Preview Night & Day · First + Last").assertIsFocused()
        press(Key.DirectionCenter)
        awaitPlayback(library) { server.sampleRequests.get() == 1 }
        dismissDialogWithBack()
        server.finishSample(wave())
        ui.waitForIdle()
        ui.onNodeWithText("Preview").assertIsFocused()
        assertNull(library.preview.status.value)
        assertFalse("sampled" in server.picks)
        assertEquals(2000L, library.player.currentPosition)
        assertTrue(server.events.isEmpty())
    }

    @Test
    fun remoteWeeklyPreviewReturnsToTheSameAlbumAndDoesNotScrobble() {
        val library = weeklyPreview(true)
        downTo("Details", 4)
        press(Key.DirectionRight)
        ui.onNodeWithText("Preview").assertIsFocused()
        press(Key.DirectionCenter)
        awaitPlayback(library) { server.sampleRequests.get() == 1 }
        assertFalse("sampled" in server.picks)
        server.finishSample(wave())
        awaitPlayback(library) { library.preview.status.value?.playing == true && "sampled" in server.picks }
        assertEquals(listOf("First + Last/Night & Day"), server.previews)
        ui.onNodeWithText("Close").assertIsFocused()
        ui.onNodeWithText("Close").performKeyInput { pressKey(Key.DirectionCenter) }
        ui.waitForIdle()
        ui.onNodeWithText("Preview").assertIsFocused()
        assertNull(library.preview.status.value)
        assertFalse(library.player.playWhenReady)
        assertEquals(2000L, library.player.currentPosition)
        assertTrue(server.events.isEmpty())
        assertEquals(1, server.picks.count { it == "sampled" })
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneWeeklyPreviewCanResumeTheOriginalSong() {
        capturePhone = captureDirectory != null
        server.multipleSamples = true
        val library = weeklyPreview(false)
        ui.onNodeWithText("Preview").performClick()
        awaitPlayback(library) { server.sampleRequests.get() == 1 }
        server.finishSample(wave())
        awaitPlayback(library) { library.preview.status.value?.playing == true }
        assertTrue(server.events.isEmpty())
        ui.onNodeWithContentDescription("Pause").performClick()
        ui.onNodeWithContentDescription("Play").performClick()
        awaitPlayback(library) { library.preview.status.value?.playing == true }
        ui.onNodeWithText("Opener").assertIsDisplayed()
        ui.onNodeWithText("Best known · Guest").assertIsDisplayed()
        ui.onNodeWithText("7 · Second track").performClick()
        awaitPlayback(library) { library.preview.status.value?.let { it.index == 1 && it.playing } == true }
        ui.onNodeWithText("Second track").assertIsDisplayed()
        assertEquals(2, server.sampleRequests.get())
        capture("sample-popup")
        ui.onNodeWithText("Resume queue").performTouchInput { click() }
        awaitPlayback(library) { library.player.isPlaying && "start:1" in server.events }
        assertNull(library.preview.status.value)
        assertEquals(listOf("1"), library.queue.map { it.id })
        assertTrue(library.player.currentPosition >= 2000)
        ui.onNodeWithText("Night & Day").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w360dp-h640dp-port-mdpi")
    fun phonePreviewSelectsEighthSampleAndRestoresControls() {
        server.fullSamples = true
        val library = weeklyPreview(false)
        ui.onNodeWithText("Preview").performClick()
        awaitPlayback(library) { server.sampleRequests.get() == 1 }
        ui.onNodeWithText("1 · Sample 1").performClick()
        server.finishSample(wave())
        awaitPlayback(library) { library.preview.status.value?.playing == true }
        assertEquals(listOf("audition", "first"), server.sampleModes)
        assertEquals("Do not restart an in-flight request", 1, server.sampleRequests.get())
        val list = ui.onNode(hasScrollToIndexAction() and hasAnyAncestor(isDialog()))
        list.performScrollToNode(hasText("8 · Sample 8"))
        ui.onNodeWithText("Resume queue").assertIsDisplayed()
        ui.onNodeWithText("8 · Sample 8").performClick()
        awaitPlayback(library) { library.preview.status.value?.let { it.index == 7 && it.playing } == true }
        ui.onNodeWithText("Sample 8").assertIsDisplayed()
        ui.onNodeWithContentDescription("Pause").performClick()
        awaitPlayback(library) { library.preview.status.value?.playing == false }
        list.performScrollToNode(hasText("8 · Sample 8"))
        ui.onNodeWithText("8 · Sample 8").performClick()
        awaitPlayback(library) { library.preview.status.value?.playing == true }
        ui.onNodeWithText("Sample 8").assertIsDisplayed()
        ui.onNodeWithContentDescription("Pause").assertIsDisplayed()
        assertEquals(2, server.sampleRequests.get())
        ui.onNodeWithText("Close").performClick()
        assertEquals(2000L, library.player.currentPosition)
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w360dp-h640dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phonePreviewRespectsJapaneseWhileKeepingTheArtistAndSongNames() {
        capturePhone = captureDirectory != null
        server.multipleSamples = true
        val library = weeklyPreview(false, language = AppLanguage.ja)
        ui.onNodeWithText("今週").assertIsDisplayed()
        ui.onNodeWithText("自分の回答").assertIsDisplayed()
        capture("weekly-ja")
        ui.onNodeWithText("今週").performClick()
        ui.onNodeWithText("過去の週").assertIsDisplayed()
        ui.onNode(hasText("今週") and hasAnyAncestor(isPopup())).performClick()
        ui.waitUntilAtLeastOneExists(hasText("試聴"), 5_000)
        ui.onNodeWithContentDescription("その他の操作 · Night & Day · First + Last").performClick()
        ui.onNodeWithText("詳細").assertIsDisplayed()
        ui.onNodeWithText("閉じる").performClick()
        ui.onNodeWithText("試聴").performClick()
        awaitPlayback(library) { server.sampleRequests.get() == 1 }
        ui.onNodeWithText("試聴音源を検索中…").assertIsDisplayed()
        server.finishSample(wave())
        awaitPlayback(library) { library.preview.status.value?.playing == true }
        ui.onNodeWithContentDescription("試聴の再生位置").assertIsDisplayed()
        ui.onNodeWithContentDescription("一時停止").performClick()
        awaitPlayback(library) { library.preview.status.value?.playing == false }
        ui.onNodeWithContentDescription("再生").assertIsDisplayed()
        ui.onNodeWithText("試聴できる曲").assertIsDisplayed()
        ui.onNodeWithText("代表曲 · Guest").assertIsDisplayed()
        ui.onNodeWithText("キューの再生を再開").assertIsDisplayed()
        ui.onNodeWithText("Sample track").assertIsDisplayed()
        capture("sample-ja")
        ui.onNodeWithText("閉じる").performClick()
        assertNull(library.preview.status.value)
        assertEquals(2000L, library.player.currentPosition)
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun remotePreviewKeepsLongGermanTransportLabelsReachable() {
        capturePhone = captureDirectory != null
        server.multipleSamples = true
        val library = weeklyPreview(true, language = AppLanguage.de)
        startPreviewRemote()
        downTo("Details", 4)
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        awaitPlayback(library) { server.sampleRequests.get() == 1 }
        server.finishSample(wave())
        awaitPlayback(library) { library.preview.status.value?.playing == true }
        ui.onNodeWithText("Schließen").assertIsFocused()
        ui.onNodeWithText("Pause").assertIsDisplayed()
        ui.onNode(isDialog()).performKeyInput { pressKey(Key.MediaPlayPause) }
        awaitPlayback(library) { library.preview.status.value?.playing == false }
        ui.onNodeWithText("Wiedergabe").assertIsDisplayed()
        ui.onNodeWithText("Verfügbare Hörproben").assertIsDisplayed()
        capture("sample-tv-de")
        ui.onNode(isDialog()).performKeyInput { pressKey(Key.DirectionRight) }
        ui.onNodeWithText("Warteschlange fortsetzen").assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        awaitPlayback(library) { library.preview.status.value == null && library.player.isPlaying }
        ui.onNodeWithText("Vorschau").assertIsFocused()
        assertEquals(listOf("1"), library.queue.map { it.id })
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneSessionPreviewOwnsSystemTransport() = sessionPreview(false)

    @Test fun remoteSessionPreviewOwnsSystemTransport() = sessionPreview(true)

    @Test fun remoteSessionPreviewStopCancelsPendingClip() {
        val library = weeklyPreview(true)
        val queue = ui.runOnIdle { QueueTransport(library) }
        val session = ui.runOnIdle {
            androidx.media3.session.MediaSession.Builder(ui.activity, queue)
                .setCallback(TransportOnly(library, true)).build()
        }
        val controls = ui.runOnIdle {
            session.followPreviews(library, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate))
        }
        try {
            ui.runOnIdle { library.resume() }
            awaitPlayback(library) { library.player.isPlaying && "start:1" in server.events }
            downTo("Details", 4)
            press(Key.DirectionRight)
            press(Key.DirectionCenter)
            awaitPlayback(library) { server.sampleRequests.get() == 1 }
            ui.runOnIdle {
                session.player.stop()
                assertFalse(library.player.playWhenReady)
                assertNull(library.preview.status.value)
                assertTrue(session.player === queue)
            }
            server.finishSample(wave())
            ui.waitForIdle()
            assertFalse(library.player.playWhenReady)
            assertNull(library.preview.status.value)
            assertFalse("sampled" in server.picks)
        } finally {
            ui.runOnIdle { controls.cancel(); session.release() }
        }
    }

    private fun pausedQueuePosition(library: LibraryPlayer): Long {
        // playWhenReady changes immediately. Sample only after the playback
        // thread has processed pause and sent its final position to the main looper.
        val paused = java.util.concurrent.atomic.AtomicBoolean()
        val engine = library.player as ExoPlayer
        android.os.Handler(engine.playbackLooper).post {
            android.os.Handler(engine.applicationLooper).post { paused.set(true) }
        }
        awaitPlayback(library) { paused.get() && !engine.isPlaying }
        assertFalse(engine.playWhenReady)
        return engine.currentPosition
    }

    private fun sessionPreview(tv: Boolean) {
        server.multipleSamples = true
        val library = weeklyPreview(tv)
        val queue = ui.runOnIdle { QueueTransport(library) }
        val session = ui.runOnIdle {
            androidx.media3.session.MediaSession.Builder(ui.activity, queue)
                .setCallback(TransportOnly(library, tv)).build()
        }
        val controls = ui.runOnIdle {
            session.followPreviews(library, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate))
        }
        val connecting = ui.runOnIdle {
            androidx.media3.session.MediaController.Builder(ui.activity, session.token).buildAsync()
        }
        try {
            awaitPlayback(library) { connecting.isDone }
            val controller = connecting.get()
            ui.runOnIdle { library.resume() }
            awaitPlayback(library) { library.player.isPlaying && "start:1" in server.events }
            if (tv) {
                downTo("Details", 4)
                press(Key.DirectionRight)
                press(Key.DirectionCenter)
            } else ui.onNodeWithText("Preview").performTouchInput { click() }
            awaitPlayback(library) { server.sampleRequests.get() == 1 }
            ui.runOnIdle {
                assertFalse(session.player.isCommandAvailable(androidx.media3.common.Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
                assertTrue(library.player.isPlaying)
            }
            server.finishSample(wave())
            awaitPlayback(library) { library.preview.status.value?.playing == true }
            val pausedAt = pausedQueuePosition(library)
            awaitPlayback(library) { controller.mediaMetadata.title == "Sample track" && controller.isPlaying }
            val jumps = mutableListOf<Long>()
            ui.runOnIdle {
                controller.addListener(object : androidx.media3.common.Player.Listener {
                    override fun onPositionDiscontinuity(oldPosition: androidx.media3.common.Player.PositionInfo,
                                                         newPosition: androidx.media3.common.Player.PositionInfo, reason: Int) {
                        if (reason == androidx.media3.common.Player.DISCONTINUITY_REASON_SEEK) jumps.add(newPosition.positionMs)
                    }
                })
                library.preview.seek(0.5f)
            }
            awaitPlayback(library) { library.preview.status.value!!.position >= 6000L }
            ui.waitForIdle()
            assertTrue("System controls missed the in-app seek: " + jumps, jumps.any { it in 5900L..6300L })
            val audition = ui.runOnIdle {
                assertNull(session.player.currentMediaItem?.localConfiguration)
                assertFalse(controller.isCommandAvailable(androidx.media3.common.Player.COMMAND_CHANGE_MEDIA_ITEMS))
                controller.pause()
                controller.seekTo(4500)
                session.player
            }
            awaitPlayback(library) { library.preview.status.value?.let { !it.playing && it.position == 4500L } == true }
            ui.runOnIdle { controller.play() }
            awaitPlayback(library) { library.preview.status.value?.playing == true && controller.isPlaying }
            ui.runOnIdle { controller.seekToNext() }
            awaitPlayback(library) { library.preview.status.value?.let { it.index == 1 && it.playing } == true }
            ui.runOnIdle {
                assertEquals("Second track", session.player.mediaMetadata.title)
                assertFalse(library.player.playWhenReady)
                assertEquals(pausedAt, library.player.currentPosition)
            }
            dismissDialogWithBack()
            awaitPlayback(library) { controller.currentMediaItem?.mediaId == queue.currentMediaItem?.mediaId }
            ui.runOnIdle {
                assertTrue(session.player === queue)
                audition.play()
                audition.seekTo(8000)
                assertFalse(library.player.playWhenReady)
                assertEquals(pausedAt, library.player.currentPosition)
                controller.play()
            }
            awaitPlayback(library) { library.player.isPlaying }
            assertEquals(listOf("start:1"), server.events.filter { it.startsWith("start:") })
            assertTrue(server.counted.isEmpty())
        } finally {
            ui.runOnIdle {
                androidx.media3.session.MediaController.releaseFuture(connecting)
                controls.cancel()
                session.release()
            }
        }
    }

    @Test @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun remotePreviewKeepsControlsAndFocusOnTheLastTrack() {
        capturePhone = captureDirectory != null
        server.fullSamples = true
        val library = weeklyPreview(true)
        startPreviewRemote()
        downTo("Details", 4)
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        awaitPlayback(library) { server.sampleRequests.get() == 1 }
        server.finishSample(wave())
        awaitPlayback(library) { library.preview.status.value?.playing == true }
        fun remote(key: Key) {
            ui.onNode(isDialog()).performKeyInput { pressKey(key) }
            ui.waitForIdle()
        }
        val last = hasText("8 · Sample 8") and isFocused()
        repeat(12) {
            if (ui.onAllNodes(last).fetchSemanticsNodes().isEmpty()) remote(Key.DirectionDown)
        }
        ui.onNode(last).assertIsDisplayed()
        remote(Key.DirectionCenter)
        awaitPlayback(library) { library.preview.status.value?.let { it.index == 7 && it.playing } == true }
        capture("sample-tv-last")
        ui.onNode(last).assertIsDisplayed()
        ui.onNodeWithText("Sample 8").assertIsDisplayed()
        ui.onNodeWithText("Pause").assertIsDisplayed()
        ui.onNodeWithText("−5s").assertIsDisplayed()
        ui.onNodeWithText("+5s").assertIsDisplayed()
        remote(Key.MediaPlayPause)
        awaitPlayback(library) { library.preview.status.value?.playing == false }
        ui.onNodeWithText("Play").assertIsDisplayed()
        ui.onNode(last).assertIsDisplayed()
        remote(Key.MediaFastForward)
        awaitPlayback(library) { (library.preview.status.value?.position ?: 0) >= 5000 }
        remote(Key.DirectionCenter)
        awaitPlayback(library) { library.preview.status.value?.let { it.playing && it.index == 7 && it.position < 2000 } == true }
        ui.onNode(last).assertIsDisplayed()
        assertEquals(listOf("audition", "first"), server.sampleModes)
        assertEquals("Replay should use the prepared clip", 2, server.sampleRequests.get())
        dismissDialogWithBack()
        ui.onNodeWithText("Preview").assertIsFocused()
        assertEquals(2, server.sampleRequests.get())
        assertEquals(2000L, library.player.currentPosition)
        assertTrue(server.events.isEmpty())
    }

    @Test fun remotePreviewSelectsHighlightedSongByAlbumPosition() {
        server.multipleSamples = true
        val library = weeklyPreview(true)
        downTo("Details", 4)
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        awaitPlayback(library) { server.sampleRequests.get() == 1 }
        server.finishSample(wave())
        awaitPlayback(library) { library.preview.status.value?.playing == true }
        assertEquals(listOf("audition"), server.sampleModes)
        val highlight = hasText("7 · Second track · Best known · Guest") and isFocused()
        repeat(6) {
            if (ui.onAllNodes(highlight).fetchSemanticsNodes().isEmpty()) {
                ui.onNode(isDialog()).performKeyInput { pressKey(Key.DirectionDown) }
                ui.waitForIdle()
            }
        }
        ui.onNode(highlight).assertIsDisplayed().performKeyInput { pressKey(Key.DirectionCenter) }
        awaitPlayback(library) { library.preview.status.value?.let { it.index == 1 && it.playing } == true }
        dismissDialogWithBack()
        ui.onNodeWithText("Preview").assertIsFocused()
        assertEquals(2, server.sampleRequests.get())
        assertEquals(2000L, library.player.currentPosition)
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneWeeklyPreviewWaitsForAudioBeforePausingAnActiveSong() {
        val library = weeklyPreview(false)
        ui.runOnIdle { library.resume() }
        awaitPlayback(library) { library.player.isPlaying && "start:1" in server.events }
        ui.onNodeWithText("Preview").performTouchInput { click() }
        awaitPlayback(library) { server.sampleRequests.get() == 1 }
        assertTrue(library.player.isPlaying)
        server.finishSample(wave())
        awaitPlayback(library) { library.preview.status.value?.playing == true }
        assertFalse(library.player.playWhenReady)
        val pausedAt = library.player.currentPosition
        ui.onNodeWithText("Resume queue").performTouchInput { click() }
        awaitPlayback(library) { library.player.isPlaying }
        assertNull(library.preview.status.value)
        assertTrue(library.player.currentPosition >= pausedAt)
        assertEquals(listOf("start:1"), server.events.filter { it.startsWith("start:") })
        assertTrue(server.counted.isEmpty())
    }

    @Test fun remoteDailyMixRepeatedSongSkipsPreviewAndMarksOnlySelectedRow() {
        server.discoverDocument = """{"sections":[{"key":"daily_mixes","content":{"shape":"mixes","mixes":[
            {"id":"daily-1","name":"Morning","tracks":[
            {"local_track_id":"1","title":"Opening","artist_name":"Band","file_format":"wav","duration_seconds":12},
            {"title":"Preview only","artist_name":"Band"},
            {"local_track_id":"1","title":"Reprise","artist_name":"Band","file_format":"wav","duration_seconds":12},
            {"local_track_id":"2","title":"Finale","artist_name":"Band","file_format":"wav","duration_seconds":12}]}]}}]}"""
        lateinit var library: LibraryPlayer
        launchLibrary(true) { library = it; serveAudio(it, wave(), java.util.concurrent.CopyOnWriteArrayList()) }
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        downTo("Morning", 5)
        press(Key.DirectionCenter)
        downTo("Reprise", 9)
        press(Key.DirectionCenter)
        awaitPlayback(library) { library.player.isPlaying && library.player.currentMediaItemIndex == 1 }
        ui.onNode(hasText("Reprise") and isSelected()).assertExists()
        ui.onNode(hasText("Opening") and isSelected()).assertDoesNotExist()
        assertEquals(listOf("1", "1", "2"), library.queue.map { it.id })
        assertTrue(server.previews.isEmpty())
        ui.runOnIdle { library.next() }
        awaitPlayback(library) { library.player.isPlaying && library.current?.id == "2" }
        ui.onNode(hasText("Finale") and isSelected()).assertExists()
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneHomeRepeatedSongStartsAtTappedOccurrence() {
        val owner = runBlocking { server.client("otohari").link("Phone") {}.homeKey() }
        ui.activity.getSharedPreferences("home", 0).edit().putString("$owner.shelves", "favorite_tracks")
            .putBoolean("$owner.recent", false).apply()
        server.favorites = """{"items":[
            {"id":"1","title":"Opening","artist_name":"Band","album_id":"record01","album_title":"Album","file_format":"wav","duration_seconds":12},
            {"id":"1","title":"Reprise","artist_name":"Band","album_id":"record01","album_title":"Album","file_format":"wav","duration_seconds":12},
            {"id":"2","title":"Finale","artist_name":"Band","album_id":"record01","album_title":"Album","file_format":"wav","duration_seconds":12}]}"""
        lateinit var library: LibraryPlayer
        launchLibrary(false) { library = it; serveAudio(it, wave(), java.util.concurrent.CopyOnWriteArrayList()) }
        ui.waitUntilExactlyOneExists(hasText("Reprise"), 5000)
        ui.onNodeWithText("Reprise").performScrollTo().performClick()
        awaitPlayback(library) { library.player.isPlaying }
        ui.runOnIdle {
            assertEquals(listOf("1", "1", "2"), library.queue.map { it.id })
            assertEquals(1, library.player.currentMediaItemIndex)
            library.next()
        }
        awaitPlayback(library) { library.player.isPlaying && library.current?.id == "2" }
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phonePlaylistSongWithOnlyReleaseGroupCoverPlaysWithArtwork() {
        server.sampleCovers["group01"] = sampleCover(1)
        server.artistCapture = mapOf(
            "/dn/api/v3/playlists" to """{"playlists":[{"id":"list1","name":"Echoes","track_count":1}]}""",
            "/dn/api/v3/smart-playlists" to "[]",
            "/dn/api/v3/playlists/list1" to """{"id":"list1","name":"Echoes","tracks":[
                {"id":"entry","source_type":"local","library_file_id":"1","track_name":"Signal",
                "artist_name":"Band","album_name":"Album","duration_seconds":12,
                "cover_url":"/api/v3/covers/release-group/group01?size=250"}]}"""
        )
        lateinit var library: LibraryPlayer
        launchLibrary(false) { library = it; serveAudio(it, wave(), java.util.concurrent.CopyOnWriteArrayList()) }
        ui.onNodeWithText("Library").performClick()
        ui.onAllNodes(hasText("Playlists") and hasClickAction()).onFirst().performClick()
        ui.waitUntilExactlyOneExists(hasText("Echoes"), 5000)
        ui.onNodeWithText("Echoes").performClick()
        ui.waitUntilExactlyOneExists(hasText("Signal"), 5000)
        ui.onNodeWithText("Signal").performScrollTo().performClick()
        awaitPlayback(library) { library.player.isPlaying && library.current?.id == "1" }
        ui.runOnIdle {
            assertTrue(library.current!!.albumId.isEmpty())
            assertNotNull(library.player.currentMediaItem?.mediaMetadata?.artworkUri)
        }
        fun awaitArt() = ui.waitUntil(5000) {
            ui.onAllNodes(hasText("♫"), useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
        }
        awaitArt()
        capture("playlist-song-mini")
        expandPlayer()
        ui.waitForIdle()
        awaitArt()
        capture("playlist-song-now-playing")
        val loaded = CompletableDeferred<Boolean>()
        ui.runOnIdle {
            CoroutineScope(Dispatchers.Main).launch {
                val track = library.current!!
                loaded.complete(library.currentArtwork(track.artworkId) != null && library.queueThumbnail(track) != null)
            }
        }
        awaitPlayback(library) { loaded.isCompleted }
        assertTrue(runBlocking { loaded.await() })
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phonePlaylistRepeatedSongUpdatesOnlyItsOwnMarker() {
        val songs = listOf("1", "1", "2").mapIndexed { i, id ->
            """{"id":"entry$i","source_type":"local","library_file_id":"$id","track_name":"Song $id",
                "artist_name":"Band","album_id":"record01","album_name":"Album","duration_seconds":12}"""
        }
        server.artistCapture = mapOf(
            "/dn/api/v3/playlists" to """{"playlists":[{"id":"list1","name":"Echoes","track_count":3}]}""",
            "/dn/api/v3/smart-playlists" to "[]",
            "/dn/api/v3/playlists/list1" to """{"id":"list1","name":"Echoes","tracks":$songs}"""
        )
        lateinit var library: LibraryPlayer
        launchLibrary(false) { library = it; serveAudio(it, wave(), java.util.concurrent.CopyOnWriteArrayList()) }
        ui.onNodeWithText("Library").performClick()
        ui.onAllNodes(hasText("Playlists") and hasClickAction()).onFirst().performClick()
        ui.waitUntilExactlyOneExists(hasText("Echoes"), 5000)
        ui.onNodeWithText("Echoes").performClick()
        val first = ui.onNode(hasText("Song 1") and hasText("1"))
        val second = ui.onNode(hasText("Song 1") and hasText("2"))
        second.performScrollTo().performTouchInput { longClick() }
        ui.onNodeWithText("1 selected").assertIsDisplayed()
        val repeated = ui.onAllNodesWithContentDescription("Song 1")
        repeated.assertCountEquals(2)
        repeated[0].assertIsNotSelected()
        repeated[1].assertIsSelected()
        repeated[0].performClick()
        ui.onNodeWithText("2 selected").assertIsDisplayed()
        ui.onNodeWithContentDescription("Cancel selection").performClick()
        assertTrue(library.queue.isEmpty())
        second.performScrollTo().performClick()
        awaitPlayback(library) { library.player.isPlaying && library.player.currentMediaItemIndex == 1 }
        first.assertIsNotSelected()
        second.assertIsSelected()
        first.performClick()
        awaitPlayback(library) { library.player.isPlaying && library.player.currentMediaItemIndex == 0 }
        first.assertIsSelected()
        second.assertIsNotSelected()
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneMissingPlaylistRowPreviewsWithoutMovingTheQueue() = missingPlaylistRow(false)

    @Test fun remoteMissingPlaylistRowPreviewsWithoutMovingTheQueue() = missingPlaylistRow(true)

    private fun missingPlaylistRow(tv: Boolean) {
        capturePhone = captureDirectory != null && !tv
        server.offerSample = true
        server.artistCapture = mapOf(
            "/dn/api/v3/playlists" to """{"playlists":[{"id":"list1","name":"Echoes","track_count":3}]}""",
            "/dn/api/v3/smart-playlists" to "[]",
            "/dn/api/v3/playlists/list1" to """{"id":"list1","name":"Echoes","tracks":[
                {"id":"first","source_type":"local","library_file_id":"1","track_name":"Opening","artist_name":"River","duration_seconds":12},
                {"id":"gap","source_type":"","track_name":"Missing song","artist_name":"Band","album_name":"After Hours"},
                {"id":"repeat","source_type":"local","library_file_id":"1","track_name":"Reprise","artist_name":"River","duration_seconds":12}]}"""
        )
        lateinit var library: LibraryPlayer
        launchLibrary(tv) { library = it; serveAudio(it, wave(), java.util.concurrent.CopyOnWriteArrayList()) }
        fun activate(label: String) {
            val action = hasText(label) and hasClickAction()
            ui.waitUntilAtLeastOneExists(action, 5000)
            val node = ui.onAllNodes(action).onFirst()
            if (tv) { node.requestFocus(); press(Key.DirectionCenter) } else node.performClick()
        }
        activate("Library")
        activate("Playlists")
        activate("Echoes")
        ui.waitUntilAtLeastOneExists(hasText("Missing song"), 5000)
        ui.onNodeWithText("Missing song").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Unavailable in DN", substring = true).assertIsDisplayed()
        assertTrue(server.previews.isEmpty())
        val later = if (tv) ui.onNodeWithText("3  Reprise") else ui.onNode(hasText("Reprise") and hasText("3"))
        later.performScrollTo()
        if (tv) { later.requestFocus(); press(Key.DirectionCenter) } else later.performClick()
        awaitPlayback(library) { library.player.isPlaying && library.player.currentMediaItemIndex == 1 }
        val preview = ui.onNodeWithContentDescription("Preview Missing song")
        preview.performScrollTo()
        if (tv) { preview.requestFocus(); press(Key.DirectionCenter) } else preview.performClick()
        awaitPlayback(library) { server.sampleRequests.get() == 1 }
        server.finishSample(wave())
        awaitPlayback(library) { library.preview.status.value?.playing == true }
        assertEquals(listOf("Band/Missing song"), server.previews)
        dismissDialogWithBack()
        if (tv) preview.assertIsFocused() else capture("playlist-missing")
        assertEquals(listOf("1", "1"), library.queue.map { it.id })
        assertEquals(1, library.player.currentMediaItemIndex)
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phonePlaylistRequestsConfirmBeforeSending() = playlistReview(false)
    @Test fun remotePlaylistRequestsConfirmBeforeSending() = playlistReview(true)
    @Test fun phonePlaylistRequestsStayHiddenOnPlay() = playlistReview(false, play = true)

    private fun playlistReview(tv: Boolean, play: Boolean = false) {
        if (play) playPolicy = { "Play" }
        capturePhone = captureDirectory != null && !tv
        server.artistCapture = mapOf(
            "/dn/api/v3/playlists" to """{"playlists":[{"id":"list1","name":"Echoes","track_count":1}]}""",
            "/dn/api/v3/smart-playlists" to "[]",
            "/dn/api/v3/playlists/list1" to """{"id":"list1","name":"Echoes","kind":"own","is_redacted":false,
                "can_edit":true,"is_owner":true,"updated_at":77,"track_count":1,"tracks":[
                {"id":"gap","position":0,"source_type":"","track_name":"Missing song","artist_name":"Band","album_name":"After Hours"}]}""",
            "/dn/api/v3/playlists/list1/request-state" to """{"entries":[{"entry_id":"gap","state":"requestable"}],"requestable_albums":1}"""
        )
        launchLibrary(tv)
        fun activate(label: String) {
            val action = hasText(label) and hasClickAction()
            ui.waitUntilAtLeastOneExists(action, 5000)
            val node = ui.onAllNodes(action).onFirst()
            if (tv) {
                node.requestFocus()
                node.performKeyInput { pressKey(Key.DirectionCenter) }
                ui.waitForIdle()
            } else node.performClick()
        }
        activate("Library")
        activate("Playlists")
        activate("Echoes")
        ui.waitUntilAtLeastOneExists(hasText("Missing song"), 5000)
        if (play) {
            ui.onNodeWithText("Review missing songs").assertDoesNotExist()
            assertTrue(server.missingRequests.isEmpty())
            return
        }
        activate("Review missing songs")
        ui.waitUntilAtLeastOneExists(hasText("Request missing albums (1)"), 5000)
        if (!tv) capture("playlist-requests")
        activate("Request album")
        activate("Cancel")
        assertTrue(server.missingRequests.isEmpty())
        activate(if (tv) "Request song" else "Request missing albums (1)")
        assertTrue(server.missingRequests.isEmpty())
        activate("Send request")
        val receipt = if (tv) "Song awaiting approval" else "1 album requested · Awaiting approval"
        ui.waitUntilAtLeastOneExists(hasText(receipt), 5000)
        val path = if (tv) "tracks/gap/request-song" else "request-missing"
        assertEquals(listOf("/dn/api/v3/playlists/list1/$path"), server.missingRequests)
        activate("Back")
        ui.waitUntilAtLeastOneExists(hasText("Missing song"), 5000)
    }

    private fun pressDialog(key: Key) {
        ui.onNode(isDialog()).performKeyInput { pressKey(key) }
        ui.waitForIdle()
    }

    @Test fun remoteDailyMixQueuesBatchAndSelectedTracks() {
        val player = pausedAutoplay(true)
        morningWithCovers()
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        downTo("Morning", 5)
        press(Key.DirectionCenter)
        downTo("Play", 4)
        repeat(2) { press(Key.DirectionRight) }
        fun options() {
            ui.onNode(hasText("More") and isFocused()).assertIsDisplayed()
            press(Key.DirectionCenter)
            ui.waitUntilExactlyOneExists(hasText("Select tracks") and isFocused(), 3000)
        }
        options()
        repeat(3) { pressDialog(Key.DirectionDown) }
        ui.onNodeWithText("Add to queue").assertIsFocused()
        pressDialog(Key.DirectionCenter)
        assertEquals(listOf("1", "1", "2"), player.queue.map { it.id })
        options()
        pressDialog(Key.DirectionCenter)
        ui.waitUntilExactlyOneExists(hasText("○  Morning song") and isFocused(), 3000)
        press(Key.DirectionDown)
        ui.onNodeWithText("○  Next").assertIsFocused()
        press(Key.DirectionCenter)
        ui.onNodeWithText("✓  Next").assertIsFocused()
        press(Key.DirectionRight)
        downTo("Actions", 4)
        press(Key.DirectionCenter)
        downTo("Play next", 3)
        press(Key.DirectionCenter)
        assertEquals(listOf("1", "2", "1", "2"), player.queue.map { it.id })
        assertEquals(2000L, player.player.currentPosition)
        assertFalse(player.player.playWhenReady)
        assertTrue(server.events.isEmpty())
    }

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun remoteDailyMixSongMenuReturnsToTheRowAndKeepsPausedPosition() {
        capturePhone = captureDirectory != null
        val player = pausedAutoplay(true)
        morningWithCovers()
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        downTo("Morning", 5)
        press(Key.DirectionCenter)
        downTo("Play", 4)
        downTo("Morning song", 3)
        press(Key.DirectionRight)
        press(Key.DirectionDown)
        press(Key.DirectionDown)
        ui.onNodeWithContentDescription("Preview Next").assertIsFocused()
        press(Key.DirectionRight)
        val target = ui.onNodeWithContentDescription("More actions · Next")
        fun openMenu() {
            target.assertIsFocused()
            press(Key.DirectionCenter)
            ui.waitUntilExactlyOneExists(hasText("Play next") and isFocused(), 3000)
        }
        openMenu()
        capture("tv-mix-actions")
        dismissDialogWithBack()
        ui.onNode(isDialog()).assertDoesNotExist()
        target.assertIsFocused()
        assertEquals(listOf("1"), player.queue.map { it.id })
        openMenu()
        repeat(2) { pressDialog(Key.DirectionDown) }
        ui.onNodeWithText("Add to queue").assertIsFocused()
        pressDialog(Key.DirectionCenter)
        target.assertIsFocused()
        assertEquals(listOf("1", "2"), player.queue.map { it.id })
        capture("tv-mix-queued")
        press(Key.DirectionLeft)
        ui.onNodeWithContentDescription("Preview Next").assertIsFocused()
        press(Key.DirectionUp)
        ui.onNodeWithContentDescription("Preview New song").assertIsFocused()
        press(Key.DirectionUp)
        ui.onNodeWithContentDescription("Preview Morning song").assertIsFocused()
        assertEquals(2000L, player.player.currentPosition)
        assertFalse(player.player.playWhenReady)
        assertEquals(0, server.sampleRequests.get())
        assertTrue(server.events.isEmpty())
    }

    @Test fun remoteDailyMixUsesDisplayedSlotAndRefreshesOnRequest() {
        launchLibrary(television = true)
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        downTo("Morning", 5)
        server.mix = "Evening"
        press(Key.DirectionCenter)
        ui.onNodeWithText("Morning song").assertIsDisplayed()
        ui.onNodeWithText("Evening song").assertDoesNotExist()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("Morning").assertIsFocused()
        moveTo("Settings", Key.DirectionUp)
        press(Key.DirectionDown)
        press(Key.DirectionLeft)
        ui.onNodeWithText("Refresh").assertIsFocused()
        press(Key.DirectionCenter)
        press(Key.DirectionUp)
        moveTo("Discover", Key.DirectionLeft)
        downTo("Evening", 8)
        press(Key.DirectionCenter)
        ui.onNodeWithText("Evening song").assertIsDisplayed()
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneDailyMixLibraryPreviewKeepsPausedQueue() = dailyMixLibraryPreview(false)

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun remoteDailyMixLibraryPreviewKeepsPausedQueue() = dailyMixLibraryPreview(true)

    private fun dailyMixLibraryPreview(tv: Boolean) {
        capturePhone = captureDirectory != null
        val player = pausedAutoplay(tv)
        morningWithCovers()
        server.librarySample = wave()
        val sample = ui.onNodeWithContentDescription("Preview Next")
        if (tv) {
            press(Key.DirectionRight)
            press(Key.DirectionCenter)
            downTo("Morning", 5)
            press(Key.DirectionCenter)
            downTo("Play", 4)
            downTo("Morning song", 3)
            press(Key.DirectionRight)
            press(Key.DirectionDown)
            press(Key.DirectionDown)
            sample.assertIsFocused()
        } else {
            ui.onNodeWithText("Discover").performClick()
            ui.onNodeWithText("Morning").performScrollTo().performClick()
            sample.performScrollTo()
        }
        ui.onNodeWithText("Near Sunset").assertIsDisplayed()
        server.holdDiscover = true
        if (tv) press(Key.DirectionCenter) else sample.performClick()
        awaitPlayback(player) { player.preview.status.value?.playing == true }
        ui.onNodeWithText("Library preview").assertIsDisplayed()
        assertEquals("Next", player.preview.status.value?.clips?.single()?.title)
        assertEquals(1, server.sampleRequests.get())
        capture(if (tv) "mix-library-tv" else "mix-library-phone")
        if (tv) ui.onNodeWithText("Close").assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        else ui.onNodeWithText("Close").performClick()
        ui.waitForIdle()
        if (tv) sample.assertIsFocused()
        ui.runOnIdle {
            assertNull(player.preview.status.value)
            assertEquals(listOf("1"), player.queue.map { it.id })
            assertEquals(2000L, player.player.currentPosition)
            assertFalse(player.player.playWhenReady)
            assertTrue(server.events.isEmpty())
            assertTrue(server.previews.isEmpty())
        }
    }

    private fun morningWithCovers() {
        server.discoverDocument = """{"sections":[{"key":"daily_mixes","content":{"shape":"mixes","mixes":[
            {"id":"daily-1","name":"Morning","tracks":[
            {"local_track_id":"1","title":"Morning song","artist_name":"Band","file_format":"wav","duration_seconds":12,
             "album":{"title":"Sunrise","local_id":"record01","in_library":true}},
            {"kind":"new","recording_mbid":"11111111-1111-4111-8111-111111111111","title":"New song","artist_name":"Another band","reason":{"line":"Near Sunset"},
             "album":{"title":"Rare","musicbrainz_id":"22222222-2222-4222-8222-222222222222"}},
            {"local_track_id":"2","title":"Next","artist_name":"Orchestra","file_format":"wav","duration_seconds":12,
             "album":{"title":"Overture","local_id":"record02","in_library":true}}]}]}}]}"""
        server.sampleCovers["record01"] = sampleCover(0)
        server.sampleCovers["22222222-2222-4222-8222-222222222222"] = sampleCover(1)
        server.sampleCovers["record02"] = sampleCover(2)
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun dailyMixTVShowsTheLibraryAndRecommendationColumns() {
        capturePhone = captureDirectory != null
        focusMixRecommendation()
        ui.onNodeWithText("2 tracks").assertDoesNotExist()
        ui.onNodeWithText("2 in library · 1 new").assertIsDisplayed()
        capture("daily-mix-tv")
        verifyRemotePreviewActions()
    }

    private fun focusMixRecommendation() {
        morningWithCovers()
        launchLibrary(television = true)
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        downTo("Morning", 5)
        ui.onNodeWithText("2 in library · 1 new").assertIsDisplayed()
        press(Key.DirectionCenter)
        downTo("Play", 4)
        downTo("Morning song", 3)
        press(Key.DirectionRight)
        ui.onNodeWithContentDescription("Preview Morning song").assertIsFocused()
        press(Key.DirectionDown)
        ui.onNodeWithContentDescription("Preview New song").assertIsFocused()
    }

    @Test fun dailyMixPreviewWithRemoteLeavesTheQueueAlone() {
        focusMixRecommendation()
        verifyRemotePreviewActions()
    }

    private fun verifyRemotePreviewActions() {
        assertTrue(server.previews.isEmpty())
        press(Key.DirectionCenter)
        ui.onNodeWithText("No sample available for this selection.").assertIsDisplayed()
        assertEquals(listOf("Another band/New song"), server.previews)
        ui.onNodeWithText("Close").assertIsFocused()
        ui.onNode(isDialog()).performKeyInput { pressKey(Key.DirectionCenter) }
        ui.waitForIdle()
        ui.onNodeWithContentDescription("Preview New song").assertIsFocused()
        press(Key.DirectionRight)
        ui.onNodeWithText("Album").assertIsFocused()
        press(Key.DirectionCenter)
        ui.onNodeWithText("Rare").assertIsDisplayed()
        ui.onNode(hasText("Back") and isFocused()).assertIsDisplayed()
        ui.onNode(isDialog()).performKeyInput { pressKey(Key.DirectionCenter) }
        ui.waitForIdle()
        ui.onNodeWithText("Album").assertIsFocused()
        press(Key.DirectionLeft)
        ui.onNodeWithContentDescription("Preview New song").assertIsFocused()
        press(Key.DirectionLeft)
        ui.onNodeWithContentDescription("Request song New song").assertIsFocused()
        press(Key.DirectionCenter)
        ui.onNode(hasText("Cancel") and hasAnyAncestor(isDialog())).assertIsFocused()
        ui.onNode(isDialog()).performKeyInput { pressKey(Key.DirectionCenter) }
        ui.waitForIdle()
        assertTrue(server.songRequests.isEmpty())
        assertTrue(server.events.isEmpty())
    }

    @Test fun dailyMixWithNoPlayableSongsReturnsToAlbumWithRemote() {
        server.discoverDocument = """{"sections":[{"key":"daily_mixes","content":{"shape":"mixes","mixes":[
            {"id":"slot","name":"Fresh","tracks":[
            {"title":"Deep cut","artist_name":"Artist","album":{"title":"Owned","local_id":"disc","in_library":true}}]}]}}]}"""
        launchLibrary(television = true)
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        downTo("Fresh", 5)
        press(Key.DirectionCenter)
        ui.onNodeWithText("0 in library · 1 new").assertIsDisplayed()
        ui.onNodeWithText("Play").assertDoesNotExist()
        ui.onNodeWithText("Shuffle").assertDoesNotExist()
        downTo("Preview", 6)
        press(Key.DirectionRight)
        ui.onNodeWithContentDescription("Open Owned").assertIsFocused()
        press(Key.DirectionCenter)
        ui.onNodeWithText("Owned").assertIsDisplayed()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithContentDescription("Open Owned").assertIsFocused()
        assertTrue(server.previews.isEmpty())
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun dailyMixTouchMapsSelectionPastARecommendation() {
        capturePhone = captureDirectory != null
        morningWithCovers()
        lateinit var player: LibraryPlayer
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        val audio = wave()
        launchLibrary(television = false) { player = it; serveAudio(it, audio, requests) }
        ui.onNodeWithText("Discover").performTouchInput { click() }
        ui.onNodeWithText("Morning").performScrollTo().assertIsDisplayed()
        capture("discover-mix")
        server.holdDiscover = true
        ui.onNodeWithText("Morning").performTouchInput { click() }
        ui.onNodeWithText("New song").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Back to Discover").assertIsDisplayed()
        ui.onNodeWithText("Pin to Home").assertIsDisplayed().performClick()
        ui.onNodeWithText("Unpin from Home").assertIsDisplayed().performClick()
        ui.onNodeWithText("More for Morning song").assertIsDisplayed()
        ui.onNodeWithText("2 in library · 1 new").assertIsDisplayed()
        ui.onNodeWithText("2 tracks").assertDoesNotExist()
        capture("daily-mix")
        ui.onNodeWithText("More for Morning song").performTouchInput { click() }
        ui.onNodeWithText("Play next").assertExists()
        ui.onNodeWithText("Close").performClick()
        ui.waitForIdle()
        assertTrue(server.events.isEmpty())
        val request = ui.onNodeWithContentDescription("Request song New song")
        request.performScrollTo().performTouchInput { click() }
        ui.onNode(hasText("Cancel") and hasAnyAncestor(isDialog())).performClick()
        assertTrue(server.songRequests.isEmpty())
        request.performClick()
        ui.onNode(hasText("Request") and hasAnyAncestor(isDialog())).performClick()
        ui.onNodeWithText("Requested").assertExists()
        request.assertDoesNotExist()
        val body = server.songRequests.single()
        assertEquals("11111111-1111-4111-8111-111111111111", body.getString("recording_mbid"))
        assertEquals("22222222-2222-4222-8222-222222222222", body.getString("release_group_mbid"))
        assertFalse(body.has("release_mbid"))
        assertTrue(server.events.isEmpty())
        ui.onNodeWithText("Next").performScrollTo().performTouchInput { click() }
        awaitPlayback(player) { player.player.isPlaying && "start:2" in server.events }
        assertEquals(listOf("1", "2"), player.queue.map { it.id })
        assertEquals(1, player.player.currentMediaItemIndex)
        assertTrue(server.previews.isEmpty())
        assertFalse("start:1" in server.events)
    }

    private fun playingStation(firstPlan: String?, television: Boolean = true,
                               language: AppLanguage = AppLanguage.en): LibraryPlayer {
        val account = runBlocking { server.client(if (television) "otohari-tv" else "otohari").link("Test") {} }
        val song = runBlocking { account.discover() }.single().tracks.first()
        val library = LibraryPlayer(ui.activity, account, rememberQueue = false)
        serveAudio(library, wave(), java.util.concurrent.CopyOnWriteArrayList())
        server.radioReply = firstPlan
        ui.setContent {
            DisposableEffect(library) { onDispose { library.release() } }
            CompositionLocalProvider(LocalLanguage provides InterfaceLanguage(language, language) {}) {
                MaterialTheme {
                    Column {
                        val status by library.stationStatus.collectAsState()
                        // The standard phone deck has its own station status. The TV
                        // artwork screen exposes retry and focus through NextPanel.
                        if (!television) StationControls(library)
                        else if (status != null) NextPanel(library, library.queue,
                            library.player.currentMediaItemIndex, {}, artworkBack = Modifier)
                    }
                }
            }
        }
        ui.runOnIdle { library.startStation(Station(requireNotNull(song.soundRadio)), listOf(song)) }
        awaitPlayback(library) { library.player.isPlaying && "start:1" in server.events && server.plans.get() == 1 }
        return library
    }

    private fun stationAtEnd(firstPlan: String?, television: Boolean = true,
                             language: AppLanguage = AppLanguage.en): LibraryPlayer {
        val library = playingStation(firstPlan, television, language)
        ui.runOnIdle { library.player.seekTo(11_500L) }
        awaitPlayback(library) { library.player.playbackState == androidx.media3.common.Player.STATE_ENDED }
        return library
    }

    @Test fun stationNextJoinsLoadingAndSkipsExactlyOnce() {
        val library = playingStation(null)
        ui.runOnIdle {
            repeat(2) {
                assertTrue(library.mediaKey(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT)))
            }
            assertEquals(1, server.plans.get())
            assertEquals("1", library.current?.id)
            server.radioReply = """{"tracks":[]}"""
            server.finishMix()
        }
        awaitPlayback(library) { library.queue.size == 2 }
        assertEquals("2", library.current?.id)
        awaitPlayback(library) { library.player.isPlaying && "start:2" in server.events }
        assertEquals(listOf("start:1", "stop:1", "start:2"), server.events.filterNot { it.startsWith("progress:") })
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun stationNextOnPausedPhoneRetriesFailureWithoutStartingAudio() {
        val library = playingStation("{", television = false)
        awaitPlayback(library) { library.stationStatus.value?.phase == StationPhase.Failed }
        ui.runOnIdle { library.toggle() }
        awaitPlayback(library) { !library.player.isPlaying }
        val transport = QueueTransport(library)
        ui.runOnIdle {
            server.radioReply = null
            assertTrue(transport.isCommandAvailable(androidx.media3.common.Player.COMMAND_SEEK_TO_NEXT))
            transport.seekToNextMediaItem()
            transport.seekToNext()
        }
        awaitPlayback(library) { server.plans.get() == 2 }
        server.finishMix()
        awaitPlayback(library) { library.queue.size == 2 }
        assertEquals("2", library.current?.id)
        assertEquals(0L, library.player.currentPosition)
        assertFalse(library.player.playWhenReady)
        assertFalse("start:2" in server.events)
        assertEquals(2, server.plans.get())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneSwipeStationNextFromRestoredTailDoesNotPlay() {
        capturePhone = true // Install the same motion host as the phone activity.
        val song = runBlocking { server.client().link("Phone") {}.discover() }.single().tracks.first()
        val station = app.otohari.core.StationResume(Station(requireNotNull(song.soundRadio)), true)
        lateinit var player: LibraryPlayer
        launchLibrary(false) { player = it }
        ui.runOnIdle {
            player.setAutoplay(false)
            player.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Saved", 1),
                app.otohari.core.QueueSnapshot(listOf(song), 0, 2000, 0, null, station = station))
        }
        ui.onNodeWithContentDescription("Next track").assertIsEnabled()
        assertEquals(0, server.plans.get())
        ui.runOnIdle { assertTrue(player.canRequestStationNext) }
        ui.onNodeWithText(song.title).performTouchInput {
            down(center)
            moveBy(androidx.compose.ui.geometry.Offset(-150f, 0f))
        }
        capture("station-mini-swipe")
        ui.onRoot().performTouchInput { up() }
        ui.waitForIdle()
        ui.waitUntil(5000) { server.plans.get() == 1 }
        ui.onNodeWithText("Loading more songs…").assertIsDisplayed()
        capture("station-mini-loading")
        assertEquals(2000L, player.player.currentPosition)
        server.finishMix()
        awaitPlayback(player) { player.stationStatus.value?.phase != StationPhase.Loading }
        assertEquals(StationPhase.Ready, player.stationStatus.value?.phase)
        assertEquals(listOf("1", "2"), player.queue.map { it.id })
        assertEquals("2", player.current?.id)
        ui.onNodeWithText("Late mix").assertIsDisplayed()
        ui.onNodeWithText("Loading more songs…").assertDoesNotExist()
        ui.onNodeWithText("Navigation").assertDoesNotExist()
        assertEquals(0L, player.player.currentPosition)
        assertFalse(player.player.playWhenReady)
        assertTrue(server.events.isEmpty())
        ui.runOnIdle { player.finishStation() }
        ui.onNodeWithContentDescription("Next track").assertIsNotEnabled()
    }

    @Test fun stationNextSeekCancelsOnlyTheAdvance() {
        val library = playingStation(null)
        ui.runOnIdle {
            library.next()
            library.seekPosition(3200)
            server.finishMix()
        }
        awaitPlayback(library) { library.queue.size == 2 }
        assertEquals("1", library.current?.id)
        assertTrue(library.player.currentPosition >= 3100L)
        assertTrue(library.player.playWhenReady)
        assertFalse("start:2" in server.events)
    }

    @Test fun stationNextAfterAnEmptyPlanDoesNotLeakIntoRetry() {
        val library = playingStation("{")
        awaitPlayback(library) { library.stationStatus.value?.phase == StationPhase.Failed }
        ui.runOnIdle { library.toggle() }
        awaitPlayback(library) { !library.player.isPlaying }
        ui.runOnIdle {
            server.radioReply = """{"tracks":[]}"""
            library.next()
        }
        awaitPlayback(library) { library.stationStatus.value?.phase == StationPhase.Exhausted }
        ui.runOnIdle {
            server.radioReply = null
            library.steer()
            server.finishMix()
        }
        awaitPlayback(library) { library.queue.size == 2 }
        assertEquals("1", library.current?.id)
        assertFalse(library.player.playWhenReady)
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneWidgetStationNextCannotSkipAReplacementWithTheSameSong() {
        val library = playingStation(null, television = false)
        var view: WidgetControls.Display? = null
        val widget = WidgetControls { view = it }
        val binding = ui.runOnIdle {
            library.setAutoplay(false)
            widget.followQueue(library, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate))
        }
        try {
            ui.runOnIdle {
                assertTrue(view!!.canNext)
                val command = view!!.action(WidgetControls.Command.Next)
                widget.receive(command)
                library.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Replacement", 1),
                    app.otohari.core.QueueSnapshot(listOf(requireNotNull(library.current)), 0, 3400, 0, null))
                widget.receive(command)
                server.finishMix()
            }
            awaitPlayback(library) { view?.canNext == false && library.stationStatus.value == null }
            ui.runOnIdle {
                assertEquals(listOf("1"), library.queue.map { it.id })
                assertEquals(3400L, library.player.currentPosition)
                assertFalse(library.player.playWhenReady)
                assertEquals(1, server.plans.get())
                assertFalse("start:2" in server.events)
            }
        } finally {
            ui.runOnIdle { binding.close() }
        }
    }

    @Test fun remoteStationNextAfterEndRetriesAndCuesWithoutPlay() {
        val library = stationAtEnd("{")
        ui.runOnIdle {
            server.radioReply = null
            repeat(2) { assertTrue(library.mediaKey(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT))) }
        }
        awaitPlayback(library) { server.plans.get() == 2 }
        server.finishMix()
        awaitPlayback(library) { library.current?.id == "2" }
        assertEquals(2, server.plans.get())
        assertFalse(library.player.playWhenReady)
        assertEquals(0L, library.player.currentPosition)
        assertEquals(listOf("start:1", "stop:1"), server.events.filterNot { it.startsWith("progress:") })
    }

    @Test fun stationNextCancelledByPauseDoesNotMoveWhenResultsArrive() {
        val library = playingStation(null)
        ui.runOnIdle {
            library.next()
            library.toggle()
        }
        val position = pausedQueuePosition(library)
        server.finishMix()
        awaitPlayback(library) { library.queue.size == 2 }
        assertEquals("1", library.current?.id)
        assertEquals(position, library.player.currentPosition)
        assertFalse(library.player.playWhenReady)
        assertFalse("start:2" in server.events)
    }

    @Test fun stationRetryAfterEndCuesNewSongUntilPlay() {
        val library = stationAtEnd("{")
        assertEquals(StationPhase.Failed, library.stationStatus.value?.phase)
        ui.runOnIdle { assertNull(library.manualQueueID) }
        server.radioReply = null
        ui.onNodeWithText("Waiting for more tracks").assertDoesNotExist()
        ui.onNodeWithText("Back to artwork").requestFocus()
        downTo("Retry loading songs", 2)
        press(Key.DirectionCenter)
        ui.onNodeWithText("Loading more songs…").assertIsDisplayed()
        ui.onNodeWithText("Back to artwork").assertIsFocused()
        server.finishMix()
        awaitPlayback(library) { library.queue.size == 2 }
        assertFalse(library.player.playWhenReady)
        assertEquals("2", library.current?.id)
        assertEquals(0L, library.player.currentPosition)
        assertFalse("start:2" in server.events)
        ui.runOnIdle { library.resume() }
        awaitPlayback(library) { library.player.isPlaying && "start:2" in server.events }
        assertEquals(listOf("start:1", "stop:1", "start:2"), server.events.filterNot { it.startsWith("progress:") })
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun stationExhaustedAtEndDoesNotReplayWhenRetried() {
        val library = stationAtEnd("""{"tracks":[]}""", television = false)
        assertEquals(StationPhase.Exhausted, library.stationStatus.value?.phase)
        server.radioReply = null
        ui.onNodeWithText("No more matches").assertIsDisplayed()
        ui.onNodeWithContentDescription("Try again").assertIsDisplayed().performTouchInput { click() }
        server.finishMix()
        awaitPlayback(library) { library.queue.size == 2 }
        assertEquals("2", library.current?.id)
        assertFalse(library.player.playWhenReady)
        assertEquals(listOf("start:1", "stop:1"), server.events.filterNot { it.startsWith("progress:") })
    }

    @Test fun stationEmptyPlanCanBeCheckedAgainWithJapaneseRemoteControls() {
        val library = stationAtEnd("""{"tracks":[]}""", language = AppLanguage.ja)
        server.radioReply = null
        ui.onNodeWithText("ジャケットに戻る").requestFocus()
        downTo("他の曲を探す", 2)
        press(Key.DirectionCenter)
        ui.onNodeWithText("次の曲を読み込み中…").assertIsDisplayed()
        ui.onNodeWithText("ジャケットに戻る").assertIsFocused()
        server.finishMix()
        awaitPlayback(library) { library.queue.size == 2 }
        assertEquals("2", library.current?.id)
        assertFalse(library.player.playWhenReady)
        assertFalse("start:2" in server.events)
    }

    @Test fun stationPendingAcrossEndContinuesPlayback() {
        val library = stationAtEnd(null)
        assertEquals(StationPhase.Loading, library.stationStatus.value?.phase)
        server.finishMix()
        awaitPlayback(library) { library.player.isPlaying && "start:2" in server.events }
        assertEquals(listOf("start:1", "stop:1", "start:2"), server.events.filterNot { it.startsWith("progress:") })
    }

    @Test fun stationReplyAfterLeavingTVOnlyCuesNewSong() {
        val library = stationAtEnd(null)
        ui.runOnIdle { library.leaveTelevision() }
        server.finishMix()
        awaitPlayback(library) { library.queue.size == 2 }
        assertEquals("2", library.current?.id)
        assertFalse(library.player.playWhenReady)
        assertFalse("start:2" in server.events)
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun byEarPhoneSearchesAsYouTypeAndRejectsStaleSeeds() {
        val player = openByEar(false)
        val song = app.otohari.core.Track("held", "Held", "Band", "Record", "album", 12.0)
        ui.runOnIdle { player.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Earlier", 1),
            app.otohari.core.QueueSnapshot(listOf(song), 0, 2400, 0, null)) }
        ui.onNodeWithText("Sunset").performScrollTo().performClick()
        ui.onNodeWithText("Change song").performClick()
        val input = ui.onNode(hasSetTextAction())
        input.performTextReplacement(" R ")
        ui.mainClock.advanceTimeBy(500)
        assertTrue(server.soundSearches.isEmpty())
        input.performTextReplacement("Late seed")
        ui.mainClock.advanceTimeBy(400)
        assertEquals(listOf("Late seed"), server.soundSearches)
        server.filteredSongs = """{"items":[{"id":"fresh-seed","title":"River road","artist_name":"Band","album_id":"album","album_title":"Album"},
            {"id":"fresh-seed","title":"Duplicate","artist_name":"Band","album_id":"album","album_title":"Album"}]}"""
        input.performTextReplacement("Ri")
        input.performTextReplacement(" Rivers ")
        ui.mainClock.advanceTimeBy(400)
        server.finishSeed()
        ui.waitForIdle()
        assertEquals(listOf("Late seed", "Rivers"), server.soundSearches)
        ui.onNodeWithText("Obsolete result").assertDoesNotExist()
        ui.onNodeWithText("Duplicate").assertDoesNotExist()
        ui.onNodeWithText("River road").assertIsDisplayed()
        input.performImeAction()
        assertEquals(2, server.soundSearches.size)
        input.performTextClearance()
        ui.onNodeWithText("River road").assertDoesNotExist()
        ui.onNodeWithText("Back").performClick()
        ui.onNodeWithText("Sunset").assertIsDisplayed()
        assertEquals(1, server.similarReads.size)
        ui.onNodeWithText("Start radio").performScrollTo().performClick()
        awaitPlayback(player) { server.plans.get() == 1 }
        assertEquals("other", server.radioBodies.single().getString("seed_id"))
        ui.onNodeWithText("Change song").performClick()
        server.finishMix()
        input.performTextReplacement("Retry seed")
        ui.mainClock.advanceTimeBy(400)
        ui.onNodeWithText("Retry").performClick()
        ui.onNodeWithText("No library matches.").assertIsDisplayed()
        input.performTextReplacement("Rivers")
        input.performImeAction()
        ui.onNodeWithText("River road").performClick()
        ui.onNodeWithText("New match").assertIsDisplayed()
        assertEquals(2, server.similarReads.size)
        assertEquals("held", player.current?.id)
        assertEquals(2400L, player.player.currentPosition)
        assertFalse(player.player.playWhenReady)
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun byEarPhoneReturnsFromRadioToTheChosenComparison() {
        capturePhone = true
        val library = openByEar(false)
        val song = app.otohari.core.Track("1", "First signal", "Band", "Morning", "album", 12.0)
        ui.runOnIdle { library.play(listOf(song), 0) }
        awaitPlayback(library) { library.player.isPlaying && "start:1" in server.events }
        val queue = library.queueID
        server.artistCapture = listOf("seed", "other").associate { id ->
            "/dn/api/v3/library/tracks/$id/sound" to """{"measures":${List(200) { it % 11 }}}"""
        }
        val chart = "DN sound measurements on the same scale. Overlap shows where the two songs are alike."
        ui.onNodeWithText("Sunset").performScrollTo().performClick()
        ui.onNodeWithText("Compare sound").performScrollTo().performClick()
        ui.onNodeWithText(chart).performScrollTo().assertIsDisplayed()
        server.artistCapture = emptyMap()
        server.radioReply = """{"tracks":[{"in_library":true,"local_file_id":"2","track_name":"North","artist_name":"Band","duration_s":12}]}"""
        repeat(2) { pass ->
            ui.onNodeWithText("Browse radio").performClick()
            ui.onNodeWithText("Start station").assertIsDisplayed()
            ui.onNodeWithText("North").assertExists()
            assertEquals("other", server.radioBodies.last().getString("seed_id"))
            assertTrue(server.radioBodies.last().getBoolean("sound_only"))
            if (pass == 0) capture("ear-radio")
            if (pass == 0) ui.onNodeWithText("Back").performClick() else leadingDrag()
            ui.onNodeWithText("Hide comparison").assertIsDisplayed()
            ui.onNodeWithText(chart).assertIsDisplayed()
            assertEquals(1, server.similarReads.size)
            assertEquals(queue, library.queueID)
        }
        ui.onNodeWithText("Back").performClick()
        ui.onNodeWithText("By ear").performClick()
        ui.onNodeWithText("Compare sound").assertIsNotSelected()
        assertEquals(2, server.similarReads.size)
        assertEquals(listOf("start:1"), server.events.filter { it.startsWith("start:") })
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun byEarPhoneCanRetryANewRadioMixAndPlayItOnce() {
        capturePhone = true
        val library = openByEar(false)
        server.radioReply = """{"tracks":[{"in_library":true,"local_file_id":"2","track_name":"North","artist_name":"Band","duration_s":12}]}"""
        ui.onNodeWithText("Browse radio").performClick()
        ui.onNodeWithText("North").assertIsDisplayed()
        ui.onNodeWithText("Pin station to Home").performClick()
        ui.onNodeWithText("Unpin station from Home").assertIsSelected()
        server.radioReply = "broken"
        ui.onNodeWithText("New radio mix").performClick()
        val failure = "Couldn’t refresh. Showing previous results."
        ui.onNodeWithText(failure).assertIsDisplayed()
        ui.onNodeWithText("North").assertIsDisplayed()
        ui.onNodeWithText("More for North").assertIsDisplayed()
        server.radioReply = """{"tracks":[{"in_library":true,"local_file_id":"1","track_name":"South","artist_name":"Band","duration_s":12}]}"""
        ui.onNodeWithText("New radio mix").performClick()
        ui.onNodeWithText(failure).assertDoesNotExist()
        ui.onNodeWithText("South").assertIsDisplayed()
        ui.onNodeWithText("North").assertDoesNotExist()
        assertEquals(3, server.radioBodies.size)
        server.radioBodies.drop(1).forEach { body ->
            assertEquals("2", body.getJSONArray("station_tracks").getJSONObject(0).getString("local_track_id"))
        }
        assertTrue(server.events.isEmpty())
        ui.onNodeWithText("Play this mix once").performClick()
        awaitPlayback(library) { library.player.isPlaying && "start:1" in server.events }
        assertEquals(listOf("South"), library.queue.map { it.title })
        assertNull(library.stationStatus.value)
    }

    @Test fun byEarRemoteNewMixKeepsTrackAndFocusOnFailure() {
        val player = openByEar(true)
        server.radioReply = """{"tracks":[{"in_library":true,"local_file_id":"2","track_name":"North","artist_name":"Band","duration_s":12}]}"""
        downTo("Play", 5)
        repeat(2) { press(Key.DirectionRight) }
        press(Key.DirectionCenter)
        downTo("Start station", 8)
        press(Key.DirectionRight)
        ui.onNodeWithText("New radio mix").assertIsFocused()
        server.radioReply = "broken"
        press(Key.DirectionCenter)
        ui.onNodeWithText("Couldn’t refresh. Showing previous results.").assertIsDisplayed()
        ui.onNodeWithText("North").assertExists()
        ui.onNodeWithText("New radio mix").assertIsFocused()
        server.radioReply = """{"tracks":[{"in_library":true,"local_file_id":"1","track_name":"South","artist_name":"Band","duration_s":12}]}"""
        press(Key.DirectionCenter)
        ui.onNodeWithText("South").assertExists()
        ui.onNodeWithText("North").assertDoesNotExist()
        ui.onNodeWithText("New radio mix").assertIsFocused()
        assertTrue(player.queue.isEmpty())
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun byEarPhonePlaysSelectedMatchAndReturnsToIt() {
        val library = openByEar(false)
        ui.onNodeWithText("Sunset").performScrollTo().performClick()
        ui.onNodeWithText("Play").performClick()
        awaitPlayback(library) { library.player.isPlaying && "start:other" in server.events }
        ui.onNodeWithContentDescription("Back to music").performClick()
        ui.mainClock.advanceTimeBy(500)
        ui.onNodeWithText("Change song").assertIsDisplayed()
        ui.onNode(hasText("Sunset") and isSelected()).assertIsDisplayed()
        assertEquals(1, server.similarReads.size)
        assertEquals(listOf("match", "other"), library.queue.map { it.id })
        assertEquals("other", library.current?.id)
        assertTrue(server.radioBodies.isEmpty())
    }

    @Test fun byEarRemotePlaysAndReturnsFocusToPlay() {
        val library = openByEar(true)
        downTo("Play", 5)
        press(Key.DirectionCenter)
        awaitPlayback(library) { library.player.isPlaying && "start:match" in server.events }
        ui.onNodeWithText("Back to music").assertIsDisplayed()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("Change song").assertIsDisplayed()
        ui.onNodeWithText("Play").assertIsFocused()
        assertEquals(1, server.similarReads.size)
        assertEquals(listOf("match", "other"), library.queue.map { it.id })
        assertEquals("match", library.current?.id)
        assertTrue(server.radioBodies.isEmpty())
    }

    @Test fun byEarRemoteReturnsToBrowseRadioWithFocus() {
        val player = openByEar(true)
        server.radioReply = """{"tracks":[{"in_library":true,"local_file_id":"2","track_name":"North","artist_name":"Band","duration_s":12}]}"""
        downTo("Play", 5)
        repeat(2) { press(Key.DirectionRight) }
        ui.onNodeWithText("Browse radio").assertIsFocused()
        press(Key.DirectionCenter)
        ui.onNodeWithText("Start station").assertExists()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("Browse radio").assertIsFocused()
        assertEquals(1, server.similarReads.size)
        assertTrue(player.queue.isEmpty())
        assertTrue(server.events.isEmpty())
    }

    @Test fun byEarRemoteSearchCanCancelAndChooseWithoutPlaying() {
        val player = openByEar(true)
        server.filteredSongs = """{"items":[{"id":"fresh-seed","title":"River road","artist_name":"Band","album_id":"album","album_title":"Album"}]}"""
        moveTo("Change song", Key.DirectionRight)
        repeat(2) { pass ->
            press(Key.DirectionCenter)
            val input = ui.onNode(hasSetTextAction())
            input.assertIsFocused()
            input.performTextReplacement("Rivers")
            ui.mainClock.advanceTimeBy(400)
            ui.onNodeWithText("River road").assertIsDisplayed()
            if (pass == 0) {
                ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
                ui.onNodeWithText("Sunrise").assertIsDisplayed()
                assertEquals(1, server.similarReads.size)
            } else {
                press(Key.DirectionDown)
                ui.onNodeWithText("River road").assertIsFocused()
                press(Key.DirectionCenter)
                ui.onNodeWithText("New match").assertIsDisplayed()
            }
            ui.onNodeWithText("Change song").assertIsFocused()
        }
        assertTrue(player.queue.isEmpty())
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun byEarPhoneReturnsToTheChosenMatchWithoutReplacingPlayback() {
        capturePhone = true
        val library = openByEar(false)
        val song = app.otohari.core.Track("1", "First signal", "Band", "Morning", "album", 12.0)
        ui.runOnIdle {
            library.preferences.setMini(app.otohari.core.MiniLayout(after = app.otohari.core.MiniButton.Queue))
            library.preferences.setInterface(library.preferences.interfaceAppearance.value.copy(floating = true))
            library.play(listOf(song), 0)
        }
        awaitPlayback(library) { library.player.isPlaying && "start:1" in server.events }
        val previous = library.queueID
        val explanation = "DN sound measurements on the same scale. Overlap shows where the two songs are alike."
        server.artistCapture = listOf("seed", "other").associate { id ->
            val values = List(200) { i -> kotlin.math.sin(i * .12 + if (id == "seed") 0.0 else .5) }
            "/dn/api/v3/library/tracks/$id/sound" to """{"measures":$values}"""
        }
        ui.onNodeWithText("Sunset").performScrollTo().performClick()
        ui.onNodeWithText("Compare sound").performScrollTo().performClick()
        ui.onNodeWithText("Hide comparison").assertIsDisplayed()
        ui.onNode(hasText("Discover") and isSelectable()).assertIsSelected()
        ui.onNodeWithText(explanation).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Hide comparison").assertIsSelected()
        server.artistCapture = emptyMap()
        capture("ear-dock")
        ui.onNodeWithText("First signal").performClick()
        ui.onNodeWithContentDescription("Back to music").assertIsDisplayed().performClick()
        ui.mainClock.advanceTimeBy(500)
        ui.onNodeWithText("Hide comparison").assertIsDisplayed()
        ui.onNodeWithText("Start radio").performScrollTo().performClick()
        awaitPlayback(library) { server.plans.get() == 1 }
        assertEquals("other", server.radioBodies.single().getString("seed_id"))
        ui.onNodeWithContentDescription("Queue").performClick()
        ui.onNodeWithText("Back to music").assertIsDisplayed()
        server.finishMix()
        ui.onNodeWithText("Back to music").performClick()
        ui.mainClock.advanceTimeBy(500)
        ui.onNodeWithText("Start radio").assertIsDisplayed()
        ui.onNodeWithText("Hide comparison").assertIsDisplayed()
        ui.onNodeWithText("Change song").performClick()
        ui.onNode(hasSetTextAction()).assertExists()
        ui.onNode(hasText("Home") and isSelectable()).assertDoesNotExist()
        ui.onNodeWithText("Back").performClick()
        ui.onNodeWithText("Hide comparison").assertIsDisplayed()
        ui.onNodeWithText(explanation).assertIsDisplayed()
        ui.onNodeWithText("Sunrise").performScrollTo().performClick()
        ui.onNodeWithText("Compare sound").assertIsNotSelected()
        ui.onNodeWithText(explanation).assertDoesNotExist()
        ui.onNode(hasText("Library") and isSelectable()).performClick()
        ui.onNode(hasText("Library") and isSelectable()).assertIsSelected()
        ui.onNodeWithText("Change song").assertDoesNotExist()
        ui.runOnIdle {
            assertTrue(library.player.isPlaying)
            assertEquals(previous, library.queueID)
            assertNull(library.stationStatus.value)
        }
        assertEquals(1, server.similarReads.size)
        assertEquals(listOf("start:1"), server.events.filter { it.startsWith("start:") })
    }

    @Test @Config(qualifiers = "ja-rJP-w320dp-h700dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun byEarPhoneKeepsOneActionRowAndOriginalTitlesAtLargeText() {
        capturePhone = true
        testFontScale = 1.5f
        val player = openByEar(false, AppLanguage.ja)
        ui.onNodeWithText("Sunrise").assertIsDisplayed()
        ui.onNodeWithText("Band · とても近い").assertIsDisplayed()
        val controls = listOf(hasContentDescription("再生"), hasText("ラジオを開始"), hasText("ラジオを見る"), hasText("音を比較"))
        capture("ear-japanese")
        ui.onNodeWithText("耳で探す").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) { get ->
            val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            assertTrue(get(layouts))
            assertTrue(layouts.isNotEmpty() && layouts.none { it.hasVisualOverflow })
        }
        val bounds = controls.map {
            ui.onNode(it).assertIsDisplayed().assertTouchWidthIsEqualTo(48.dp).assertTouchHeightIsEqualTo(48.dp)
                .fetchSemanticsNode().boundsInRoot
        }
        assertTrue(bounds.all { it.center.y == bounds.first().center.y })
        assertTrue(bounds.zipWithNext().all { (a, b) -> a.right <= b.left })
        ui.onNodeWithText("曲を変更").performClick()
        ui.onNodeWithText("曲名またはアーティスト").assertIsDisplayed()
        ui.onNodeWithText("戻る").performClick()
        ui.onNodeWithText("ラジオを開始").assertIsDisplayed()
        assertNull(player.current)
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phonePlaylistSuggestionsKeepTransportAndChoices() = chooseSuggestions(false)

    @Test fun remotePlaylistSuggestionsKeepTransportAndChoices() = chooseSuggestions(true)

    private fun chooseSuggestions(tv: Boolean) {
        val account = runBlocking { server.client(if (tv) "otohari-tv" else "otohari").link("Test") {} }
        val owner = runBlocking { account.homeKey() }
        ui.activity.getSharedPreferences("home", 0).edit().putString("$owner.discover.order", "playlist_discovery").apply()
        val path = "/dn/api/v3/playlists"
        server.artistCapture = mapOf(path to """{"playlists":[
            {"id":"first","name":"Back roads","is_owner":true},
            {"id":"other","name":"Not mine","is_owner":false},
            {"id":"mix","name":"Quiet hours","is_owner":true}]}""")
        server.discoverDocument = """{"sections":[]}"""
        capturePhone = !tv
        lateinit var library: LibraryPlayer
        launchLibrary(tv) { library = it; serveAudio(it, wave(), java.util.concurrent.CopyOnWriteArrayList()) }
        val song = app.otohari.core.Track("1", "Held signal", "Band", "Morning", "album", 12.0)
        ui.runOnIdle {
            library.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Earlier", 1),
                app.otohari.core.QueueSnapshot(listOf(song), 0, 2400, 0, null))
        }
        fun back() = ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        if (tv) {
            press(Key.DirectionRight)
            press(Key.DirectionCenter)
            downTo("For a playlist", 6)
            press(Key.DirectionCenter)
        } else {
            ui.onNodeWithText("Discover").performTouchInput { click() }
            ui.onNodeWithText("For a playlist").performTouchInput { click() }
        }
        ui.onNodeWithText("Not mine").assertDoesNotExist()
        ui.onNodeWithText("Quiet hours").assertIsDisplayed()
        val reads = server.playlistReads.count { it == path }
        assertTrue(reads > 0)
        if (tv) {
            ui.onNodeWithText("Back roads").assertIsFocused()
            press(Key.DirectionDown)
            ui.onNodeWithText("Quiet hours").assertIsFocused()
            press(Key.DirectionCenter)
        } else {
            capture("playlist-discovery")
            ui.onNodeWithText("Home").assertIsDisplayed()
            ui.onNodeWithText("Held signal").performTouchInput { click() }
            ui.onNodeWithText("Quiet hours").assertDoesNotExist()
            back()
            ui.onNodeWithText("Quiet hours").assertIsDisplayed().performTouchInput { click() }
        }
        ui.onNodeWithText("Harbour Lights", substring = true).assertExists()
        back()
        if (tv) ui.onNodeWithText("Quiet hours").assertIsFocused()
        else ui.onNodeWithText("Quiet hours").assertIsDisplayed()
        assertEquals(reads, server.playlistReads.count { it == path })
        assertEquals(listOf("mix"), server.suggestionSeeds)
        assertEquals("1", library.current?.id)
        assertEquals(2400L, library.player.currentPosition)
        assertFalse(library.player.playWhenReady)
        if (!tv) {
            server.artistCapture = mapOf(path to """{"playlists":[{"id":"new","name":"New mix","is_owner":true}]}""")
            ui.onNodeWithContentDescription("Refresh").performClick()
            ui.onNodeWithText("New mix").assertIsDisplayed()
            ui.onNodeWithText("Quiet hours").assertDoesNotExist()
            assertEquals(reads + 1, server.playlistReads.count { it == path })
            assertEquals(listOf("mix"), server.suggestionSeeds)
            ui.onNodeWithText("Library").performTouchInput { click() }
            ui.onNodeWithText("New mix").assertDoesNotExist()
            ui.onNodeWithText("Albums").assertExists()
        }
    }

    private fun openByEar(tv: Boolean, language: AppLanguage = AppLanguage.en): LibraryPlayer {
        val account = runBlocking { server.client(if (tv) "otohari-tv" else "otohari").link("Test") {} }
        val owner = runBlocking { account.homeKey() }
        ui.activity.getSharedPreferences("home", 0).edit().putString("$owner.discover.order", "sound_bench").apply()
        server.discoverDocument = """{"sections":[{"key":"sound_bench","content":{"shape":"sound_bench","sound_bench":{
            "seed":{"track_id":"seed","title":"First","artist_name":"Band"}}}}]}"""
        lateinit var library: LibraryPlayer
        val audio = wave()
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        launchLibrary(tv) { library = it; serveAudio(it, audio, requests) }
        if (tv) {
            press(Key.DirectionRight)
            press(Key.DirectionCenter)
            downTo("By ear", 6)
            press(Key.DirectionCenter)
        } else {
            ui.onNodeWithText(language[app.otohari.core.InterfaceLabel.Discover]).performTouchInput { click() }
            ui.onNodeWithText(language[app.otohari.core.InterfaceLabel.DiscoverByEar]).performTouchInput { click() }
        }
        ui.onNodeWithText("Sunrise").assertIsDisplayed()
        ui.onNodeWithText(language[app.otohari.core.InterfaceLabel.EarBrowse]).assertExists()
        assertTrue(server.radioBodies.isEmpty())
        return library
    }

    @Test
    fun byEarRemoteStartsAndSteersSoundRadioThenStopsWithoutClearing() {
        val library = openByEar(true)
        server.radioReply = """{"tracks":[{"in_library":false,"local_file_id":"external"},
            {"in_library":true,"local_file_id":"1","track_name":"North","artist_name":"Band","duration_s":12}]}"""
        downTo("Play", 5)
        press(Key.DirectionRight)
        ui.onNodeWithText("Start radio").assertIsFocused()
        press(Key.DirectionCenter)
        awaitPlayback(library) { library.player.isPlaying && "start:1" in server.events }
        val plan = server.radioBodies.first()
        assertTrue(plan.getBoolean("sound_only"))
        assertEquals("match", plan.getString("seed_id"))
        assertEquals("library", plan.getString("mode"))
        assertEquals(listOf("1"), library.queue.map { it.id })
        ui.onNodeWithText("On this station · North", substring = true).assertIsDisplayed()
        server.radioReply = """{"tracks":[{"in_library":true,"local_file_id":"2","track_name":"South","artist_name":"Band","duration_s":12}]}"""
        press(Key.DirectionUp)
        press(Key.DirectionUp)
        ui.onNodeWithText("Try again").assertIsFocused()
        repeat(3) { press(Key.DirectionLeft) }
        ui.onNodeWithText("More like this").assertIsFocused()
        press(Key.DirectionCenter)
        awaitPlayback(library) { library.queue.size == 2 }
        assertEquals("1", server.radioBodies.last().getJSONArray("more_like").getString(0))
        assertEquals(listOf("1", "2"), library.queue.map { it.id })
        assertEquals("1", library.current?.id)
        press(Key.DirectionRight)
        ui.onNodeWithText("Not this").assertIsFocused()
        press(Key.DirectionCenter)
        awaitPlayback(library) { "start:2" in server.events }
        assertEquals("1", server.radioBodies.last().getJSONArray("not_this").getString(0))
        assertEquals(0, server.radioBodies.last().getJSONArray("more_like").length())
        ui.onNodeWithText("On this station · South", substring = true).assertIsDisplayed()
        press(Key.DirectionRight)
        ui.onNodeWithText("Stop radio").assertIsFocused()
        press(Key.DirectionCenter)
        assertFalse(library.player.playWhenReady)
        assertNull(library.stationStatus.value)
        assertEquals(listOf("1", "2"), library.queue.map { it.id })
        ui.onNodeWithText("Sunrise").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun byEarPhoneChangesSeedAndCancelsDelayedStart() {
        val library = openByEar(false)
        ui.onNodeWithText("Sunset").performTouchInput { click() }
        ui.onNodeWithText("Start radio").performScrollTo().performTouchInput { click() }
        awaitPlayback(library) { server.plans.get() == 1 }
        assertEquals("other", server.radioBodies.single().getString("seed_id"))
        ui.onNodeWithText("Cancel").performTouchInput { click() }
        server.finishMix()
        ui.waitForIdle()
        ui.onNodeWithText("Start radio").assertIsDisplayed()
        assertTrue(library.queue.isEmpty())
        assertNull(library.stationStatus.value)
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun byEarPhoneKeepsPlayingOnEmptyPlanAndCanRetry() {
        capturePhone = true
        val library = openByEar(false)
        server.radioReply = """{"tracks":[{"in_library":true,"local_file_id":"1","track_name":"North","duration_s":12}]}"""
        fun start() = ui.onNodeWithText("Start radio").performScrollTo().performTouchInput { click() }
        start()
        awaitPlayback(library) { library.player.isPlaying && "start:1" in server.events }
        ui.onNodeWithText("Sunset").performScrollTo().performTouchInput { click() }
        server.radioReply = """{"tracks":[{"in_library":false,"local_file_id":"external"}]}"""
        start()
        ui.onNodeWithText("No playable library tracks for this station.").assertIsDisplayed()
        assertTrue(library.player.isPlaying)
        assertEquals("1", library.current?.id)
        ui.onNodeWithText("On this station · North", substring = true).assertIsDisplayed()
        capture("radio-active")
        server.radioReply = """{"tracks":[{"in_library":true,"local_file_id":"2","track_name":"South","duration_s":12}]}"""
        start()
        awaitPlayback(library) { library.player.isPlaying && "start:2" in server.events }
        ui.onNodeWithText("No playable library tracks for this station.").assertDoesNotExist()
        assertEquals(listOf("2"), library.queue.map { it.id })
        assertEquals("other", server.radioBodies.last().getString("seed_id"))
        ui.onNodeWithText("Stop radio").assertDoesNotExist()
        ui.onNodeWithContentDescription("More actions · On this station · South", substring = true)
            .performScrollTo().performClick()
        ui.onNodeWithText("More like this").assertIsDisplayed()
        ui.onNodeWithText("Not this").assertIsDisplayed()
        ui.onNodeWithText("Stop radio").performClick()
        ui.runOnIdle {
            assertNull(library.stationStatus.value)
            assertFalse(library.player.playWhenReady)
            assertEquals("2", library.current?.id)
        }
    }

    private fun weeklySongSetup(television: Boolean): DroppedNeedle.Session {
        val account = runBlocking { server.client(if (television) "otohari-tv" else "otohari").link("Test") {} }
        val owner = runBlocking { account.homeKey() }
        ui.activity.getSharedPreferences("home", 0).edit().putString("$owner.discover.order", "weekly_exploration").apply()
        server.discoverDocument = """{"sections":[{"key":"weekly_exploration","content":{"shape":"weekly",
            "weekly":{"tracks":[{"title":"Rivers","artist_name":"Band","album_name":"Album"}]}}}]}"""
        server.filteredSongs = """{"items":[{"id":"1","title":"Rivers","artist_name":"Band","album_title":"Album","album_id":"record01"}]}"""
        return account
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneCardPreviewIsUnavailableWhileListeningAlong() = jamPreviewGuard(false)

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneDailyMixDoesNotInterruptListeningAlong() = jamPreviewGuard(true)

    @Test fun remoteDailyMixMoreWithoutAQueueAndDuringJamNeverStartsPlayback() {
        val account = runBlocking { server.client("otohari-tv").link("TV") {} }
        val page = pausedGuestPage(account)
        morningWithCovers()
        lateinit var library: LibraryPlayer
        launchLibrary(true, account = account) {
            library = it
            serveAudio(it, wave(), java.util.concurrent.CopyOnWriteArrayList())
        }
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        downTo("Morning", 5)
        press(Key.DirectionCenter)
        downTo("Play", 4)
        downTo("Morning song", 3)
        press(Key.DirectionRight)
        press(Key.DirectionRight)
        fun inspectOptions() {
            val more = ui.onNodeWithContentDescription("More actions · Morning song")
            more.assertIsFocused()
            press(Key.DirectionCenter)
            ui.waitUntilExactlyOneExists(hasText("Track details") and isFocused(), 3000)
            for (title in listOf("Play next", "Add to Up Next", "Add to queue")) {
                ui.onNode(hasText(title) and hasAnyAncestor(isDialog())).assertDoesNotExist()
            }
            dismissDialogWithBack()
            more.assertIsFocused()
        }
        inspectOptions()
        assertTrue(library.queue.isEmpty())
        ui.runOnIdle { assertTrue(library.listenAlong(page)) }
        ui.waitForIdle()
        inspectOptions()
        ui.runOnIdle {
            assertNull(library.manualQueueID)
            assertNotNull(library.listeningAlong.value)
            assertFalse(library.player.playWhenReady)
            library.stopListeningAlong()
        }
        assertTrue(server.events.isEmpty())
    }

    private fun pausedGuestPage(account: app.otohari.core.DroppedNeedle.Session): app.otohari.core.JamPage {
        server.jam = """{"invites":[],"jam":{"id":"r","name":"Night","revision":1,"now_ms":100500,
            "people":[{"user_id":"listener","host":false,"state":"joined"}],
            "playing":{"song_id":7,"is_playing":false,"player":"web","at_ms":100000,"position_ms":1500},
            "songs_wait":true,"members_steer":false,"queue":[7],"waiting":[],
            "songs":[{"id":7,"track":{"id":"2","title":"Together","artist_name":"Band","album_id":"x","album_title":"Album","duration_seconds":12}}]}}"""
        return runBlocking { requireNotNull(account.jams()) }
    }

    private fun jamPreviewGuard(mix: Boolean) {
        val account = if (mix) {
            server.includeSuggestion = true
            runBlocking { server.client("otohari").link("Test") {} }
        } else weeklySongSetup(false)
        val page = pausedGuestPage(account)
        lateinit var library: LibraryPlayer
        launchLibrary(television = false, account = account) {
            library = it
            serveAudio(it, wave(), java.util.concurrent.CopyOnWriteArrayList())
        }
        ui.onNodeWithText("Discover").performClick()
        if (mix) ui.onNodeWithText("Morning").performScrollTo().performClick()
        val stale = if (mix) runBlocking {
            account.discover().firstNotNullOf { it.mix }.entries.last().sample
        } else null
        val title = if (mix) "New song" else "Rivers"
        val preview = ui.onNodeWithContentDescription("Preview $title")
        preview.performScrollTo().assertIsDisplayed()
        ui.runOnIdle { assertTrue(library.listenAlong(page)) }
        ui.onNodeWithText(title).assertExists()
        if (mix) ui.onNodeWithContentDescription("Request song New song").assertDoesNotExist()
        preview.assertDoesNotExist()
        assertNotNull(library.listeningAlong.value)
        if (mix) ui.runOnIdle {
            assertFalse(library.preview.open(requireNotNull(stale)))
            assertNull(library.preview.status.value)
            assertNotNull(library.listeningAlong.value)
        }
        assertTrue(server.previews.isEmpty())
        ui.runOnIdle { library.stopListeningAlong() }
        preview.performScrollTo().assertIsDisplayed()
    }

    private fun openWeeklySongSample() {
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        downTo("Rivers", 7)
        press(Key.DirectionCenter)
        downTo("Preview", 7)
        press(Key.DirectionCenter)
    }

    @Test
    fun remoteSampleReturnsToTheWeeklySongInsteadOfTheGuideHeader() {
        weeklySongSetup(true)
        server.offerSample = true
        lateinit var library: LibraryPlayer
        launchLibrary(television = true) { library = it }
        openWeeklySongSample()
        awaitPlayback(library) { server.sampleRequests.get() == 1 }
        server.finishSample(wave())
        awaitPlayback(library) { library.preview.status.value?.playing == true }
        ui.onNodeWithText("Close").assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        ui.waitForIdle()
        ui.onNodeWithText("Preview").assertIsFocused()
        assertNull(library.preview.status.value)
        assertEquals(listOf("Band/Rivers"), server.previews)
        assertTrue(server.events.isEmpty())
        press(Key.DirectionUp)
        ui.onNodeWithText("Play if owned").assertIsFocused()
    }

    @Test
    fun remoteSampleMediaKeysControlOnlyTheClip() {
        val library = weeklyPreview(true)
        downTo("Details", 4)
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        awaitPlayback(library) { server.sampleRequests.get() == 1 }
        server.finishSample(wave())
        awaitPlayback(library) { library.preview.status.value?.playing == true }
        val close = ui.onNodeWithText("Close").assertIsFocused()
        close.performKeyInput { pressKey(Key.MediaPlayPause) }
        ui.waitForIdle()
        assertEquals(false, library.preview.status.value?.playing)
        close.performKeyInput { pressKey(Key.MediaPlayPause) }
        awaitPlayback(library) { library.preview.status.value?.playing == true }
        close.performKeyInput { pressKey(Key.DirectionCenter) }
        ui.waitForIdle()
        assertNull(library.preview.status.value)
        assertEquals(2000L, library.player.currentPosition)
        assertFalse(library.player.playWhenReady)
        assertTrue(server.events.isEmpty())
    }

    @Test fun remoteSampleMissingClipDoesNotStartOrSeekThePausedQueue() {
        val account = runBlocking { server.client().link("TV") {} }
        val song = runBlocking { account.discover() }.single().tracks.first()
        weeklySongSetup(true)
        lateinit var library: LibraryPlayer
        launchLibrary(television = true) {
            library = it
            it.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Original", 1),
                app.otohari.core.QueueSnapshot(listOf(song), 0, 2000, 0, null))
        }
        openWeeklySongSample()
        awaitPlayback(library) { library.preview.status.value?.loading == false }
        ui.onNodeWithText("No sample available for this selection.").assertExists()
        ui.onNodeWithText("Close").performKeyInput {
            pressKey(Key.MediaFastForward)
            pressKey(Key.MediaPlayPause)
        }
        ui.waitForIdle()
        assertFalse(library.player.playWhenReady)
        assertEquals(2000L, library.player.currentPosition)
        ui.onNodeWithText("Resume queue").assertExists()
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun remoteSamplePhoneClosesPendingLookupBeforePlayingOwnedSong() {
        capturePhone = captureDirectory != null
        weeklySongSetup(false)
        server.sampleCovers["record01"] = sampleCover(1)
        server.offerSample = true
        lateinit var library: LibraryPlayer
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        val audio = wave()
        launchLibrary(television = false) { library = it; serveAudio(it, audio, requests) }
        ui.onNodeWithText("Discover").performTouchInput { click() }
        ui.onNodeWithText("Rivers").performScrollTo().performTouchInput { click() }
        ui.onNodeWithContentDescription("Preview Rivers").performTouchInput { click() }
        awaitPlayback(library) { server.sampleRequests.get() == 1 }
        ui.onNodeWithText("Close").performTouchInput { click() }
        ui.waitUntilExactlyOneExists(hasText("Play"), 5000)
        ui.onNodeWithContentDescription("Track actions").assertExists()
        ui.onNodeWithText("View album").assertExists()
        ui.onNodeWithText("Play if owned").assertDoesNotExist()
        capture("browse-recording")
        ui.onNodeWithText("Play").performTouchInput { click() }
        awaitPlayback(library) { library.player.isPlaying && "start:1" in server.events }
        server.finishSample(wave())
        ui.waitForIdle()
        assertNull(library.preview.status.value)
        assertTrue(library.player.isPlaying)
        assertEquals(listOf("1"), library.queue.map { it.id })
        assertEquals(1, server.events.count { it == "start:1" })
    }

    @Test
    fun weeklySongRemotePlaysAnOwnedTrackWithoutARecordingID() {
        weeklySongSetup(true)
        lateinit var player: LibraryPlayer
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        val audio = wave()
        launchLibrary(television = true) { player = it; serveAudio(it, audio, requests) }
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        downTo("Rivers", 7)
        press(Key.DirectionCenter)
        ui.onNodeWithText("Preview").assertExists()
        assertTrue(server.events.isEmpty())
        downTo("Play if owned", 7)
        press(Key.DirectionCenter)
        awaitPlayback(player) { player.player.isPlaying && "start:1" in server.events }
        assertEquals(listOf("1"), player.queue.map { it.id })
        assertTrue(server.previews.isEmpty())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun weeklySongPhoneRejectsTheWrongArtistAndKeepsPreview() {
        weeklySongSetup(false)
        server.filteredSongs = server.filteredSongs.replace("Band", "Another artist")
        launchLibrary(television = false)
        ui.onNodeWithText("Discover").performTouchInput { click() }
        ui.onNodeWithText("Rivers").performScrollTo().performTouchInput { click() }
        ui.waitUntilExactlyOneExists(hasText("Check library"), 5000)
        ui.onNodeWithText("Couldn’t verify a single library copy.", substring = true).assertExists()
        ui.onNodeWithContentDescription("Preview Rivers").performScrollTo().assertIsDisplayed()
        assertTrue(server.events.isEmpty())
        assertTrue(server.previews.isEmpty())
    }

    private fun requestSecondFavoritesPage() {
        val account = runBlocking { server.client().link("TV") {} }
        val owner = runBlocking { account.homeKey() }
        ui.activity.getSharedPreferences("home", 0).edit().putString("$owner.shelves", "favorite_tracks")
            .putBoolean("$owner.recent", false).apply()
        server.favorites = """{"items":[{"id":"1","title":"Rivers","artist_name":"Band","album_id":"record01",
            "album_title":"Album","file_format":"wav","duration_seconds":12}],"next":"page-two"}"""
        launchLibrary(true)
        downTo("Favorite songs · Show all", 8)
        press(Key.DirectionCenter)
        downTo("Load more · Favorite songs", 10)
        press(Key.DirectionCenter)
        ui.onNodeWithText("Retry Favorite songs").assertIsFocused()
        press(Key.DirectionCenter)
        ui.onNodeWithText("Loading…").assertIsFocused()
        press(Key.DirectionCenter)
        assertEquals(2, server.pageReads.size)
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneHistoryHeadingOpensOnlyOnTap() = historyHeading(false)

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun remoteHistoryHeadingOpensAndRestoresFocus() = historyHeading(true)

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneHistoryHeadingExplainsHiddenLayoutAndReopens() = hiddenHistory(false)

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun remoteHistoryHeadingExplainsDisabledSectionAndReopens() = hiddenHistory(true)

    private fun hiddenHistory(tv: Boolean) {
        capturePhone = true
        val session = runBlocking { server.client(if (tv) "otohari-tv" else "otohari").link("Device") {} }
        val owner = runBlocking { session.homeKey() }
        val title = if (tv) "My history  ›" else "My history"
        val hint = if (tv) "To see recent plays, enable Recently Played in Home settings on DN web."
                   else "Recently Played is hidden on DN Home. Check your Home layout in the DN web app."
        ui.activity.getSharedPreferences("home", 0).edit()
            .putString("$owner.shelves", "recent_listens").putBoolean("$owner.recent", false)
            .putString("$owner.title.recent_listens", "My history").apply()
        server.homeDocument = """{"refreshing":false,"sections":[]}"""
        server.registry = if (tv) """{"pages":{"home":[{"key":"recently_played","enabled":false}]}}"""
            else """{"pages":{"discover":[],"sidebar":[]}}"""
        server.homeWidgetLayout = """{"page":"home","document":{"version":1,"hidden":["recently_played"],"items":[]}}"""
        launchLibrary(tv, account = session)
        ui.waitUntilExactlyOneExists(hasText(hint), 5000)
        ui.onNodeWithText(hint).assertIsDisplayed()
        ui.onNodeWithText("No recent plays to show.").assertDoesNotExist()
        ui.onNodeWithText(title).assertIsDisplayed()
        capture("history-visibility-$tv")
        server.homeDocument = """{"refreshing":false,"sections":[{"key":"recently_played","content":{"shape":"shelf","shelf":{"type":"tracks","source":"local","items":[{"kind":"track","title":"First play","artist_name":"Unit","album_name":"Signals","local_album_id":"record01"}]}}}]}"""
        if (tv) {
            downTo(title, 10)
            press(Key.DirectionCenter)
        } else ui.onNodeWithText(title).performClick()
        ui.waitUntilExactlyOneExists(hasText("First play"), 5000)
        ui.onNodeWithText("First play").assertIsDisplayed()
        ui.onNodeWithText(hint).assertDoesNotExist()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.waitForIdle()
        ui.onNodeWithText(title).assertIsDisplayed()
        if (tv) ui.onNodeWithText(title).assertIsFocused()
        assertTrue(server.events.isEmpty())
    }

    private fun historyHeading(tv: Boolean) {
        capturePhone = true
        val session = runBlocking { server.client(if (tv) "otohari-tv" else "otohari").link("Device") {} }
        val owner = runBlocking { session.homeKey() }
        val display = app.otohari.core.ShelfDisplay(false, preview = false).encode()
        ui.activity.getSharedPreferences("home", 0).edit()
            .putString("$owner.shelves", "recent_listens,recently_played")
            .putBoolean("$owner.recent", false)
            .putString("$owner.title.recent_listens", "Last songs")
            .putString("$owner.title.recently_played", "Last albums")
            .putString("$owner.display.recent_listens", display)
            .putString("$owner.display.recently_played", display)
            .apply()
        server.homeDocument = """{"sections":[{"key":"recently_played","content":{"shape":"shelf","shelf":{"type":"tracks","source":"local","items":[{"kind":"track","title":"Rivers","artist_name":"Unit","album_name":"Signals","local_album_id":"record01"},{"kind":"track","title":"Rivers","artist_name":"Unit","album_name":"Signals","local_album_id":"record01"},{"kind":"track","title":"You and I","album_name":"Night","release_group_mbid":"514914c2-19cb-4909-930b-c271b6d672af"}]}}}]}"""
        launchLibrary(tv, account = session)
        val lane = if (tv) "tv" else "phone"
        for ((index, title) in listOf("Last songs", "Last albums").withIndex()) {
            val heading = if (tv) "$title  ›" else title
            ui.waitUntilExactlyOneExists(hasText(heading), 5000)
            ui.onNodeWithText("Rivers").assertDoesNotExist()
            assertEquals(index, server.homeReads.get())
            if (tv) {
                downTo(heading, 10)
                press(Key.DirectionCenter)
            } else ui.onNodeWithText(heading).performClick()
            ui.waitUntilExactlyOneExists(hasText(if (index == 0) "You and I" else "Night"), 5000)
            ui.onAllNodesWithText(if (index == 0) "Rivers" else "Signals").assertCountEquals(if (index == 0) 2 else 1)
            capture("history-$lane-$index")
            if (index == 1) {
                if (tv) {
                    downTo("Signals", 8)
                    press(Key.DirectionCenter)
                } else ui.onNodeWithText("Signals").performClick()
                ui.waitUntilAtLeastOneExists(hasText("Birthday song", substring = true), 5000)
                ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
                ui.waitUntilExactlyOneExists(hasText("Night"), 5000)
                ui.waitForIdle()
                ui.onNodeWithText("Signals").assertIsDisplayed()
                if (tv) ui.onNodeWithText("Signals").assertIsFocused()
            }
            if (tv) ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
            else ui.onNodeWithText("Back").performClick()
            ui.waitForIdle()
            ui.onNodeWithText(heading).assertIsDisplayed()
            if (tv) ui.onNodeWithText(heading).assertIsFocused()
        }
        assertEquals(2, server.homeReads.get())
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "ja-rJP-w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneSongHeadingOpensLibraryAndReturnsToHome() = songHeading(false)

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun remoteSongHeadingOpensLibraryAndRestoresFocus() = songHeading(true)

    private fun songHeading(tv: Boolean) {
        capturePhone = true
        server.ruleGroups = true
        val session = runBlocking { server.client(if (tv) "otohari-tv" else "otohari").link(if (tv) "TV" else "Phone") {} }
        val owner = runBlocking { session.homeKey() }
        val lane = if (tv) "tv" else "phone"
        val heading = if (tv) "Songbook  ›" else "Songbook"
        ui.activity.getSharedPreferences("home", 0).edit()
            .putString("$owner.shelves", "library_tracks,sound_bench")
            .putBoolean("$owner.recent", false)
            .putString("$owner.title.library_tracks", "Songbook")
            .putString("$owner.display.library_tracks", app.otohari.core.ShelfDisplay(false, preview = false).encode())
            .apply()
        server.artistCapture = mapOf("/dn/api/v3/library/tracks?sort=title&order=asc" to
            """{"items":[{"id":"1","title":"Northbound","artist_name":"The Slow Hours","album_id":"record01","album_title":"Signals","duration_seconds":203}]}""")
        launchLibrary(tv, account = session)
        ui.onNodeWithText(heading).assertIsDisplayed()
        ui.onNodeWithText(if (tv) "By ear" else "耳で探す", substring = true).assertIsDisplayed()
        ui.onNodeWithText("Northbound").assertDoesNotExist()
        capture("song-heading-$lane")
        if (tv) {
            downTo(heading, 10)
            press(Key.DirectionCenter)
        } else ui.onNodeWithText(heading).performClick()
        ui.waitUntilExactlyOneExists(hasText("Northbound"), 5000)
        ui.onNodeWithText("Northbound").assertIsDisplayed()
        capture("song-list-$lane")
        if (tv) {
            ui.onNodeWithText("Filtered · Edit", substring = true).assertDoesNotExist()
            ui.onNodeWithText("Filter and sort", substring = true).assertExists()
            ui.waitUntilExactlyOneExists(hasText("DN smart filter"), 5000)
            ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        } else {
            ui.onNodeWithText("ホームに戻る").assertDoesNotExist()
            ui.onNodeWithText("曲名 ↑").assertIsDisplayed()
            ui.onNodeWithText("1件").assertIsDisplayed()
            ui.onNodeWithText("戻る").performClick()
        }
        ui.waitForIdle()
        ui.onNodeWithText(heading).assertIsDisplayed()
        if (tv) ui.onNodeWithText(heading).assertIsFocused()
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneEmptyPreviewOpensRefreshedList() = emptyFavoritePreview(false)

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun remoteEmptyPreviewOpensRefreshedListAndRestoresFocus() = emptyFavoritePreview(true)

    private fun emptyFavoritePreview(tv: Boolean) {
        capturePhone = true
        val account = runBlocking { server.client(if (tv) "otohari-tv" else "otohari").link("Test") {} }
        val owner = runBlocking { account.homeKey() }
        val heading = if (tv) "My stars  ›" else "My stars"
        ui.activity.getSharedPreferences("home", 0).edit()
            .putString("$owner.shelves", "favorite_tracks")
            .putBoolean("$owner.recent", false)
            .putString("$owner.title.favorite_tracks", "My stars").apply()
        server.favorites = """{"items":[]}"""
        launchLibrary(tv, account = account)
        ui.waitUntilExactlyOneExists(hasText("Nothing here yet."), 5000)
        ui.onNodeWithText(heading).assertIsDisplayed()
        capture("home-empty-preview-$tv")
        // A new favorite appeared on DN after Home last refreshed.
        server.favorites = """{"items":[{"id":"1","title":"Favorite song","artist_name":"Band","album_id":"record01",
            "album_title":"Album","file_format":"wav","duration_seconds":12}]}"""
        if (tv) {
            downTo(heading, 10)
            press(Key.DirectionCenter)
        } else ui.onNodeWithText(heading).performClick()
        ui.waitUntilExactlyOneExists(hasText("Favorite song"), 5000)
        ui.onNodeWithText("Favorite song").assertIsDisplayed()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.waitForIdle()
        ui.onNodeWithText(heading).assertIsDisplayed()
        if (tv) ui.onNodeWithText(heading).assertIsFocused()
        assertTrue(server.events.isEmpty())
    }

    @Test fun remoteHomePageKeepsRetryAndFocusesNewSong() {
        requestSecondFavoritesPage()
        server.finishRefill()
        ui.waitForIdle()
        ui.onNodeWithText("Next song").assertIsFocused()
        press(Key.DirectionLeft)
        ui.onNodeWithText("Rivers").assertIsFocused()
        assertTrue(server.events.isEmpty())
    }

    @Test fun remoteHomePageDoesNotStealFocusWhenListenerMovesAway() {
        requestSecondFavoritesPage()
        press(Key.DirectionUp)
        val active = ui.onNode(isFocused()).fetchSemanticsNode().id
        server.finishRefill()
        ui.waitForIdle()
        ui.onNodeWithText("Next song").assertExists()
        assertEquals(active, ui.onNode(isFocused()).fetchSemanticsNode().id)
        assertTrue(server.events.isEmpty())
    }

    private fun anniversarySetup(television: Boolean) {
        val account = runBlocking { server.client(if (television) "otohari-tv" else "otohari").link("Test") {} }
        val owner = runBlocking { account.homeKey() }
        ui.activity.getSharedPreferences("home", 0).edit().putString("$owner.discover.order", "anniversaries")
            .putString("$owner.title.discover.anniversaries", "Birthdays").apply()
    }

    @Test fun anniversaryRemoteRetriesHomeThenOpensAndRestoresFocus() {
        anniversarySetup(true)
        server.discoverDocument = """{"sections":[]}"""
        launchLibrary(television = true)
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        downTo("Retry sections", 6)
        ui.onNodeWithText("No playable library music here yet.").assertDoesNotExist()
        server.homeDocument = """{"sections":[{"key":"anniversaries","content":{"shape":"shelf","shelf":{"title":"Jubilæer","items":[{"kind":"album","title":"Milestone record","artist_name":"Band","in_library":true,"local_id":"record01"},{"kind":"album","title":"Repeat","local_id":"record01"},{"kind":"album","title":"Unavailable","in_library":false,"local_id":"other"},{"kind":"album","title":"External"}]}}}]}"""
        press(Key.DirectionCenter)
        ui.onNodeWithText("Birthdays").assertExists()
        ui.onNodeWithText("No playable library music here yet.").assertDoesNotExist()
        downTo("Milestone record", 6)
        press(Key.DirectionCenter)
        ui.onNodeWithText("Birthday song", substring = true).assertExists()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("Milestone record").assertIsFocused()
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun anniversaryPhonePlaysLegacyAlbumWithoutExtraHomeRequest() {
        capturePhone = captureDirectory != null
        if (capturePhone) server.sampleCovers["record01"] = sampleCover(0)
        anniversarySetup(false)
        server.discoverDocument = """{"sections":[{"key":"anniversaries","content":{"shape":"shelf","shelf":{"title":"Jubilæer","items":[{"kind":"album","title":"Milestone record","artist_name":"Band","in_library":true,"local_id":"record01"},{"kind":"album","title":"Repeat","local_id":"record01"},{"kind":"album","title":"Unavailable","in_library":false,"local_id":"other"},{"kind":"album","title":"External"}]}}}]}"""
        lateinit var player: LibraryPlayer
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        val audio = wave()
        launchLibrary(television = false) { player = it; serveAudio(it, audio, requests) }
        ui.waitForIdle()
        val initial = server.homeReads.get()
        ui.onNodeWithText("Discover").performTouchInput { click() }
        ui.onNodeWithText("Birthdays").assertExists()
        ui.onNodeWithText("Milestone record").performTouchInput { click() }
        if (capturePhone) {
            ui.onAllNodesWithText("More")[0].performClick()
            ui.onNodeWithText("Close").performClick()
            ui.onNodeWithText("More for Birthday song").performClick()
            ui.onNodeWithText("Play next").assertIsDisplayed()
            ui.onNodeWithText("Close").performClick()
            ui.onNodeWithText("Track number").performClick()
            ui.onNodeWithText("Reverse track number").performClick()
            ui.onNodeWithText("Ratings").assertDoesNotExist()
        }
        ui.onNodeWithText("Birthday song").performScrollTo().performTouchInput { click() }
        awaitPlayback(player) { player.player.isPlaying && "start:1" in server.events }
        assertEquals(listOf("1"), player.queue.map { it.id })
        assertEquals(initial, server.homeReads.get())
    }

    @Test fun remoteReleaseRetryKeepsRowsAndOnlyAdvancesOnce() {
        val account = runBlocking { server.client("otohari").link("TV") {} }
        server.discoverDocument = """{"sections":[{"key":"new_from_your_artists","content":{
            "shape":"new_releases","new_releases":{"releases":[]}}}]}"""
        val guide = runBlocking { account.homePicks(listOf(app.otohari.core.HomeShelf.Highlights)) }
            .highlights.single { it.releases }
        val model = app.otohari.home.HomeModel(ui.activity.getSharedPreferences("release-pages", 0))
        val library = LibraryPlayer(ui.activity, account, rememberQueue = false)
        val path = "/dn/api/v3/discover/new-releases"
        val original = """{"album":{"title":"First record","in_library":true,"local_id":"first"}}"""
        val fresh = """{"album":{"title":"Another record","in_library":true,"local_id":"second"}}"""
        val first = """{"items":[$original],"next_cursor":"more","total":3}"""
        server.artistCapture = mapOf(path to first)
        var pages by mutableStateOf(emptyList<app.otohari.core.GuideCursor>())
        ui.setContent {
            DisposableEffect(library) { onDispose { library.release() } }
            MaterialTheme {
                Column(Modifier.fillMaxSize()) {
                    Explore(account, library, true, guide, app.otohari.core.ExploreSection.Popular,
                        app.otohari.core.ChartPeriod.Week, pages, { pages = it }, model,
                        {}, { error("Sign-out") }, {}, { _, _ -> }, {}, {}, {}, { error("Exit") })
                }
            }
        }
        fun choose(label: String) = ui.onNodeWithText(label).performScrollTo().performClick()
        choose("All new releases")
        ui.onNodeWithText("First record").assertExists()
        server.artistCapture = mapOf(path to "invalid")
        choose("Next page")
        ui.onNodeWithText("Couldn’t load the next page.").assertExists()
        ui.onNodeWithText("First record").assertExists()
        assertEquals(1, pages.size)
        server.artistCapture = mapOf(path to """{"items":[$original,$fresh],"next_cursor":null,"total":3}""")
        choose("Retry")
        ui.onNodeWithText("Another record").assertExists()
        ui.onNodeWithText("First record").assertDoesNotExist()
        assertEquals(2, pages.size)
        server.artistCapture = mapOf(path to first)
        choose("Previous page")
        ui.onNodeWithText("First record").assertExists()
        assertEquals(1, pages.size)
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneChartRetryKeepsPositionAndOnlyAdvancesOnce() = chartRetry(false)

    @Test @Config(qualifiers = "ja-rJP-w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneJapaneseChartRetryKeepsPositionAndOnlyAdvancesOnce() = chartRetry(true)

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneConcertCitySuggestionsRevealTheNewCityAndSaveOnlyOnRequest() = cityPicker(false)

    @Test fun remoteConcertCitySearchRevealsTheNewCityAndKeepsFocus() = cityPicker(true)

    @Test @Config(qualifiers = "ja-rJP-w320dp-h700dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneJapaneseConcertCityPickerOnNarrowScreen() = cityPicker(false, japanese = true)

    private fun cityPicker(tv: Boolean, japanese: Boolean = false) {
        val title = if (japanese) "ライブ開催都市" else "Concert cities"
        val saveLabel = if (japanese) "DNに保存" else "Save to DN"
        capturePhone = !tv && captureDirectory != null
        val account = runBlocking { server.client(if (tv) "otohari-tv" else "otohari").link(if (tv) "TV" else "Phone") {} }
        val model = app.otohari.home.HomeModel(ui.activity.getSharedPreferences("concert-picker", 0))
        val library = LibraryPlayer(ui.activity, account, rememberQueue = false)
        val base = "/dn/api/v3/following/concerts"
        val rows = (1..49).joinToString(",") {
            """{"city_name":"Test $it","latitude":$it,"longitude":1,"radius_km":20.75}"""
        }
        server.artistCapture = mapOf(
            base to """{"items":[],"configured":true}""",
            "$base/cities" to """{"items":[$rows]}""",
            "$base/city-search" to """{"items":[{"name":"Osaka","country_code":"JP","country":"Japan","latitude":34.7,"longitude":135.5}]}"""
        )
        ui.setContent {
            DisposableEffect(library) { onDispose { library.release() } }
            CompositionLocalProvider(LocalLanguage provides rememberLanguage()) {
                ListeningTheme(library, ArtworkSurface(), true) {
                    androidx.compose.material3.Surface {
                        Column(Modifier.fillMaxSize().padding(16.dp)) {
                            Explore(account, library, tv, null, app.otohari.core.ExploreSection.Concerts,
                                app.otohari.core.ChartPeriod.Week, emptyList(), { error("Release page") }, model,
                                {}, { error("Sign-out") }, {}, { _, _ -> }, {}, {}, {}, { error("Exit") })
                        }
                    }
                }
            }
        }
        fun clickLabel(label: String) {
            val node = ui.onNodeWithText(label).performScrollTo()
            if (tv) {
                node.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.RequestFocus)
                press(Key.DirectionCenter)
            } else node.performTouchInput { click() }
        }
        clickLabel(title)
        val field = ui.onNode(hasSetTextAction())
        field.performTextInput("O")
        ui.mainClock.advanceTimeBy(350)
        assertTrue(server.citySearches.isEmpty())
        field.performTextInput("s")
        ui.mainClock.advanceTimeBy(100)
        field.performTextInput("aka")
        ui.mainClock.advanceTimeBy(380)
        if (tv) {
            assertTrue(server.citySearches.isEmpty())
            clickLabel("Search")
        }
        clickLabel(if (japanese) "「Osaka, Japan」を追加" else "Add Osaka, Japan")
        assertEquals(listOf("Osaka"), server.citySearches)
        val city = ui.onNodeWithText(if (tv) "Osaka, JP · 32 km" else "Osaka, JP")
        city.assertIsDisplayed()
        if (tv) city.assertIsFocused()
        else capture(if (japanese) "phone-city-radius-ja" else "phone-city-radius")
        if (tv) {
            press(Key.DirectionDown)
            repeat(3) {
                if (ui.onAllNodes(hasText("80 km") and isFocused()).fetchSemanticsNodes().isEmpty()) press(Key.DirectionRight)
            }
            ui.onNodeWithText("80 km").assertIsFocused()
            press(Key.DirectionCenter)
        } else clickLabel("80 km")
        assertTrue(server.citySaves.isEmpty())
        server.loseCityConfirmation = !japanese && !tv
        val save = if (tv) ui.onAllNodesWithText(saveLabel).onLast().performScrollTo()
                   else ui.onNodeWithText(saveLabel).assertIsDisplayed()
        if (tv) {
            downTo(saveLabel, 4)
            press(Key.DirectionCenter)
        } else save.performTouchInput { click() }
        if (!tv && !japanese) {
            ui.onNodeWithText("Retry save").assertIsDisplayed()
            server.artistCapture = server.artistCapture + ("$base/cities" to server.citySaves.single())
            ui.onNodeWithText("Retry save").performTouchInput { click() }
        }
        ui.onNode(hasSetTextAction()).assertDoesNotExist()
        ui.onNodeWithText(title).assertExists()
        val cities = org.json.JSONObject(server.citySaves.single()).getJSONArray("items")
        assertEquals(50, cities.length())
        assertEquals("Osaka", cities.getJSONObject(49).getString("city_name"))
        assertEquals(80, cities.getJSONObject(49).getInt("radius_km"))
        assertEquals(20.75, cities.getJSONObject(0).getDouble("radius_km"), 0.0)
        assertTrue(server.events.isEmpty() && server.previews.isEmpty())
    }

    private fun chartRetry(japanese: Boolean) {
        fun name(en: String, ja: String) = if (japanese) ja else en
        capturePhone = captureDirectory != null
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        val model = app.otohari.home.HomeModel(ui.activity.getSharedPreferences("chart-pages", 0))
        val library = LibraryPlayer(ui.activity, account, rememberQueue = false)
        val path = "/dn/api/v3/home/popular/albums"
        fun page(name: String, offset: Int, more: Boolean) = """
            {"items":[{"title":"$name","artist_name":"Band","local_id":"first","in_library":true}],
             "offset":$offset,"limit":24,"has_more":$more}
        """
        server.artistCapture = mapOf(path to page("First chart album", 0, true))
        ui.setContent {
            DisposableEffect(library) { onDispose { library.release() } }
            CompositionLocalProvider(LocalLanguage provides rememberLanguage()) {
                ListeningTheme(library, ArtworkSurface(), true) {
                    androidx.compose.material3.Surface {
                        Column(Modifier.fillMaxSize().padding(16.dp)) {
                            Explore(account, library, false, null, app.otohari.core.ExploreSection.Popular,
                                app.otohari.core.ChartPeriod.Week, emptyList(), { error("Release page") }, model,
                                {}, { error("Sign-out") }, {}, { _, _ -> }, {}, {}, {}, { error("Exit") })
                        }
                    }
                }
            }
        }
        fun choose(label: String) = ui.onNodeWithText(label).performScrollTo().performClick()
        ui.onNodeWithText("First chart album", substring = true).assertExists()
        server.artistCapture = mapOf(path to "invalid")
        choose(name("Next page", "次のページ"))
        ui.onNodeWithText(name("Couldn’t load the next page.", "次のページを読み込めませんでした。")).assertIsDisplayed()
        ui.onNodeWithText("First chart album", substring = true).assertExists()
        ui.onNodeWithText(name("Previous page", "前のページ")).assertDoesNotExist()
        ui.onNodeWithText(name("Popular", "人気")).assertExists()
        ui.onNodeWithText(name("This week", "今週")).assertExists()
        ui.onNodeWithText(name("Band · In library", "Band · ライブラリ内")).assertIsDisplayed()
        capture(if (japanese) "chart-retry-ja" else "chart-retry")
        server.artistCapture = mapOf(path to page("Stale album", 0, false))
        choose(name("Retry", "再試行"))
        ui.onNodeWithText("First chart album", substring = true).assertExists()
        ui.onNodeWithText("Stale album", substring = true).assertDoesNotExist()
        server.artistCapture = mapOf(path to page("Second chart album", 24, false))
        choose(name("Retry", "再試行"))
        ui.onNodeWithText("Second chart album", substring = true).assertExists()
        ui.onNodeWithText("First chart album", substring = true).assertDoesNotExist()
        ui.onNodeWithText(name("Next page", "次のページ")).assertDoesNotExist()
        server.artistCapture = mapOf(path to page("First chart album", 0, true))
        choose(name("Previous page", "前のページ"))
        ui.onNodeWithText("First chart album", substring = true).assertExists()
        assertEquals(listOf("0", "24", "24", "24", "0"), server.exploreOffsets)
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun genrePhoneStartsStationAndRetainsPinnedBatch() = genreStation(false)

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneDiscoverRadioGuideSeparatesSuggestionsFromPlayback() = discoverStation(false)

    @Test fun remoteDiscoverRadioGuideSeparatesSuggestionsFromPlayback() = discoverStation(true)

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneDiscoverRadioGuideClearsFloatingDockAndCancelsPendingStation() = discoverStation(false, floating = true)

    private fun discoverStation(tv: Boolean, floating: Boolean = false) {
        server.discoverDocument = """{"sections":[{"key":"radio_sections","content":{"shape":"shelves","shelves":[{
            "title":"Radio: Sundown","radio_seed_type":"genre","radio_seed_id":"Jazz",
            "items":[
                {"kind":"genre","name":"Cool jazz"},
                {"kind":"artist","name":"Miles","in_library":true,"local_id":"a"},
                {"kind":"track","title":"Dawn","artist_name":"June"},
                {"kind":"album","title":"Dusk","artist_name":"June","in_library":true,"local_id":"album1"},
                {"kind":"album","title":"Another Dusk","artist_name":"Miles","in_library":true,"local_id":"album2"},
                {"kind":"album","title":"Unlinked","artist_name":"June"},
                {"kind":"album","title":"Duplicate","in_library":true,"local_id":"album1"},
                {"kind":"artist","name":"Duplicate artist","in_library":true,"local_id":"a"},
                {"kind":"track","title":"Dawn","artist_name":"Miles"}
            ]}]}}]}"""
        capturePhone = !tv
        lateinit var library: LibraryPlayer
        launchLibrary(tv) {
            library = it
            serveAudio(it, wave(), java.util.concurrent.CopyOnWriteArrayList())
        }
        if (!tv) ui.runOnIdle {
            library.preferences.setInterface(library.preferences.interfaceAppearance.value.copy(floating = floating))
            library.preferences.setMini(app.otohari.core.MiniLayout(after = app.otohari.core.MiniButton.Queue))
        }
        val song = app.otohari.core.Track("1", "First signal", "Band", "Morning", "album", 12.0)
        ui.runOnIdle { library.play(listOf(song), 0) }
        awaitPlayback(library) { "start:1" in server.events && library.player.isPlaying }
        val previous = library.queueID
        if (tv) {
            press(Key.DirectionRight)
            press(Key.DirectionCenter)
            downTo("Sundown", 7)
            press(Key.DirectionCenter)
            ui.onNodeWithText("Start station").assertIsFocused()
            press(Key.DirectionRight)
            ui.onNodeWithText("View station queue").assertIsFocused()
            press(Key.DirectionRight)
            ui.onNodeWithText("Pin station to Home").assertIsFocused()
            press(Key.DirectionCenter)
            ui.onNodeWithText("Unpin station from Home").assertIsFocused()
        } else {
            ui.onNodeWithText("Discover").performClick()
            ui.onNodeWithText("Sundown").performScrollTo().performClick()
            ui.onNodeWithText("Pin station to Home").performClick()
            ui.onNodeWithText("Unpin station from Home").assertIsDisplayed()
            ui.onNode(hasText("Discover") and isSelectable()).assertIsSelected()
            ui.onNodeWithText("First signal").assertIsDisplayed().performClick()
            ui.onNodeWithContentDescription("Back to music").assertIsDisplayed().performClick()
            ui.mainClock.advanceTimeBy(500)
            ui.onNodeWithText("Unpin station from Home").assertIsDisplayed()
            capture(if (floating) "station-floating" else "station-guide")
        }
        ui.onNodeWithText("Albums").assertIsDisplayed()
        ui.onNodeWithText("Dusk").assertIsDisplayed()
        if (!tv) {
            val feed = ui.onNode(hasScrollToIndexAction())
            feed.performScrollToNode(hasText("Unlinked"))
            feed.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy) { it(0f, 1000f) }
            ui.waitForIdle()
            val last = ui.onNodeWithText("Unlinked").fetchSemanticsNode().boundsInRoot
            val mini = ui.onNodeWithText("First signal").fetchSemanticsNode().boundsInRoot
            assertTrue(last.bottom <= mini.top)
            if (floating) capture("station-final-row")
            ui.onNodeWithText("Other recommendations").assertIsDisplayed()
            ui.onNodeWithText("Unlinked").assertIsDisplayed()
            ui.onNodeWithContentDescription("Queue").assertIsDisplayed().performClick()
            ui.mainClock.advanceTimeBy(500)
            capture("station-queue")
            ui.onNodeWithText("Back to music").assertIsDisplayed().performClick()
            ui.mainClock.advanceTimeBy(500)
            ui.onNodeWithText("Unlinked").assertIsDisplayed()
        }
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        if (tv) ui.onNodeWithText("Sundown").assertIsFocused()
        else {
            ui.onNodeWithText("Sundown").assertIsDisplayed().performClick()
            if (floating) {
                ui.onNodeWithText("Start station").performClick()
                ui.waitUntil(5000) { server.plans.get() == 1 }
                ui.onNodeWithText("First signal").performClick()
                ui.onNodeWithContentDescription("Back to music").assertIsDisplayed()
                server.finishMix()
                ui.onNodeWithContentDescription("Back to music").performClick()
                ui.mainClock.advanceTimeBy(500)
                ui.onNodeWithText("Start station").assertIsDisplayed()
            }
            ui.onNode(hasText("Home") and isSelectable()).performClick()
            ui.onNode(hasText("Home") and isSelectable()).assertIsSelected()
            ui.onNodeWithText("Start station").assertDoesNotExist()
            ui.onNodeWithText("First signal").assertIsDisplayed()
        }
        ui.runOnIdle {
            assertEquals(previous, library.queueID)
            assertEquals(listOf("1"), library.queue.map { it.id })
            assertTrue(library.player.isPlaying)
            assertNull(library.stationStatus.value)
        }
        assertEquals(listOf("start:1"), server.events.filter { it.startsWith("start:") })
        assertEquals(if (floating) 1 else 0, server.plans.get())
    }

    @Test fun genreRemoteStartsStationAndRetainsPinnedBatch() = genreStation(true)

    private fun genreStation(tv: Boolean) {
        val account = runBlocking { server.client(if (tv) "otohari-tv" else "otohari").link("Test") {} }
        server.discoverDocument = """{"sections":[{"key":"genre_list","content":{"shape":"shelf","shelf":{
            "title":"Genres","items":[{"kind":"genre","name":"Jazz"}]}}}]}"""
        capturePhone = !tv
        lateinit var library: LibraryPlayer
        launchLibrary(tv, rememberQueue = true, withDownloads = true, account = account) {
            library = it
            serveAudio(it, wave(), java.util.concurrent.CopyOnWriteArrayList())
        }
        if (tv) {
            press(Key.DirectionRight)
            press(Key.DirectionCenter)
            downTo("Jazz", 7)
            press(Key.DirectionCenter)
            ui.onNodeWithText("Library tracks").assertIsFocused()
            press(Key.DirectionRight)
            ui.onNodeWithText("Start station").assertIsFocused()
            press(Key.DirectionRight)
            ui.onNodeWithText("More actions").assertIsFocused()
            press(Key.DirectionCenter)
            ui.onNodeWithText("View station queue").assertIsFocused()
            ui.onNode(isDialog()).performKeyInput { pressKey(Key.DirectionDown) }
            ui.onNodeWithText("Pin station to Home").assertIsFocused()
            ui.onNode(isDialog()).performKeyInput { pressKey(Key.DirectionCenter) }
        } else {
            ui.onNodeWithText("Discover").performClick()
            ui.onNodeWithText("Jazz").performScrollTo().performClick()
            capture("genre-station")
            ui.onNodeWithText("More actions").performClick()
            ui.onNodeWithText("View station queue").assertIsDisplayed()
            ui.onNodeWithText("Pin genre to Home").performClick()
            ui.onNodeWithText("More actions").performClick()
            ui.onNodeWithText("Unpin genre from Home").assertExists()
            ui.onNodeWithText("Pin station to Home").performClick()
        }
        ui.waitForIdle()
        assertEquals(0, server.plans.get())
        assertTrue(server.events.isEmpty())
        if (tv) {
            ui.onNodeWithText("More actions").assertIsFocused()
            press(Key.DirectionLeft)
        }
        fun start() {
            if (tv) {
                ui.onNodeWithText("Start station").assertIsFocused()
                press(Key.DirectionCenter)
            } else ui.onNodeWithText("Start station").performClick()
        }
        start()
        ui.waitUntil(5000) { server.plans.get() == 1 }
        if (tv) {
            ui.onNodeWithText("Cancel").assertIsFocused()
            press(Key.DirectionCenter)
        } else ui.onNodeWithText("Cancel").performClick()
        server.finishMix()
        ui.waitForIdle()
        assertNull(library.current)
        assertTrue(server.events.isEmpty())
        server.radioReply = """{"tracks":[{"in_library":false,"local_file_id":"external"}]}"""
        start()
        ui.onNodeWithText("No playable library tracks for this station.").assertIsDisplayed()
        assertTrue(server.events.isEmpty())
        server.radioReply = """{"tracks":[{"in_library":true,"local_file_id":"1","track_name":"North","duration_s":12},
            {"in_library":false,"local_file_id":"external"},
            {"in_library":true,"local_file_id":"2","track_name":"South","duration_s":12}]}"""
        start()
        awaitPlayback(library) { "start:1" in server.events && library.player.isPlaying }
        assertEquals(listOf("1", "2"), library.queue.map { it.id })
        val first = server.radioBodies.first()
        assertEquals("genre", first.getString("seed_type"))
        assertEquals("Jazz", first.getString("seed_id"))
        assertEquals("library", first.getString("mode"))
        val home = app.otohari.home.HomeModel(ui.activity.getSharedPreferences("home", 0), !tv)
        runBlocking { home.connect(account) }
        val station = home.layout.pins.single { it.kind == app.otohari.core.Kind.Radio }
        assertEquals("genre:Jazz", station.id)
        assertEquals(listOf("1", "2"), home.layout.savedBatch(station))
        if (!tv) assertTrue(home.layout.pins.any { it.kind == app.otohari.core.Kind.Genre && it.id == "Jazz" })
        val queueID = library.queueID
        if (tv) ui.onNodeWithText("Back to music").assertIsDisplayed()
        else ui.onNodeWithContentDescription("Back to music").assertIsDisplayed()
        server.artistCapture = mapOf("/dn/api/v3/home/genre/Jazz" to "invalid")
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.mainClock.advanceTimeBy(500)
        ui.onNodeWithText("Owned record").assertIsDisplayed()
        if (tv) ui.onNodeWithText("Start station").assertIsFocused()
        else ui.onNode(hasText("Discover") and isSelectable()).assertIsSelected()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        if (tv) ui.onNodeWithText("Jazz").assertIsFocused()
        else ui.onNodeWithText("Start station").assertDoesNotExist()
        assertEquals(queueID, library.queueID)
        assertEquals(1, server.events.count { it == "start:1" })
    }

    @Test @Config(qualifiers = "ja-rJP-w320dp-h700dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneJapaneseGenreOpensStationQueueWithoutStarting() {
        capturePhone = captureDirectory != null
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        val model = app.otohari.home.HomeModel(ui.activity.getSharedPreferences("genre-queue-test", 0), true)
        runBlocking { model.connect(account) }
        val library = LibraryPlayer(ui.activity, account, rememberQueue = false)
        val guide = requireNotNull(app.otohari.core.genreGuide("Jazz"))
        var opened: app.otohari.core.Pin? = null
        ui.setContent {
            DisposableEffect(library) { onDispose { library.release() } }
            CompositionLocalProvider(LocalLanguage provides rememberLanguage()) {
                ListeningTheme(library, ArtworkSurface(), true) {
                    androidx.compose.material3.Surface {
                        Column(Modifier.fillMaxSize().padding(16.dp)) {
                            Explore(account, library, false, guide, app.otohari.core.ExploreSection.Popular,
                                app.otohari.core.ChartPeriod.Week, emptyList(), { error("Page") }, model,
                                { error("Playback") }, { error("Expired") }, { opened = it },
                                { _, _ -> error("Play") }, {}, {}, {}, { error("Exit") })
                        }
                    }
                }
            }
        }
        ui.onNodeWithText("ラジオを再生").assertIsDisplayed()
        capture("genre-station-ja")
        ui.onNodeWithText("その他の操作").performClick()
        ui.onNodeWithText("ステーションをホームにピン留め").assertIsDisplayed()
        ui.onNodeWithText("ラジオのキューを表示").performClick()
        ui.waitForIdle()
        assertEquals(requireNotNull(guide.playbackStation), opened)
        assertEquals(0, server.plans.get())
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun genrePhoneReturnsToArtistChartAfterSongPlayback() = genreArtistReturn(false)

    @Test fun genreRemoteReturnsToArtistChartAfterSongPlayback() = genreArtistReturn(true)

    private fun genreArtistReturn(tv: Boolean) {
        server.discoverDocument = """{"sections":[{"key":"genre_list","content":{"shape":"shelf","shelf":{
            "title":"Genres","items":[{"kind":"genre","name":"Jazz"}]}}}]}"""
        val artist = "11111111-1111-4111-8111-111111111111"
        server.artistCapture = mapOf("/dn/api/v3/home/genre/Jazz" to """
            {"genre":"Jazz","popular":{"artists":[{"name":"Jazz headliner","musicbrainz_id":"$artist"}]}}""")
        lateinit var player: LibraryPlayer
        launchLibrary(tv) {
            player = it
            serveAudio(it, wave(seconds = 60), java.util.concurrent.CopyOnWriteArrayList())
        }
        fun tap(label: String) = ui.onNodeWithText(label).performScrollTo().performClick()
        if (tv) {
            press(Key.DirectionRight)
            press(Key.DirectionCenter)
            downTo("Jazz", 7)
            press(Key.DirectionCenter)
            downTo("Artist", 6)
            press(Key.DirectionCenter)
            tap("Top songs")
            tap("Play")
        } else {
            ui.onNodeWithText("Discover").performClick()
            tap("Jazz")
            tap("Jazz headliner")
            tap("Releases")
            ui.onNodeWithText("Top songs").performClick()
            tap("Local hit")
        }
        awaitPlayback(player) { "start:2" in server.events && player.player.isPlaying }
        if (tv) ui.onNodeWithText("Back to music").assertIsDisplayed()
        else ui.onNodeWithContentDescription("Back to music").assertIsDisplayed()
        val queue = player.queueID
        server.artistCapture = mapOf("/dn/api/v3/artists/$artist/top-songs" to "invalid")
        fun back() {
            ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
            ui.mainClock.advanceTimeBy(500)
        }
        back()
        ui.onNodeWithText("Sample only").assertIsDisplayed()
        if (tv) ui.onNodeWithText("Play").assertIsFocused()
        else {
            ui.onNodeWithText("Top songs").assertIsDisplayed()
            ui.onNode(hasText("Discover") and isSelectable()).assertIsSelected()
            ui.onNode(hasText("Local hit") and hasAnyAncestor(hasScrollAction())).performScrollTo()
                .performTouchInput { longClick() }
            ui.onNodeWithText("1 selected").assertIsDisplayed()
            ui.onNode(hasText("Discover") and isSelectable()).assertDoesNotExist()
            back()
            ui.onNodeWithText("1 selected").assertDoesNotExist()
            ui.onNode(hasText("Discover") and isSelectable()).assertIsSelected()
        }
        back()
        ui.onNodeWithText("Start station").assertIsDisplayed()
        if (tv) ui.onNodeWithText("Artist").assertIsFocused()
        else {
            // The mini-player also names the artist. Reopen only the Jazz result.
            ui.onNode(hasText("Jazz headliner") and hasAnyAncestor(hasScrollAction())).assertIsDisplayed().performClick()
            ui.onNodeWithText("Releases").assertIsDisplayed()
        }
        assertEquals(queue, player.queueID)
        assertEquals(listOf("2"), player.queue.map { it.id })
        assertEquals(1, server.events.count { it == "start:2" })
    }

    @Test fun genreRemoteOpensBothShelvesAndPagesWithoutStartingPlayback() {
        server.discoverDocument = """{"sections":[{"key":"genre_list","content":{"shape":"shelf","shelf":{
            "title":"Genres","items":[{"kind":"genre","name":"Jazz"}]}}}]}"""
        launchLibrary(television = true)
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        downTo("Jazz", 7)
        press(Key.DirectionCenter)
        ui.onNodeWithText("Library tracks").assertIsDisplayed()
        ui.onNodeWithText("Start station").assertIsDisplayed()
        ui.onNodeWithText("Owned record").assertIsDisplayed()
        downTo("Next page", 7)
        server.artistCapture = mapOf("/dn/api/v3/home/genre/Jazz" to "invalid")
        press(Key.DirectionCenter)
        ui.onNodeWithText("Retry").assertIsFocused()
        ui.onNodeWithText("Owned record").assertExists()
        ui.onNodeWithText("Previous page").assertDoesNotExist()
        server.artistCapture = emptyMap()
        press(Key.DirectionCenter)
        ui.onNodeWithText("Second artist").assertIsDisplayed()
        ui.onNodeWithText("Library tracks").assertIsFocused()
        ui.onNodeWithText("Owned record").assertDoesNotExist()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("Owned record").assertIsDisplayed()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("Jazz").assertIsFocused()
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun genrePhoneCanFindAnUnlistedGenreAndReturnToDiscover() {
        server.discoverDocument = """{"sections":[]}"""
        launchLibrary(television = false)
        ui.onNodeWithText("Discover").performClick()
        ui.onNodeWithText("Find a genre").performScrollTo().performClick()
        ui.onNode(hasSetTextAction()).performTextReplacement(" Jazz ")
        ui.onNodeWithText("Browse genre").performClick()
        ui.onNodeWithText("Owned record").assertIsDisplayed()
        ui.onNodeWithText("First artist").assertIsDisplayed()
        ui.onNodeWithContentDescription("Back").performClick()
        ui.onNodeWithText("Find a genre").assertExists()
        assertTrue(server.events.isEmpty())
    }

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneRecentListenActionsFromPreviewAndList() = recentListenActions(false)

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun remoteRecentListenActionsKeepPausedSongAndFocus() = recentListenActions(true)

    private fun recentListenActions(tv: Boolean) {
        capturePhone = captureDirectory != null
        val session = runBlocking { server.client(if (tv) "otohari-tv" else "otohari").link("Device") {} }
        val owner = runBlocking { session.homeKey() }
        ui.activity.getSharedPreferences("home", 0).edit().putString("$owner.shelves", "recent_listens")
            .putBoolean("$owner.recent", false).apply()
        server.homeDocument = """{"sections":[{"key":"recently_played","content":{"shape":"shelf","shelf":{
            "type":"tracks","source":"local","items":[{"kind":"track","title":"Rivers",
            "artist_name":"Unit","album_name":"Album","listened_at":"2026-12-15T22:14:32+09:00"},
            {"kind":"track","title":"Unknown recording"}]}}}]}"""
        fun song(id: Int) = """{"id":"$id","title":"Rivers","artist_name":"Unit","album_id":"a","album_title":"Album",
            "file_format":"wav","duration_seconds":12}"""
        server.filteredSongs = """{"items":[${song(2)},${song(3)}]}"""
        val player = pausedAutoplay(tv)
        val more = ui.onNodeWithContentDescription("More actions · Rivers")
        if (tv) {
            downTo("Rivers", 12)
            press(Key.DirectionDown)
            more.assertIsFocused()
        }
        more.assertIsDisplayed()
        ui.onNodeWithContentDescription("More actions · Unknown recording").assertDoesNotExist()
        capture(if (tv) "tv-history-actions" else "phone-history-actions")
        if (tv) press(Key.DirectionCenter) else more.performTouchInput { click() }
        ui.waitUntilExactlyOneExists(hasText("Multiple local copies. Choose one in Search."), 5000)
        dismissDialogWithBack()
        assertEquals(listOf("1"), player.queue.map { it.id })
        server.filteredSongs = """{"items":[${song(2)}]}"""
        if (tv) {
            more.assertIsFocused()
            press(Key.DirectionCenter)
            ui.waitUntilExactlyOneExists(hasText("Track details") and isFocused(), 5000)
            repeat(12) {
                if (ui.onAllNodes(hasText("Play next") and isFocused()).fetchSemanticsNodes().isEmpty())
                    pressDialog(Key.DirectionDown)
            }
            ui.onNodeWithText("Play next").assertIsFocused()
            pressDialog(Key.DirectionCenter)
            more.assertIsFocused()
        } else {
            ui.onNode(hasText("Recently played") and hasContentDescription("Show all")).performClick()
            more.performTouchInput { click() }
            ui.waitUntilExactlyOneExists(hasText("Play next"), 5000)
            ui.onNodeWithText("Play next").performScrollTo().performClick()
        }
        assertEquals(listOf("1", "2"), player.queue.map { it.id })
        assertEquals(2000L, player.player.currentPosition)
        assertFalse(player.player.playWhenReady)
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneRecentListenLibraryCancelsDelayedLookupAndCanRetry() {
        val session = runBlocking { server.client("otohari").link("Phone") {} }
        val owner = runBlocking { session.homeKey() }
        ui.activity.getSharedPreferences("home", 0).edit().putString("$owner.library.order", "recently-played").apply()
        server.homeDocument = """{"sections":[{"key":"recently_played","content":{"shape":"shelf","shelf":{
            "type":"tracks","source":"local","items":[{"kind":"track","title":"Rivers",
            "artist_name":"Unit","album_name":"Album","local_album_id":"a"}]}}}]}"""
        server.filteredSongs = """{"items":[{"id":"2","title":"Rivers","artist_name":"Unit","album_id":"a",
            "album_title":"Album","file_format":"wav","duration_seconds":12}],"next":"page-two"}"""
        val player = pausedAutoplay(false)
        ui.onNodeWithText("Library").performTouchInput { click() }
        val more = ui.onNodeWithContentDescription("More actions · Rivers")
        more.assertIsDisplayed().performTouchInput { click() }
        ui.waitUntilExactlyOneExists(hasText("Couldn’t check your library. Try again."), 5000)
        dismissDialogWithBack()
        ui.onNodeWithText("Recently played").performClick()
        more.assertIsDisplayed().performTouchInput { click() }
        ui.waitForIdle()
        assertEquals(2, server.pageReads.size)
        ui.onNodeWithText("Finding this recording…").assertIsDisplayed()
        dismissDialogWithBack()
        server.finishRefill()
        ui.waitForIdle()
        ui.onNode(isDialog()).assertDoesNotExist()
        assertEquals(listOf("1"), player.queue.map { it.id })
        more.performTouchInput { click() }
        ui.waitUntilExactlyOneExists(hasText("Add to queue"), 5000)
        ui.onNodeWithText("Add to queue").performScrollTo().performClick()
        assertEquals(listOf("1", "2"), player.queue.map { it.id })
        assertEquals(2000L, player.player.currentPosition)
        assertFalse(player.player.playWhenReady)
    }

    @Test fun remoteListenTimeStaysWithinTheFocusableSong() = listenTime(true)

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneListenTimeSurvivesExpandingTheShelf() = listenTime(false)

    private fun listenTime(television: Boolean) {
        val session = runBlocking { server.client(if (television) "otohari-tv" else "otohari").link("Device") {} }
        val owner = runBlocking { session.homeKey() }
        ui.activity.getSharedPreferences("home", 0).edit().putString("$owner.shelves", "recent_listens")
            .putBoolean("$owner.recent", false).apply()
        server.homeDocument = """{"sections":[{"key":"recently_played","content":{"shape":"shelf","shelf":{
            "type":"tracks","source":"local","items":[{"kind":"track","title":"Yesterday",
            "artist_name":"Unit","album_name":"Album","listened_at":"2026-12-15T22:14:32+09:00"}]}}}]}"""
        launchLibrary(television)
        val time = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT)
            .format(java.util.Date(1797340472000L))
        val row = hasText("Yesterday") and hasText(time) and hasClickAction()
        if (television) downTo("Yesterday", 12)
        ui.onNode(row).assertIsDisplayed()
        if (television) ui.onNode(row).assertIsFocused()
        else {
            ui.onNode(hasText("Recently played") and hasContentDescription("Show all")).performClick()
            ui.onNode(hasText("Recently played") and hasContentDescription("Show less")).assertIsDisplayed()
            ui.onNode(row).assertIsDisplayed()
        }
        assertTrue(server.events.isEmpty())
    }

    @Test fun remoteHomeBuildKeepsNavigationFocusWhileMixAndChartArrive() = homeBuild(true)

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneHomeBuildKeepsFavoritePlayableWhileMixAndChartArrive() = homeBuild(false)

    private fun homeBuild(television: Boolean) {
        val session = runBlocking { server.client(if (television) "otohari-tv" else "otohari").link("Device") {} }
        val owner = runBlocking { session.homeKey() }
        ui.activity.getSharedPreferences("home", 0).edit()
            .putString("$owner.shelves", "favorite_tracks,daily_mixes,popular_albums")
            .putBoolean("$owner.recent", false).apply()
        server.homeDocument = """{"refreshing":true,"sections":[]}"""
        server.discoverDocument = """{"refreshing":true,"sections":[]}"""
        server.favorites = """{"items":[{"id":"1","title":"Favorite song","artist_name":"Band","album_id":"record01",
            "album_title":"Album","file_format":"wav","duration_seconds":12}]}"""
        lateinit var library: LibraryPlayer
        launchLibrary(television) { library = it; serveAudio(it, wave(), java.util.concurrent.CopyOnWriteArrayList()) }
        ui.onNodeWithText("Updating Home…").assertIsDisplayed()
        ui.onNodeWithText("Favorite song").assertExists()
        if (television) ui.onNodeWithText("Home").assertIsFocused()
        else {
            ui.onNodeWithText("Favorite song").performTouchInput { click() }
            awaitPlayback(library) { library.player.isPlaying && "start:1" in server.events }
        }
        server.discoverDocument = """{"refreshing":false,"sections":[{"key":"daily_mixes","content":{"shape":"mixes","mixes":[{"id":"daily-1","name":"Morning","tracks":[{"local_track_id":"1","title":"First","artist_name":"Band","file_format":"wav","duration_seconds":12}]}]}}]}"""
        ui.mainClock.advanceTimeBy(2400)
        ui.waitForIdle()
        ui.onNodeWithText("Updating Home…").assertExists()
        if (television) {
            ui.onNodeWithText("Home").assertIsFocused()
            downTo("Morning", 12)
        } else ui.onNodeWithText("Morning").assertExists()
        server.homeDocument = """{"refreshing":false,"sections":[{"key":"popular_albums","content":{"shape":"shelf","shelf":{"type":"albums","source":"local","items":[{"kind":"album","title":"Hot album","in_library":true,"local_id":"hot"}]}}}]}"""
        ui.mainClock.advanceTimeBy(3200)
        ui.waitForIdle()
        ui.onNodeWithText("Updating Home…").assertDoesNotExist()
        server.holdDiscover = true
        if (television) {
            ui.onNodeWithText("Morning").assertIsFocused()
            press(Key.DirectionCenter)
            ui.onNodeWithText("First").assertIsDisplayed()
            ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
            ui.onNodeWithText("Morning").assertIsFocused()
            downTo("Hot album", 6)
        } else {
            ui.onNodeWithText("Hot album").assertExists()
            ui.onNodeWithText("Morning").performScrollTo().performTouchInput { click() }
            ui.onNodeWithText("First").performScrollTo().assertIsDisplayed()
        }
        assertEquals(3, server.homeReads.get())
        assertEquals(0, server.rebuilds.get())
        if (!television) {
            assertEquals("1", library.current?.id)
            assertTrue(library.player.isPlaying)
            assertEquals(1, server.events.count { it == "start:1" })
        }
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phonePullRefreshesDiscoverAndRequestsWithoutPlaying() {
        capturePhone = true
        launchLibrary(false)
        ui.onNodeWithText("Discover").performClick()
        ui.waitUntilExactlyOneExists(hasText("Morning"), 5000)
        ui.onNodeWithContentDescription("Edit Discover").assertDoesNotExist()
        ui.onNodeWithContentDescription("Play queue").assertDoesNotExist()
        server.registry = """{"pages":{"discover":[{"key":"top_picks","enabled":true}]}}"""
        fun pull() {
            ui.onNodeWithContentDescription("Refresh").assertDoesNotExist()
            ui.onNode(hasScrollToIndexAction()).performTouchInput {
                swipe(center.copy(y = 52f), center.copy(y = height * .78f), 480)
            }
            ui.mainClock.advanceTimeBy(500)
        }
        ui.onNodeWithText("By ear").assertIsDisplayed()
        ui.onNodeWithText("Weekly settings").assertDoesNotExist()
        capture("browse-discover")
        ui.onNodeWithText("Show all").performClick()
        ui.onNodeWithText("Weekly settings").assertIsDisplayed()
        capture("discover-links-expanded")
        ui.onNodeWithText("Show less").performClick()
        ui.onNodeWithText("Weekly settings").assertDoesNotExist()
        pull()
        ui.waitUntil(5000) { server.rebuilds.get() == 1 }
        fun response(title: String) = mapOf(
            "/dn/api/v3/me" to """{"id":"listener","role":"user"}""",
            "/dn/api/v3/requests/active" to """{"items":[{"album_title":"$title","artist_name":"Band",
                "request_kind":"album","musicbrainz_id":"11111111-1111-4111-8111-111111111111",
                "user_id":"listener","requested_at":1797336000,"status":"queued"}]}""",
            "/dn/api/v3/requests/history" to """{"page":1,"total_pages":1,"total":0,"items":[]}"""
        )
        server.artistCapture = response("First request")
        ui.onNode(hasText("Requests") and isSelectable()).performClick()
        ui.waitUntilExactlyOneExists(hasText("First request"), 5000)
        server.artistCapture = response("Second request")
        pull()
        ui.waitUntilExactlyOneExists(hasText("Second request"), 5000)
        ui.onNodeWithText("First request").assertDoesNotExist()
        capture("browse-requests")
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneDiscoverHistoryKeepsFirstImportOptional() {
        server.importStage = "null"
        launchLibrary(false)
        ui.onNodeWithText("Discover").performTouchInput { click() }
        ui.waitUntilExactlyOneExists(hasText("Bring in your ListenBrainz history"), 5000)
        ui.onNodeWithText("Import listening history").performClick()
        ui.waitUntilExactlyOneExists(hasText("Your DroppedNeedle account · all devices"), 5000)
        ui.onNodeWithText("Back").performClick()
        ui.waitUntilExactlyOneExists(hasText("Not now"), 5000)
        ui.onNodeWithText("Not now").performClick()
        ui.onNodeWithText("Bring in your ListenBrainz history").assertDoesNotExist()
        val reads = server.historyReads.get()
        ui.onNodeWithText("Home").performTouchInput { click() }
        ui.onNodeWithText("Discover").performTouchInput { click() }
        ui.waitForIdle()
        ui.onNodeWithText("Bring in your ListenBrainz history").assertDoesNotExist()
        assertEquals(reads, server.historyReads.get())
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun remoteDiscoverHistoryFollowsImportAndStopsCheckingOnCompletion() {
        server.importStage = "\"pending\""
        launchLibrary(true)
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        ui.waitUntilExactlyOneExists(hasText("Waiting for ListenBrainz"), 5000)
        ui.onNodeWithText("View import details").requestFocus()
        server.importStage = "\"current\""
        ui.mainClock.advanceTimeBy(30_050)
        ui.waitUntilExactlyOneExists(hasText("History imported"), 5000)
        val reads = server.historyReads.get()
        ui.mainClock.advanceTimeBy(31_000)
        ui.onNodeWithText("View import details").assertIsFocused()
        assertEquals(reads, server.historyReads.get())
        press(Key.DirectionCenter)
        ui.waitUntilExactlyOneExists(hasText("Discover history"), 5000)
        ui.onNodeWithText("Back").requestFocus()
        press(Key.DirectionCenter)
        ui.onNodeWithText("History imported").assertIsDisplayed()
        assertTrue(server.events.isEmpty())
    }

    @Test fun remoteColdDiscoverPopulatesWithoutRequestingRebuild() = coldDiscover(true)

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneColdDiscoverPopulatesWithoutRequestingRebuild() = coldDiscover(false)

    private fun coldDiscover(television: Boolean) {
        server.discoverDocument = """{"refreshing":true,"sections":[]}"""
        launchLibrary(television)
        if (television) {
            press(Key.DirectionRight)
            press(Key.DirectionCenter)
        } else ui.onNodeWithText("Discover").performTouchInput { click() }
        ui.onNodeWithText("Updating recommendations…").assertIsDisplayed()
        ui.onNodeWithText("No items in these sections", substring = true).assertDoesNotExist()
        server.discoverDocument = """{"refreshing":false,"sections":[{"key":"daily_mixes","content":{"shape":"mixes","mixes":[{"id":"daily-1","name":"Morning","tracks":[{"local_track_id":"1","title":"First","artist_name":"Band","file_format":"wav","duration_seconds":12}]}]}}]}"""
        ui.mainClock.advanceTimeBy(2500)
        ui.waitForIdle()
        ui.onNodeWithText("Morning").assertExists()
        ui.onNodeWithText("Updating recommendations…").assertDoesNotExist()
        assertEquals(0, server.rebuilds.get())
        assertTrue(server.events.isEmpty())
    }

    @Test fun remoteDiscoverRetainsCurrentMixWhenBackgroundReadFails() {
        launchLibrary(true)
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        ui.onNodeWithText("Morning").assertExists()
        server.discoverDocument = """{"refreshing":true,"sections":[]}"""
        repeat(4) { press(Key.DirectionRight) }
        press(Key.DirectionDown)
        press(Key.DirectionLeft)
        ui.onNodeWithText("Refresh").assertIsFocused()
        press(Key.DirectionCenter)
        ui.onNodeWithText("Updating recommendations…").assertIsDisplayed()
        ui.onNodeWithText("Morning").assertExists()
        server.discoverDocument = """{"refreshing":false}"""
        ui.mainClock.advanceTimeBy(2500)
        ui.waitForIdle()
        ui.onNodeWithText("Couldn’t finish updating. Try Refresh.").assertIsDisplayed()
        ui.onNodeWithText("Morning").assertExists()
        ui.onNodeWithText("Refresh").assertIsFocused()
        // The legacy refresh endpoint is opt-in. This server does not advertise it.
        assertEquals(0, server.rebuilds.get())
    }

    @Test fun remoteRefreshKeepsDiscoverFocusedAndNeverRepostsAnAcceptedRebuildOnReadRetry() {
        launchLibrary(true)
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        ui.onNodeWithText("Morning").assertExists()
        assertEquals(0, server.rebuilds.get())
        server.registry = """{"pages":{"discover":[{"key":"top_picks","enabled":true}]}}"""
        server.holdDiscover = true
        repeat(4) { press(Key.DirectionRight) }
        ui.onNodeWithText("Settings").assertIsFocused()
        press(Key.DirectionDown)
        ui.onNodeWithText("Edit").assertIsFocused()
        press(Key.DirectionLeft)
        ui.onNodeWithText("Refresh").assertIsFocused()
        press(Key.DirectionCenter)
        ui.onNodeWithText("Refreshing…").assertIsFocused()
        ui.onNodeWithText("Morning").assertExists()
        press(Key.DirectionCenter)
        assertEquals(1, server.rebuilds.get())
        server.failDiscoverRead()
        ui.waitForIdle()
        ui.onNodeWithText("Couldn’t refresh. Showing previous results.").assertIsDisplayed()
        ui.onNodeWithText("Morning").assertExists()
        ui.onNodeWithText("Refresh").assertIsFocused()
        server.mix = "Afternoon"
        press(Key.DirectionCenter)
        ui.onNodeWithText("Afternoon").assertExists()
        ui.onNodeWithText("Morning").assertDoesNotExist()
        ui.onNodeWithText("Refresh requested.", substring = true).assertExists()
        assertEquals(1, server.rebuilds.get())
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneHomeTicketDismissalSurvivesReopeningAndCanBeRestored() {
        server.quickPanels = true
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        val prefs = ui.activity.getSharedPreferences("home", 0)
        val date = java.util.GregorianCalendar(2026, java.util.Calendar.JANUARY, 15)
        fun reopen() = app.otohari.home.HomeModel(prefs).also {
            runBlocking { it.connect(account, rememberedPhone = true); it.checkYear(account, date) }
        }
        val model = reopen()
        var opened = 0
        ui.setContent {
            ListeningTheme(null, ArtworkSurface(), true) {
                Column(Modifier.fillMaxSize().padding(16.dp)) {
                    PhoneHeader(false) {}
                    model.yearOffer?.takeIf { it.year > model.dismissedYear }?.let {
                        HomeTicket(it.year, { opened = it.year }, { model.dismissYear(it.year) })
                    }
                    PageTitle(false, "Home")
                }
            }
        }
        capture("home-ticket")
        ui.onNodeWithText("Your year is ready").performClick()
        assertEquals(2025, opened)
        opened = 0
        ui.onNodeWithContentDescription("Dismiss 2025 year in review").performClick()
        ui.onNodeWithText("Your year is ready").assertDoesNotExist()
        assertEquals(0, opened)
        val again = reopen()
        assertNull(again.yearOffer)
        again.dismissYear(0)
        assertEquals(2025, reopen().yearOffer?.year)
        date.add(java.util.Calendar.DATE, 1)
        assertNull(reopen().yearOffer)
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneAccountThemeFollowsHomeAndRespectsManualSelection() = accountThemeJourney(false)

    @Test fun remoteAccountThemeFollowsHomeAndRespectsManualSelection() = accountThemeJourney(true)

    private fun accountThemeJourney(tv: Boolean) {
        val account = runBlocking { server.client(if (tv) "otohari-tv" else "otohari").link(if (tv) "TV" else "Phone") {} }
        val owner = runBlocking { account.homeKey() }
        ui.activity.getSharedPreferences("home", 0).edit().putString("$owner.shelves", "favorite_tracks")
            .putBoolean("$owner.recent", false).apply()
        server.favorites = """{"items":[{"id":"1","title":"Favorite song","artist_name":"Band","album_id":"record01",
            "album_title":"Album","file_format":"wav","duration_seconds":12}]}"""
        val endpoint = "/dn/api/v3/me/appearance"
        server.artistCapture = mapOf(endpoint to """{"theme":"light"}""")
        lateinit var library: LibraryPlayer
        val local = DeviceTheme(ThemePreset.Ocean)
        launchLibrary(tv, account = account, rememberQueue = !tv, withDownloads = !tv) {
            library = it
            it.connectQueue(owner)
            if (generation == 0) it.preferences.setTheme(local)
        }
        fun checkTheme(expected: DeviceTheme, count: Int) {
            ui.waitForIdle()
            assertEquals(count, server.appearanceReads.get())
            assertEquals(expected, library.preferences.theme.value)
            assertFalse(library.player.isPlaying)
        }
        fun refresh() {
            if (tv) ui.onNodeWithText("Refresh").performClick() else pullHome()
        }
        ui.onNodeWithText("Favorite song").assertExists()
        checkTheme(local, 0)
        ui.runOnIdle { library.preferences.followTheme(true) }
        val light = DeviceTheme(ThemePreset.Light)
        val midnight = DeviceTheme(ThemePreset.Midnight)
        checkTheme(light, 1)
        ui.runOnIdle { generation++ }
        checkTheme(light, 2)
        server.artistCapture = mapOf(endpoint to """{"theme":"midnight"}""")
        refresh()
        checkTheme(midnight, 3)
        if (!tv) {
            ui.onNodeWithText("Library").performTouchInput { click() }
            checkTheme(midnight, 3)
            ui.onNodeWithText("Home").performTouchInput { click() }
            checkTheme(midnight, 3)
        }
        ui.runOnIdle { foreground = false }
        server.artistCapture = mapOf(endpoint to "invalid")
        checkTheme(midnight, 3)
        ui.runOnIdle { foreground = true }
        checkTheme(midnight, 4)
        server.artistCapture = mapOf(endpoint to """{"theme":null,"stored":false}""")
        refresh()
        checkTheme(local, 5)
        assertTrue(library.preferences.followsTheme.value)
        server.artistCapture = mapOf(endpoint to """{"theme":"light","site":{"allow_user_css":false},
            "custom_css":{"enabled":true,"text":":root{--color-primary:#abc}"}}""")
        refresh()
        checkTheme(light, 6)
        server.waitingListPath = endpoint
        refresh()
        checkTheme(light, 7)
        ui.runOnIdle { library.preferences.selectTheme(local) }
        server.finishAppearance("""{"theme":"midnight"}""")
        checkTheme(local, 7)
        ui.runOnIdle { generation++ }
        checkTheme(local, 7)
        if (!tv) {
            ui.runOnIdle { library.setOfflineOnly(true) }
            ui.runOnIdle {
                assertTrue(account.offlineOnly)
                library.preferences.followTheme(true)
            }
            checkTheme(light, 7)
            server.artistCapture = mapOf(endpoint to """{"theme":"midnight"}""")
            ui.runOnIdle { library.setOfflineOnly(false) }
            checkTheme(midnight, 8)
            ui.runOnIdle { library.preferences.followTheme(false) }
            checkTheme(local, 8)
        }
    }

    @Test @Config(qualifiers = "ja-rJP-w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneHomeJapaneseSectionRetryPreservesCustomTitle() = homeSectionRetry(tv = false)

    @Test @Config(qualifiers = "ja-rJP-w960dp-h540dp-land-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun remoteHomeJapaneseSectionRetryKeepsDefaultTranslated() = homeSectionRetry(tv = true)

    private fun homeSectionRetry(tv: Boolean) {
        capturePhone = true
        val account = runBlocking { server.client(if (tv) "otohari-tv" else "otohari").link(if (tv) "TV" else "Phone") {} }
        val owner = runBlocking { account.homeKey() }
        val heading = if (tv) "お気に入りの曲" else "Daily mixes"
        val screen = if (tv) "tv" else "phone"
        ui.activity.getSharedPreferences("home", 0).edit().putString("$owner.shelves", "favorite_tracks")
            .putBoolean("$owner.recent", false).putString("$owner.title.favorite_tracks", heading.takeUnless { tv }).apply()
        server.favorites = "invalid"
        lateinit var library: LibraryPlayer
        launchLibrary(tv, account = account) { library = it }
        val message = "更新できませんでした · $heading"
        ui.onNodeWithText(message).assertIsDisplayed()
        ui.onNodeWithText("まだ何もありません。").assertDoesNotExist()
        capture("home-retry-$screen-ja")
        server.favorites = """{"items":[{"id":"1","title":"Favorite song","artist_name":"Band","album_id":"record01",
            "album_title":"Album","file_format":"wav","duration_seconds":12}]}"""
        val action = ui.onNodeWithText("セクションを再読み込み")
        if (tv) {
            action.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.RequestFocus)
            action.assertIsFocused()
            press(Key.DirectionCenter)
        } else action.performTouchInput { click() }
        ui.onNodeWithText(message).assertDoesNotExist()
        ui.onNodeWithText(heading, substring = true).assertIsDisplayed()
        ui.onNodeWithText("Favorite song").assertIsDisplayed()
        assertFalse(library.player.isPlaying)
        if (tv) ui.onNodeWithText("すべて表示", substring = true).assertIsDisplayed()
        capture("home-success-$screen-ja")
    }

    @Test @Config(qualifiers = "ja-rJP-w390dp-h840dp-port-mdpi")
    fun phonePlaylistShuffleKeepsCancelAndRetryActionsInJapanese() {
        var state by mutableStateOf(ShuffleControl.Cancel)
        var attempts = 0
        ui.setContent {
            CompositionLocalProvider(LocalLanguage provides rememberLanguage()) {
                MaterialTheme {
                    PlaylistTransport(4, state != ShuffleControl.Cancel, state, {}, {
                        attempts++
                        state = if (state == ShuffleControl.Cancel) ShuffleControl.Retry else ShuffleControl.Start
                    }, null, false, {})
                }
            }
        }
        ui.onNodeWithText("再生").assertIsNotEnabled()
        ui.onNodeWithText("シャッフルをキャンセル").assertIsEnabled().performClick()
        assertEquals(1, attempts)
        ui.onNodeWithText("シャッフルを再試行").assertIsEnabled().performClick()
        assertEquals(2, attempts)
        ui.onNodeWithText("シャッフル").assertIsEnabled()
    }

    private fun pullHome() {
        ui.onNodeWithContentDescription("Play queue").assertDoesNotExist()
        ui.onNodeWithContentDescription("Downloaded only").assertDoesNotExist()
        ui.onNodeWithContentDescription("Edit Home").assertDoesNotExist()
        ui.onNodeWithContentDescription("Refresh").assertDoesNotExist()
        ui.onNode(hasScrollToIndexAction()).performTouchInput {
            swipe(center.copy(y = 52f), center.copy(y = height * .78f), 480)
        }
        ui.mainClock.advanceTimeBy(500)
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneRefreshKeepsFavoritePlayableUntilAuthoritativeEmptyRetry() {
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        val owner = runBlocking { account.homeKey() }
        ui.activity.getSharedPreferences("home", 0).edit().putString("$owner.shelves", "favorite_tracks")
            .putBoolean("$owner.recent", false).apply()
        server.favorites = """{"items":[{"id":"1","title":"Favorite song","artist_name":"Band","album_id":"record01",
            "album_title":"Album","file_format":"wav","duration_seconds":12}]}"""
        lateinit var library: LibraryPlayer
        launchLibrary(false) { library = it; serveAudio(it, wave(), java.util.concurrent.CopyOnWriteArrayList()) }
        ui.onNodeWithText("Favorite song").assertExists()
        server.favorites = "invalid"
        pullHome()
        ui.onNodeWithText("Retry sections").assertExists()
        ui.onNodeWithText("Favorite song").performTouchInput { click() }
        awaitPlayback(library) { library.player.isPlaying && "start:1" in server.events }
        server.favorites = """{"items":[]}"""
        ui.onNodeWithText("Retry sections").performScrollTo().performTouchInput { click() }
        ui.onNodeWithText("Retry sections").assertDoesNotExist()
        ui.onNodeWithText("Favorite songs").assertIsDisplayed()
        ui.onNodeWithText("Nothing here yet.").assertIsDisplayed()
        ui.onAllNodesWithText("Favorite song").assertCountEquals(1)
        assertEquals("1", library.current?.id)
        assertTrue(library.player.isPlaying)
        assertEquals(1, server.events.count { it == "start:1" })
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneRefreshKeepsFilteredHomeRowsAndClearsThemWhenEmpty() {
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        val owner = runBlocking { account.homeKey() }
        val filter = app.otohari.core.FilteredSection(name = "Water", query = "Rivers", home = app.otohari.core.SectionSlot())
        ui.activity.getSharedPreferences("home", 0).edit()
            .putString("$owner.filters", app.otohari.core.FilteredSection.encode(listOf(filter)))
            .putBoolean("$owner.recent", false).apply()
        server.filteredSongs = """{"items":[{"id":"1","title":"Rivers","artist_name":"Band","album_id":"record01","album_title":"Album"}]}"""
        launchLibrary(false)
        ui.onNodeWithText("Rivers").assertIsDisplayed()
        server.filteredSongs = "invalid"
        pullHome()
        ui.onNodeWithText("Retry Water").assertIsDisplayed()
        ui.onNodeWithText("Rivers").assertIsDisplayed()
        server.filteredSongs = """{"items":[]}"""
        ui.onNodeWithText("Retry Water").performTouchInput { click() }
        ui.onNodeWithText("Rivers").assertDoesNotExist()
        ui.onNodeWithText("No matches.").assertIsDisplayed()
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneRefreshLibraryRetriesOneSectionAndAcceptsEmptyResult() {
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        val owner = runBlocking { account.homeKey() }
        ui.activity.getSharedPreferences("home", 0).edit().putString("$owner.library.order", "favorites").apply()
        server.favorites = """{"items":[{"id":"1","title":"Rivers","artist_name":"Band","album_id":"record01","album_title":"Album"}]}"""
        launchLibrary(false)
        ui.onNodeWithText("Library").performTouchInput { click() }
        ui.onNodeWithText("Rivers").assertIsDisplayed()
        server.favorites = "invalid"
        ui.onNodeWithContentDescription("Refresh").performTouchInput { click() }
        ui.onNodeWithText("Rivers").assertIsDisplayed()
        server.favorites = """{"items":[]}"""
        ui.onNodeWithText("Retry Favorites").performTouchInput { click() }
        ui.onNodeWithText("Rivers").assertDoesNotExist()
        ui.onNodeWithText("No music here yet.").assertIsDisplayed()
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phonePinnedPlanPlaysInPlaceAndReusesTracks() = pinnedPlan(false)

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun remotePinnedPlanPlaysInPlaceAndReusesTracks() = pinnedPlan(true)

    private fun pinnedPlan(television: Boolean) {
        capturePhone = captureDirectory != null
        val account = runBlocking { server.client(if (television) "otohari-tv" else "otohari").link("Test") {} }
        val home = app.otohari.home.HomeModel(ui.activity.getSharedPreferences("home", 0))
        runBlocking { home.connect(account) }
        val band = "12345678-1234-4234-8234-123456789012"
        val recipe = app.otohari.core.LibraryMix("Trip", app.otohari.core.MixMode.Artists,
            listOf(app.otohari.core.MixSeed(band, "Band", "Band", band)))
        val station = app.otohari.core.Pin(app.otohari.core.Kind.Radio, "genre:Jazz", "Midnight radio")
        home.saveMix(recipe)
        val pin = if (television) recipe.pin else station
        home.toggle(pin)
        lateinit var library: LibraryPlayer
        launchLibrary(television, account = account) {
            library = it
            serveAudio(it, wave(), java.util.concurrent.CopyOnWriteArrayList())
        }
        awaitPlayback(library) { library.savedQueues.value != null }
        val song = app.otohari.core.Track("1", "Earlier", "Band", "Record", "album", 12.0)
        ui.runOnIdle {
            library.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Original", 1),
                app.otohari.core.QueueSnapshot(listOf(song), 0, 2400, 0, null))
        }
        ui.waitForIdle()
        if (television) downTo(pin.title, 6)
        fun choose() {
            if (television) {
                ui.onNodeWithText(pin.title).assertIsFocused()
                press(Key.DirectionCenter)
            } else ui.onNodeWithText(pin.title).performTouchInput { click() }
        }
        server.radioReply = """{"tracks":[]}"""
        choose()
        ui.onNodeWithText("No playable tracks for " + pin.title + ".").assertIsDisplayed()
        assertEquals("Earlier", library.current?.title)
        assertFalse(library.player.playWhenReady)
        server.radioReply = null
        choose()
        ui.onNodeWithText("Preparing " + pin.title + "…").assertIsDisplayed()
        if (!television) {
            ui.onNodeWithText("Cancel").performClick()
            server.finishMix()
            ui.waitForIdle()
            assertEquals("Earlier", library.current?.title)
            assertFalse(library.player.playWhenReady)
        }
        server.radioReply = """{"tracks":[{"in_library":true,"local_file_id":"1","track_name":"First","artist_name":"Band","duration_s":12},
            {"in_library":false,"local_file_id":"external"}]}"""
        choose()
        if (television) server.finishMix()
        awaitPlayback(library) { library.player.isPlaying && "start:1" in server.events }
        assertEquals(listOf("First"), library.queue.map { it.title })
        assertEquals(if (television) "items" else "genre", server.radioBodies.last().getString("seed_type"))
        if (!television) assertNotNull(library.stationStatus.value)
        val plansBeforeView = server.plans.get()
        if (television) assertEquals(3, plansBeforeView) else assertTrue(plansBeforeView >= 3)
        ui.onNodeWithText("View tracks").assertIsDisplayed()
        if (capturePhone) {
            ui.mainClock.advanceTimeBy(400)
            capture(if (television) "home-plan-tv" else "home-plan")
        }
        if (television) {
            press(Key.DirectionUp)
            ui.onNodeWithText("View tracks").assertIsFocused()
            press(Key.DirectionCenter)
        } else ui.onNodeWithText("View tracks").performClick()
        ui.waitForIdle()
        ui.onNodeWithText("View tracks").assertDoesNotExist()
        if (!television) ui.onNodeWithText("Start station").assertIsDisplayed()
        assertEquals(plansBeforeView, server.plans.get())
        assertEquals("First", library.current?.title)
    }

    @Test fun remotePinnedMixRefreshesAndRestoresAfterOneListen() = pinnedMixRecovery(television = true)

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phonePinnedMixRefreshesAndRestoresAfterOneListen() = pinnedMixRecovery(television = false)

    private fun pinnedMixRecovery(television: Boolean) {
        server.twoTracks = true
        val audio = wave()
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        lateinit var library: LibraryPlayer
        launchLibrary(television, rememberQueue = true) { owner ->
            library = owner
            serveAudio(owner, audio, requests)
        }
        fun activate(title: String) {
            if (television) {
                downTo(title, 6)
                press(Key.DirectionCenter)
            } else ui.onNodeWithText(title).performScrollTo().performTouchInput { click() }
        }
        if (television) {
            press(Key.DirectionRight)
            activate("Discover")
            downTo("Morning", 5)
        } else ui.onNodeWithText("Discover").performTouchInput { click() }
        activate("Pin")
        ui.onNodeWithText("Unpin").assertIsDisplayed()
        val original = library
        ui.runOnIdle { server.mix = "Afternoon"; generation++ }
        ui.waitForIdle()
        assertNotSame(original, library)
        activate("Morning")
        ui.onNodeWithText("Afternoon song").assertIsDisplayed()
        activate("Play")
        awaitNaturalEnd(library) { "start:2" in server.events && library.player.currentPosition >= 1000L }
        val active = library
        ui.runOnIdle { if (television) library.leaveTelevision() else library.player.pause() }
        // Pause is asynchronous. Capture Media3's settled position before recreating the player.
        awaitPlayback(library) { !library.player.isPlaying && server.pauses.lastOrNull() == true }
        val position = ui.runOnIdle {
            library.checkpoint()
            library.player.currentPosition
        }
        assertTrue(position in 1000L until 12000L)
        assertEquals(listOf("1"), server.counted)
        assertEquals(1, server.events.count { it == "stop:1" })
        val streams = requests.toList()
        assertTrue(streams.containsAll(listOf("/dn/api/v3/stream/local/1", "/dn/api/v3/stream/local/2")))
        ui.runOnIdle { server.mix = "Evening"; generation++ }
        ui.waitForIdle()
        assertNotSame(active, library)
        awaitPlayback(library) { library.current != null }
        ui.runOnIdle {
            assertEquals(listOf("Afternoon song", "Next"), library.queue.map { it.title })
            assertEquals("2", library.current?.id)
            assertEquals(position, library.player.currentPosition)
            assertFalse(library.player.playWhenReady)
        }
        activate("Afternoon")
        ui.onNodeWithText("Evening song").assertIsDisplayed()
        assertEquals(streams, requests.toList())
        assertEquals(1, server.events.count { it == "start:2" })
        assertEquals(listOf("1"), server.counted)
    }

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun remoteHomeSongMenuOnCarousel() = homeSongMenu(false)

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun remoteHomeSongMenuOnGrid() = homeSongMenu(true)

    private fun homeSongMenu(grid: Boolean) {
        capturePhone = captureDirectory != null
        val session = runBlocking { server.client("otohari-tv").link("TV") {} }
        val prefs = ui.activity.getSharedPreferences("home", 0)
        val home = app.otohari.home.HomeModel(prefs)
        runBlocking { home.connect(session) }
        val song = app.otohari.core.Track("1", "Southern sky", "Band", "Record", "album", 12.0)
        val other = song.copy(id = "2", title = "Northbound")
        home.toggle(song.pin())
        if (grid) prefs.edit().putString(checkNotNull(home.storageKey) + ".display." + app.otohari.core.ShelfDisplay.PINS,
            app.otohari.core.ShelfDisplay(true, 4).encode()).apply()
        lateinit var player: LibraryPlayer
        launchLibrary(true, rememberQueue = true, account = session) { player = it }
        awaitPlayback(player) { player.savedQueues.value != null }
        fun load() = ui.runOnIdle {
            player.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Saved", 2),
                app.otohari.core.QueueSnapshot(listOf(other, song), 0, 2400, 0, null))
        }
        load()
        downTo(song.title, 7)
        press(Key.DirectionDown)
        val target = ui.onNodeWithContentDescription("More actions · Southern sky")
        fun openMenu() {
            target.assertIsFocused()
            press(Key.DirectionCenter)
            ui.waitUntilExactlyOneExists(hasText("Play next") and isFocused(), 3000)
        }
        openMenu()
        pressDialog(Key.DirectionCenter)
        target.assertIsFocused()
        ui.onNodeWithText("Queued").assertIsDisplayed()
        assertEquals(listOf("2", "1", "1"), player.queue.map { it.id })
        assertFalse(player.player.playWhenReady)
        assertEquals(2400L, player.player.currentPosition)
        if (capturePhone) capture(if (grid) "tv-pinned-grid" else "tv-pinned-row")
        openMenu()
        pressDialog(Key.DirectionDown)
        pressDialog(Key.DirectionDown)
        ui.onNodeWithText("Add to queue").assertIsFocused()
        load()
        pressDialog(Key.DirectionCenter)
        ui.onNodeWithText("Queue changed or unavailable. Try again.").assertIsDisplayed()
        ui.waitUntilExactlyOneExists(hasText("Close") and isFocused(), 3000)
        pressDialog(Key.DirectionCenter)
        target.assertIsFocused()
        press(Key.DirectionUp)
        ui.onNodeWithText(song.title).assertIsFocused()
        assertEquals(listOf("2", "1"), player.queue.map { it.id })
        assertFalse(player.player.playWhenReady)
        assertEquals(2400L, player.player.currentPosition)
        assertTrue(server.events.isEmpty())
    }

    @Test fun remoteExpandedFavoritesQueueAndSongOptions() {
        val account = runBlocking { server.client("otohari-tv").link("TV") {} }
        val owner = runBlocking { account.homeKey() }
        ui.activity.getSharedPreferences("home", 0).edit().putString("$owner.shelves", "favorite_tracks")
            .putBoolean("$owner.recent", false).apply()
        server.favorites = """{"items":[{"id":"1","title":"Rivers","artist_name":"Band","album_id":"record01",
            "album_title":"Album","file_format":"wav","duration_seconds":12}]}"""
        lateinit var player: LibraryPlayer
        launchLibrary(true, rememberQueue = true, account = account) { player = it }
        awaitPlayback(player) { player.savedQueues.value != null }
        val song = app.otohari.core.Track("2", "Northbound", "Band", "Album", "record01", 12.0)
        fun load() = ui.runOnIdle {
            player.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Saved", 2),
                app.otohari.core.QueueSnapshot(listOf(song, song.copy(id = "3", title = "Last")), 0, 2400, 0, null))
        }
        load()
        downTo("Favorite songs · Show all", 8)
        press(Key.DirectionCenter)
        downTo("Rivers", 8)
        press(Key.DirectionDown)
        val target = ui.onNodeWithContentDescription("More actions · Rivers")
        fun openMenu() {
            target.assertIsFocused()
            press(Key.DirectionCenter)
            ui.waitUntilExactlyOneExists(hasText("Play next") and isFocused(), 3000)
        }
        openMenu()
        pressDialog(Key.DirectionDown)
        ui.onNodeWithText("Add to Up Next").assertIsFocused()
        pressDialog(Key.DirectionCenter)
        target.assertIsFocused()
        assertEquals(listOf("2", "1", "3"), player.queue.map { it.id })
        openMenu()
        repeat(3) { pressDialog(Key.DirectionDown) }
        ui.onNodeWithText("Song options").assertIsFocused()
        pressDialog(Key.DirectionCenter)
        ui.waitUntilExactlyOneExists(hasText("Track details") and isFocused(), 3000)
        pressDialog(Key.DirectionDown)
        ui.onNodeWithText("Audio quality").assertIsFocused()
        pressDialog(Key.DirectionDown)
        ui.onNodeWithText("Play next").assertIsFocused()
        load()
        pressDialog(Key.DirectionCenter)
        ui.onNodeWithText("Queue changed or unavailable. Try again.").assertIsDisplayed()
        ui.waitUntilExactlyOneExists(hasText("Close") and isFocused(), 3000)
        pressDialog(Key.DirectionCenter)
        target.assertIsFocused()
        assertEquals(listOf("2", "3"), player.queue.map { it.id })
        assertFalse(player.player.playWhenReady)
        assertEquals(2400L, player.player.currentPosition)
        assertTrue(server.events.isEmpty())
    }

    @Test fun pinDailyMixAndReturnFromHome() {
        launchLibrary(television = true)
        ui.onNodeWithText("Home").assertIsFocused()
        press(Key.DirectionRight)
        ui.onNodeWithText("Discover").assertIsFocused()
        press(Key.DirectionCenter)
        downTo("Morning", 4)
        downTo("Pin", 1)
        press(Key.DirectionCenter)
        ui.onNodeWithText("Unpin").assertIsFocused()
        ui.runOnIdle { server.mix = "Afternoon"; generation++ }
        downTo("Morning", 5)
        press(Key.DirectionCenter)
        ui.onNodeWithText("Afternoon song").assertIsDisplayed()
        ui.onNodeWithText("1 in library · 0 new").assertIsDisplayed()
        downTo("Play", 3)
        press(Key.DirectionRight)
        ui.onNodeWithText("Shuffle").assertIsFocused()
        press(Key.DirectionDown)
        ui.onNodeWithText("Afternoon song").assertIsFocused()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("Afternoon").assertIsFocused()
    }

    // The default shadow consumes an entire PCM buffer instantly. Limit the
    // playback head to simulated time while allowing Media3 to buffer ahead.
    @org.robolectric.annotation.Implements(android.media.AudioTrack::class)
    class ClockedTrack : ShadowAudioTrack() {
        @org.robolectric.annotation.RealObject private lateinit var device: android.media.AudioTrack
        private var last = android.os.SystemClock.elapsedRealtime()
        private var elapsed = 0L

        @org.robolectric.annotation.Implementation
        override fun getPlaybackHeadPosition(): Int {
            val time = android.os.SystemClock.elapsedRealtime()
            if (device.playState == android.media.AudioTrack.PLAYSTATE_PLAYING) elapsed += time - last
            last = time
            return minOf(super.getPlaybackHeadPosition(), (elapsed * device.sampleRate / 1000).toInt())
        }

        @org.robolectric.annotation.Implementation
        override fun flush() {
            elapsed = 0L
            last = android.os.SystemClock.elapsedRealtime()
            super.flush()
        }
    }

    private fun awaitPlayback(library: LibraryPlayer, condition: () -> Boolean) {
        ui.waitUntil(5000) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(10, java.util.concurrent.TimeUnit.MILLISECONDS)
            library.player.playerError?.let { throw it }
            condition()
        }
    }

    // Media3 also samples the JVM clock. Keep the simulated AudioTrack and
    // elapsedRealtime moving on busy hosts without seeking or forcing a stop.
    private fun awaitNaturalEnd(library: LibraryPlayer, condition: () -> Boolean) {
        ui.waitUntil(30000) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(40, java.util.concurrent.TimeUnit.MILLISECONDS)
            library.player.playerError?.let { throw it }
            condition()
        }
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phonePlayerAndQueueKeepThePlayingOccurrenceAcrossEditing() {
        capturePhone = captureDirectory != null
        val titles = listOf("Northbound", "A Different View", "Light on the Water", "Overnight", "Snowfall",
            "Third Platform", "Sunrise", "River Road", "On the Way Home")
        val tracks = titles.mapIndexed { i, title ->
            val album = "record0" + (i % 4 + 1)
            app.otohari.core.Track((i + 1).toString(), title, "The Slow Hours", "Signals", album, 203.0 + i * 7)
        }
        homeFixture(runBlocking { server.client("otohari").link("Phone") {} }, history = true)
        server.quickPanels = false
        server.artistCapture = mapOf("/dn/api/v3/library/tracks" to
            """{"items":[{"id":"1","title":"Northbound","artist_name":"The Slow Hours","album_id":"record01",
                "album_title":"Signals","duration_seconds":203,"favorite":true}]}""")
        lateinit var library: LibraryPlayer
        launchLibrary(false) {
            library = it
            serveAudio(it, wave(rate = 8000, seconds = 203), java.util.concurrent.CopyOnWriteArrayList())
        }
        awaitPlayback(library) { library.savedQueues.value != null }
        ui.runOnIdle { library.play(tracks, 0) }
        awaitPlayback(library) { library.player.isPlaying }
        val token = library.occurrence.value
        ui.waitUntilExactlyOneExists(hasText("Starboard"), 5000)
        ui.waitUntil(5000) {
            val mini = SemanticsMatcher("Expand player") {
                it.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsActions.OnClick) { null }?.label == "Expand player"
            }
            ui.onAllNodes(hasText("♫") and hasAnyAncestor(mini), useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
        }
        capture("home-playing")
        val originalAppearance = library.preferences.interfaceAppearance.value
        ui.runOnIdle { library.preferences.setInterface(originalAppearance.copy(floating = true)) }
        ui.waitForIdle()
        capture("floating-home-playing")
        val feed = ui.onNode(SemanticsMatcher.keyIsDefined(
            androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange
        ) and hasAnyDescendant(hasText("Starboard")))
        val mini = ui.onNode(SemanticsMatcher("Expand player") {
            it.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsActions.OnClick) { null }?.label == "Expand player"
        })
        assertTrue(feed.fetchSemanticsNode().boundsInRoot.bottom > mini.fetchSemanticsNode().boundsInRoot.bottom)
        feed.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy) { it(0f, 12f) }
        ui.waitForIdle()
        capture("floating-home-scroll")
        feed.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.ScrollBy) { it(0f, 400f) }
        ui.waitForIdle()
        assertTrue(ui.onNode(hasText("The Slow Hours · Signals", substring = true) and hasAnyAncestor(
            SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange))).fetchSemanticsNode().boundsInRoot.bottom <
            mini.fetchSemanticsNode().boundsInRoot.top)
        ui.runOnIdle { library.preferences.setInterface(originalAppearance) }
        expandPlayer()
        ui.waitUntilExactlyOneExists(hasText("3:23"), 5000)
        ui.waitUntil(5000) { ui.onAllNodes(hasContentDescription("4 of 5", substring = true)).fetchSemanticsNodes().size == 5 }
        capture("player")
        ui.onNodeWithContentDescription("More actions").performClick()
        ui.onNodeWithText("Audio").assertIsDisplayed()
        ui.onNodeWithText("Add to playlist").assertIsDisplayed()
        capture("player-actions")
        ui.onNodeWithText("Close").performClick()
        ui.onNodeWithContentDescription("Queue").performClick()
        ui.onNodeWithText("Play queue").assertIsDisplayed()
        ui.onNodeWithContentDescription("Move track 2 · A Different View").assertIsDisplayed()
        ui.waitUntil(5000) { ui.onAllNodesWithTag("queue-cover", useUnmergedTree = true).fetchSemanticsNodes().size == tracks.size }
        capture("queue")
        ui.onNodeWithText("A Different View").performTouchInput { longClick() }
        ui.onNodeWithText("1 selected").assertIsDisplayed()
        ui.onNodeWithContentDescription("Move track 2 · A Different View").assertDoesNotExist()
        ui.onNodeWithContentDescription("Snowfall").performClick()
        ui.onNodeWithText("2 selected").assertIsDisplayed()
        ui.onNodeWithContentDescription("Cancel selection").performClick()
        ui.onNodeWithText("Edit queue").performClick()
        ui.onNodeWithContentDescription("Remove from queue · Northbound").assertIsDisplayed()
        ui.onNodeWithContentDescription("Move track 2 · A Different View").assertIsDisplayed()
        capture("edit-queue")
        ui.onNodeWithContentDescription("Remove from queue · Snowfall").performClick()
        ui.waitForIdle()
        ui.onNodeWithText("Snowfall").assertDoesNotExist()
        ui.onNodeWithText("Done editing queue").performClick()
        ui.onNodeWithText("Now Playing").performClick()
        ui.onNodeWithContentDescription("Pause").assertIsDisplayed()
        ui.runOnIdle {
            assertTrue(library.player.isPlaying)
            assertEquals(token, library.occurrence.value)
            assertEquals(titles - "Snowfall", library.queue.map { it.title })
        }
    }

    @Test @Config(qualifiers = "w360dp-h760dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneArrangePinsFromHome() = arrangeHomePins(false)

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun remoteArrangePinsFromHome() = arrangeHomePins(true)

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phonePinnedCoversRefreshFromSummaries() = pinnedCovers(false)

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun remotePinnedCoversRefreshFromSummaries() = pinnedCovers(true)

    private fun pinnedCovers(television: Boolean) {
        capturePhone = true
        val session = runBlocking { server.client(if (television) "otohari-tv" else "otohari").link("Listener") {} }
        val prefs = ui.activity.getSharedPreferences("home", 0)
        val home = app.otohari.home.HomeModel(prefs)
        runBlocking { home.connect(session) }
        val regular = app.otohari.core.Pin(app.otohari.core.Kind.Playlist, "s", "Late trains")
        val smart = app.otohari.core.Pin(app.otohari.core.Kind.Smart, "s", "Five stars")
        val shared = app.otohari.core.Pin(app.otohari.core.Kind.Playlist, "shared", "Sunday morning")
        home.toggle(regular)
        home.toggle(smart)
        home.toggle(shared)
        val owner = requireNotNull(home.storageKey)
        val lists = "/dn/api/v3/playlists"
        val rules = "/dn/api/v3/smart-playlists"
        for (i in 0..3) server.sampleCovers["record0$i"] = sampleCover(i)
        val renamed = regular.copy(title = "Night trains")
        val renamedSmart = smart.copy(title = "My favorites")
        fun summaries(album: Int) = mapOf(
            lists to """{"playlists":[{"id":"s","name":"${if (album == 0) regular.title else renamed.title}","cover_urls":["/api/v3/covers/album/record0$album"]},
                {"id":"shared","name":"Sunday morning","custom_cover_url":"/api/v3/playlists/shared/cover"}]}""",
            rules to """[{"id":"s","name":"${if (album == 0) smart.title else renamedSmart.title}","min_rating":5,"track_count":4,"cover_urls":[
                "/api/v3/covers/album/record01","/api/v3/covers/album/record00",
                "/api/v3/covers/album/record03","/api/v3/covers/album/record02"]}]"""
        )
        server.artistCapture = summaries(0)
        fun waitForImages(album: Int) {
            ui.waitUntil(5000) {
                val cache = app.otohari.core.CollectionGallery.decode(prefs.getString("$owner.art", null).orEmpty())
                cache.art(regular.key).parts == listOf("album:record0$album") && cache.art(smart.key).parts.size == 4
            }
            ui.mainClock.advanceTimeBy(400)
        }
        launchLibrary(television, account = session)
        waitForImages(0)
        ui.waitUntil(5000) { server.sharedCoverReads.get() == 1 }
        capture(if (television) "pin-before-tv" else "pin-before-phone")
        assertEquals(listOf(lists, rules), server.playlistReads.sorted())
        if (television) {
            press(Key.DirectionDown)
            moveTo("Refresh", Key.DirectionLeft)
            ui.onNodeWithText("Refresh").assertIsFocused()
        }
        server.artistCapture = summaries(2)
        if (television) press(Key.DirectionCenter) else pullHome()
        ui.waitForIdle()
        waitForImages(2)
        ui.waitUntil(5000) { server.sharedCoverReads.get() == 2 }
        assertEquals(listOf(lists, lists, rules, rules), server.playlistReads.sorted())
        if (television) {
            ui.onNodeWithText("Refresh").assertIsFocused()
            press(Key.DirectionDown)
            ui.onNodeWithText(renamed.title).assertIsFocused()
        }
        ui.onNodeWithText(renamed.title).assertExists()
        ui.onNodeWithText(renamedSmart.title).assertExists()
        capture(if (television) "pin-covers-tv" else "pin-covers-phone")
        assertEquals(listOf(renamed, renamedSmart, shared), home.savedLayout().pins)
    }

    @Test @Config(qualifiers = "ja-rJP-w360dp-h760dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneJapaneseArrangePinsFromHome() = arrangeHomePins(false, true)

    @Test @Config(qualifiers = "ja-rJP-w960dp-h540dp-land-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun remoteJapaneseArrangePinsFromHome() = arrangeHomePins(true, true)

    private fun arrangeHomePins(television: Boolean, japanese: Boolean = false) {
        fun name(en: String, ja: String) = if (japanese) ja else en
        capturePhone = true
        val account = runBlocking { server.client(if (television) "otohari-tv" else "otohari").link("Listener") {} }
        val home = app.otohari.home.HomeModel(ui.activity.getSharedPreferences("home", 0))
        runBlocking { home.connect(account) }
        val first = app.otohari.core.Pin(app.otohari.core.Kind.Album, "a1", "Long winter afternoons", "Band")
        val second = app.otohari.core.Pin(app.otohari.core.Kind.Playlist, "p2", "Headphones")
        home.toggle(first)
        home.toggle(second)
        val before = home.savedLayout()
        lateinit var library: LibraryPlayer
        launchLibrary(television, account = account) { library = it }
        val song = app.otohari.core.Track("1", "Rivers", "Band", "Record", "album", 12.0)
        ui.runOnIdle {
            library.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Before", 1),
                app.otohari.core.QueueSnapshot(listOf(song), 0, 2400, 0, null))
        }
        ui.mainClock.advanceTimeBy(500)
        fun select(label: String) {
            if (television) {
                ui.onNode(hasText(label) and isFocused()).assertExists()
                press(Key.DirectionCenter)
            } else ui.onNodeWithText(label).performTouchInput { click() }
            ui.mainClock.advanceTimeBy(300)
        }
        fun back() {
            ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
            ui.mainClock.advanceTimeBy(300)
        }
        val screen = (if (television) "tv" else "phone") + if (japanese) "-ja" else ""
        ui.onNodeWithText(name("Recently added", "最近追加した曲")).assertIsDisplayed()
        ui.onNodeWithText(name("No playable library music here yet.", "ここにはまだ再生できるライブラリの曲がありません。")).assertIsDisplayed()
        if (television) ui.onNodeWithText(name("Refresh", "更新")).assertIsDisplayed()
        capture("pinned-home-$screen")
        if (television) {
            press(Key.DirectionDown)
            moveTo(name("Arrange pins", "ピンを並べ替え"), Key.DirectionRight)
        }
        select(name("Arrange pins", "ピンを並べ替え"))
        capture("pinned-arrange-$screen")
        ui.onNodeWithText("Restore default layout").assertDoesNotExist()
        if (television) {
            select(name("Down", "下へ"))
            ui.onNodeWithText(name("Up", "上へ")).assertIsFocused()
        } else {
            assertCanRaiseSection("Headphones", true, japanese)
            ui.onNodeWithContentDescription(name("Reorder Headphones", "「Headphones」を並べ替え")).performTouchInput {
                swipe(center, center.copy(y = center.y - 78f), 450)
            }
            assertCanRaiseSection("Headphones", false, japanese)
            assertCanRaiseSection(first.title, true, japanese)
        }
        assertEquals(before.pins, home.savedLayout().pins)
        if (television) back() else select(name("Cancel", "キャンセル"))
        assertEquals(before.pins, home.savedLayout().pins)
        select(name("Arrange pins", "ピンを並べ替え"))
        if (television) {
            select(name("Down", "下へ"))
            moveTo(name("Cancel", "キャンセル"), Key.DirectionUp)
            press(Key.DirectionRight)
        } else {
            sectionMenu("Headphones", japanese)
            ui.onNodeWithContentDescription(name("Move Headphones down", "「Headphones」を下に移動")).assertIsNotEnabled()
            ui.onNodeWithContentDescription(name("Move Headphones up", "「Headphones」を上に移動")).performClick()
        }
        select(name("Save", "保存"))
        assertEquals(listOf(second, first), home.savedLayout().pins)
        select(name("Arrange pins", "ピンを並べ替え"))
        if (television) {
            press(Key.DirectionRight)
            select(name("Unpin", "ピン留めを外す"))
            moveTo(name("Save", "保存"), Key.DirectionUp)
        } else {
            sectionMenu("Headphones", japanese)
            ui.onNodeWithContentDescription(name("Move Headphones up", "「Headphones」を上に移動")).assertIsNotEnabled()
            ui.onNodeWithContentDescription(name("Unpin Headphones", "「Headphones」のピン留めを外す")).performClick()
        }
        select(name("Save", "保存"))
        assertEquals(listOf(first), home.savedLayout().pins)
        select(name("Arrange pins", "ピンを並べ替え"))
        if (television) select(name("Unpin", "ピン留めを外す")) else ui.onNodeWithContentDescription(name("Unpin Long winter afternoons", "「Long winter afternoons」のピン留めを外す")).performClick()
        ui.onNodeWithText(name("Save to remove all pins from Home.", "保存するとホームのピン留めがすべて解除されます。")).assertIsDisplayed()
        assertEquals(listOf(first), home.savedLayout().pins)
        if (television) {
            ui.onNodeWithText(name("Cancel", "キャンセル")).assertIsFocused()
            press(Key.DirectionRight)
        }
        select(name("Save", "保存"))
        ui.onNodeWithText(name("Arrange pins", "ピンを並べ替え")).assertDoesNotExist()
        if (television) ui.onNodeWithText(name("Edit Home", "ホームを編集")).assertIsFocused()
        assertTrue(home.savedLayout().pins.isEmpty())
        assertEquals(before.shelves, home.savedLayout().shelves)
        assertEquals(2400L, library.player.currentPosition)
        assertFalse(library.player.isPlaying)
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneQueueUsesMatchingQueryCountBeforeLoadingMore() {
        capturePhone = true
        fun row(id: Int) = """{"id":"$id","title":"Rivers $id","artist_name":"Band","album_id":"record0$id","album_title":"Record","file_format":"wav","duration_seconds":12}"""
        val rows = (1..8).map { id ->
            server.sampleCovers["record0$id"] = sampleCover(id % 3)
            row(id)
        }
        server.filteredSongs = """{"items":$rows,"next":"page-two","total":500}"""
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        val source = app.otohari.core.BrowseSource(app.otohari.core.Destination.Tracks, query = "Rivers")
        val page = runBlocking { source.load(account, app.otohari.core.HomeLayout.restore()) }
        val songs = requireNotNull(page.page)
        val next = requireNotNull(source.continuation(page.next, songs.extent))
        val encoded = app.otohari.core.QueueSnapshot(songs.tracks, 1, 2400, 0, next).encode()
        lateinit var library: LibraryPlayer
        launchLibrary(false, account = account) { library = it }
        awaitPlayback(library) { library.savedQueues.value != null }
        ui.runOnIdle {
            library.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Rivers", 8),
                requireNotNull(app.otohari.core.QueueSnapshot.decode(encoded)))
        }
        ui.waitForIdle()
        expandPlayer()
        ui.onNodeWithContentDescription("Queue").performTouchInput { click() }
        ui.onNodeWithText("2 of 500 · 8 loaded").assertIsDisplayed()
        assertEquals(8, library.queue.size)
        assertTrue(server.pageReads.isEmpty())
        ui.waitUntil(5000) { ui.onAllNodesWithTag("queue-cover", useUnmergedTree = true).fetchSemanticsNodes().size == 8 }
        capture("queue-total")
        ui.runOnIdle {
            library.enqueue(listOf(songs.tracks.first()), app.otohari.core.QueuePlacement.End)
        }
        ui.onNodeWithText("2 of 501 · 9 loaded").assertIsDisplayed()
        ui.runOnIdle {
            val target = app.otohari.core.UpcomingEdit.open(8, library.player.currentMediaItemIndex,
                library.occurrence.value, library.queue, library.upcoming.value)
            assertTrue(library.editQueue(requireNotNull(target), null))
        }
        ui.onNodeWithText("Load more songs").performScrollTo().performClick()
        awaitPlayback(library) { library.queueRefill.value == LibraryPlayer.Refill.Retry }
        ui.onNodeWithText("2 of 500 · 8 loaded").assertIsDisplayed()
        ui.runOnIdle { library.retryRefill() }
        awaitPlayback(library) { server.pageReads.size == 2 }
        server.finishRefill("""{"items":[${row(1)},${row(9)}],"next":"page-3","total":500}""")
        awaitPlayback(library) { library.queue.size == 9 }
        ui.onNodeWithText("2 of 499 · 9 loaded").assertIsDisplayed()
        ui.runOnIdle {
            assertEquals(9, library.loadedSnapshot()!!.tracks.size)
            assertNull(library.accountSnapshot())
            assertFalse(library.player.playWhenReady)
        }
        assertTrue(server.events.isEmpty())
    }

    private fun pausedPagedQueue(television: Boolean): LibraryPlayer {
        lateinit var library: LibraryPlayer
        launchLibrary(television) { library = it }
        awaitPlayback(library) { library.savedQueues.value != null }
        if (television && capturePhone) {
            ui.mainClock.advanceTimeBy(400)
            capture("queue-before-tv")
            ui.onNodeWithText("Home").assertIsFocused()
        }
        val song = app.otohari.core.Track("1", "Rivers", "Band", "Record", "album", 12.0)
        ui.runOnIdle {
            library.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Earlier", 8),
                app.otohari.core.QueueSnapshot(List(8) { song }, 1, 2400, 0,
                    app.otohari.core.Continuation("page-two", true, false, null, "Rock")))
        }
        ui.waitForIdle()
        assertTrue(server.pageReads.isEmpty())
        assertNull(library.accountSnapshot())
        return library
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phonePagedQueueSavesOnlyLoadedOccurrencesAndKeepsPaging() {
        capturePhone = captureDirectory != null
        if (capturePhone) server.sampleCovers["album"] = sampleCover(0)
        val library = pausedPagedQueue(false)
        expandPlayer()
        ui.onNodeWithContentDescription("More actions").performClick()
        ui.onNodeWithText("Track details").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Playback speed · 1×").assertDoesNotExist()
        ui.onNodeWithText("Add to playlist").assertIsDisplayed()
        ui.onNodeWithText("Close").performClick()
        ui.onNodeWithContentDescription("More actions").performClick()
        ui.onNodeWithText("Close player").performScrollTo().performClick()
        assertFalse(library.player.playWhenReady)
        expandPlayer()
        ui.onNodeWithContentDescription("Queue").performTouchInput { click() }
        ui.onNodeWithText("2 of 8 loaded").assertIsDisplayed()
        ui.onNodeWithText("Edit queue").performClick()
        ui.onNodeWithText("Done editing queue").assertIsDisplayed()
        ui.onNodeWithText("Done editing queue").performClick()
        ui.onAllNodesWithText("More actions for Rivers")[2].performClick()
        ui.onNodeWithText("Move to position…").assertExists()
        ui.onNodeWithText("Cancel").performClick()
        ui.onNodeWithText("Saved queues").assertDoesNotExist()
        ui.onNodeWithText("Options").performClick()
        ui.onNodeWithText("Saved queues").performTouchInput { click() }
        ui.waitUntilExactlyOneExists(hasText("Save current queue"), 5000)
        ui.onNodeWithText("Save current queue").performClick()
        ui.waitUntil(5000) { ui.onAllNodes(hasSetTextAction() and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasSetTextAction()).performTextReplacement("Road")
        ui.onNodeWithText("Save loaded songs").performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText("Review").fetchSemanticsNodes().isNotEmpty() }
        val store = requireNotNull(library.savedQueues.value)
        val saved = store.load(store.list().single { it.name == "Road" }.id)
        assertNull(saved.next)
        assertNull(saved.savedID)
        assertEquals(8, saved.tracks.size)
        assertEquals(1, saved.index)
        assertEquals(2400L, saved.offsetMs)
        assertEquals("Earlier", library.queueName.value?.name)
        assertTrue(library.hasMoreSongs.value)
        assertNull(library.accountSnapshot())
        assertTrue(server.pageReads.isEmpty())
        assertTrue(server.events.isEmpty())
    }

    @Test fun remoteWindowRefillKeepsThePausedOccurrenceAndProtectsAccountSaves() {
        val library = pausedPagedQueue(true)
        val song = library.queue.first()
        val state = app.otohari.core.QueueSnapshot(List(2000) { song }, 1998, 2400, 0,
            app.otohari.core.Continuation("page-two", true, false, null, "Rock",
                extent = app.otohari.core.QueueExtent.of(2000, 2001)))
        ui.runOnIdle { library.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Large", 2000), state) }
        val token = library.occurrence.value
        ui.runOnIdle { library.loadMoreSongs(library.queueID) }
        awaitPlayback(library) { library.queueRefill.value == LibraryPlayer.Refill.Retry }
        assertEquals(0, library.windowStart.value)
        assertEquals(1, library.remainingSongs.value)
        ui.runOnIdle { library.retryRefill() }
        awaitPlayback(library) { server.pageReads.size == 2 }
        server.finishRefill()
        awaitPlayback(library) { library.queue.size == 53 }
        ui.runOnIdle {
            assertEquals(1948, library.windowStart.value)
            assertEquals(0, library.remainingSongs.value)
            assertEquals(50, library.player.currentMediaItemIndex)
            assertEquals(2400L, library.player.currentPosition)
            assertEquals(token, library.occurrence.value)
            assertFalse(library.player.playWhenReady)
            assertFalse(library.hasMoreSongs.value)
            assertNull(library.snapshot())
            assertNull(library.accountSnapshot())
            assertEquals(0, library.loadedSnapshot()!!.windowStart)
            assertEquals("Next song", library.queue.last().title)
        }
        assertTrue(server.pageReads.all { it.contains("limit=100") })
        assertTrue(server.events.isEmpty())
    }

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w800dp-h480dp-land-mdpi")
    fun shortTabletKeepsTheMiniPlayerInsteadOfClippingActions() {
        capturePhone = true
        val library = pausedPagedQueue(false)
        ui.onNodeWithContentDescription("Expand player").assertDoesNotExist()
        expandPlayer()
        ui.onNodeWithContentDescription("More actions").assertIsDisplayed()
        ui.runOnIdle { assertFalse(library.player.playWhenReady) }
    }

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w792dp-h540dp-land-mdpi")
    fun tabletSplitPlayerKeepsPinAndRepeatInReach() {
        capturePhone = true
        server.sampleCovers["album"] = sampleCover(0)
        val library = pausedPagedQueue(false)
        ui.mainClock.advanceTimeBy(400)
        val row = hasParent(hasAnyChild(hasContentDescription("Expand player")))
        fun button(label: String) = ui.onNode(hasContentDescription(label) and row)
        val controls = listOf("Expand player", "Lyrics", "Rate and favorite", "Shuffle upcoming",
            "Repeat off", "Pin album to Home", "More actions")
        capture("split-entry-tablet")
        var end = 0f
        controls.forEach {
            val bounds = button(it).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue(it, bounds.left >= end && bounds.width >= 44 && bounds.height >= 44)
            end = bounds.right
        }
        button("Repeat off").performTouchInput { click() }
        button("Repeat one").assertIsDisplayed()
        button("Pin album to Home").performTouchInput { click() }
        button("Unpin album from Home").assertIsDisplayed()
        capture("split-actions-tablet")
        button("Unpin album from Home").performTouchInput { click() }
        button("Pin album to Home").assertIsDisplayed()
        ui.runOnIdle {
            assertFalse(library.player.playWhenReady)
            assertEquals(2400L, library.player.currentPosition)
        }
        assertTrue(server.events.isEmpty())
    }

    @Test fun remoteMiniPlayerBackRestoresSongAfterTrackChange() {
        val library = pausedPagedQueue(true)
        downTo("Rivers", 7)
        press(Key.DirectionCenter)
        ui.mainClock.advanceTimeBy(400)
        ui.onNodeWithText("Back to music").assertIsDisplayed()
        ui.runOnIdle {
            val songs = library.queue.mapIndexed { i, track -> track.copy(title = "Track $i") }
            library.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Later", songs.size),
                app.otohari.core.QueueSnapshot(songs, 3, 1100L, 0, null))
        }
        ui.waitForIdle()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.mainClock.advanceTimeBy(400)
        ui.onNodeWithText("Track 3").assertIsFocused()
        ui.runOnIdle {
            assertFalse(library.player.playWhenReady)
            assertEquals(1100L, library.player.currentPosition)
        }
        assertTrue(server.events.isEmpty())
    }

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun remoteSplitPlayerKeepsEveryActionVisibleAndFocused() {
        capturePhone = true
        server.sampleCovers["album"] = sampleCover(0)
        val library = pausedPagedQueue(true)
        repeat(4) { press(Key.DirectionRight) }
        ui.onNodeWithText("Queue").assertIsFocused()
        press(Key.DirectionCenter)
        ui.mainClock.advanceTimeBy(400)
        val labels = listOf("Expand player", "Lyrics", "Rate and favorite", "Shuffle upcoming",
            "Repeat off", "Pin album to Home", "More actions")
        val row = hasParent(hasAnyChild(hasContentDescription("Expand player")))
        fun button(label: String) = ui.onNode(hasContentDescription(label) and row)
        labels.forEach { button(it).assertIsDisplayed() }
        // Navigate from the restored queue row rather than assigning focus.
        repeat(2) { press(Key.DirectionRight) }
        repeat(5) {
            if (ui.onAllNodes(row and isFocused()).fetchSemanticsNodes().isEmpty()) press(Key.DirectionDown)
        }
        repeat(6) {
            if (ui.onAllNodes(hasContentDescription(labels.first()) and isFocused()).fetchSemanticsNodes().isEmpty()) {
                press(Key.DirectionLeft)
            }
        }
        capture("split-entry-tv")
        button("Expand player").assertIsFocused()
        press(Key.DirectionCenter)
        ui.mainClock.advanceTimeBy(400)
        ui.onNodeWithText("Back to music").assertIsDisplayed()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.mainClock.advanceTimeBy(400)
        button("Expand player").assertIsFocused()
        labels.forEachIndexed { i, label ->
            if (i != 0) press(Key.DirectionRight)
            button(label).assertIsFocused()
            when (i) {
                1 -> {
                    press(Key.DirectionCenter)
                    ui.onNodeWithText("Exit full screen").assertIsDisplayed()
                    ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
                    ui.mainClock.advanceTimeBy(400)
                    button(label).assertIsFocused()
                }
                4 -> {
                    press(Key.DirectionCenter)
                    button("Repeat one").assertIsFocused()
                    repeat(2) { press(Key.DirectionCenter) }
                    button(label).assertIsFocused()
                }
                5 -> {
                    press(Key.DirectionCenter)
                    button("Unpin album from Home").assertIsFocused()
                    capture("split-actions-tv")
                    press(Key.DirectionCenter)
                    button(label).assertIsFocused()
                }
            }
        }
        ui.runOnIdle {
            assertFalse(library.player.playWhenReady)
            assertEquals(2400L, library.player.currentPosition)
        }
        assertTrue(server.events.isEmpty())
    }

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun remoteQueueFinderLoadsMoreAndKeepsPosition() = searchBeyondLoadedQueue(true)

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneQueueFinderLoadsMoreAndKeepsPosition() = searchBeyondLoadedQueue(false)

    private fun searchBeyondLoadedQueue(tv: Boolean) {
        capturePhone = true
        val screen = if (tv) "tv" else "phone"
        val library = pausedPagedQueue(tv)
        if (tv) {
            ui.mainClock.advanceTimeBy(400)
            capture("queue-entry-tv")
            ui.onNodeWithText("Home").assertIsFocused()
            repeat(4) { press(Key.DirectionRight) }
            ui.onNodeWithText("Queue").assertIsFocused()
            press(Key.DirectionCenter)
            ui.mainClock.advanceTimeBy(400)
            capture("queue-opening-tv")
            repeat(3) {
                if (ui.onAllNodes(hasText("Find") and isFocused()).fetchSemanticsNodes().isEmpty()) press(Key.DirectionUp)
            }
            capture("queue-find-action-tv")
            ui.onNodeWithText("Find").assertIsFocused()
            press(Key.DirectionCenter)
        } else {
            expandPlayer()
            ui.onNodeWithContentDescription("Queue").performTouchInput { click() }
            ui.onNodeWithText("Options").performClick()
            ui.onNodeWithText("Find in queue").performClick()
        }
        val dialog = hasAnyAncestor(isDialog())
        fun choose(text: String) {
            val item = ui.onNode(hasText(text) and dialog)
            if (tv) {
                item.assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
            } else item.performClick()
        }
        val input = ui.onNode(hasSetTextAction() and dialog)
        if (tv) input.assertIsFocused()
        input.performTextReplacement("#9")
        ui.waitUntilExactlyOneExists(hasText("No matches in the loaded songs."), 5000)
        ui.onNodeWithText("Loaded · #1–8").assertIsDisplayed()
        assertTrue(server.pageReads.isEmpty())
        if (tv) input.performKeyInput { pressKey(Key.DirectionDown) }
        capture("queue-find-$screen")
        choose("Load more songs")
        awaitPlayback(library) { library.queueRefill.value == LibraryPlayer.Refill.Retry }
        choose("Retry loading songs")
        awaitPlayback(library) { server.pageReads.size == 2 }
        ui.onNode(hasText("Loading more songs…") and dialog).assertIsDisplayed()
        server.finishRefill()
        ui.waitUntilExactlyOneExists(hasText("Next song") and dialog, 5000)
        ui.onNode(hasSetTextAction() and dialog).assertTextContains("#9")
        ui.onNodeWithText("Load more songs").assertDoesNotExist()
        if (tv) input.assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        capture("queue-result-$screen")
        choose("Next song")
        ui.waitForIdle()
        ui.onNode(isDialog()).assertDoesNotExist()
        val found = ui.onNodeWithText("Next song").assertIsDisplayed()
        if (tv) found.assertIsFocused()
        assertEquals(1, library.player.currentMediaItemIndex)
        assertEquals(2400L, library.player.currentPosition)
        assertFalse(library.player.playWhenReady)
        assertEquals(2, server.pageReads.size)
        assertTrue(server.events.isEmpty())
    }

    @Test fun remotePagedQueueLoadsEarlyAndRetriesWithoutPlaying() {
        val library = pausedPagedQueue(true)
        press(Key.DirectionLeft)
        ui.onNodeWithText("Now Playing").assertIsFocused()
        press(Key.DirectionCenter)
        ui.mainClock.advanceTimeBy(400)
        downTo("Full queue", 8)
        press(Key.DirectionCenter)
        ui.onNodeWithText("Options").requestFocus()
        press(Key.DirectionCenter)
        ui.onNodeWithText("Add loaded songs to playlist").assertIsDisplayed()
        ui.onNodeWithText("Find in queue").assertIsFocused()
        ui.onNode(isDialog()).performKeyInput { pressKey(Key.DirectionDown) }
        ui.onNodeWithText("Load more songs").assertIsFocused()
        ui.onNode(isDialog()).performKeyInput { pressKey(Key.DirectionCenter) }
        awaitPlayback(library) { library.queueRefill.value == LibraryPlayer.Refill.Retry }
        ui.onNodeWithText("Retry loading songs").requestFocus()
        press(Key.DirectionCenter)
        awaitPlayback(library) { server.pageReads.size == 2 }
        ui.runOnIdle { library.loadMoreSongs(library.queueID) }
        server.finishRefill()
        awaitPlayback(library) { library.queue.size == 9 }
        ui.onNodeWithText("2 of 9").assertIsDisplayed()
        assertFalse(library.hasMoreSongs.value)
        assertEquals("Next song", library.queue.last().title)
        assertEquals(2400L, library.player.currentPosition)
        assertFalse(library.player.playWhenReady)
        assertEquals(2, server.pageReads.size)
        assertEquals(server.pageReads.first(), server.pageReads.last())
        assertTrue(server.events.isEmpty())
    }

    private fun startFailedRefill(television: Boolean, withPrevious: Boolean = false): LibraryPlayer {
        val account = runBlocking { server.client().link("TV") {} }
        val song = runBlocking { account.discover() }.single().tracks.first()
        lateinit var library: LibraryPlayer
        launchLibrary(television) { owner ->
            library = owner
            serveAudio(owner, wave(), java.util.concurrent.CopyOnWriteArrayList())
        }
        val tracks = if (withPrevious) listOf(song.copy(id = "seed", title = "First song"), song) else listOf(song)
        ui.runOnIdle { library.play(tracks, tracks.lastIndex, app.otohari.core.Continuation("page-two", true, false, null, "Rock")) }
        awaitPlayback(library) { library.player.isPlaying && "start:1" in server.events &&
            library.queueRefill.value == LibraryPlayer.Refill.Retry }
        return library
    }

    @Test
    fun remotePageSkipJoinsInFlightRetryAndAdvancesOnlyOnce() {
        val library = startFailedRefill(true)
        ui.runOnIdle {
            library.retryRefill()
            repeat(2) { assertTrue(library.mediaKey(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT))) }
        }
        awaitPlayback(library) { server.pageReads.size == 2 }
        server.finishRefill()
        awaitPlayback(library) { library.player.isPlaying && "start:2" in server.events }
        assertEquals(1, library.player.currentMediaItemIndex)
        assertEquals(2, server.pageReads.size)
        assertEquals(listOf("start:1", "stop:1", "start:2"), server.events.filterNot { it.startsWith("progress:") })
    }

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun remoteSuggestionPreviewReturnsToHeadphonesAndAddsOnlyOnce() {
        capturePhone = true
        val player = pausedAutoplay(tv = true)
        server.librarySample = wave()
        server.finishMix()
        press(Key.DirectionLeft)
        ui.onNodeWithText("Now Playing").assertIsFocused()
        press(Key.DirectionCenter)
        ui.mainClock.advanceTimeBy(400)
        moveTo("Suggestions", Key.DirectionUp)
        press(Key.DirectionCenter)
        ui.waitUntilExactlyOneExists(hasText("Late mix"), 5000)
        downTo("Late mix", 4)
        press(Key.DirectionRight)
        val sample = ui.onNodeWithContentDescription("Preview Late mix")
        sample.assertIsFocused()
        capture("remote-queue-suggestions")
        press(Key.DirectionCenter)
        checkSuggestionPreview(player, true)
        sample.assertIsFocused()
        press(Key.DirectionLeft)
        ui.onNodeWithText("Late mix").assertIsFocused()
        press(Key.DirectionCenter)
        ui.onNodeWithText("Added to Up Next · Late mix").assertExists()
        ui.mainClock.advanceTimeBy(400)
        ui.onNodeWithText("Close").assertIsFocused()
        ui.runOnIdle {
            assertEquals(listOf("1", "2"), player.queue.map { it.id })
            assertFalse(player.player.playWhenReady)
        }
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneSuggestionRejectsFullResponseAndRetriesWithoutDuplicatingListens() {
        val player = pausedAutoplay()
        server.librarySample = wave()
        server.ignoreSampleRange = true
        server.finishMix()
        ui.runOnIdle { player.resume() }
        awaitPlayback(player) { player.player.isPlaying && "start:1" in server.events }
        expandPlayer()
        ui.mainClock.advanceTimeBy(400)
        ui.onNodeWithContentDescription("More actions").performClick()
        ui.onNodeWithText("Mix").performClick()
        ui.onNodeWithText("Find similar tracks").performScrollTo().performClick()
        ui.waitUntilExactlyOneExists(hasText("Late mix"), 5000)
        ui.onNodeWithContentDescription("Preview Late mix").performClick()
        awaitPlayback(player) { player.preview.status.value?.failed == true }
        assertTrue(player.player.isPlaying)
        assertEquals(1, server.sampleRequests.get())
        server.ignoreSampleRange = false
        ui.onNodeWithText("Try again").performClick()
        awaitPlayback(player) { player.preview.status.value?.playing == true }
        val position = player.player.currentPosition
        assertFalse(player.player.playWhenReady)
        ui.onNodeWithText("Resume queue").performClick()
        awaitPlayback(player) { player.player.isPlaying }
        assertEquals(2, server.sampleRequests.get())
        assertEquals(1, server.plans.get())
        assertNull(player.preview.status.value)
        assertEquals(listOf("1"), player.queue.map { it.id })
        assertTrue(player.player.currentPosition >= position)
        assertEquals(listOf("start:1"), server.events.filter { it.startsWith("start:") })
    }

    private fun checkSuggestionPreview(player: LibraryPlayer, tv: Boolean) {
        awaitPlayback(player) { player.preview.status.value?.playing == true }
        ui.onNodeWithText("Library preview").assertIsDisplayed()
        assertEquals("Late mix", player.preview.status.value?.clips?.single()?.title)
        assertEquals(1, server.sampleRequests.get())
        capture(if (tv) "remote-suggestion-preview" else "phone-suggestion-preview")
        if (tv) ui.onNodeWithText("Close").assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        else ui.onNodeWithText("Close").performClick()
        ui.waitForIdle()
        ui.runOnIdle {
            assertNull(player.preview.status.value)
            assertEquals(listOf("1"), player.queue.map { it.id })
            assertEquals(2000L, player.player.currentPosition)
            assertFalse(player.player.playWhenReady)
            assertTrue(server.events.isEmpty())
        }
    }

    private fun pausedAutoplay(tv: Boolean = false): LibraryPlayer {
        server.discoverDocument = """
            {"sections":[{"key":"daily_mixes","content":{"shape":"mixes","mixes":[
              {"id":"daily-1","name":"Evening","tracks":[{"local_track_id":"1","title":"Evening song",
                "genre":"Rock","artist_name":"Band","file_format":"wav","duration_seconds":12}]}]}}]}
        """
        val account = runBlocking { server.client().link("Phone") {} }
        val song = runBlocking { account.discover() }.single().tracks.first()
        lateinit var library: LibraryPlayer
        launchLibrary(tv) {
            library = it
            serveAudio(it, wave(), java.util.concurrent.CopyOnWriteArrayList())
        }
        ui.runOnIdle {
            library.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Paused", 1),
                app.otohari.core.QueueSnapshot(listOf(song), 0, 2000, 0, null))
            library.setAutoplay(true)
            assertTrue(library.canAutoplayNext)
        }
        return library
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneAutoplayRetryKeepsPausesAndRejectsStaleActions() {
        capturePhone = captureDirectory != null
        val library = pausedAutoplay()
        expandPlayer()
        ui.onNodeWithContentDescription("Queue").performClick()
        server.radioReply = "{"
        ui.runOnIdle { library.next() }
        awaitPlayback(library) { library.radioStatus.value == app.otohari.playback.RadioStatus.Failed }
        ui.onNodeWithText("Couldn’t load similar music.").assertIsDisplayed()
        capture("retry-autoplay")
        val origin = library.queueID
        val token = library.occurrence.value
        ui.runOnIdle {
            library.retryAutoplay(origin - 1, token)
            library.retryAutoplay(origin, token - 1)
            assertEquals(app.otohari.playback.RadioStatus.Failed, library.radioStatus.value)
            assertEquals(2000L, library.player.currentPosition)
        }
        server.radioReply = null
        ui.onNodeWithText("Retry similar music").assertIsDisplayed().performTouchInput { click() }
        awaitPlayback(library) { server.plans.get() == 2 }
        ui.onNodeWithText("Finding similar music…").assertIsDisplayed()
        ui.onNodeWithText("Retry similar music").assertDoesNotExist()
        ui.runOnIdle { library.retryAutoplay(origin, token) }
        server.finishMix()
        awaitPlayback(library) { library.player.currentMediaItemIndex == 1 }
        ui.runOnIdle {
            assertFalse(library.player.playWhenReady)
            assertEquals(listOf("1", "2"), library.queue.map { it.id })
            assertEquals(2, server.plans.get())
            assertTrue(server.events.isEmpty())
            assertNull(library.radioStatus.value)
        }
    }

    @Test fun remoteAutoplayRetryAfterNaturalEndStartsOnce() {
        val library = pausedAutoplay(tv = true)
        press(Key.DirectionLeft)
        ui.onNodeWithText("Now Playing").assertIsFocused()
        press(Key.DirectionCenter)
        ui.mainClock.advanceTimeBy(400)
        downTo("Full queue", 8)
        press(Key.DirectionCenter)
        server.radioReply = """{"tracks":[]}"""
        ui.runOnIdle { library.resume() }
        awaitPlayback(library) { library.player.isPlaying && "start:1" in server.events }
        ui.runOnIdle { library.player.seekTo(11_700L) }
        awaitNaturalEnd(library) { library.radioStatus.value == app.otohari.playback.RadioStatus.Empty }
        ui.onNodeWithText("No new library matches.").assertIsDisplayed()
        server.radioReply = null
        ui.onNodeWithText("Find").requestFocus()
        press(Key.DirectionUp)
        ui.onNodeWithText("Retry similar music").assertIsFocused()
        press(Key.DirectionDown)
        ui.onNodeWithText("Find").assertIsFocused()
        press(Key.DirectionUp)
        press(Key.DirectionCenter)
        awaitPlayback(library) { server.plans.get() == 2 }
        ui.onNodeWithText("Find").assertIsFocused()
        server.finishMix()
        awaitPlayback(library) { library.player.isPlaying && "start:2" in server.events }
        ui.onNodeWithText("Retry similar music").assertDoesNotExist()
        assertEquals(2, server.plans.get())
        assertEquals(listOf("start:1", "start:2"), server.events.filter { it.startsWith("start:") })
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneAutoplayRetryCannotReviveReplacedQueue() {
        val library = pausedAutoplay()
        server.radioReply = """{"tracks":[]}"""
        ui.runOnIdle { library.next() }
        awaitPlayback(library) { library.radioStatus.value == app.otohari.playback.RadioStatus.Empty }
        server.radioReply = null
        ui.runOnIdle { library.retryAutoplay(library.queueID, library.occurrence.value) }
        awaitPlayback(library) { server.plans.get() == 2 }
        ui.runOnIdle {
            val other = requireNotNull(library.current).copy(id = "other", title = "Changed queue")
            library.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Changed", 1),
                app.otohari.core.QueueSnapshot(listOf(other), 0, 3000, 0, null))
        }
        server.finishMix()
        ui.waitForIdle()
        ui.runOnIdle {
            assertEquals(listOf("other"), library.queue.map { it.id })
            assertNull(library.radioStatus.value)
            assertEquals(3000L, library.player.currentPosition)
            assertFalse(library.player.playWhenReady)
        }
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneAutoplayHintsFollowRepeatAndOfflineWithoutChangingPreference() {
        lateinit var library: LibraryPlayer
        launchLibrary(false, rememberQueue = true, withDownloads = true) { library = it }
        awaitPlayback(library) { library.downloads?.status?.value?.ready == true }
        val song = app.otohari.core.Track("1", "First", "Band", "Record", "album", 12.0)
        ui.runOnIdle {
            library.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Saved", 1),
                app.otohari.core.QueueSnapshot(listOf(song), 0, 2400, 0, null))
            library.setAutoplay(true)
        }
        expandPlayer()
        ui.onNodeWithContentDescription("Queue").performClick()
        ui.runOnIdle { library.player.repeatMode = androidx.media3.common.Player.REPEAT_MODE_ONE }
        ui.onNodeWithText("Turn off repeat to play similar songs.").assertIsDisplayed()
        ui.runOnIdle { library.player.repeatMode = androidx.media3.common.Player.REPEAT_MODE_OFF }
        ui.onNodeWithText("Turn off repeat to play similar songs.").assertDoesNotExist()
        // Changing the mode recreates the library surface. Reopen from the mini player.
        fun switchMode(offline: Boolean) {
            ui.runOnIdle { library.setOfflineOnly(offline) }
            expandPlayer()
            ui.onNodeWithContentDescription("Queue").performClick()
            ui.onNodeWithText("Autoplay when the queue ends").assertIsDisplayed()
        }
        switchMode(true)
        ui.onNodeWithText("Autoplay needs a connection to your server.").assertIsDisplayed()
        ui.onNodeWithText("Retry similar music").assertDoesNotExist()
        switchMode(false)
        ui.onNodeWithText("Autoplay needs a connection to your server.").assertDoesNotExist()
        ui.runOnIdle {
            assertTrue(library.preferences.autoplay.value)
            assertTrue(library.canAutoplayNext)
            assertFalse(library.player.playWhenReady)
            assertEquals(0, server.plans.get())
        }
    }

    private fun radioPreview() {
        for (i in 1..4) server.sampleCovers["r$i"] = sampleCover(i - 1)
        server.soundPreview = """{"tracks":[{"track_id":"a","album_id":"r1","title":"First pick","artist_name":"One"},
            {"track_id":"b","album_id":"r2","title":"Second pick","artist_name":"One"},
            {"track_id":"c","album_id":"r3","title":"Third pick","artist_name":"Two"},
            {"track_id":"d","album_id":"r4","title":"Fourth pick","artist_name":"Three"}]}"""
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun playerDiscoveryPhoneAddsSuggestionsAndPreviewsWithoutReplacingPlayback() {
        capturePhone = true
        val player = pausedAutoplay()
        fun tap(text: String) = ui.onNodeWithText(text).performScrollTo().performTouchInput { click() }
        fun menu() {
            ui.mainClock.advanceTimeBy(400)
            ui.onNodeWithContentDescription("More actions").performTouchInput { click() }
            ui.mainClock.advanceTimeBy(400)
        }
        expandPlayer()
        menu()
        ui.onNodeWithText("Mix").performClick()
        tap("Find similar tracks")
        awaitPlayback(player) { server.plans.get() == 1 }
        assertEquals("genre", server.radioBodies.single().getString("seed_type"))
        assertTrue(server.similarReads.isEmpty())
        server.finishMix()
        ui.waitUntilExactlyOneExists(hasText("Late mix"), 5000)
        capture("player-queue-suggestions")
        server.librarySample = wave()
        ui.onNodeWithContentDescription("Preview Late mix").performTouchInput { click() }
        checkSuggestionPreview(player, false)
        ui.onNodeWithText("Late mix").performTouchInput { click() }
        ui.onNodeWithText("Added to Up Next · Late mix").assertExists()
        ui.onNodeWithContentDescription("Refresh suggestions").performClick()
        ui.waitUntilExactlyOneExists(hasText("No new library matches for this queue."), 5000)
        ui.onNodeWithContentDescription("Back").performClick()
        menu()
        ui.onNodeWithText("Mix").performClick()
        ui.onNodeWithText("Songs like this one").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Library radio").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Queue suggestions").assertDoesNotExist()
        server.soundPreview = """{"tracks":[]}"""
        tap("Track radio")
        ui.onNodeWithText("Retry sound matches").assertIsDisplayed()
        radioPreview()
        tap("Retry sound matches")
        tap("Radio mode")
        tap("Artist rotation")
        ui.mainClock.advanceTimeBy(450)
        capture("player-track-radio")
        ui.onNodeWithText("Fourth pick").performScrollTo().assertIsDisplayed()
        tap("Add next")
        ui.runOnIdle {
            assertEquals(listOf("1", "a", "c", "d", "b", "2"), player.queue.map { it.id })
            assertEquals(2000L, player.player.currentPosition)
            assertFalse(player.player.playWhenReady)
            assertNull(player.stationStatus.value)
            assertTrue(server.events.isEmpty())
        }
        menu()
        ui.onNodeWithText("Mix").performClick()
        tap("Track radio")
        tap("Add next")
        ui.onNodeWithText("These songs are already in the queue.").performScrollTo().assertIsDisplayed()
        tap("Fourth pick")
        awaitPlayback(player) { player.current?.id == "d" && player.player.isPlaying }
        assertEquals("1", player.queue.first().id)
        assertEquals(app.otohari.core.SoundPattern.Close, player.stationStatus.value?.station?.pattern)
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun playerDiscoveryAddNextRejectsReplacementQueueWithSameTrack() {
        radioPreview()
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        val seed = app.otohari.core.Track("seed", "Starting song", "Band", "", "", 12.0)
        val player = LibraryPlayer(ui.activity, account, rememberQueue = false)
        fun load(position: Long) {
            player.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Saved", 1),
                app.otohari.core.QueueSnapshot(listOf(seed), 0, position, 0, null))
        }
        ui.runOnIdle { load(2000) }
        ui.setContent {
            DisposableEffect(player) { onDispose { player.release() } }
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    SoundMixPicker(account, player, seed, { error("Sign-out") }, standalone = true,
                        phoneMenu = true) { error("Stale mix was accepted") }
                }
            }
        }
        ui.waitUntilExactlyOneExists(hasText("Add next"), 5000)
        ui.runOnIdle { load(3700) }
        ui.onNodeWithText("Add next").performScrollTo().performClick()
        ui.onNodeWithText("Queue changed or unavailable. Try again.").performScrollTo().assertIsDisplayed()
        ui.runOnIdle {
            assertEquals(listOf(seed), player.queue)
            assertEquals(3700L, player.player.currentPosition)
            assertFalse(player.player.playWhenReady)
        }
    }

    @Test @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun playerDiscoveryRemoteStartsAndStopsOriginalPattern() {
        radioPreview()
        val account = runBlocking { server.client("otohari-tv").link("TV") {} }
        val seed = app.otohari.core.Track("seed", "Starting song", "Band", "", "", 12.0)
        val player = LibraryPlayer(ui.activity, account, rememberQueue = false)
        serveAudio(player, wave(), java.util.concurrent.CopyOnWriteArrayList())
        var closed by mutableStateOf(false)
        ui.setContent {
            DisposableEffect(player) { onDispose { player.release() } }
            MaterialTheme {
                if (!closed) Column(Modifier.verticalScroll(rememberScrollState())) {
                    SoundMixPicker(account, player, seed, { error("Sign-out") }, standalone = true) { closed = true }
                }
            }
        }
        ui.onNodeWithText("Stay close").assertIsFocused()
        ui.onNodeWithText("Add next").assertDoesNotExist()
        moveTo("Artist rotation", Key.DirectionRight)
        press(Key.DirectionCenter)
        downTo("Start radio queue", 4)
        press(Key.DirectionCenter)
        awaitPlayback(player) { player.player.isPlaying && closed }
        ui.runOnIdle {
            player.player.pause()
            closed = false
        }
        ui.onNodeWithText("Artist rotation").assertIsFocused()
        ui.waitUntilExactlyOneExists(hasText("Start radio queue"), 5000)
        ui.onNodeWithText("Add next").assertDoesNotExist()
        val before = player.queue
        downTo("Stop adding songs", 4)
        press(Key.DirectionCenter)
        ui.onNodeWithText("Stop adding songs").assertDoesNotExist()
        ui.runOnIdle {
            assertNull(player.stationStatus.value)
            assertFalse(player.player.playWhenReady)
            assertEquals(before, player.queue)
            assertEquals(listOf("seed", "a", "c", "d", "b"), before.map { it.id })
        }
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneWidgetFollowsAutoplayAndRejectsStaleCommandsOnReplacement() {
        val library = pausedAutoplay()
        var view: WidgetControls.Display? = null
        val widget = WidgetControls { view = it }
        val binding = ui.runOnIdle {
            widget.followQueue(library, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate))
        }
        try {
            ui.runOnIdle {
                assertTrue(view!!.canNext)
                library.setAutoplay(false)
            }
            awaitPlayback(library) { view?.canNext == false }
            ui.runOnIdle {
                widget.receive(view!!.action(WidgetControls.Command.Next))
                assertEquals(0, server.plans.get())
                val first = view!!.action(WidgetControls.Command.Toggle)
                library.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Replacement", 1),
                    app.otohari.core.QueueSnapshot(library.queue, 0, 3300, 0, null))
                widget.receive(first)
                assertFalse(library.player.playWhenReady)
                assertEquals(3300L, library.player.currentPosition)
                library.setAutoplay(true)
            }
            awaitPlayback(library) { view?.canNext == true }
            val next = ui.runOnIdle {
                view!!.action(WidgetControls.Command.Next).also { widget.receive(it) }
            }
            awaitPlayback(library) { server.plans.get() == 1 }
            server.finishMix()
            awaitPlayback(library) { library.player.currentMediaItemIndex == 1 && view?.title == library.current?.title }
            ui.runOnIdle {
                widget.receive(next)
                assertFalse(library.player.playWhenReady)
                assertTrue(server.events.isEmpty())
                assertEquals(1, server.plans.get())
                assertEquals(listOf("1", "2"), library.queue.map { it.id })
            }
        } finally {
            ui.runOnIdle { binding.close(); assertNull(view) }
        }
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneWidgetDoesNotControlTheQueueThroughAPreview() {
        val library = weeklyPreview(false)
        var view: WidgetControls.Display? = null
        val widget = WidgetControls { view = it }
        val binding = ui.runOnIdle {
            widget.followQueue(library, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate))
        }
        try {
            val oldPlay = ui.runOnIdle {
                view!!.action(WidgetControls.Command.Toggle).also { widget.receive(it) }
            }
            awaitPlayback(library) { library.player.isPlaying && view?.playing == true }
            ui.runOnIdle {
                widget.receive(oldPlay)
                assertTrue(library.player.playWhenReady)
            }
            ui.onNodeWithText("Preview").performTouchInput { click() }
            awaitPlayback(library) { server.sampleRequests.get() == 1 && view == null }
            server.finishSample(wave())
            awaitPlayback(library) { library.preview.status.value?.playing == true }
            ui.runOnIdle {
                widget.receive(oldPlay)
                assertNull(view)
                assertFalse(library.player.playWhenReady)
            }
            dismissDialogWithBack()
            awaitPlayback(library) { view?.playing == false }
            ui.runOnIdle {
                widget.receive(oldPlay)
                assertFalse(library.player.playWhenReady)
                widget.receive(view!!.action(WidgetControls.Command.Toggle))
            }
            awaitPlayback(library) { library.player.isPlaying && view?.playing == true }
            assertEquals(listOf("start:1"), server.events.filter { it.startsWith("start:") })
        } finally {
            ui.runOnIdle { binding.close(); assertNull(view) }
        }
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneNextWithAutoplayJoinsOnePlanAndPreservesPause() {
        val library = pausedAutoplay()
        ui.onNodeWithContentDescription("Next track").assertIsEnabled().performClick()
        awaitPlayback(library) { server.plans.get() == 1 }
        ui.runOnIdle {
            library.next()
            assertTrue(library.mediaKey(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT)))
            assertFalse(library.player.playWhenReady)
        }
        server.finishMix()
        awaitPlayback(library) { library.player.currentMediaItemIndex == 1 }
        ui.runOnIdle {
            assertEquals(listOf("1", "2"), library.queue.map { it.id })
            assertEquals(1, server.plans.get())
            assertFalse(library.player.playWhenReady)
            assertTrue(server.events.isEmpty())
        }
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneNextWithAutoplaySkipsDuringPlaybackAndReportsOnlyTheActualChange() {
        val library = pausedAutoplay()
        ui.runOnIdle { library.resume() }
        awaitPlayback(library) { library.player.isPlaying && "start:1" in server.events }
        ui.runOnIdle { library.next() }
        awaitPlayback(library) { server.plans.get() == 1 }
        ui.runOnIdle {
            assertTrue(library.player.isPlaying)
            assertEquals(0, library.player.currentMediaItemIndex)
        }
        server.finishMix()
        awaitPlayback(library) { library.player.isPlaying && "start:2" in server.events }
        assertEquals(listOf("start:1", "stop:1", "start:2"), server.events.filterNot { it.startsWith("progress:") })
        assertEquals(1, server.plans.get())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneNextWithAutoplayDoesNotReplaceAChangedQueue() {
        val library = pausedAutoplay()
        ui.runOnIdle { library.next() }
        awaitPlayback(library) { server.plans.get() == 1 }
        ui.runOnIdle {
            val other = requireNotNull(library.current).copy(id = "other", title = "Changed queue")
            library.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Changed", 1),
                app.otohari.core.QueueSnapshot(listOf(other), 0, 3000, 0, null))
        }
        server.finishMix()
        ui.waitForIdle()
        ui.runOnIdle {
            assertEquals(listOf("other"), library.queue.map { it.id })
            assertNull(library.radioStatus.value)
            assertEquals(3000L, library.player.currentPosition)
            assertFalse(library.player.playWhenReady)
        }
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneNextWithAutoplayHonorsCancellationWhilePaused() {
        val library = pausedAutoplay()
        ui.runOnIdle { library.next() }
        awaitPlayback(library) { server.plans.get() == 1 }
        ui.runOnIdle { assertTrue(library.mediaKey(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))) }
        server.finishMix()
        ui.waitForIdle()
        ui.runOnIdle {
            assertEquals(listOf("1"), library.queue.map { it.id })
            assertNull(library.radioStatus.value)
            assertEquals(2000L, library.player.currentPosition)
            assertFalse(library.player.playWhenReady)
            assertTrue(server.events.isEmpty())
        }
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneForwardPreviewWaitsForPageBeforeRepeatAllWraps() {
        val library = startFailedRefill(false, withPrevious = true)
        ui.runOnIdle {
            library.player.pause()
            library.player.repeatMode = androidx.media3.common.Player.REPEAT_MODE_ALL
            assertEquals(0, library.player.nextMediaItemIndex)
            assertTrue(library.nextNeedsPage)
            assertNull(library.swipeNeighbor(1))
            assertEquals("First song", library.swipeNeighbor(-1)?.title)
            library.retryRefill()
        }
        awaitPlayback(library) { server.pageReads.size == 2 }
        ui.runOnIdle { assertNull(library.swipeNeighbor(1)) }
        server.finishRefill()
        awaitPlayback(library) { library.queue.size == 3 }
        ui.runOnIdle {
            assertEquals("2", library.swipeNeighbor(1)?.id)
            assertEquals(1, library.player.currentMediaItemIndex)
            library.next()
        }
        ui.runOnIdle {
            assertEquals(2, library.player.currentMediaItemIndex)
            assertEquals("First song", library.swipeNeighbor(1)?.title)
            assertFalse(library.player.playWhenReady)
        }
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneNextReflectsPausedQueueAndRepeatChanges() {
        val song = runBlocking { server.client().link("Phone") {}.discover() }.single().tracks.first()
        lateinit var library: LibraryPlayer
        launchLibrary(false) { library = it }
        ui.runOnIdle {
            library.setAutoplay(false)
            library.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Paused", 1),
                app.otohari.core.QueueSnapshot(listOf(song), 0, 2000, 0, null))
        }
        ui.onNodeWithContentDescription("Next track").assertIsNotEnabled()
        expandPlayer()
        val next = ui.onNodeWithContentDescription("Next")
        next.assertIsNotEnabled()
        ui.runOnIdle { library.player.repeatMode = androidx.media3.common.Player.REPEAT_MODE_ALL }
        next.assertIsEnabled()
        ui.runOnIdle { library.player.repeatMode = androidx.media3.common.Player.REPEAT_MODE_OFF }
        next.assertIsNotEnabled()
        ui.runOnIdle {
            assertTrue(library.enqueueQuick(library.queueID, song.copy(id = "2", title = "Second"),
                app.otohari.core.QueuePlacement.End))
        }
        next.assertIsEnabled().performClick()
        next.assertIsNotEnabled()
        ui.runOnIdle {
            assertEquals(1, library.player.currentMediaItemIndex)
            assertFalse(library.player.playWhenReady)
        }
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phonePageSkipKeepsPausedRepeatAllQueueSilent() {
        val library = startFailedRefill(false)
        ui.runOnIdle {
            library.player.pause()
            library.player.repeatMode = androidx.media3.common.Player.REPEAT_MODE_ALL
            library.player.seekTo(3000)
        }
        ui.runOnIdle { library.next() }
        awaitPlayback(library) { server.pageReads.size == 2 }
        assertTrue(library.player.currentPosition >= 2900)
        server.finishRefill()
        awaitPlayback(library) { library.player.currentMediaItemIndex == 1 }
        assertFalse(library.player.playWhenReady)
        assertFalse("start:2" in server.events)
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun systemPageSkipAdvertisesNextUntilTheFinalPage() {
        val library = startFailedRefill(false)
        val transport = QueueTransport(library)
        ui.runOnIdle {
            assertTrue(transport.isCommandAvailable(androidx.media3.common.Player.COMMAND_SEEK_TO_NEXT))
            assertTrue(transport.availableCommands.contains(androidx.media3.common.Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM))
            transport.seekToNext()
        }
        awaitPlayback(library) { server.pageReads.size == 2 }
        server.finishRefill()
        awaitPlayback(library) { library.player.currentMediaItemIndex == 1 }
        assertFalse(transport.isCommandAvailable(androidx.media3.common.Player.COMMAND_SEEK_TO_NEXT))
        assertFalse(transport.availableCommands.contains(androidx.media3.common.Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM))
    }

    @Test
    fun remotePageSkipCannotOverrideALaterSeek() {
        val library = startFailedRefill(true)
        ui.runOnIdle { library.next() }
        awaitPlayback(library) { server.pageReads.size == 2 }
        ui.runOnIdle { library.player.seekTo(3200) }
        server.finishRefill()
        awaitPlayback(library) { library.queue.size == 2 }
        assertEquals(0, library.player.currentMediaItemIndex)
        assertTrue(library.player.currentPosition >= 3100)
        assertFalse("start:2" in server.events)
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneRefillPreservesPositionAndReportsOnlyRealPlays() {
        val library = startFailedRefill(false)
        ui.runOnIdle { library.player.pause(); library.player.seekTo(3000) }
        expandPlayer()
        ui.onNodeWithContentDescription("Queue").performTouchInput { click() }
        val position = library.player.currentPosition
        assertTrue(position >= 2900)
        ui.onNodeWithText("Retry loading songs").performTouchInput { click() }
        ui.onNodeWithText("Loading more songs…").assertIsDisplayed()
        ui.runOnIdle { library.retryRefill() }
        assertEquals(2, server.pageReads.size)
        assertEquals(server.pageReads.first(), server.pageReads.last())
        assertTrue(server.pageReads.first().contains("favorites=true") && server.pageReads.first().contains("q=Rock"))
        server.finishRefill()
        awaitPlayback(library) { library.queue.size == 2 }
        ui.onNodeWithText("Retry loading songs").assertDoesNotExist()
        ui.onNodeWithText("Next song").assertIsDisplayed()
        assertEquals(position, library.player.currentPosition)
        assertFalse(library.player.playWhenReady)
        assertEquals(listOf("start:1"), server.events.filter { it.startsWith("start:") })
        ui.runOnIdle { library.player.seekToNextMediaItem(); library.player.play() }
        awaitPlayback(library) { library.player.isPlaying && "start:2" in server.events }
    }

    @Test fun remotePausedQueueCanRequestNextSongsFromUpNext() = pausedUpNext(true)

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phonePausedQueueCanRequestNextSongsFromUpNext() = pausedUpNext(false)

    private fun pausedUpNext(tv: Boolean) {
        val library = pausedPagedQueue(tv)
        ui.runOnIdle {
            if (!tv) {
                val grid = app.otohari.core.PlayerGrid.starter(false)
                val art = requireNotNull(grid.item(app.otohari.core.PlayerField.Artwork))
                val free = requireNotNull(grid.removing(art.field))
                val preview = art.copy(field = app.otohari.core.PlayerField.UpNext, sectionTitle = "Coming up")
                library.preferences.saveGrid(app.otohari.core.LayoutTarget.PhonePortrait, requireNotNull(free.putting(preview)))
            }
            val paused = app.otohari.core.QueueSnapshot(library.queue, 7, 2400, 0,
                app.otohari.core.Continuation("page-two", true, false, null, "Rock"))
            library.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Paged", 8), paused)
        }
        ui.waitForIdle()
        if (tv) {
            press(Key.DirectionLeft)
            ui.onNodeWithText("Now Playing").assertIsFocused()
            press(Key.DirectionCenter)
            ui.mainClock.advanceTimeBy(400)
        } else {
            expandPlayer()
            ui.onNodeWithText("Coming up").assertIsDisplayed()
        }
        assertTrue(server.pageReads.isEmpty())
        ui.onNodeWithText("End of queue").assertDoesNotExist()
        fun choose(label: String) {
            if (tv) {
                downTo(label, 9)
                press(Key.DirectionCenter)
            } else ui.onNodeWithText(label).assertIsDisplayed().performClick()
        }
        choose("Load more songs")
        awaitPlayback(library) { library.queueRefill.value == LibraryPlayer.Refill.Retry }
        if (tv) ui.onNodeWithText("Full queue").assertIsFocused()
        choose("Retry loading songs")
        awaitPlayback(library) { server.pageReads.size == 2 }
        server.finishRefill()
        awaitPlayback(library) { library.queue.size == 9 }
        ui.onNodeWithText("Next song").assertIsDisplayed()
        if (tv) ui.onNodeWithText("Full queue").assertIsFocused()
        assertEquals(7, library.player.currentMediaItemIndex)
        assertEquals(2400L, library.player.currentPosition)
        assertFalse(library.player.playWhenReady)
        assertTrue(server.events.isEmpty())
    }

    @Test
    fun remoteRefillFromUpNextDoesNotReplaceNewerQueue() {
        val library = startFailedRefill(true)
        press(Key.DirectionLeft)
        ui.onNodeWithText("Now Playing").assertIsFocused()
        press(Key.DirectionCenter)
        ui.mainClock.advanceTimeBy(400)
        ui.onNodeWithText("End of queue").assertDoesNotExist()
        downTo("Retry loading songs", 8)
        press(Key.DirectionCenter)
        ui.onNodeWithText("Loading more songs…").assertIsDisplayed()
        ui.runOnIdle { library.play(library.queue, 0) }
        server.finishRefill()
        ui.waitForIdle()
        assertEquals(2, server.pageReads.size)
        assertEquals(1, library.queue.size)
        assertNull(library.queueRefill.value)
        ui.onNodeWithText("Loading more songs…").assertDoesNotExist()
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneAlbumTransfersConfirmOnlyAfterExplicitChoice() = albumTransfersJourney(false)

    @Test fun remoteAlbumTransfersConfirmOnlyAfterExplicitChoice() = albumTransfersJourney(true)

    @Test @Config(qualifiers = "w410dp-h820dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneAdminPlaysAndCover() = adminAlbumJourney(false)

    @Test @Config(qualifiers = "w360dp-h780dp-port-mdpi")
    fun phoneLibraryShowsSelectedPlaylistsTab() {
        launchLibrary(false)
        ui.onNodeWithText("Library").performClick()
        ui.onAllNodes(hasText("Playlists") and hasClickAction()).onFirst().performScrollTo().performClick()
        ui.waitForIdle()
        ui.onAllNodes(hasText("Playlists") and hasClickAction()).onFirst().assertIsDisplayed()
        ui.onNodeWithText("New playlist").assertIsDisplayed()
    }

    @Test fun remoteAdminPlaysAndCover() = adminAlbumJourney(true)

    private fun adminAlbumJourney(tv: Boolean) {
        server.albumAdmin = true
        capturePhone = !tv && captureDirectory != null
        launchLibrary(tv)
        fun open(label: String, dialog: Boolean = false) {
            val matcher = hasText(label) and hasClickAction() and
                if (dialog) hasAnyAncestor(isDialog()) else !hasAnyAncestor(isDialog())
            ui.waitUntilAtLeastOneExists(matcher, 5_000)
            val key = ui.onAllNodes(matcher).onFirst()
            if (!key.isDisplayed()) key.performScrollTo()
            if (tv) key.requestFocus().performKeyInput { pressKey(Key.DirectionCenter) }
            else key.performTouchInput { click() }
            ui.waitForIdle()
        }
        fun changeSection(current: String, next: String) {
            if (tv) open(next) else {
                open(current)
                ui.onNode(hasText(next) and hasClickAction()).performClick()
                open("Sort")
            }
        }
        fun reverseRanking() = open(if (tv) "Most played" else "Server plays ↓")
        open("Library")
        open("Playlists")
        changeSection("Playlists", "Tracks")
        open("Server plays")
        val divider = if (tv) "  ·  " else " · "
        ui.onNodeWithText("1 server play${divider}Band").performScrollTo().assertIsDisplayed()
        reverseRanking()
        ui.onNodeWithText("0 server plays${divider}Band").performScrollTo().assertIsDisplayed()
        if (tv) open("Server plays") else {
            open("Sort")
            open("Track title")
        }
        changeSection("Tracks", "Albums")
        open("Server plays")
        ui.onNodeWithText("42 server plays · Band").assertIsDisplayed()
        reverseRanking()
        ui.onNodeWithText("0 server plays · Band").assertIsDisplayed()
        open("Ranked record")
        if (!tv) open("More")
        open("Copies & editions", !tv)
        if (!tv) capture("album-editions")
        open("Refresh cover")
        open("Cancel", true)
        assertEquals(0, server.coverRefreshes.get())
        open("Refresh cover")
        open("Refresh", true)
        ui.onNodeWithText("No front cover found in Cover Art Archive.").assertIsDisplayed()
        assertEquals(1, server.coverRefreshes.get())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phonePartialAlbumShowsMissingSongsWithoutChangingPlay() = partialAlbum(false)

    @Test fun remotePartialAlbumRequiresConfirmation() = partialAlbum(true)
    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun playPartialAlbumStillShowsSongsWithoutRequests() = partialAlbum(false, true)

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneWeeklyPartialAlbumOpensWithoutReplacingQueue() = weeklyPartialAlbum(false)

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun remoteWeeklyPartialAlbumOpensWithoutReplacingQueue() = weeklyPartialAlbum(true)

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneWeeklyLibraryPreviewPreservesPausedQueue() = weeklyLibraryPreview(false)

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun remoteWeeklyLibraryPreviewRestoresFocus() = weeklyLibraryPreview(true)

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneWeeklyWaitingAlbumKeepsViewWithoutPlay() = weeklyWaitingAlbum(false)

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun remoteWeeklyWaitingAlbumKeepsViewWithoutPlay() = weeklyWaitingAlbum(true)

    private fun weeklyWaitingAlbum(tv: Boolean) {
        weeklyShelf(tv)
        server.artistCapture = server.artistCapture.mapValues { (_, body) ->
            body.replace(""""local_id":"record01"""", """"local_id":"record01","place":"waiting"""")
        }
        val library = pausedPagedQueue(tv)
        if (tv) {
            downTo("Milestone record", 5)
            press(Key.DirectionCenter)
            downTo("View album", 7)
            ui.onNodeWithText("View album").assertIsFocused()
        } else {
            ui.onNodeWithText("Discover").performClick()
            ui.onNodeWithText("Milestone record").performClick()
        }
        ui.onNodeWithContentDescription("View album · Milestone record · Band").assertExists()
        ui.onNodeWithText("Play album").assertDoesNotExist()
        ui.onNodeWithText("Queue album").assertDoesNotExist()
        ui.runOnIdle {
            assertEquals(8, library.queue.size)
            assertFalse(library.player.playWhenReady)
        }
    }

    private fun weeklyLibraryPreview(tv: Boolean) {
        weeklyShelf(tv)
        partialAlbumFixture(trackID = "second")
        server.librarySample = wave()
        val library = pausedPagedQueue(tv)
        if (tv) {
            downTo("Milestone record", 5)
            press(Key.DirectionCenter)
            downTo("View album", 7)
            repeat(3) { press(Key.DirectionRight) }
            ui.onNodeWithText("Preview").assertIsFocused()
            press(Key.DirectionCenter)
        } else {
            ui.onNodeWithText("Discover").performClick()
            ui.onNodeWithText("Milestone record").performClick()
            ui.onNodeWithContentDescription("Preview Milestone record · Band").performClick()
        }
        awaitPlayback(library) { library.preview.status.value?.playing == true }
        ui.onNodeWithText("Second signal").assertIsDisplayed()
        ui.onNodeWithText("Band · Milestone record").assertIsDisplayed()
        assertEquals(1, server.sampleRequests.get())
        capture(if (tv) "weekly-library-tv" else "weekly-library-phone")
        ui.onNodeWithText("Library preview").assertIsDisplayed()
        if (tv) {
            ui.onNodeWithText("Close").assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
            ui.onNodeWithText("Preview").assertIsFocused()
        } else ui.onNodeWithText("Close").performClick()
        ui.waitForIdle()
        ui.onNodeWithText("View album").assertIsDisplayed()
        ui.runOnIdle {
            assertNull(library.preview.status.value)
            assertEquals(8, library.queue.size)
            assertEquals(2400L, library.player.currentPosition)
            assertFalse(library.player.playWhenReady)
        }
        assertTrue(server.previews.isEmpty() && server.events.isEmpty() && server.songRequests.isEmpty())
    }

    private fun weeklyPartialAlbum(tv: Boolean) {
        weeklyShelf(tv)
        partialAlbumFixture(trackID = "second")
        val library = pausedPagedQueue(tv)
        if (tv) {
            downTo("Milestone record", 5)
            press(Key.DirectionCenter)
        } else {
            ui.onNodeWithText("Discover").performClick()
            ui.onNodeWithText("Milestone record").performClick()
        }
        val view = ui.onNodeWithContentDescription("View album · Milestone record · Band")
        view.assertIsDisplayed()
        capture(if (tv) "weekly-view-tv" else "weekly-view-phone")
        if (tv) {
            downTo("View album", 7)
            press(Key.DirectionCenter)
        } else view.performClick()
        ui.waitUntilAtLeastOneExists(hasText("Missing tracks"), 5_000)
        ui.onNodeWithText("Missing tracks").performScrollTo().assertIsDisplayed()
        ui.onNodeWithContentDescription("Preview First signal").performScrollTo().assertIsDisplayed()
        ui.onNodeWithContentDescription("Preview Second signal").assertDoesNotExist()
        capture(if (tv) "weekly-partial-tv" else "weekly-partial-phone")
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.mainClock.advanceTimeBy(500)
        ui.onNodeWithText("1/2 answered · From your library").assertIsDisplayed()
        if (tv) ui.onNodeWithText("Milestone record").assertIsFocused()
        ui.runOnIdle {
            assertEquals(8, library.queue.size)
            assertEquals(2400L, library.player.currentPosition)
            assertFalse(library.player.playWhenReady)
        }
        assertTrue(server.events.isEmpty() && server.previews.isEmpty() && server.songRequests.isEmpty())
    }

    private val partialGroup = "11111111-1111-4111-8111-111111111111"
    private val partialRelease = "22222222-2222-4222-8222-222222222222"
    private val partialRecording = "33333333-3333-4333-8333-333333333333"
    private fun partialAlbumFixture(trackID: String = "1") {
        server.sampleCovers["record01"] = sampleCover(1)
        server.artistCapture = server.artistCapture + mapOf(
            "/dn/api/v3/library/albums/record01" to """{"id":"record01","artist_name":"Band","release_group_mbid":"$partialGroup"}""",
            "/dn/api/v3/library/tracks" to """{"items":[{"id":"$trackID","title":"Second signal","artist_name":"Band","album_id":"record01",
                "album_title":"Signals","track_number":2,"file_format":"wav","duration_seconds":12}],"next":null}""",
            "/dn/api/v3/albums/$partialGroup/tracks" to """{"selected_release_mbid":"$partialRelease","tracks":[
                {"disc_number":1,"position":1,"title":"First signal","length":203000,"recording_id":"$partialRecording"},
                {"disc_number":1,"position":2,"title":"Second signal"},
                {"disc_number":1,"position":3,"title":"Third signal","length":172000}]}""")
    }

    private fun partialAlbum(tv: Boolean, play: Boolean = false) {
        partialAlbumFixture()
        val session = runBlocking { server.client(if (tv) "otohari-tv" else "otohari").link("fixture") {} }
        val owner = runBlocking { session.homeKey() }
        val album = app.otohari.core.Pin(app.otohari.core.Kind.Album, "record01", "Signals", "Band")
        ui.activity.getSharedPreferences("home", 0).edit().putString(owner, Pins.encode(listOf(album))).apply()
        if (play) playPolicy = { "Play" }
        capturePhone = !tv && !play
        lateinit var library: LibraryPlayer
        launchLibrary(tv, account = session) { library = it }
        if (play) ui.onNodeWithText("Requests").assertDoesNotExist()
        fun activate(matcher: SemanticsMatcher) {
            val key = ui.onNode(matcher)
            if (!key.isDisplayed()) key.performScrollTo()
            if (tv) key.requestFocus().performKeyInput { pressKey(Key.DirectionCenter) } else key.performClick()
            ui.waitForIdle()
        }
        activate(hasText("Signals") and hasClickAction())
        ui.waitUntilAtLeastOneExists(hasText("Missing tracks"), 5_000)
        ui.onNodeWithText("Missing tracks").performScrollTo().assertIsDisplayed()
        if (tv) ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Third signal"))
        ui.onNodeWithText("Third signal").performScrollTo().assertIsDisplayed()
        ui.onNodeWithContentDescription("Preview Second signal").assertDoesNotExist()
        ui.onNodeWithContentDescription("Preview Third signal").assertExists()
        ui.onNodeWithContentDescription("Request song Third signal").assertDoesNotExist()
        assertTrue(server.previews.isEmpty() && server.songRequests.isEmpty())
        if (play) {
            ui.onNodeWithContentDescription("Request song First signal").assertDoesNotExist()
            return
        }
        if (!tv) capture("partial-album")
        val request = hasContentDescription("Request song First signal")
        activate(request)
        activate(hasText("Cancel") and hasAnyAncestor(isDialog()))
        assertTrue(server.songRequests.isEmpty())
        activate(request)
        activate(hasText("Request") and hasAnyAncestor(isDialog()))
        ui.onNodeWithText("Requested").assertExists()
        val body = server.songRequests.single()
        assertEquals(partialRecording, body.getString("recording_mbid"))
        assertEquals(partialRelease, body.getString("release_mbid"))
        assertEquals(partialGroup, body.getString("release_group_mbid"))
        assertEquals("Band", body.getString("artist_name"))
        assertEquals(203, body.getInt("duration_seconds"))
        assertTrue(server.events.isEmpty())
        if (!tv) {
            activate(hasText("Play") and hasClickAction())
            ui.runOnIdle { assertEquals(listOf("1"), library.queue.map { it.id }) }
        }
    }

    @Test fun phoneAlbumQualityReportsTheWholeRecord() = albumQualityJourney(false)
    @Test fun remoteAlbumQualityReportsTheWholeRecord() = albumQualityJourney(true)

    private fun albumQualityJourney(tv: Boolean) {
        server.highResolutionAlbum = true
        val session = runBlocking { server.client(if (tv) "otohari-tv" else "otohari").link("fixture") {} }
        val owner = runBlocking { session.homeKey() }
        val album = app.otohari.core.Pin(app.otohari.core.Kind.Album, "record01", "Pinned album")
        ui.activity.getSharedPreferences("home", 0).edit().putString(owner, Pins.encode(listOf(album))).apply()
        launchLibrary(tv, account = session)
        ui.waitUntilExactlyOneExists(hasText("Pinned album"), 5000)
        if (tv) ui.onNodeWithText("Pinned album").requestFocus().performKeyInput { pressKey(Key.DirectionCenter) }
        else ui.onNodeWithText("Pinned album").performTouchInput { click() }
        ui.waitUntilExactlyOneExists(hasText("Hi-Res Lossless", substring = true), 5000)
        ui.onNodeWithText("Hi-Res Lossless", substring = true).assertIsDisplayed()
        assertTrue(server.events.isEmpty())
    }

    private fun albumTransfersJourney(tv: Boolean) {
        server.albumTransfers = true
        val session = runBlocking { server.client(if (tv) "otohari-tv" else "otohari").link("fixture") {} }
        val owner = runBlocking { session.homeKey() }
        val album = app.otohari.core.Pin(app.otohari.core.Kind.Album, "record01", "Pinned album")
        ui.activity.getSharedPreferences("home", 0).edit().putString(owner, Pins.encode(listOf(album))).apply()
        launchLibrary(tv)
        fun choose(label: String, dialog: Boolean = false) {
            val matcher = hasText(label) and hasClickAction() and
                if (dialog) hasAnyAncestor(isDialog()) else !hasAnyAncestor(isDialog())
            ui.waitUntilExactlyOneExists(matcher, 5_000)
            val key = ui.onNode(matcher)
            if (!key.isDisplayed()) key.performScrollTo()
            if (tv) key.requestFocus().performKeyInput { pressKey(Key.DirectionCenter) }
            else key.performTouchInput { click() }
            ui.waitForIdle()
        }
        choose("Pinned album")
        if (!tv) choose("More")
        choose("DN downloads", !tv)
        ui.onNodeWithText("Hide history").assertDoesNotExist()
        choose("Retry pinned edition")
        choose("Back", true)
        assertTrue(server.transferWrites.isEmpty())
        choose("Retry any edition")
        choose("Retry any edition", true)
        // Compose can be idle while the transfer request is still on the IO dispatcher.
        ui.waitUntil(5_000) { server.transferWrites.isNotEmpty() }
        assertEquals("/dn/api/v3/downloads/tasks/last/retry?drop_edition_pin=true", server.transferWrites.single())
        choose("Dismiss album notices")
        choose("Dismiss album notices for your account", true)
        ui.waitUntilExactlyOneExists(hasText("No DN downloads for this album."), 5_000)
        assertEquals(2, server.transferWrites.size)
        assertEquals("/dn/api/v3/downloads/clear?release_group_mbid=11111111-1111-4111-8111-111111111111",
            server.transferWrites.last())
        choose("Back")
        if (!tv) choose("More")
        ui.onNodeWithText("Copies & editions").assertExists()
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneAlbumSaveResolvesLaterPagesEvenWhenShownSongsAreAlreadySaved() {
        val session = runBlocking { server.client("otohari").link("Phone") {} }
        val album = app.otohari.core.Pin(app.otohari.core.Kind.Album, "record01", "Pinned album")
        val owner = runBlocking { session.homeKey() }
        ui.activity.getSharedPreferences("home", 0).edit().putString(owner, Pins.encode(listOf(album))).apply()
        val audio = wave()
        val root = File(ui.activity.noBackupFilesDir, "music-" + session.offlineScope)
        for (id in listOf("1", "2")) {
            val song = app.otohari.core.Track(id, "Song $id", "Band", "Milestone record", "record01", 12.0)
            val directory = File(root, "song-$id")
            check(directory.mkdirs())
            File(directory, "audio").writeBytes(audio)
            File(directory, "track.json").writeText(JSONObject().put("bytes", audio.size)
                .put("song", Pins.encode(listOf(song.pin()))).toString())
            if (id == "2") File(directory, "cached").createNewFile()
        }
        server.pageAlbum = true
        lateinit var player: LibraryPlayer
        launchLibrary(false, rememberQueue = true, withDownloads = true) { player = it }
        val store = requireNotNull(player.downloads)
        awaitPlayback(player) { store.status.value.ready }
        assertEquals(2, store.status.value.songs.size)
        ui.onNodeWithText("Pinned album").performTouchInput { click() }
        val save = ui.onNodeWithText("Save album offline")
        save.performScrollTo().performClick()
        awaitPlayback(player) { server.pageReads.size == 1 && !store.status.value.busy }
        assertTrue(store.status.value.songs.single { it.track.id == "2" }.cached)
        assertTrue(store.status.value.unfinished.isEmpty())
        save.performScrollTo().performClick()
        awaitPlayback(player) { server.pageReads.size == 2 }
        server.finishRefill("""{"total":2,"items":[
            {"id":"2","title":"Encore","artist_name":"Band","album_id":"record01","album_title":"Milestone record"}]}""")
        awaitPlayback(player) { !store.status.value.busy }
        assertEquals(2, store.status.value.songs.size)
        assertTrue(store.status.value.songs.none { it.cached })
        assertEquals(0, server.downloadChecks.get())
        assertTrue(server.events.isEmpty())
    }

    private fun openPagedAlbum(): LibraryPlayer {
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        val owner = runBlocking { account.homeKey() }
        val album = app.otohari.core.Pin(app.otohari.core.Kind.Album, "record01", "Pinned album")
        ui.activity.getSharedPreferences("home", 0).edit().putString(owner, Pins.encode(listOf(album))).apply()
        server.pageAlbum = true
        lateinit var library: LibraryPlayer
        launchLibrary(false) {
            library = it
            serveAudio(it, wave(), java.util.concurrent.CopyOnWriteArrayList())
        }
        ui.onNodeWithText("Pinned album").performTouchInput { click() }
        return library
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneAlbumRetrySkipsOverlappingSongsBeforePlaying() {
        val library = openPagedAlbum()
        ui.onNodeWithText("Load more").performScrollTo().performTouchInput { click() }
        ui.onNodeWithText("Retry page").performScrollTo().performTouchInput { click() }
        server.finishRefill("""{"items":[
            {"id":"1","title":"Birthday song","artist_name":"Band","album_id":"record01","album_title":"Milestone record"},
            {"id":"2","title":"Encore","artist_name":"Band","album_id":"record01","album_title":"Milestone record","file_format":"wav","duration_seconds":12}]}""")
        ui.waitForIdle()
        assertTrue(server.events.isEmpty())
        ui.onNodeWithText("Encore").performScrollTo().performTouchInput { click() }
        awaitPlayback(library) { library.player.isPlaying && "start:2" in server.events }
        assertEquals(listOf("1", "2"), library.queue.map { it.id })
        assertEquals(1, library.player.currentMediaItemIndex)
        assertEquals(2, server.pageReads.size)
        assertTrue(server.pageReads.all { it.contains("album_id=record01") && it.contains("sort=album") })
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun pinnedAlbumRefillAfterEndCuesNextSongWithoutStartingIt() {
        val library = openPagedAlbum()
        ui.onNodeWithText("Birthday song").performScrollTo().performTouchInput { click() }
        awaitPlayback(library) { library.player.isPlaying && library.queueRefill.value == LibraryPlayer.Refill.Retry }
        ui.runOnIdle { library.player.seekTo(11_500) }
        awaitPlayback(library) { library.player.playbackState == androidx.media3.common.Player.STATE_ENDED }
        ui.runOnIdle { library.retryRefill() }
        server.finishRefill()
        awaitPlayback(library) { library.player.currentMediaItemIndex == 1 }
        assertTrue(server.pageReads.all { it.contains("album_id=record01") && it.contains("sort=album") })
        assertFalse(library.player.playWhenReady)
        assertFalse("start:2" in server.events)
        ui.runOnIdle { library.resume() }
        awaitPlayback(library) { library.player.isPlaying && "start:2" in server.events }
    }

    @Test
    fun lateRefillContinuesPlayingOnlyWithPlayIntent() {
        val library = startFailedRefill(true)
        ui.runOnIdle {
            library.retryRefill()
            library.player.seekTo(11_500)
        }
        awaitPlayback(library) { library.player.playbackState == androidx.media3.common.Player.STATE_ENDED }
        assertTrue(library.player.playWhenReady)
        assertEquals(LibraryPlayer.Refill.Loading, library.queueRefill.value)
        server.finishRefill()
        awaitPlayback(library) { library.player.isPlaying && "start:2" in server.events }
        assertEquals(listOf("start:1", "stop:1", "start:2"), server.events.filterNot { it.startsWith("progress:") })
        assertEquals(1, library.player.currentMediaItemIndex)
        assertNull(library.queueRefill.value)
    }

    @Test
    fun lateRefillDoesNotRestartAudioAfterLeavingTV() {
        val library = startFailedRefill(true)
        ui.runOnIdle { library.retryRefill(); library.player.seekTo(11_500) }
        awaitPlayback(library) { library.player.playbackState == androidx.media3.common.Player.STATE_ENDED }
        ui.runOnIdle { library.leaveTelevision() }
        server.finishRefill()
        awaitPlayback(library) { library.player.currentMediaItemIndex == 1 }
        assertFalse(library.player.playWhenReady)
        assertFalse("start:2" in server.events)
    }

    private fun serveAudio(owner: LibraryPlayer, audio: ByteArray, requests: MutableList<String>,
                           formats: MutableList<String>? = null, extraStreams: Set<String> = emptySet(),
                           received: ((String, Long) -> Unit)? = null) {
        // Replace only the network boundary in the test process. Keep the
        // streaming policy interceptor and the real Media3 progressive source.
        val transport = ReflectionHelpers.getField<OkHttpClient>(owner, "http")
        ReflectionHelpers.setField(owner, "http", transport.newBuilder().addInterceptor { chain ->
            val req = chain.request()
            check(req.url.host == "music.example" && req.header("Authorization") == "Bearer fixture")
            check(req.url.encodedPath in listOf("/dn/api/v3/stream/local/1", "/dn/api/v3/stream/local/2",
                "/dn/api/v3/stream/local/seed", "/dn/api/v3/stream/local/match", "/dn/api/v3/stream/local/other",
                "/dn/api/v3/download/local/track/2") || req.url.encodedPath in extraStreams ||
                (server.soundPreview != null && req.url.encodedPath.matches(Regex("/dn/api/v3/stream/local/[abcd]"))))
            requests.add(req.url.encodedPath)
            if (req.url.encodedPath.endsWith("/stream/local/1")) formats?.add(req.url.query ?: "original")
            val mime = "audio/wav".toMediaType()
            val body = if (received == null) audio.toResponseBody(mime) else {
                val stream = object : okio.ForwardingSource(okio.Buffer().write(audio)) {
                    override fun read(sink: okio.Buffer, byteCount: Long): Long {
                        val count = super.read(sink, byteCount)
                        if (count > 0) received(req.url.encodedPath, count)
                        return count
                    }
                }
                stream.buffer().asResponseBody(mime, audio.size.toLong())
            }
            Response.Builder().protocol(Protocol.HTTP_1_1).request(req).code(200).message("OK")
                .header("Content-Length", audio.size.toString()).header("Content-Type", "audio/wav")
                .body(body).build()
        }.build())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun nativeSoundEditsReachMedia3AndSurviveReopening() {
        val audio = wave()
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        lateinit var library: LibraryPlayer
        launchLibrary(television = false, rememberQueue = true) { owner ->
            library = owner
            serveAudio(owner, audio, requests)
        }
        ui.onNodeWithText("Discover").performTouchInput { click() }
        ui.onNodeWithText("Morning").performScrollTo().performTouchInput { click() }
        ui.onNodeWithText("Play").performScrollTo().performTouchInput { click() }
        awaitPlayback(library) { library.player.isPlaying && "start:1" in server.events }
        ui.runOnIdle {
            library.setSpeed(1.25f)
            library.setVolume(0)
        }
        assertEquals(1.25f, library.player.playbackParameters.speed, 0f)
        assertEquals(0f, library.player.volume, 0f)
        val previous = library
        ui.runOnIdle {
            library.player.pause()
            library.setSpeed(1f)
            library.setVolume(25)
            library.checkpoint()
            generation++
        }
        ui.waitForIdle()
        assertNotSame(previous, library)
        awaitPlayback(library) { library.current != null }
        assertEquals(1f, library.player.playbackParameters.speed, 0f)
        assertEquals(.25f, library.player.volume, .0001f)
        assertFalse(library.player.playWhenReady)
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phonePlaysRefreshedPinAndRestoresPausedQueue() {
        server.twoTracks = true
        val audio = wave()
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        lateinit var library: LibraryPlayer
        launchLibrary(television = false, rememberQueue = true) { owner ->
            library = owner
            serveAudio(owner, audio, requests)
        }
        fun tap(label: String) = ui.onNodeWithText(label).performScrollTo().performTouchInput { click() }
        ui.onNodeWithText("Discover").performTouchInput { click() }
        tap("Pin")
        ui.onNodeWithText("Unpin").assertIsDisplayed()
        ui.runOnIdle { server.mix = "Afternoon"; generation++ }
        ui.onNodeWithText("Morning").performTouchInput { click() }
        ui.onNodeWithText("Afternoon song").assertIsDisplayed()
        tap("Play")
        awaitPlayback(library) { library.player.isPlaying && "start:1" in server.events }
        assertTrue("/dn/api/v3/stream/local/1" in requests)
        ui.onNodeWithContentDescription("Pause").performTouchInput { click() }
        ui.waitForIdle()
        assertFalse(library.player.playWhenReady)
        ui.onNodeWithContentDescription("Next track").performTouchInput { click() }
        ui.waitForIdle()
        assertEquals("2", library.current?.id)
        val previous = library
        ui.runOnIdle {
            library.player.seekTo(4250)
            library.checkpoint()
            server.mix = "Evening"
            // A newer local collection format must not block Home or queue recovery.
            val prefs = ui.activity.getSharedPreferences("home", 0)
            val owner = prefs.all.keys.single { it.startsWith("pins.v1.") && it.substringAfterLast('.').length == 64 }
            prefs.edit().putString("$owner.smart", """[{"version":99}]""").apply()
            generation++
        }
        ui.waitForIdle()
        assertNotSame(previous, library)
        awaitPlayback(library) { library.current != null }
        assertEquals("Afternoon song", library.queue.first().title)
        assertEquals("2", library.current?.id)
        assertEquals(4250L, library.player.currentPosition)
        assertFalse(library.player.playWhenReady)
        assertTrue(server.counted.isEmpty())
        ui.onNodeWithContentDescription("Play").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneTrackDetailsFromMoreStayWithSelectedFileAcrossAPlaybackChange() {
        server.twoTracks = true
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        lateinit var library: LibraryPlayer
        launchLibrary(television = false, rememberQueue = true) { owner ->
            library = owner
            serveAudio(owner, wave(), requests)
        }
        fun tap(label: String) = ui.onNodeWithText(label).performScrollTo().performTouchInput { click() }
        ui.onNodeWithText("Discover").performTouchInput { click() }
        tap("Morning")
        tap("Play")
        awaitPlayback(library) { library.player.isPlaying && "start:1" in server.events }
        expandPlayer()
        ui.onNodeWithContentDescription("More actions").performTouchInput { click() }
        tap("Track details")
        ui.onNodeWithText("Library file").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Current playback").performScrollTo().assertIsDisplayed()
        ui.onNode(hasText("Signal path") and hasAnyAncestor(isDialog())).performScrollTo().performClick()
        ui.onNodeWithText("Audio processing").performScrollTo().assertIsDisplayed()
        assertTrue(library.player.isPlaying)
        ui.runOnIdle { library.player.seekToNextMediaItem() }
        awaitPlayback(library) { library.player.isPlaying && "start:2" in server.events }
        ui.mainClock.advanceTimeBy(400)
        ui.onNodeWithText("Current playback").assertDoesNotExist()
        ui.onNodeWithText("Audio processing").assertDoesNotExist()
        ui.onNodeWithText("Library file").assertExists()
        ui.onNode(hasText("Close") and isFocused()).performTouchInput { click() }
        ui.onNodeWithText("Library file").assertDoesNotExist()
        assertEquals("2", library.current?.id)
        assertTrue(library.player.isPlaying)
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneAlphabetRailScrubsToTheNextPageWithoutOpeningAnAlbum() {
        val path = "/dn/api/v3/library/albums"
        val rows = (1..40).map { """{"id":"id$it","title":"Alpha $it","artist_name":"Band"}""" }
        server.artistCapture = mapOf(path to """{"items":$rows,"next":"more"}""")
        launchLibrary(false)
        ui.onNode(hasText("Library") and isSelectable()).performClick()
        ui.onNodeWithText("Albums").performClick()
        ui.waitUntilExactlyOneExists(hasText("Alpha 1"), 5000)
        server.artistCapture = mapOf(path to """{"items":[{"id":"new","title":"Zulu","artist_name":"Band"}]}""")
        val rail = ui.onNodeWithContentDescription("Jump to letter")
        rail.performTouchInput { swipe(topCenter, bottomCenter, 500L) }
        ui.waitUntilExactlyOneExists(hasText("Zulu"), 5000)
        ui.onNodeWithText("Zulu").assertIsDisplayed()
        rail.performTouchInput { click(center.copy(y = height * 1.5f / 27f)) }
        ui.waitUntilExactlyOneExists(hasText("Alpha 1"), 5000)
        ui.onNodeWithText("Alpha 1").assertIsDisplayed()
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneSongFadeModesKeepTheQueuePaused() {
        val player = pausedAutoplay()
        expandPlayer()
        ui.onNodeWithContentDescription("More actions").performTouchInput { click() }
        fun tap(label: String) = ui.onNodeWithText(label).performScrollTo().performClick()
        ui.onNodeWithText("Audio").performClick()
        tap("Use playback settings")
        ui.onNodeWithText("No fades").performClick()
        ui.onNodeWithText("Fade in").assertDoesNotExist()
        tap("No fades")
        ui.onNodeWithText("Choose fade times").performClick()
        ui.onNodeWithText("Fade in").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Fade out").performScrollTo().assertIsDisplayed()
        assertTrue(player.preferences.fades.value.songs.getValue("1").custom)
        tap("Choose fade times")
        ui.onNodeWithText("Use playback settings").performClick()
        ui.onNodeWithText("Fade out").assertDoesNotExist()
        ui.runOnIdle {
            assertTrue(player.preferences.fades.value.songs.isEmpty())
            assertFalse(player.player.playWhenReady)
            assertEquals("1", player.current?.id)
        }
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneSpeedChangesInMoreKeepPlayingAndRespectPausedQueue() {
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        lateinit var library: LibraryPlayer
        launchLibrary(television = false, rememberQueue = true) { owner ->
            library = owner
            serveAudio(owner, wave(), requests)
        }
        fun tap(text: String) = ui.onNodeWithText(text).performScrollTo().performTouchInput { click() }
        ui.onNodeWithText("Discover").performTouchInput { click() }
        tap("Morning")
        tap("Play")
        awaitPlayback(library) { library.player.isPlaying && "start:1" in server.events }
        val token = library.occurrence.value
        expandPlayer()
        ui.onNodeWithContentDescription("More actions").performTouchInput { click() }
        ui.onNodeWithText("Audio").performTouchInput { click() }
        tap("Playback speed · 1×")
        tap("1.5×")
        awaitPlayback(library) { library.player.isPlaying && library.lyricSpeed == 1.5 }
        ui.runOnIdle { library.player.pause() }
        tap("Playback speed · 1.5×")
        ui.onNodeWithText("Cancel").performTouchInput { click() }
        ui.runOnIdle {
            assertFalse(library.player.playWhenReady)
            assertEquals(0.0, library.lyricSpeed, 0.0)
            assertEquals(1.5f, library.preferences.speed.value, 0f)
            assertEquals(token, library.occurrence.value)
            // A media controller can temporarily use an intermediate rate.
            library.player.setPlaybackSpeed(1.1f)
        }
        tap("Playback speed · 1.1×")
        tap("1× · Normal")
        ui.runOnIdle {
            assertFalse(library.player.playWhenReady)
            assertEquals(1f, library.player.playbackParameters.speed, 0f)
            assertEquals(token, library.occurrence.value)
            library.setSpeed(.75f)
            library.checkpoint()
            generation++
        }
        ui.waitForIdle()
        awaitPlayback(library) { library.current != null }
        assertEquals(.75f, library.player.playbackParameters.speed, 0f)
        assertFalse(library.player.playWhenReady)
        assertEquals(1, server.events.count { it.startsWith("start:") })
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneSignalPathSeparatesOfflineCacheFromOriginalFormat() = offlineSignalPath(false)

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun remoteSignalPathSeparatesAutomaticDownloadFromOriginalFormat() = offlineSignalPath(true)

    private fun offlineSignalPath(tv: Boolean) {
        capturePhone = captureDirectory != null
        val session = runBlocking { server.client(if (tv) "otohari-tv" else "otohari").link(if (tv) "TV" else "Phone") {} }
        val track = runBlocking { session.discover() }.single().tracks.single().copy(format = if (tv) "wav" else "flac")
        // The server file is high resolution. The cached playback copy is 44.1 kHz.
        val metadata = org.json.JSONArray(Pins.encode(listOf(track.pin())))
        metadata.getJSONObject(0).put("sample_rate", 96000).put("bit_depth", 24).put("bit_rate", 2200)
        val folder = File(ui.activity.noBackupFilesDir, "music-" + session.offlineScope + "/song-" + track.id)
        check(folder.mkdirs())
        val audio = wave()
        File(folder, "audio").writeBytes(audio)
        File(folder, if (tv) "automatic" else "cached").createNewFile()
        File(folder, "track.json").writeText(JSONObject().put("bytes", audio.size)
            .put("song", metadata.toString()).toString())
        lateinit var library: LibraryPlayer
        launchLibrary(television = tv, rememberQueue = true, withDownloads = true, account = session) {
            library = it
            it.setOfflineOnly(true)
        }
        awaitPlayback(library) { library.downloads!!.status.value.ready }
        // A sparse playlist entry can lack the original file format.
        ui.runOnIdle { library.play(listOf(track.copy(format = null)), 0) }
        awaitPlayback(library) { library.player.isPlaying && library.streamInfo != null }
        if (tv) {
            ui.onNodeWithText("Now Playing").performClick()
            ui.mainClock.advanceTimeBy(400)
            moveTo("Artwork", Key.DirectionUp)
            press(Key.DirectionCenter)
            press(Key.DirectionDown)
            press(Key.DirectionUp)
            moveTo("Signal path", Key.DirectionRight)
            ui.onNodeWithText("Signal path").assertIsFocused()
            press(Key.DirectionCenter)
        } else {
            expandPlayer()
            ui.onNodeWithContentDescription("More actions").performClick()
            ui.onNodeWithText("Audio").performClick()
            ui.onNodeWithText("Signal path").performScrollTo().performClick()
        }
        val origin = if (tv) "Automatic download" else "Playback cache"
        ui.onNodeWithText(origin).assertIsDisplayed()
        ui.onNodeWithText("Lossless").assertIsDisplayed()
        ui.onNodeWithText("On this device").assertIsDisplayed()
        ui.onNodeWithText("Hi-Res Lossless").assertDoesNotExist()
        ui.onNodeWithText("Direct lossless").assertDoesNotExist()
        ui.onNodeWithText((if (tv) "WAV" else "FLAC") + " · 24-bit · 96000 Hz · 2200 kbps · Local metadata").assertIsDisplayed()
        ui.onNodeWithText("44100 Hz", substring = true).assertIsDisplayed()
        ui.onNodeWithText("Requested quality", substring = true).assertDoesNotExist()
        capture(if (tv) "signal-download-tv" else "signal-cache-phone")
        if (tv) {
            ui.onNodeWithText("Close").assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
            ui.onNodeWithText("Signal path").assertIsFocused()
        } else {
            ui.onNode(hasContentDescription("Close") and hasAnyAncestor(hasAnyDescendant(hasText("Audio processing")))).performClick()
            ui.onNodeWithText("Audio").assertIsDisplayed()
            ui.onNodeWithText("Signal path").assertIsDisplayed()
        }
        ui.onNodeWithText("Audio processing").assertDoesNotExist()
        assertTrue(library.player.isPlaying)
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneSignalPathExplainsSmartFadeAlbumTiming() = albumSignalPath(false)

    @Test @Config(qualifiers = "ja-rJP-w390dp-h840dp-port-mdpi")
    fun phoneSignalPathExplainsSmartFadeAlbumTimingInJapanese() = albumSignalPath(true)

    private fun albumSignalPath(japanese: Boolean) {
        lateinit var library: LibraryPlayer
        launchLibrary(television = false) { owner ->
            library = owner
            serveAudio(owner, wave(), java.util.concurrent.CopyOnWriteArrayList())
        }
        val first = app.otohari.core.Track("1", "Opening", "Band", "Live", "album", 12.0, trackNumber = 1)
        val second = first.copy(id = "2", title = "Encore", trackNumber = 2)
        ui.runOnIdle {
            library.setSmartFade(2000)
            library.play(listOf(first, second), 0)
        }
        awaitPlayback(library) { library.player.isPlaying && library.streamInfo != null }
        expandPlayer(if (japanese) "プレーヤーを拡大" else "Expand player")
        ui.onNodeWithContentDescription(if (japanese) "その他の操作" else "More actions").performClick()
        ui.onNodeWithText(if (japanese) "オーディオ" else "Audio").performClick()
        ui.onNodeWithText(if (japanese) "信号経路" else "Signal path").performScrollTo().performClick()
        ui.onNodeWithText(if (japanese) "アルバムの曲間を維持" else "Preserving album timing").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText(if (japanese) "スマートフェード" else "Smart fades").performScrollTo().performClick()
        ui.onNodeWithText(if (japanese) "スマートフェード計画" else "Smart Fade plan").assertIsDisplayed()
        ui.onNodeWithText(if (japanese) "切り替えモード" else "Transition mode").assertIsDisplayed()
        ui.onNodeWithText("Encore").assertIsDisplayed()
        ui.onAllNodesWithText(if (japanese) "閉じる" else "Close").onLast().performClick()
        ui.onNodeWithText(if (japanese) "スマートフェード計画" else "Smart Fade plan").assertDoesNotExist()
        ui.runOnIdle { library.setSmartFade(0) }
        ui.onNodeWithText(if (japanese) "アルバムの曲間を維持" else "Preserving album timing").assertDoesNotExist()
        ui.onNodeWithText(if (japanese) "音声処理" else "Audio processing").assertExists()
        if (!japanese) {
            ui.onNodeWithText("Track fades").assertDoesNotExist()
            ui.onNodeWithText("Audio processing").performScrollTo().performClick()
            ui.onNodeWithText("Bit-transparent bypass").assertIsDisplayed()
            ui.onAllNodesWithText("Close").onLast().performClick()
            ui.onNodeWithText("Bit-transparent bypass").assertDoesNotExist()
        }
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneQualityBadgeShowsDecoderAndClosesOnNextSong() {
        server.twoTracks = true
        lateinit var library: LibraryPlayer
        launchLibrary(television = false, rememberQueue = true) { owner ->
            library = owner
            serveAudio(owner, wave(), java.util.concurrent.CopyOnWriteArrayList())
        }
        ui.onNodeWithText("Discover").performTouchInput { click() }
        ui.onNodeWithText("Morning").performScrollTo().performTouchInput { click() }
        ui.onNodeWithText("Play").performScrollTo().performTouchInput { click() }
        awaitPlayback(library) { library.player.isPlaying && "start:1" in server.events }
        ui.runOnIdle {
            val starter = app.otohari.core.PlayerGrid.starter(false)
            val rating = requireNotNull(starter.item(app.otohari.core.PlayerField.Rating))
            val free = requireNotNull(starter.removing(rating.field))
            val grid = requireNotNull(free.putting(rating.copy(field = app.otohari.core.PlayerField.Quality)))
            library.preferences.saveGrid(app.otohari.core.LayoutTarget.PhonePortrait, grid)
            library.setSpeed(1.25f)
            library.setMusicPreset("Rock")
            library.setReplayGain(app.otohari.core.ReplayGain.Track)
        }
        expandPlayer()
        ui.onNodeWithText("44100 Hz", substring = true).performTouchInput { click() }
        ui.onNodeWithText("Signal path").assertIsDisplayed()
        ui.onNodeWithText("Original stream").assertIsDisplayed()
        ui.onNodeWithText("Stream profile · ", substring = true).assertIsDisplayed()
        ui.onNodeWithText("Requested quality · Original").assertIsDisplayed()
        ui.onNodeWithText("DN response · Original file").assertIsDisplayed()
        ui.onNodeWithText("Playback speed · 1.25×").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Equalizer · On").assertIsDisplayed()
        ui.onNodeWithText("ReplayGain setting · Track").performScrollTo().assertIsDisplayed()
        ui.runOnIdle { library.player.seekToNextMediaItem() }
        awaitPlayback(library) { library.player.isPlaying && "start:2" in server.events }
        ui.onNode(isDialog()).assertDoesNotExist()
    }

    private fun moveTo(label: String, key: Key) {
        repeat(6) {
            if (ui.onAllNodes(hasText(label) and isFocused()).fetchSemanticsNodes().isNotEmpty()) return
            press(key)
        }
        error("Could not reach $label. Focused on " + ui.onNode(isFocused()).printToString())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneEmbeddedQueueScrollsWithoutLeavingPlayer() = embeddedQueue(false)

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun remoteEmbeddedQueueSelectsPreviousAndRepeatedEntries() = embeddedQueue(true)

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneCaptionFieldsKeepCaretAndExplainSpaceLimit() = captionFields(false)

    @Test @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    fun remoteCaptionFieldsWorkWithoutTouch() = captionFields(true)

    private fun captionFields(tv: Boolean) {
        var tile by mutableStateOf(app.otohari.core.PlayerTile(
            app.otohari.core.PlayerField.Text, 1, 0, 28, 5, template = "Track "))
        ui.setContent {
            CompositionLocalProvider(LocalTelevision provides tv) {
                MaterialTheme {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        CaptionEditor(tile) { tile = it }
                    }
                }
            }
        }
        val text = ui.onNode(hasSetTextAction())
        val insert = ui.onNodeWithText("Insert field")
        if (tv) {
            insert.requestFocus().performKeyInput { pressKey(Key.DirectionCenter) }
            ui.onNodeWithText("Track title").assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
            ui.onNodeWithText("Artist").assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
            ui.runOnIdle { assertEquals("Track {artist}", tile.template) }
            return
        }
        text.performTextReplacement("a".repeat(512))
        insert.performClick()
        ui.onNodeWithText("Track title").performClick()
        ui.onNodeWithText("This field would exceed 512 characters.").assertExists()
        ui.runOnIdle { assertEquals("a".repeat(512), tile.template) }
        text.performTextInputSelection(androidx.compose.ui.text.TextRange(2, 12))
        insert.performClick()
        ui.onNodeWithText("Track title").performClick()
        ui.onNodeWithText("This field would exceed 512 characters.").assertDoesNotExist()
        text.performTextInput("!")
        ui.runOnIdle { assertEquals("aa{title}!" + "a".repeat(500), tile.template) }
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneLayoutEditsSecondCaptionWithoutChangingFirst() {
        val session = runBlocking { server.client("otohari").link("Phone") {} }
        val player = LibraryPlayer(ui.activity, session, rememberQueue = true)
        val target = app.otohari.core.LayoutTarget.PhonePortrait
        val owner = "test.layout.captions"
        player.connectQueue(owner)
        val grid = requireNotNull(app.otohari.core.PlayerGrid.decode("""{"format":"droppedneedle-player-layout","version":3,"sections":[
            {"id":"player-artwork","title":"","preview":true,"grid":{"x":0,"y":0,"w":30,"h":18}},
            {"id":"player-text","title":"","preview":true,"grid":{"x":1,"y":19,"w":28,"h":3},"template":"{artist} · {album}"},
            {"id":"player-transport","title":"","preview":true,"grid":{"x":1,"y":28,"w":28,"h":5}}
        ]}"""))
        player.preferences.saveGrid(target, grid)
        ui.setContent {
            DisposableEffect(player) { onDispose { player.release() } }
            ListeningTheme(player, ArtworkSurface(), true, false) {
                GridEditor(player.preferences, target, false) {}
            }
        }
        fun tap(label: String) = ui.onNodeWithText(label).performClick()
        fun enter(value: String) {
            ui.onNode(hasSetTextAction()).performScrollTo().performTextReplacement(value)
            tap("Apply item")
        }
        tap("Add item")
        tap("Category")
        ui.onNodeWithText("Track information").performScrollTo().performClick()
        ui.onNodeWithText("Custom text").performScrollTo().performClick()
        enter("{elapsed} / {duration}")
        ui.onNodeWithText("1:24 / 3:42").assertIsDisplayed()
        tap("Selected item")
        ui.onAllNodesWithText("Custom text").onLast().performScrollTo().performClick()
        tap("Selected item")
        ui.onAllNodesWithText("Custom text 2").onLast().performScrollTo().performClick()
        tap("Edit item")
        ui.onNodeWithText("Maximum lines").performScrollTo().performClick()
        ui.onAllNodesWithText("Unlimited").onLast().performScrollTo().performClick()
        val text = ui.onNode(hasSetTextAction())
        text.performScrollTo().performTextReplacement("Left value")
        text.performTextInputSelection(androidx.compose.ui.text.TextRange(5, 10))
        ui.onNodeWithText("Insert field").performScrollTo().performClick()
        ui.onNodeWithText("Remaining time").performScrollTo().performClick()
        text.assertIsFocused().assertTextContains("Left {remaining}")
        text.performTextInput("!")
        text.assertTextContains("Left {remaining}!")
        text.performTextClearance()
        text.performTextInput("Left {remaining}")
        ui.onAllNodesWithText("Left 2:18").assertCountEquals(2).onLast().performScrollTo().assertIsDisplayed()
        capture("caption-editor")
        tap("Apply item")
        ui.onNodeWithText("Left 2:18").assertIsDisplayed()
        ui.onNodeWithText("Artist Name · Album Title").assertIsDisplayed()
        capture("multiple-captions")
        tap("Apply layout")
        ui.runOnIdle {
            val saved = requireNotNull(player.preferences.grids.value[target])
            assertEquals("{artist} · {album}", saved.item("player-text")?.template)
            assertEquals("Left {remaining}", saved.item("player-text-2")?.template)
            assertEquals(0, saved.item("player-text-2")?.maxLines)
        }
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneDeckPortraitPresets() = verifyDeckPreviews(app.otohari.core.LayoutTarget.PhonePortrait)

    @Test @Config(qualifiers = "w840dp-h390dp-land-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneDeckLandscapePresets() = verifyDeckPreviews(app.otohari.core.LayoutTarget.PhoneLandscape)

    private fun verifyDeckPreviews(target: app.otohari.core.LayoutTarget) {
        val session = runBlocking { server.client("otohari").link("Phone") {} }
        val player = LibraryPlayer(ui.activity, session, rememberQueue = true)
        var selected by mutableStateOf(app.otohari.core.MediaPreset.Disc)
        ui.setContent {
            DisposableEffect(player) { onDispose { player.release() } }
            ListeningTheme(player, ArtworkSurface(), true, false) {
                val grid = remember(selected) { app.otohari.core.PlayerGrid.deck(target.wide, selected) }
                LayoutSample(grid, target, Modifier.fillMaxSize(), phone = true)
            }
        }
        for (preset in app.otohari.core.MediaPreset.entries) {
            ui.runOnIdle { selected = preset }
            ui.waitForIdle()
            capture("deck-" + target.id + "-" + preset.name)
            ui.runOnIdle {
                val view = ui.activity.findViewById<android.view.View>(android.R.id.content)
                val image = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
                view.draw(android.graphics.Canvas(image))
                val colors = mutableSetOf<Int>()
                for (y in 0 until view.height step 6) for (x in 0 until view.width step 6) colors.add(image.getPixel(x, y))
                image.recycle()
                assertTrue("Missing deck preview: " + preset.title, colors.size > 64)
            }
        }
    }

    @Test @Config(qualifiers = "w320dp-h568dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneSkinCompactInspectorKeepsControlsReachable() {
        val session = runBlocking { server.client("otohari").link("Phone") {} }
        val player = LibraryPlayer(ui.activity, session, rememberQueue = true)
        val target = app.otohari.core.LayoutTarget.PhonePortrait
        val grid = app.otohari.core.SkinPreset.Sleeve.create(false)
        ui.setContent {
            DisposableEffect(player) { onDispose { player.release() } }
            ListeningTheme(player, ArtworkSurface(), true, false) {
                SkinDesigner(grid, target, television = false, keepLayout = true,
                    previewing = false, preview = {}, cancel = {}, use = {})
            }
        }
        ui.onNodeWithText(target.title).assertIsDisplayed()
        ui.onNodeWithText("Keep my layout").assertIsSelected()
        ui.onNodeWithText("Full design").performClick()
        val tape = ui.onNodeWithText("Tape deck").performScrollTo()
        val top = tape.fetchSemanticsNode().boundsInRoot.top
        tape.performClick()
        assertEquals(top, ui.onNode(hasText("Tape deck") and hasClickAction()).assertIsSelected().fetchSemanticsNode().boundsInRoot.top, .5f)
        capture("skin-compact")
        ui.onNodeWithText("Layers").performClick()
        ui.onNodeWithContentDescription("Lock Background").performScrollTo().performClick()
        ui.onNodeWithContentDescription("Unlock Background").assertIsOn()
        capture("skin-compact-layers")
        ui.onNodeWithText("Undo").assertIsDisplayed().performClick()
        ui.onNodeWithContentDescription("Lock Background").assertIsOff()
        ui.onNodeWithText("Redo").assertIsDisplayed().performClick()
        ui.onNodeWithContentDescription("Unlock Background").assertIsOn()
        ui.onNodeWithText("Style").performClick()
        ui.onNodeWithText("Gold").performScrollTo().performClick()
        capture("skin-compact-style")
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneSkinDraftCanSwitchAndCancelBeforeSaving() {
        val session = runBlocking { server.client("otohari").link("Phone") {} }
        val player = LibraryPlayer(ui.activity, session, rememberQueue = true)
        player.connectQueue("test.skin")
        val target = app.otohari.core.LayoutTarget.PhonePortrait
        val prefs = player.preferences
        val before = prefs.grids.value
        ui.setContent {
            DisposableEffect(player) { onDispose { player.release() } }
            ListeningTheme(player, ArtworkSurface(), true, false) {
                GridEditor(prefs, target, false) {}
            }
        }
        fun tap(text: String) = ui.onNodeWithText(text).performClick()
        tap("Skin")
        tap("Studio 33")
        capture("skin-gallery")
        tap("Style")
        tap("Play / pause")
        ui.onNodeWithText("Gold").performScrollTo().performClick()
        capture("skin-style")
        tap("Designs")
        tap("My layout")
        tap("Studio 33")
        tap("Style")
        tap("Play / pause")
        ui.onNodeWithText("Gold").assertIsSelected()
        tap("Undo")
        ui.onNodeWithText("Gold").assertIsNotSelected()
        tap("Redo")
        ui.onNodeWithText("Gold").assertIsSelected()
        tap("Layers")
        ui.onNodeWithContentDescription("Lock Track card").performScrollTo().performClick()
        capture("skin-layers")
        tap("Cancel")
        ui.runOnIdle { assertEquals(before, prefs.grids.value) }
        tap("Skin")
        tap("Tape deck")
        capture("skin-tape-editor")
        ui.onNodeWithContentDescription("Preview").performClick()
        ui.onNodeWithContentDescription("Back to designer").assertIsDisplayed()
        capture("skin-tape-full")
        ui.onNodeWithContentDescription("Back to designer").performClick()
        ui.onNode(hasText("Tape deck") and hasClickAction()).assertIsSelected()
        ui.runOnIdle { assertEquals(before, prefs.grids.value) }
        tap("Use skin")
        ui.runOnIdle { assertEquals(before, prefs.grids.value) }
        tap("Apply layout")
        ui.runOnIdle {
            val saved = requireNotNull(prefs.grids.value[target])
            assertEquals(app.otohari.core.SkinPreset.Tape.create(false), saved)
        }
    }

    @Test @Config(qualifiers = "w840dp-h390dp-land-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneSkinKeepsSavedLayoutAndLockedKeysByDefault() {
        val session = runBlocking { server.client("otohari").link("Phone") {} }
        val player = LibraryPlayer(ui.activity, session, rememberQueue = true)
        player.connectQueue("test.skin.saved")
        val target = app.otohari.core.LayoutTarget.PhoneLandscape
        val prefs = player.preferences
        val design = app.otohari.core.SkinPreset.Tape.design.copy(locks = setOf("controls"))
        val before = app.otohari.core.SkinPreset.Tape.create(true).withSkin(design)
        ui.runOnIdle { prefs.saveGrid(target, before) }
        ui.setContent {
            DisposableEffect(player) { onDispose { player.release() } }
            ListeningTheme(player, ArtworkSurface(), true, false) {
                GridEditor(prefs, target, false) {}
            }
        }
        fun tap(text: String) = ui.onNodeWithText(text).performClick()
        tap("Skin")
        ui.onNodeWithText("Studio 33").performScrollTo().performClick()
        ui.onNodeWithText("Keep my layout").assertIsSelected()
        capture("skin-keep-wide")
        tap("Use skin")
        ui.runOnIdle { assertEquals(before, prefs.grids.value[target]) }
        tap("Apply layout")
        ui.runOnIdle {
            val saved = requireNotNull(prefs.grids.value[target])
            assertEquals(before.withSkin(design.copy(surface = "walnut")), saved)
        }
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneSkinDuringPlayback() {
        capturePhone = true
        server.sampleCovers["record01"] = sampleCover(0)
        lateinit var library: LibraryPlayer
        launchLibrary(false) {
            library = it
            serveAudio(it, wave(seconds = 120), java.util.concurrent.CopyOnWriteArrayList())
        }
        awaitPlayback(library) { library.preferences.hasListener }
        val song = app.otohari.core.Track("1", "Midnight Lines", "Mira", "Night Signals", "record01", 120.0)
        ui.runOnIdle {
            // Keep the rotating label still until the transport has settled. A permanent
            // frame callback otherwise prevents Compose from ever reporting idle.
            library.preferences.setRecordSpeed(app.otohari.core.RecordSpeed.restore("off"))
            library.preferences.saveGrid(app.otohari.core.LayoutTarget.PhonePortrait, app.otohari.core.SkinPreset.Studio.create(false))
            library.play(listOf(song, song.copy(id = "2", title = "Daylight"), song.copy(id = "3", title = "After Hours")), 0)
        }
        awaitPlayback(library) { library.player.isPlaying && library.seekable }
        expandPlayer()
        ui.waitUntilAtLeastOneExists(hasContentDescription("Track position"), 5000)
        ui.onNodeWithContentDescription("Pause").assertIsDisplayed().performClick()
        awaitPlayback(library) { !library.player.isPlaying }
        ui.onNodeWithContentDescription("Play").assertIsDisplayed().assertHasClickAction()
        capture("studio-playing")
        ui.runOnIdle { library.preferences.setRecordSpeed(app.otohari.core.RecordSpeed.normal) }
        ui.mainClock.autoAdvance = false
        try {
            ui.onNodeWithContentDescription("Play").performClick()
            awaitPlayback(library) { library.player.isPlaying }
            ui.mainClock.advanceTimeBy(480)
            ui.onNodeWithContentDescription("Pause").assertIsDisplayed().performClick()
            awaitPlayback(library) { !library.player.isPlaying }
            ui.mainClock.advanceTimeBy(64)
        } finally {
            ui.mainClock.autoAdvance = true
        }
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneSkinMaterialSamples() {
        val session = runBlocking { server.client("otohari").link("Phone") {} }
        val player = LibraryPlayer(ui.activity, session, rememberQueue = true)
        val starter = app.otohari.core.SkinPreset.Studio.create(false)
        var grid by mutableStateOf(starter)
        ui.setContent {
            DisposableEffect(player) { onDispose { player.release() } }
            ListeningTheme(player, ArtworkSurface(), true, false) {
                LayoutSample(grid, app.otohari.core.LayoutTarget.PhonePortrait, Modifier.fillMaxSize(), phone = true)
            }
        }
        for (preset in app.otohari.core.SkinPreset.entries) {
            ui.runOnIdle { grid = preset.create(false) }
            ui.waitForIdle()
            capture("skin-" + preset.name)
        }
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneLayoutEditsRenderFullDeckAndCustomControlsInLibrary() {
        val grid = requireNotNull(app.otohari.core.PlayerGrid.decode("""{"format":"droppedneedle-player-layout","version":3,"sections":[
            {"id":"player-artwork","title":"","preview":true,"grid":{"x":0,"y":0,"w":30,"h":18},"artworkStyle":"turntable","artworkFinish":"cobalt","deckDesign":"listening-room","armDesign":"listening-room"},
            {"id":"player-title","title":"","preview":true,"grid":{"x":1,"y":19,"w":23,"h":3},"infoStyle":"sleeve"},
            {"id":"player-artist","title":"","preview":true,"grid":{"x":1,"y":22,"w":23,"h":2}},
            {"id":"player-album","title":"","preview":true,"grid":{"x":25,"y":19,"w":4,"h":19},"textOrientation":"vertical","reserveLines":true,"infoStyle":"label","maxLines":2,"align":"center"},
            {"id":"player-timeline","title":"","preview":true,"grid":{"x":1,"y":25,"w":23,"h":3},"controlColorMode":"custom","controlFaceColor":"#188888","controlIndicatorColor":"#ffb550"},
            {"id":"player-transport","title":"","preview":true,"grid":{"x":1,"y":29,"w":23,"h":4},"buttonStyle":"push","buttonFinish":"graphite","buttonHaptics":"firm"},
            {"id":"player-volume","title":"","preview":true,"grid":{"x":1,"y":33,"w":23,"h":7},"rotary":true,"knobSize":126,"knobStyle":"listening-room","controlColorMode":"custom","controlFaceColor":"#125e61","controlIndicatorColor":"#ffb550"}
        ]}"""))
        val session = runBlocking { server.client("otohari").link("Phone") {} }
        val player = LibraryPlayer(ui.activity, session, rememberQueue = true)
        player.connectQueue("test.layout.preview")
        ui.setContent {
            DisposableEffect(player) { onDispose { player.release() } }
            ListeningTheme(player, ArtworkSurface(), true, false) {
                LayoutSample(grid, app.otohari.core.LayoutTarget.PhonePortrait, Modifier.fillMaxSize(), phone = true)
            }
        }
        capture("player-preview")
        ui.runOnIdle {
            val view = ui.activity.findViewById<android.view.View>(android.R.id.content)
            val image = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
            view.draw(android.graphics.Canvas(image))
            // A canvas smaller than 1000px used to paint only the upper left of the housing.
            val corner = image.getPixel(view.width * 9 / 10, view.height * 41 / 100)
            assertTrue("Cobalt finish reaches the far corner", android.graphics.Color.blue(corner) > android.graphics.Color.red(corner) + 30)
            val pixels = IntArray(view.width * view.height)
            image.getPixels(pixels, 0, view.width, 0, 0, view.width, view.height)
            assertTrue("Slider uses its gold indicator", (pixels.size * 25 / 40 until pixels.size * 28 / 40).any {
                pixels[it] and 0xffffff == 0xffb550
            })
        }
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneLayoutEditsHardwareColorsFeedbackAndVerticalTextTogether() {
        val session = runBlocking { server.client("otohari").link("Phone") {} }
        val owner = "test.layout.hardware"
        val player = LibraryPlayer(ui.activity, session, rememberQueue = true)
        player.connectQueue(owner)
        val target = app.otohari.core.LayoutTarget.PhonePortrait
        var closed = false
        ui.setContent {
            DisposableEffect(player) { onDispose { player.release() } }
            ListeningTheme(player, ArtworkSurface(), true, false) {
                GridEditor(player.preferences, target, false) { closed = true }
            }
        }
        fun tap(name: String) = ui.onNodeWithText(name).performClick()
        fun choose(name: String) = ui.onNodeWithText(name).performScrollTo().performClick()
        fun edit(name: String) {
            tap("Selected item")
            ui.onAllNodesWithText(name).onLast().performScrollTo().performClick()
            tap("Edit item")
        }
        edit("Playback position")
        choose("Colors")
        choose("Custom")
        choose("Slider rail")
        choose("Hex color…")
        ui.onNode(hasSetTextAction()).performScrollTo().performTextReplacement("#12345Z")
        ui.onNodeWithText("Use color").assertIsNotEnabled()
        ui.onNode(hasSetTextAction()).performTextReplacement("#125E61")
        choose("Use color")
        choose("Slider indicator")
        choose("Gold")
        ui.onNodeWithText("Colors").performScrollTo()
        capture("control-colors")
        tap("Apply item")
        edit("Play or pause")
        choose("Haptic feedback")
        choose("Firm")
        tap("Apply item")
        edit("Artwork")
        choose("Style")
        choose("Turntable")
        choose("Tonearm")
        choose("Listening Room")
        ui.onAllNodesWithText("Turntable").onLast().performScrollTo().performClick()
        ui.onAllNodesWithText("Listening Room").onLast().performScrollTo().performClick()
        tap("Apply item")
        capture("custom-deck")
        edit("Track title")
        ui.onNodeWithContentDescription("Vertical text").performScrollTo().performClick()
        choose("Maximum lines")
        ui.onAllNodesWithText("2").onLast().performScrollTo().performClick()
        ui.onNodeWithContentDescription("Reserve all lines").performScrollTo().performClick()
        tap("Apply item")
        tap("Apply layout")
        ui.runOnIdle {
            assertTrue(closed)
            val fresh = LibraryPlayer(ui.activity, session, rememberQueue = true)
            try {
                fresh.connectQueue(owner)
                val saved = requireNotNull(fresh.preferences.grids.value[target])
                fun tile(id: String) = saved.tiles.single { it.field.key == id }
                assertEquals("custom", tile("timeline").appearance.controlColorMode)
                assertEquals("#125e61", tile("timeline").appearance.controlFaceColor)
                assertEquals("#cba85f", tile("timeline").appearance.controlIndicatorColor)
                assertEquals("firm", tile("toggle").appearance.buttonHaptics)
                assertEquals(true, tile("title").appearance.reserveLines)
                assertEquals("vertical", tile("title").appearance.textOrientation)
                assertEquals("listening-room", tile("artwork").artwork.deckDesign)
                assertEquals("listening-room", tile("artwork").artwork.armDesign)
            } finally { fresh.release() }
        }
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneStandardLayoutPreviewUsesFullWidthAndTwoTimeLabels() = standardPreview(false)

    @Test @Config(qualifiers = "w840dp-h390dp-land-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneStandardLayoutPreviewShowsTheEmbeddedQueueInLandscape() = standardPreview(true)

    private fun standardPreview(wide: Boolean) {
        val session = runBlocking { server.client("otohari").link("Phone") {} }
        val player = LibraryPlayer(ui.activity, session, rememberQueue = true)
        val target = if (wide) app.otohari.core.LayoutTarget.PhoneLandscape else app.otohari.core.LayoutTarget.PhonePortrait
        player.connectQueue("test.layout.untouched")
        ui.setContent {
            DisposableEffect(player) { onDispose { player.release() } }
            ListeningTheme(player, ArtworkSurface(), true, false) {
                GridEditor(player.preferences, target, false) {}
            }
        }
        val preview = ui.onNode(hasContentDescription("Preview") or hasText("Preview"))
        if (wide) preview.performScrollTo()
        preview.performClick()
        if (wide) {
            ui.onNodeWithText("Play queue").assertIsDisplayed()
            ui.onNodeWithText("Daylight").assertIsDisplayed()
        } else {
            val elapsed = ui.onNodeWithText("1:24").fetchSemanticsNode().boundsInRoot
            val duration = ui.onNodeWithText("3:42").fetchSemanticsNode().boundsInRoot
            assertTrue(elapsed.left < 35f && duration.right > 355f && elapsed.top == duration.top)
        }
        ui.onNodeWithText("Sleep timer").assertDoesNotExist()
        capture(if (wide) "standard-preview-wide" else "standard-preview")
        ui.onNodeWithContentDescription("Back to editing").performClick()
        ui.runOnIdle { assertNull(player.preferences.grids.value[target]) }
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneStandardLayoutUsesSavedWaveformAndIconControlsDuringPlayback() {
        // Use the real phone insets even without a screenshot directory. The available
        // width determines whether ratings use one picker or five individual buttons.
        capturePhone = true
        server.sampleCovers["record01"] = sampleCover(0)
        lateinit var library: LibraryPlayer
        launchLibrary(false) {
            library = it
            serveAudio(it, wave(seconds = 120), java.util.concurrent.CopyOnWriteArrayList())
        }
        awaitPlayback(library) { library.preferences.hasListener }
        val starter = app.otohari.core.PlayerGrid.starter(false)
        val bar = requireNotNull(starter.item(app.otohari.core.PlayerField.Timeline))
        val grid = requireNotNull(starter.placing(bar.withSeekStyle(app.otohari.core.SeekStyle.Waveform)))
        val song = app.otohari.core.Track("1", "Midnight Lines", "Mira", "Night Signals", "record01", 120.0)
        ui.runOnIdle {
            library.play(listOf(song), 0)
        }
        awaitPlayback(library) { library.player.isPlaying && library.seekable }
        // Supply the result of analysis without requiring a platform codec on the host.
        ui.runOnIdle {
            val reader = ReflectionHelpers.getField<Any>(library, "peaks")
            val cache = ReflectionHelpers.getField<MutableMap<String, List<Float>>>(reader, "cache")
            cache[song.waveformKey(120000)] = List(112) { .15f + (it * 31 % 17) / 22f }
        }
        expandPlayer()
        ui.waitUntilAtLeastOneExists(hasContentDescription("Track position"), 5000)
        fun positions() = listOf("Track position", "Audio output", "More actions", "Pause")
            .associateWith { ui.onNodeWithContentDescription(it).fetchSemanticsNode().boundsInRoot }
        ui.waitUntilAtLeastOneExists(hasContentDescription("Rate 3 stars", substring = true), 5000)
        val original = positions()
        capture("untouched-player")
        check(original.getValue("Track position").width > 320f)
        ui.onNodeWithContentDescription("Rate 3 stars", substring = true).assertHasClickAction()
        val edited = requireNotNull(starter.removing(app.otohari.core.PlayerField.Rating))
        ui.runOnIdle { library.preferences.saveGrid(app.otohari.core.LayoutTarget.PhonePortrait, edited) }
        ui.waitUntilDoesNotExist(hasContentDescription("Rate 3 stars", substring = true), 5000)
        assertEquals(original, positions())
        capture("without-rating")
        ui.runOnIdle { library.preferences.saveGrid(app.otohari.core.LayoutTarget.PhonePortrait, grid) }
        ui.waitUntilAtLeastOneExists(SemanticsMatcher("Song waveform") {
            it.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.StateDescription) { null }
                ?.contains("Song waveform") == true
        }, 5000)
        ui.onNodeWithContentDescription("Track position").assertIsDisplayed()
        ui.onNodeWithContentDescription("Sleep timer").assertDoesNotExist()
        for (name in listOf("Audio output", "More actions", "Pause")) {
            ui.onNodeWithText(name).assertDoesNotExist()
            ui.onNodeWithContentDescription(name).assertHasClickAction().assertIsDisplayed()
        }
        ui.onNodeWithText("♡").assertDoesNotExist()
        ui.onNodeWithText("☆").assertDoesNotExist()
        ui.onNodeWithText("★", substring = true).assertDoesNotExist()
        ui.waitUntilAtLeastOneExists(hasContentDescription("Rate 3 stars", substring = true), 5000)
        ui.onNodeWithContentDescription("Rate 3 stars", substring = true).assertHasClickAction()
        capture("standard-waveform")
        ui.onNodeWithContentDescription("Pause").performClick()
        awaitPlayback(library) { !library.player.isPlaying }
        ui.onNodeWithContentDescription("Play").assertHasClickAction()
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneSmallQueueTileOpensFullQueueAndUpNextStaysCompact() {
        lateinit var library: LibraryPlayer
        launchLibrary(false) {
            library = it
            serveAudio(it, wave(seconds = 120), java.util.concurrent.CopyOnWriteArrayList())
        }
        awaitPlayback(library) { library.preferences.hasListener }
        val starter = app.otohari.core.PlayerGrid.starter(false)
        val art = requireNotNull(starter.item(app.otohari.core.PlayerField.Artwork))
        val free = requireNotNull(starter.removing(art.field))
        val panel = art.copy(field = app.otohari.core.PlayerField.QueuePanel, w = 6, h = 4)
        val preview = art.copy(field = app.otohari.core.PlayerField.UpNext, x = 7, w = 23, sectionTitle = "Coming up")
        val grid = requireNotNull(requireNotNull(free.putting(panel)).putting(preview))
        val songs = (1..8).map { app.otohari.core.Track(if (it % 2 == 0) "2" else "1",
            "Movement $it", "River", "Signals", "record01", 120.0) }
        ui.runOnIdle {
            library.play(songs, 1)
            library.preferences.saveGrid(app.otohari.core.LayoutTarget.PhonePortrait, grid)
        }
        awaitPlayback(library) { library.player.isPlaying && library.player.currentMediaItemIndex == 1 }
        expandPlayer()
        ui.waitUntilAtLeastOneExists(hasContentDescription("Play queue"), 5000)
        ui.onNodeWithText("Coming up").assertIsDisplayed()
        for (n in 3..5) ui.onNodeWithText("Movement $n").assertIsDisplayed()
        ui.onNodeWithText("Movement 1").assertDoesNotExist()
        ui.onNodeWithText("Movement 6").assertDoesNotExist()
        ui.onNodeWithContentDescription("Play queue").performClick()
        ui.waitUntilAtLeastOneExists(hasText("Movement 6"), 5000)
        assertEquals(1, library.player.currentMediaItemIndex)
    }

    private fun embeddedQueue(tv: Boolean) {
        capturePhone = captureDirectory != null
        server.sampleCovers["record01"] = sampleCover(0)
        val target = if (tv) app.otohari.core.LayoutTarget.TV else app.otohari.core.LayoutTarget.PhonePortrait
        val starter = app.otohari.core.PlayerGrid.starter(tv)
        val grid = if (tv) starter else {
            val cover = requireNotNull(starter.item(app.otohari.core.PlayerField.Artwork))
            val free = requireNotNull(starter.removing(cover.field))
            requireNotNull(free.putting(cover.copy(field = app.otohari.core.PlayerField.QueuePanel)))
        }
        lateinit var library: LibraryPlayer
        val streams = (1..36).map { "/dn/api/v3/stream/local/$it" }.toSet()
        if (tv) library = openTelevisionPlayer(streams)
        else launchLibrary(false) {
            library = it
            serveAudio(it, wave(seconds = 180), java.util.concurrent.CopyOnWriteArrayList(), extraStreams = streams)
        }
        awaitPlayback(library) { library.preferences.hasListener }
        val songs = (1..36).map {
            val id = if (it == 14) 12 else it
            val title = when (id) {
                11 -> "Light on the Water"
                12 -> "Northbound"
                13 -> "Overnight"
                15 -> "Third Platform"
                16 -> "Sunrise"
                17 -> "On the Way Home"
                else -> "Signal $id"
            }
            app.otohari.core.Track("$id", title, "The Slow Hours", "Signals", "record01", 180.0)
        }
        ui.runOnIdle {
            library.play(songs, 11)
            library.preferences.saveGrid(target, grid)
        }
        awaitPlayback(library) { library.player.isPlaying && library.player.currentMediaItemIndex == 11 }
        if (!tv) expandPlayer()
        ui.waitUntilAtLeastOneExists(hasText("Play queue") and hasClickAction(), 5000)
        val list = ui.onNode(hasScrollToIndexAction())
        val selected = hasText("Northbound") and isSelected()
        ui.onNode(selected).assertIsDisplayed()
        ui.onNodeWithText("Signal 1").assertDoesNotExist()
        ui.onNodeWithText("14").assertIsDisplayed()
        if (tv) ui.waitUntilDoesNotExist(hasText("♫"), 5000)
        ui.waitUntil(5000) { ui.onAllNodesWithTag("queue-cover", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        capture(if (tv) "queue-panel-tv" else "queue-panel")
        if (tv) {
            // Navigate in from the transport with only the remote.
            repeat(2) { press(Key.DirectionRight) }
            repeat(8) {
                if (ui.onAllNodes(selected and isFocused()).fetchSemanticsNodes().isEmpty()) press(Key.DirectionUp)
            }
            ui.onNode(selected).assertIsFocused()
            press(Key.DirectionDown)
            ui.onNodeWithText("Overnight").assertIsFocused()
            press(Key.DirectionDown)
            ui.onNode(isFocused() and hasText("Northbound")).assertIsNotSelected()
            press(Key.DirectionCenter)
        } else {
            list.performTouchInput { swipeUp() }
            ui.waitForIdle()
            ui.onNode(hasText("Play queue") and hasClickAction()).assertIsDisplayed()
            ui.onNode(selected).assertIsNotDisplayed()
            list.performScrollToIndex(26)
            ui.runOnIdle { library.jump(12) }
            awaitPlayback(library) { library.player.currentMediaItemIndex == 12 }
            ui.onNodeWithText("Signal 27").assertIsDisplayed()
            list.performScrollToIndex(13)
            ui.onNode(hasText("Northbound") and isNotSelected()).performTouchInput { click() }
        }
        awaitPlayback(library) { library.player.currentMediaItemIndex == 13 }
        if (tv) {
            repeat(3) { press(Key.DirectionUp) }
            ui.onNodeWithText("Light on the Water").assertIsFocused()
            press(Key.DirectionCenter)
        } else {
            list.performScrollToIndex(10)
            ui.onNodeWithText("Light on the Water").performClick()
        }
        awaitPlayback(library) { library.player.currentMediaItemIndex == 10 }
        val open = ui.onNode(hasText("Play queue") and hasClickAction())
        if (tv) { open.requestFocus(); press(Key.DirectionCenter) } else open.performClick()
        ui.waitUntilAtLeastOneExists(hasText("Light on the Water"), 5000)
        open.assertDoesNotExist()
        assertEquals(10, library.player.currentMediaItemIndex)
        assertEquals(songs.map { it.id }, library.queue.map { it.id })
    }

    private fun openTelevisionPlayer(extraStreams: Set<String> = emptySet()): LibraryPlayer {
        lateinit var library: LibraryPlayer
        launchLibrary(television = true) { owner ->
            library = owner
            serveAudio(owner, wave(), java.util.concurrent.CopyOnWriteArrayList(), extraStreams = extraStreams)
        }
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        downTo("Morning", 5)
        press(Key.DirectionCenter)
        downTo("Play", 4)
        press(Key.DirectionCenter)
        awaitPlayback(library) { library.player.isPlaying && "start:1" in server.events }
        moveTo("Now Playing", Key.DirectionUp)
        press(Key.DirectionCenter)
        ui.mainClock.advanceTimeBy(400)
        return library
    }

    @Test @Config(qualifiers = "w960dp-h540dp-land-mdpi")
    fun playerDiscoveryRemoteOpensRadioFromNowPlayingAndReturnsPaused() {
        radioPreview()
        val player = openTelevisionPlayer()
        press(Key.DirectionCenter)
        awaitPlayback(player) { !player.player.playWhenReady }
        val song = player.current?.id
        val queue = player.queue
        fun focused(label: String) = ui.onAllNodes(hasText(label) and isFocused()).fetchSemanticsNodes().isNotEmpty()
        press(Key.DirectionDown) // Feedback
        press(Key.DirectionDown) // Player actions
        moveTo("More", if (focused("Lyrics") || focused("Visuals")) Key.DirectionRight else Key.DirectionLeft)
        press(Key.DirectionCenter)
        ui.waitUntilExactlyOneExists(hasText("Track radio"), 5000)
        ui.onNodeWithText("Find similar tracks").assertExists()
        repeat(3) {
            if (!focused("Track radio")) ui.onNode(isDialog()).performKeyInput { pressKey(Key.DirectionDown) }
        }
        ui.onNodeWithText("Track radio").assertIsFocused()
        ui.onNode(isDialog()).performKeyInput { pressKey(Key.DirectionCenter) }
        ui.mainClock.advanceTimeBy(400)
        ui.onNodeWithText("Stay close").assertIsFocused()
        ui.onNodeWithText("Coming up · 4").assertExists()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.mainClock.advanceTimeBy(400)
        ui.onNodeWithText("Back to music").assertIsDisplayed()
        ui.runOnIdle {
            assertEquals(queue, player.queue)
            assertEquals(song, player.current?.id)
            assertFalse(player.player.playWhenReady)
            assertNull(player.stationStatus.value)
            assertEquals(0, server.plans.get())
        }
    }

    @Test @Config(sdk = [32])
    fun remoteAudioOutputKeepsQueueAndFocusWhenSystemPickerIsUnavailable() {
        val library = openTelevisionPlayer()
        press(Key.DirectionCenter)
        awaitPlayback(library) { !library.player.playWhenReady }
        val queue = library.queue
        val song = library.current
        moveTo("Suggestions", Key.DirectionUp)
        moveTo("Sleep timer", Key.DirectionRight)
        press(Key.DirectionRight)
        val output = ui.onNodeWithContentDescription("Audio output")
        output.assertIsFocused().assertIsDisplayed()
        press(Key.DirectionCenter)
        ui.onNodeWithText("Audio output").assertIsDisplayed()
        ui.onNodeWithText("Use system media controls", substring = true).assertIsDisplayed()
        ui.onNode(isDialog()).performKeyInput { pressKey(Key.DirectionDown) }
        ui.onNodeWithText("Close").assertIsFocused()
        ui.onNode(isDialog()).performKeyInput { pressKey(Key.DirectionCenter) }
        ui.onNode(isDialog()).assertDoesNotExist()
        output.assertIsFocused()
        ui.runOnIdle {
            assertEquals(queue, library.queue)
            assertEquals(song, library.current)
            assertFalse(library.player.playWhenReady)
        }
    }

    @Test @Config(qualifiers = "w320dp-h720dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneAudioOutputShowsDiscoveryConnectionAndFailures() {
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        val library = ui.runOnIdle { LibraryPlayer(ui.activity, account, rememberQueue = true, background = false) }
        val kitchen = app.otohari.playback.SpeakerChoice("cast", "Kitchen display", "Google Cast")
        val lounge = app.otohari.playback.SpeakerChoice("sonos", "Lounge", "Sonos")
        val flow = kotlinx.coroutines.flow.MutableStateFlow(app.otohari.playback.SpeakerState(choices = listOf(kitchen, lounge)))
        var chosen: String? = null
        var scans = 0
        var closed = false
        val route = object : app.otohari.playback.SpeakerRoute {
            override val player = library.player
            override val state = flow
            override val connected get() = state.value.destination != null
            override val sonos get() = false
            override val duration = 0L
            override var onAdvance: ((Boolean) -> Unit)? = null
            override fun scan(activity: android.app.Activity) { scans++; flow.value = flow.value.copy(message = null) }
            override fun select(activity: android.app.Activity, key: String) {
                chosen = key
                flow.value = flow.value.copy(connecting = true, connectingName = "Kitchen display")
            }
            override fun confirm() {}
            override fun hidden(choice: app.otohari.playback.SpeakerChoice, hide: Boolean) {
                flow.value = flow.value.copy(hidden = if (hide) listOf(choice) else emptyList())
            }
            override suspend fun roomControls(): app.otohari.playback.SpeakerRooms = error("Unexpected rooms")
            override fun dismiss() {}
            override fun disconnect() { flow.value = flow.value.copy(destination = null) }
            override fun pauseAtEnd(enabled: Boolean) {}
            override fun close() {}
        }
        try {
            ui.setContent {
                val state by flow.collectAsState()
                ListeningTheme(library, ArtworkSurface(), true) {
                    SpeakerPhoneSheet(library, route, state, ui.activity, false, "This device", null,
                        false, { false }) { closed = true }
                }
            }
            ui.waitUntilAtLeastOneExists(hasText("Kitchen display"), 5000)
            ui.onNodeWithText("Current output").assertIsDisplayed()
            ui.onNodeWithText("This device").assertIsDisplayed()
            ui.onNodeWithText("Available devices").assertIsDisplayed()
            capture("cast-devices")
            ui.onNodeWithText("Kitchen display").performClick()
            assertEquals("cast", chosen)
            ui.onNodeWithText("Connecting to Kitchen display…").assertIsDisplayed()
            ui.runOnIdle { flow.value = flow.value.copy(connecting = false, connectingName = null,
                message = "Couldn’t connect. Try again.") }
            ui.onNodeWithText("Couldn’t connect. Try again.").assertIsDisplayed()
            capture("cast-error")
            ui.onNodeWithText("Find speakers").performClick()
            assertEquals(1, scans)
            ui.onNodeWithText("Couldn’t connect. Try again.").assertDoesNotExist()
            ui.runOnIdle { flow.value = flow.value.copy(destination = "Kitchen display", volume = 0) }
            ui.onNodeWithText("Kitchen display").assertIsDisplayed()
            ui.onNodeWithText("Choose a song to play.").assertIsDisplayed()
            ui.onNodeWithText("Volume is 0%").assertIsDisplayed()
            ui.onNodeWithText("0%").assertIsDisplayed()
            ui.onNodeWithContentDescription("Speaker volume").assert(
                SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.StateDescription, "0%"))
            ui.onNodeWithText("Mute").assertIsDisplayed()
            ui.runOnIdle { flow.value = flow.value.copy(volume = 42) }
            ui.onNodeWithText("42%").assertIsDisplayed()
            ui.onNodeWithText("Volume is 0%").assertDoesNotExist()
            capture("cast-connected")
            ui.runOnIdle { flow.value = flow.value.copy(muted = true, message = "Speaker disconnected.") }
            ui.onNodeWithText("Muted").assertIsDisplayed()
            ui.onNodeWithText("Unmute").assertIsDisplayed()
            ui.onNodeWithText("Speaker disconnected.").assertIsDisplayed()
            ui.onNodeWithText("Stop casting").performClick()
            ui.onNodeWithText("Available devices").assertIsDisplayed()
            ui.onNodeWithText("Close").performClick()
            assertTrue(closed)
        } finally { library.release() }
    }

    private fun openArtworkControls(): LibraryPlayer {
        val library = openTelevisionPlayer()
        moveTo("Suggestions", Key.DirectionUp)
        moveTo("Artwork", Key.DirectionRight)
        press(Key.DirectionCenter)
        press(Key.DirectionDown)
        ui.mainClock.advanceTimeBy(400)
        ui.onNodeWithText("Back to artwork").assertIsFocused()
        return library
    }

    @Test fun remoteArtworkPlaylistKeepsOriginalSongAcrossNextAndConflictingWebEdit() {
        server.twoTracks = true
        val library = openArtworkControls()
        server.allowAppends = true
        ui.runOnIdle { library.player.pause() }
        press(Key.DirectionUp)
        moveTo("Add to playlist", Key.DirectionLeft)
        press(Key.DirectionCenter)
        ui.waitUntilExactlyOneExists(hasText("New playlist"), 5000)
        ui.onNodeWithText("Auto mix").assertDoesNotExist()
        ui.runOnIdle { library.next() }
        awaitPlayback(library) { library.current?.id == "2" }
        ui.runOnIdle { library.player.pause(); library.seekPosition(2500) }
        ui.mainClock.advanceTimeBy(400)
        downTo("Saved", 4)
        press(Key.DirectionCenter)
        ui.waitUntilExactlyOneExists(hasText("Add to this playlist"), 5000)
        ui.mainClock.advanceTimeBy(400)
        assertTrue(server.appended.isEmpty())
        server.playlistEntries.add("web")
        downTo("Add to this playlist", 3)
        press(Key.DirectionCenter)
        ui.waitUntilExactlyOneExists(hasText("This playlist changed.", substring = true), 5000)
        assertTrue(server.appended.isEmpty())
        ui.mainClock.advanceTimeBy(400)
        downTo("Reload", 4)
        press(Key.DirectionCenter)
        ui.waitUntilExactlyOneExists(hasText("New playlist"), 5000)
        ui.mainClock.advanceTimeBy(400)
        downTo("Saved", 4)
        press(Key.DirectionCenter)
        ui.waitUntilExactlyOneExists(hasText("Add to this playlist"), 5000)
        ui.mainClock.advanceTimeBy(400)
        downTo("Add to this playlist", 3)
        press(Key.DirectionCenter)
        ui.waitUntilExactlyOneExists(hasText("Added 1 track to Saved"), 5000)
        ui.mainClock.advanceTimeBy(400)
        ui.onNodeWithText("Done").assertIsFocused()
        press(Key.DirectionCenter)
        ui.mainClock.advanceTimeBy(400)
        ui.onNodeWithText("Add to playlist").assertIsFocused()
        assertEquals(listOf("1"), server.appended)
        assertEquals(listOf("1", "2"), library.queue.map { it.id })
        assertEquals(2500L, library.player.currentPosition)
        assertFalse(library.player.playWhenReady)
        press(Key.DirectionCenter)
        ui.waitUntilExactlyOneExists(hasText("Add to this playlist"), 5000)
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.waitUntilExactlyOneExists(hasText("New playlist"), 5000)
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.mainClock.advanceTimeBy(400)
        ui.onNodeWithText("Add to playlist").assertIsFocused()
        assertEquals(listOf("1"), server.appended)
    }

    @Test fun remoteArtworkReviewsAndLoadsSavedQueueWithoutRestartingPlayback() {
        val library = openArtworkControls()
        ui.runOnIdle { library.player.pause(); library.seekPosition(2500) }
        val store = requireNotNull(library.savedQueues.value)
        val song = app.otohari.core.Track("2", "Saved song", "Band", "Record", "record", 12.0)
        val saved = app.otohari.core.QueueSnapshot(listOf(song, song), 1, 4000, 0, null)
        val row = store.save("Evening", saved)
        fun back() {
            ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
            ui.mainClock.advanceTimeBy(400)
        }
        fun review() {
            press(Key.DirectionCenter)
            ui.waitUntil(5000) { ui.onAllNodes(hasText("Review") and isFocused()).fetchSemanticsNodes().isNotEmpty() }
            press(Key.DirectionCenter)
            ui.waitUntilExactlyOneExists(hasText("Resume at 0:04 · Saved song"), 5000)
        }
        fun focusSaved() {
            ui.onNodeWithText("Back to artwork").assertIsFocused()
            press(Key.DirectionDown)
            if (ui.onAllNodes(hasText("Queue suggestions") and isFocused()).fetchSemanticsNodes().isNotEmpty()) {
                press(Key.DirectionLeft)
            }
            ui.onNodeWithText("Saved queues").assertIsFocused()
        }
        focusSaved()
        review()
        server.allowAppends = true
        moveTo("Options", Key.DirectionRight)
        press(Key.DirectionCenter)
        ui.mainClock.advanceTimeBy(400)
        ui.onNodeWithText("Find in queue").assertIsFocused()
        repeat(4) { ui.onNode(isDialog()).performKeyInput { pressKey(Key.DirectionDown) } }
        ui.onNodeWithText("Add to playlist").assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        ui.waitUntilExactlyOneExists(hasText("New playlist"), 5000)
        ui.mainClock.advanceTimeBy(400)
        downTo("Saved", 4)
        press(Key.DirectionCenter)
        ui.waitUntilExactlyOneExists(hasText("Add to this playlist"), 5000)
        ui.mainClock.advanceTimeBy(400)
        downTo("Add to this playlist", 3)
        press(Key.DirectionCenter)
        ui.waitUntilExactlyOneExists(hasText("Added 2 tracks to Saved"), 5000)
        ui.mainClock.advanceTimeBy(400)
        ui.onNodeWithText("Done").assertIsFocused()
        // A refreshed list can put the original queue beyond the first screen.
        val others = List(12) { store.save("Afternoon $it", saved.copy(index = 0, offsetMs = 0)) }
        assertEquals(row, store.list().last())
        press(Key.DirectionCenter)
        ui.waitUntil(5000) { ui.onAllNodes(hasText("Review") and isFocused()).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Evening").assertIsDisplayed()
        others.forEach { store.remove(it.id) }
        assertEquals(listOf("2", "2"), server.appended)
        assertEquals(listOf("2", "2"), store.load(row.id).tracks.map { it.id })
        press(Key.DirectionCenter)
        ui.waitUntilExactlyOneExists(hasText("Resume at 0:04 · Saved song"), 5000)
        back()
        ui.onNodeWithText("Review").assertIsFocused()
        back()
        ui.onNodeWithText("Saved queues").assertIsFocused()
        assertEquals("1", library.current?.id)
        assertEquals(2500L, library.player.currentPosition)
        review()
        ui.onNodeWithText("Back").assertIsFocused()
        press(Key.DirectionRight)
        ui.onNodeWithText("Load paused").assertIsFocused()
        press(Key.DirectionCenter)
        awaitPlayback(library) { library.queueName.value == row }
        ui.onNodeWithText("Evening").assertIsDisplayed()
        assertEquals(1, library.player.currentMediaItemIndex)
        assertEquals(4000L, library.player.currentPosition)
        assertFalse(library.player.playWhenReady)
        store.save("A different queue", saved.copy(index = 0))
        press(Key.DirectionDown)
        ui.mainClock.advanceTimeBy(400)
        focusSaved()
        review()
        back()
        ui.onNodeWithText("Current queue").assertIsDisplayed()
        moveTo("Restore previous queue", Key.DirectionUp)
        press(Key.DirectionCenter)
        awaitPlayback(library) { library.current?.id == "1" }
        assertNull(library.queueName.value)
        assertEquals(2500L, library.player.currentPosition)
        assertFalse(library.player.playWhenReady)
        assertEquals(1, server.events.count { it.startsWith("start:") })
    }

    @Test fun remoteLyricRefreshKeepsWorkingLinesUntilConfirmedReplacement() {
        server.lyricSheet = """{"lines":[{"text":"Original verse","start_seconds":1}]}"""
        val library = openArtworkControls()
        ui.runOnIdle { library.player.pause(); library.seekPosition(2500) }
        ui.onNodeWithText("Full lyrics").requestFocus()
        press(Key.DirectionCenter)
        ui.waitUntilExactlyOneExists(hasText("Original verse"), 5000)
        ui.onNodeWithText("Line synced").assertDoesNotExist()
        fun refresh() {
            ui.onNodeWithText("Refresh lyrics").requestFocus()
            press(Key.DirectionCenter)
        }
        server.lyricStatus = 503
        refresh()
        ui.waitUntilExactlyOneExists(hasText("Couldn’t refresh lyrics.", substring = true), 5000)
        ui.onNodeWithText("Original verse").assertIsDisplayed()
        server.lyricStatus = 200
        server.lyricSheet = """{"text":"Corrected verse"}"""
        refresh()
        ui.waitUntilExactlyOneExists(hasText("Corrected verse"), 5000)
        ui.onNodeWithText("Original verse").assertDoesNotExist()
        ui.onNodeWithText("Browse lines").assertDoesNotExist()
        server.lyricStatus = 404
        refresh()
        ui.waitUntilExactlyOneExists(hasText("No lyrics available."), 5000)
        ui.onNodeWithText("Corrected verse").assertDoesNotExist()
        assertEquals(listOf("no-cache", "no-cache", "no-cache"), server.lyricReads.drop(1))
        assertEquals(2500L, library.player.currentPosition)
        assertFalse(library.player.playWhenReady)
    }

    @Test fun remoteLyricBrowsingStartsAtPlayingLineAndReturnsToFollow() {
        server.lyricSheet = """{"lines":[{"text":"Intro","start_seconds":1},
            {"text":"First verse","start_seconds":2},{"text":"Chorus","start_seconds":4},
            {"text":"Other edition","start_seconds":12}]}"""
        val library = openArtworkControls()
        ui.runOnIdle { library.player.pause(); library.seekPosition(2500) }
        ui.onNodeWithText("Full lyrics").requestFocus()
        press(Key.DirectionCenter)
        ui.waitUntilExactlyOneExists(hasText("First verse"), 5000)
        ui.onNodeWithText("Browse lines").assertDoesNotExist()
        ui.onNodeWithText("Exit full screen").requestFocus()
        press(Key.DirectionDown)
        ui.onNodeWithText("First verse").assertIsFocused()
        press(Key.DirectionDown)
        ui.onNodeWithText("Chorus").assertIsFocused()
        press(Key.DirectionDown)
        ui.onNodeWithText("Other edition").assertIsFocused()
        press(Key.DirectionCenter)
        assertEquals(2500L, library.player.currentPosition)
        press(Key.DirectionUp)
        press(Key.DirectionCenter)
        ui.onNodeWithText("Exit full screen").assertIsFocused()
        assertEquals(4000L, library.player.currentPosition)
        assertFalse(library.player.playWhenReady)
        press(Key.DirectionDown)
        ui.onNodeWithText("Chorus").assertIsFocused()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("Exit full screen").assertIsFocused()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.mainClock.advanceTimeBy(400)
        ui.onNodeWithText("Full lyrics").assertIsFocused()
        assertEquals(1, server.events.count { it == "start:1" })
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneLyricsHighlightOnlyTheTimedWord() {
        server.lyricSheet = """{"lines":[{"text":"Over the hills","start_seconds":0},
            {"text":"The lights are fading","start_seconds":1},
            {"text":"<00:02.00>We <00:02.50>follow <00:03.80>the river","start_seconds":2},
            {"text":"Into the night","start_seconds":4},{"text":"A sky full of stars","start_seconds":6},
            {"text":"And a road that leads home","start_seconds":8}]}"""
        val session = runBlocking { server.client("otohari").link("Phone") {} }
        val track = app.otohari.core.Track("1", "Evening", "The Slow Hours", "Signals", "album", 12.0)
        val library = LibraryPlayer(ui.activity, session, rememberQueue = false)
        library.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Paused", 1),
            app.otohari.core.QueueSnapshot(listOf(track), 0, 3000, 0, null))
        ui.setContent {
            DisposableEffect(library) { onDispose { library.release() } }
            ListeningTheme(library, ArtworkSurface(), true) {
                Column(Modifier.fillMaxSize().padding(16.dp)) { Lyrics(session, track, library, false) {} }
            }
        }
        val line = "We follow the river"
        ui.waitUntilExactlyOneExists(hasText(line), 5000)
        ui.mainClock.advanceTimeBy(500)
        fun highlighted(): String {
            val annotated = ui.onNodeWithText(line).fetchSemanticsNode()
                .config[androidx.compose.ui.semantics.SemanticsProperties.Text].single()
            val span = annotated.spanStyles.single { it.item.fontWeight == androidx.compose.ui.text.font.FontWeight.Bold }
            return annotated.text.substring(span.start, span.end).trim()
        }
        ui.onNodeWithText("Word synced").assertIsDisplayed()
        assertEquals("follow", highlighted())
        ui.onNodeWithText("Exit full screen").assertIsDisplayed()
        ui.onNodeWithContentDescription("Play").assertHasClickAction()
        ui.onNodeWithText("Resume sync").assertDoesNotExist()
        capture("lyrics-timed")
        ui.runOnIdle { library.seekPosition(2250) }
        ui.mainClock.advanceTimeBy(500)
        assertEquals("We", highlighted())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneLyricsInJapaneseSeekOnlyWithinPausedSong() {
        val extra = (1..36).joinToString(",") { """{"text":"Line $it","start_seconds":${25 + it}}""" }
        server.lyricSheet = """{"lines":[{"text":"Intro","start_seconds":0},
            {"text":"Verse","start_seconds":3.5},{"text":"Lost","start_seconds":25},$extra]}"""
        val session = runBlocking { server.client("otohari").link("Phone") {} }
        val track = app.otohari.core.Track("1", "Song", "Band", "Record", "album", 12.0)
        val library = LibraryPlayer(ui.activity, session, rememberQueue = false)
        library.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Paused", 1),
            app.otohari.core.QueueSnapshot(listOf(track), 0, 1000, 0, null))
        ui.setContent {
            DisposableEffect(library) { onDispose { library.release() } }
            CompositionLocalProvider(LocalLanguage provides InterfaceLanguage(AppLanguage.ja, null) {}) {
                MaterialTheme { Column(Modifier.fillMaxSize()) { Lyrics(session, track, library, false) {} } }
            }
        }
        ui.waitUntilExactlyOneExists(hasText("Verse"), 5000)
        ui.onNodeWithText("全画面を終了").assertIsDisplayed()
        ui.onNodeWithText("行ごとに同期").assertIsDisplayed()
        ui.onNodeWithContentDescription("再生").assertHasClickAction()
        ui.onNodeWithText("行を選択").assertDoesNotExist()
        ui.onNodeWithText("再生位置に戻る").assertDoesNotExist()
        ui.onNodeWithText("Lost").assertHasNoClickAction()
        ui.onNode(hasScrollToIndexAction()).performTouchInput { swipeUp() }
        ui.onNodeWithText("再生位置に戻る").assertIsDisplayed().performClick()
        ui.onNodeWithText("Verse").assertIsDisplayed().performTouchInput { click() }
        ui.onNodeWithText("再生位置に戻る").assertDoesNotExist()
        server.lyricSheet = """{"text":"Updated"}"""
        ui.onNodeWithContentDescription("歌詞を更新").performClick()
        ui.waitUntilExactlyOneExists(hasText("Updated"), 5000)
        ui.onNodeWithText("歌詞のみ").assertIsDisplayed()
        ui.onNodeWithText("行ごとに同期").assertDoesNotExist()
        assertEquals(3500L, library.player.currentPosition)
        assertFalse(library.player.playWhenReady)
        assertTrue(server.events.isEmpty())
    }

    @Test
    fun remoteArtworkKeepsControlsAndFocusAcrossPlaybackChanges() {
        server.twoTracks = true
        val library = openArtworkControls()
        fun back() {
            ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
            ui.mainClock.advanceTimeBy(400)
        }
        press(Key.DirectionUp)
        moveTo("Playback speed · 1×", Key.DirectionLeft)
        press(Key.DirectionLeft)
        ui.onNodeWithText("Sleep timer").assertIsFocused()
        awaitNaturalEnd(library) { "start:2" in server.events }
        ui.mainClock.advanceTimeBy(400)
        ui.onNodeWithText("Sleep timer").assertIsFocused()
        press(Key.DirectionCenter)
        ui.onNodeWithText("Minutes").assertExists()
        ui.runOnIdle { library.player.seekToPreviousMediaItem() }
        awaitPlayback(library) { library.current?.id == "1" && library.player.isPlaying }
        back()
        ui.onNodeWithText("Sleep timer").assertIsFocused()
        ui.onNodeWithText("Full lyrics").performClick()
        back()
        ui.onNodeWithText("Full lyrics").assertIsFocused()
        press(Key.DirectionLeft)
        press(Key.DirectionLeft)
        ui.onNodeWithText("Choose music").assertIsFocused()
        press(Key.DirectionCenter)
        ui.onNodeWithText("Back to controls").assertExists()
        back()
        ui.onNodeWithText("Choose music").assertIsFocused()
        back()
        ui.onNodeWithText("Back to artwork").assertDoesNotExist()
        assertTrue(library.player.playWhenReady)
        assertEquals(listOf("1"), server.counted)
    }

    @Test
    fun remoteSpeedInArtworkCommitsOnlyOnSelect() {
        val library = openArtworkControls()
        press(Key.DirectionUp)
        moveTo("Playback speed · 1×", Key.DirectionLeft)
        val action = ui.onNodeWithText("Playback speed · 1×")
        press(Key.DirectionCenter)
        fun dialogKey(key: Key) {
            ui.onNode(isDialog()).performKeyInput { pressKey(key) }
            ui.waitForIdle()
        }
        ui.onNodeWithText("✓  1× · Normal").assertIsFocused()
        dialogKey(Key.DirectionDown)
        ui.onNodeWithText("1.25×").assertIsFocused()
        assertEquals(1f, library.player.playbackParameters.speed, 0f)
        dialogKey(Key.DirectionCenter)
        ui.onNodeWithText("Playback speed · 1.25×").assertIsFocused()
        assertEquals(1.25f, library.player.playbackParameters.speed, 0f)
        press(Key.DirectionCenter)
        ui.onNodeWithText("✓  1.25×").assertIsFocused()
        dialogKey(Key.DirectionUp)
        dialogKey(Key.DirectionCenter)
        action.assertIsFocused()
        press(Key.DirectionRight)
        ui.onNodeWithText("Signal path").assertIsFocused()
        press(Key.DirectionCenter)
        ui.onNodeWithText("Close").assertIsFocused()
        ui.onNodeWithText("Original stream").assertIsDisplayed()
        dialogKey(Key.DirectionDown)
        ui.onNodeWithText("ReplayGain setting · Off").assertIsDisplayed()
        dialogKey(Key.DirectionCenter)
        ui.onNodeWithText("Signal path").assertIsFocused()
        assertEquals(1f, library.player.playbackParameters.speed, 0f)
        assertTrue(library.player.playWhenReady)
        assertEquals(listOf("start:1"), server.events.filterNot { it.startsWith("progress:") })
    }

    @Test fun waveformLookaheadFollowsRepeatAndSleepOnTV() = waveformLookahead(true)

    @Test fun waveformLookaheadFollowsRepeatAndSleepOnPhone() = waveformLookahead(false)

    private fun waveformLookahead(tv: Boolean) {
        val first = app.otohari.core.Track("1", "First", "Band", "Record", "record", 60.0)
        val second = first.copy(id = "2", title = "Second")
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        lateinit var library: LibraryPlayer
        launchLibrary(television = tv) {
            library = it
            serveAudio(it, wave(rate = 16000, seconds = 60), requests)
        }
        val current = if (tv) 1 else 0
        val queue = if (tv) listOf(first, second) else listOf(second, first)
        ui.runOnIdle { library.play(queue, current) }
        awaitPlayback(library) { library.current == second && library.player.isPlaying }
        val player = library.player
        // Seed a decoded rail for this track and a disk hit for the wraparound.
        val reader = ReflectionHelpers.getField<Any>(library, "peaks")
        val cache = ReflectionHelpers.getField<MutableMap<String, List<Float>>>(reader, "cache")
        val disk = ReflectionHelpers.getField<Any>(library, "waveformCache")
        val values = List(112) { if (it % 2 == 0) 0f else 1f }
        disk.javaClass.getMethod("put", String::class.java, List::class.java).invoke(disk, first.waveformKey(60000), values)
        val clock = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        fun timeline() {
            ui.runOnIdle {
                cache[second.waveformKey(60000)] = values
                assertEquals(values, runBlocking { library.waveform(second) })
            }
            clock.idleFor(1800, java.util.concurrent.TimeUnit.MILLISECONDS)
        }
        ui.runOnIdle { player.repeatMode = androidx.media3.common.Player.REPEAT_MODE_ONE }
        timeline()
        ui.runOnIdle {
            assertNull(ReflectionHelpers.getField<Any?>(library, "prefetchJob"))
            player.repeatMode = if (tv) androidx.media3.common.Player.REPEAT_MODE_ALL else androidx.media3.common.Player.REPEAT_MODE_OFF
            library.sleep.start(1, minutes = false, finish = true)
        }
        timeline()
        ui.runOnIdle {
            assertNull(ReflectionHelpers.getField<Any?>(library, "prefetchJob"))
            assertFalse(cache.containsKey(first.waveformKey(60000)))
            library.sleep.cancel()
        }
        timeline()
        awaitPlayback(library) { cache[first.waveformKey(60000)] == values }
        assertEquals(second.id, library.current?.id)
    }

    @Test fun currentSongBufferSeeksBeyondFiveMinutesWithoutReopeningTheStream() {
        val network = ui.activity.applicationContext.getSystemService(android.net.ConnectivityManager::class.java)!!
        val capabilities = org.robolectric.shadows.ShadowNetworkCapabilities.newInstance()
        val path = org.robolectric.Shadows.shadowOf(capabilities)
        path.addTransportType(android.net.NetworkCapabilities.TRANSPORT_WIFI)
        path.addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        org.robolectric.Shadows.shadowOf(network).setNetworkCapabilities(network.activeNetwork, capabilities)
        val track = app.otohari.core.Track("1", "Long", "Band", "Record", "record", 480.0)
        lateinit var library: LibraryPlayer
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        launchLibrary(false) {
            library = it
            serveAudio(it, wave(rate = 16000, seconds = 480), requests)
        }
        ui.runOnIdle { library.play(listOf(track), 0) }
        val player = library.player
        awaitPlayback(library) { player.isPlaying && !player.isLoading && library.availablePosition >= 479000 }
        assertTrue(player.bufferedPosition < 400000)
        ui.runOnIdle { player.seekTo(427000) }
        awaitPlayback(library) { player.isPlaying && player.currentPosition in 427000..442000 }
        ui.runOnIdle { player.seekTo(26000) }
        awaitPlayback(library) { player.isPlaying && player.currentPosition in 26000..41000 }
        assertEquals(1, requests.count { it.endsWith("/1") })
    }

    @Test fun currentSongBufferDefaultsToFullOnCellularAndHonorsDataSaver() {
        val network = ui.activity.applicationContext.getSystemService(android.net.ConnectivityManager::class.java)!!
        val manager = org.robolectric.Shadows.shadowOf(network)
        route(android.net.NetworkCapabilities.TRANSPORT_CELLULAR)
        manager.setRestrictBackgroundStatus(android.net.ConnectivityManager.RESTRICT_BACKGROUND_STATUS_DISABLED)
        val track = app.otohari.core.Track("1", "Long", "Band", "Record", "record", 480.0)
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        val first = java.util.concurrent.atomic.AtomicLong()
        val following = java.util.concurrent.atomic.AtomicLong()
        val audio = wave(rate = 16000, seconds = 480)
        lateinit var library: LibraryPlayer
        launchLibrary(false) {
            library = it
            serveAudio(it, audio, requests) { path, count ->
                if (path.endsWith("/1")) first.addAndGet(count) else following.addAndGet(count)
            }
        }
        manager.setRestrictBackgroundStatus(android.net.ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED)
        assertTrue(library.preferences.bufferOnCellular.value)
        ui.runOnIdle { library.play(listOf(track, track.copy(id = "2")), 0) }
        val player = library.player
        awaitPlayback(library) { player.isPlaying && !player.isLoading && player.bufferedPosition >= 49_000 }
        assertTrue(library.availablePosition in 45_000..100_000)
        ui.runOnIdle { library.preferences.setBufferOnCellular(false) }
        manager.setRestrictBackgroundStatus(android.net.ConnectivityManager.RESTRICT_BACKGROUND_STATUS_DISABLED)
        val clock = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        clock.idleFor(2, java.util.concurrent.TimeUnit.SECONDS)
        assertTrue(library.availablePosition in 45_000..100_000)
        ui.runOnIdle { library.preferences.setBufferOnCellular(true) }
        awaitPlayback(library) { player.isPlaying && library.availablePosition >= 479_000 }
        assertTrue(player.totalBufferedDuration < 400_000)
        assertEquals(audio.size.toLong(), first.get())
        assertTrue(library.hasLocalWaveformSource("1"))
        assertFalse(library.hasLocalWaveformSource("2"))
        ui.runOnIdle { player.seekTo(427_000) }
        awaitPlayback(library) { player.isPlaying && player.currentPosition in 427_000..442_000 }
        assertEquals(1, requests.count { it.endsWith("/1") })
        // Media3 may prepare the following period after a seek near the end.
        // It must stay within the normal playback window, never drain the next file.
        awaitPlayback(library) { !player.isLoading }
        assertEquals(audio.size.toLong(), first.get())
        assertTrue("Next track bytes: " + following.get(), following.get() < audio.size / 5)
        if (captureDirectory != null) println("Cellular fixture bytes, current ${first.get()}, next ${following.get()}")
    }

    @Test fun currentSongBufferRespectsMeteredWifi() {
        val network = ui.activity.applicationContext.getSystemService(android.net.ConnectivityManager::class.java)!!
        fun wifi(free: Boolean) {
            val capabilities = org.robolectric.shadows.ShadowNetworkCapabilities.newInstance()
            val path = org.robolectric.Shadows.shadowOf(capabilities)
            path.addTransportType(android.net.NetworkCapabilities.TRANSPORT_WIFI)
            if (free) path.addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            else path.removeCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            org.robolectric.Shadows.shadowOf(network).setNetworkCapabilities(network.activeNetwork, capabilities)
        }
        wifi(false)
        val track = app.otohari.core.Track("1", "First", "Band", "Record", "record", 240.0)
        lateinit var library: LibraryPlayer
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        launchLibrary(false) {
            library = it
            serveAudio(it, wave(rate = 16000, seconds = 240), requests)
        }
        ui.runOnIdle { library.play(listOf(track, track.copy(id = "2")), 0) }
        val player = library.player
        awaitPlayback(library) { player.isPlaying && !player.isLoading && player.bufferedPosition >= 49_000 }
        assertTrue(player.totalBufferedDuration in 45_000..100_000)
        // The cellular setting cannot override a metered Wi-Fi network.
        ui.runOnIdle { library.preferences.setBufferOnCellular(true) }
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(2, java.util.concurrent.TimeUnit.SECONDS)
        assertTrue(library.availablePosition in 45_000..100_000)
        ui.runOnIdle { library.preferences.setBufferOnCellular(false) }
        wifi(true)
        awaitPlayback(library) { player.bufferedPosition >= 239_000 && !player.isLoading }
        assertTrue(player.isPlaying)
        assertTrue(player.currentPosition < 30_000)
        assertEquals(1, requests.count { it.endsWith("/1") })
        // The next item may be prepared, but must not be filled as another active song.
        val buffered = player.totalBufferedDuration
        assertTrue("Queued buffer in ms: $buffered", buffered <= 252_000)
    }

    private fun route(type: Int) {
        val network = ui.activity.applicationContext.getSystemService(android.net.ConnectivityManager::class.java)!!
        val capabilities = org.robolectric.shadows.ShadowNetworkCapabilities.newInstance()
        org.robolectric.Shadows.shadowOf(capabilities).addTransportType(type)
        org.robolectric.Shadows.shadowOf(network).setNetworkCapabilities(network.activeNetwork, capabilities)
    }

    @Test fun tvFireplaceFollowsMusicThroughVolumeMuteAndPause() {
        val account = runBlocking { server.client("otohari-tv").link("TV") {} }
        val songs = runBlocking { account.discover() }.single().tracks
        val tile = requireNotNull(app.otohari.core.PlayerGrid.fireplace(true)
            .item(app.otohari.core.PlayerField.Fireplace)).copy(crackle = true)
        lateinit var library: LibraryPlayer
        ui.setContent {
            val context = LocalContext.current
            val player = remember {
                LibraryPlayer(context, account, rememberQueue = false).also {
                    library = it
                    serveAudio(it, wave(), java.util.concurrent.CopyOnWriteArrayList())
                }
            }
            DisposableEffect(player) { onDispose { player.release() } }
            // Measure a real composition. Media3 can report playing before the next
            // frame has applied the volume flow and the listener's snapshot.
            androidx.compose.material3.Text("Fireplace gain ${fireplaceVolume(tile, player)}")
        }
        fun assertOutput(playing: Boolean, level: Float) {
            awaitPlayback(library) { library.player.isPlaying == playing }
            ui.onNodeWithText("Fireplace gain $level").assertIsDisplayed()
            ui.runOnIdle { assertEquals(playing, library.player.isPlaying) }
        }
        assertOutput(false, 0f)
        ui.runOnIdle {
            library.setVolume(50)
            library.play(songs, 0)
        }
        assertOutput(true, .11f)
        ui.runOnIdle { library.setVolume(0) }
        assertOutput(true, 0f)
        ui.runOnIdle { library.setVolume(100) }
        assertOutput(true, .22f)
        ui.runOnIdle { library.toggle() }
        assertOutput(false, 0f)
        ui.runOnIdle { library.toggle() }
        assertOutput(true, .22f)
    }

    private fun networkFixture(television: Boolean, formats: MutableList<String>?): Pair<LibraryPlayer, List<app.otohari.core.Track>> {
        val changeNetwork = formats != null
        if (changeNetwork) route(android.net.NetworkCapabilities.TRANSPORT_WIFI)
        server.twoTracks = true
        val songs = runBlocking { server.client().link("Test") {}.discover() }.single().tracks
        lateinit var library: LibraryPlayer
        launchLibrary(television) {
            library = it
            serveAudio(it, wave(), java.util.concurrent.CopyOnWriteArrayList(), formats)
        }
        if (changeNetwork) {
            ui.waitUntil(5000) { library.preferences.hasListener }
            library.preferences.set(true, app.otohari.core.StreamQuality(app.otohari.core.Codec.MP3, 128))
        }
        return library to songs
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneHealthyNetworkSwitchLetsBufferedMusicFinish() {
        val formats = java.util.concurrent.CopyOnWriteArrayList<String>()
        val (library, songs) = networkFixture(false, formats)
        ui.runOnIdle { library.play(songs, 0) }
        awaitPlayback(library) { library.player.isPlaying && "start:1" in server.events }
        assertEquals(listOf("original"), formats.distinct())
        val reads = formats.size
        route(android.net.NetworkCapabilities.TRANSPORT_CELLULAR)
        awaitNaturalEnd(library) { "stop:1" in server.events && "start:2" in server.events }
        assertEquals("A healthy stream should not be reopened", reads, formats.size)
        assertEquals(listOf("start:1", "stop:1", "start:2"), server.events.filterNot { it.startsWith("progress:") })
        assertEquals(listOf("1"), server.counted)
    }

    private fun failMidSong(television: Boolean, formats: MutableList<String>? = null,
                            switchAfterError: Boolean = false): LibraryPlayer {
        val (library, songs) = networkFixture(television, formats)
        val changeNetwork = formats != null
        var startedAt = -1L
        var interruptedAt = -1L
        ui.runOnIdle {
            val engine = ReflectionHelpers.getField<ExoPlayer>(library, "local")
            engine.addListener(object : androidx.media3.common.Player.Listener {
                override fun onIsPlayingChanged(playing: Boolean) {
                    if (playing && startedAt < 0) {
                        startedAt = android.os.SystemClock.elapsedRealtime()
                        if (changeNetwork && !switchAfterError) route(android.net.NetworkCapabilities.TRANSPORT_CELLULAR)
                    }
                    if (!playing && startedAt >= 0 && interruptedAt < 0) {
                        interruptedAt = android.os.SystemClock.elapsedRealtime()
                        engine.removeListener(this)
                    }
                }
            })
            library.play(songs, 0)
            // Schedule against media time. Pumping the simulated main looper faster
            // than the renderer can run can credit a full listen before injection.
            engine.createMessage { _, _ ->
                throw ExoPlaybackException.createForSource(java.io.IOException("Fixture stream interrupted"),
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
            }.setPosition(0, 3000L).send()
        }
        ui.waitUntil(30000) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(10, java.util.concurrent.TimeUnit.MILLISECONDS)
            library.player.playerError != null && ("stop:1" in server.events || server.pauses.lastOrNull() == true)
        }
        val elapsed = interruptedAt - startedAt
        assertTrue("Start $startedAt, stop $interruptedAt, position " + library.player.currentPosition,
            startedAt >= 0 && elapsed in 1L until 10000L)
        assertEquals(12000L, library.duration)
        assertTrue("start:1" in server.events)
        assertFalse("stop:1" in server.events)
        assertEquals(true, server.pauses.last())
        assertEquals("1", library.current?.id)
        return library
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneDecoderRecoveryKeepsPositionAndSingleListen() = decoderRecovery(false, "flac", "mp3")

    @Test fun tvDecoderRecoveryPreservesLosslessAudio() = decoderRecovery(true, "alac", "flac")

    @Test fun tvDecoderRecoveryWhenNoRendererCanPlayAppleLossless() =
        decoderRecovery(true, "m4a", "flac", useAlac = true)

    @Test fun tvDecoderRecoveryStopsASilentClockWithoutReportingAListen() =
        decoderRecovery(true, "m4a", "flac", useAlac = true, silentResponse = true)

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneDecoderRecoveryDoesNotReconvertALiveStream() =
        decoderRecovery(false, "flac", "mp3", alreadyConverted = true)

    private fun decoderRecovery(tv: Boolean, original: String, expected: String, declined: Boolean = false,
                                useAlac: Boolean = false, alreadyConverted: Boolean = false,
                                silentResponse: Boolean = false) {
        route(android.net.NetworkCapabilities.TRANSPORT_WIFI)
        server.twoTracks = true
        val songs = runBlocking { server.client().link("Test") {}.discover() }.single().tracks
        val requests = java.util.concurrent.CopyOnWriteArrayList<okhttp3.HttpUrl>()
        val audio = wave()
        // Host tests have no Android JNI runtime or platform ALAC codec. Exercise
        // Media3's real unsupported-track path and return playable PCM from the fake DN.
        val alac = if (useAlac) checkNotNull(javaClass.getResourceAsStream("/tone-alac-16.m4a"))
            .use { it.readBytes() } else null
        lateinit var library: LibraryPlayer
        launchLibrary(tv) { owner ->
            library = owner
            val http = ReflectionHelpers.getField<OkHttpClient>(owner, "http")
            ReflectionHelpers.setField(owner, "http", http.newBuilder().addInterceptor { chain ->
                val request = chain.request()
                val url = request.url
                check(url.host == "music.example" && request.header("Authorization") == "Bearer fixture")
                check(url.encodedPath in listOf("/dn/api/v3/stream/local/1", "/dn/api/v3/stream/local/2"))
                // Count stream starts. The M4A extractor also makes a byte-range
                // read to get back to the first sample after scanning the index.
                if (request.header("Range") == null) requests.add(url)
                val converted = url.queryParameter("format") != null
                val source = if ((!converted || silentResponse) && alac != null && url.encodedPath.endsWith("/1")) alac else audio
                val mime = if (source === audio) "audio/wav" else "audio/mp4"
                val response = Response.Builder().protocol(Protocol.HTTP_1_1).request(request)
                if (converted && declined) response.code(409).message("Unavailable")
                    .body(byteArrayOf().toResponseBody(null)).build()
                else response.code(200).message("OK").header("Accept-Ranges", if (converted) "none" else "bytes")
                    .header("Content-Type", mime).header("Content-Length", source.size.toString())
                    .body(source.toResponseBody(mime.toMediaType())).build()
            }.build())
        }
        if (alreadyConverted) {
            ui.waitUntil(5000) { library.preferences.hasListener }
            library.preferences.set(cellular = false, quality = app.otohari.core.StreamQuality(app.otohari.core.Codec.MP3, 128))
        }
        val occurrence = ui.runOnIdle {
            library.play(songs.map { it.copy(format = original) }, 0)
            val engine = ReflectionHelpers.getField<ExoPlayer>(library, "local")
            if (!useAlac) engine.createMessage { _, _ ->
                throw ExoPlaybackException.createForSource(java.io.IOException("Fixture cannot decode original"),
                    PlaybackException.ERROR_CODE_DECODING_FAILED)
            }.setPosition(0, 3000L).send()
            library.occurrence.value
        }
        ui.waitUntil(20000) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(10, java.util.concurrent.TimeUnit.MILLISECONDS)
            (!alreadyConverted && requests.any { it.query != null }) || library.player.playerError != null
        }
        if (silentResponse) {
            // The second extractor still needs Media3's delayed work to run after
            // its HTTP request starts. Require READY without audio, not a player error.
            awaitPlayback(library) { library.playbackFailed && !library.player.playWhenReady }
            assertEquals(listOf(null, expected), requests.filter { it.encodedPath.endsWith("/1") }.map { it.queryParameter("format") })
            assertTrue(server.events.isEmpty())
            return
        }
        if (alreadyConverted) {
            assertEquals(PlaybackException.ERROR_CODE_DECODING_FAILED, library.player.playerError?.errorCode)
            assertEquals(listOf("128"), requests.filter { it.encodedPath.endsWith("/1") }.map { it.queryParameter("max_bitrate") })
            return
        }
        if (declined) {
            ui.waitUntil(10000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(10, java.util.concurrent.TimeUnit.MILLISECONDS)
                requests.any { it.query != null } && library.player.playerError != null
            }
            assertEquals("Requests " + requests.map { it.query } + " cause " + library.player.playerError?.cause,
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED, library.player.playerError?.errorCode)
            assertFalse(library.player.isPlaying)
            assertEquals(listOf(null, expected), requests.filter { it.encodedPath.endsWith("/1") }.map { it.queryParameter("format") })
            assertTrue(server.counted.isEmpty())
            return
        }
        awaitPlayback(library) { library.player.isPlaying && library.streamInfo?.delivery?.response == "Live conversion" }
        assertEquals(expected, requests.first { it.query != null }.queryParameter("format"))
        assertEquals(if (expected == "flac") null else "192", requests.first { it.query != null }.queryParameter("max_bitrate"))
        assertEquals(occurrence, library.occurrence.value)
        val expectedPosition = if (useAlac) 0L..2000L else 2900L..5000L
        assertTrue("Resumed at " + library.player.currentPosition, library.player.currentPosition in expectedPosition)
        awaitNaturalEnd(library) { "stop:1" in server.events && "start:2" in server.events }
        assertEquals(listOf("start:1", "stop:1", "start:2"), server.events.filterNot { it.startsWith("progress:") })
        assertEquals(listOf("1"), server.counted)
        assertTrue(requests.filter { it.encodedPath.endsWith("/2") }.all { it.query == null })
    }

    @Test fun tvDecoderRecoveryNeverLoopsWhenConversionIsDeclined() = decoderRecovery(true, "mp3", "opus", true)

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneNetworkSwitchResumesSameListenAtMediaTime() {
        val formats = java.util.concurrent.CopyOnWriteArrayList<String>()
        val library = failMidSong(false, formats)
        assertEquals(listOf("original"), formats.distinct())
        val position = library.player.currentPosition
        assertTrue(library.reconnecting.value)
        assertEquals(0L, library.historyRevision.value)
        ui.waitUntil(10000) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(10, java.util.concurrent.TimeUnit.MILLISECONDS)
            library.player.isPlaying && server.pauses.lastOrNull() == false
        }
        assertFalse(library.reconnecting.value)
        assertEquals(listOf("original", "format=mp3&max_bitrate=128"), formats.distinct())
        assertEquals("1", library.current?.id)
        assertTrue(library.player.currentPosition in (position - 100)..(position + 1500))
        awaitNaturalEnd(library) { "stop:1" in server.events && "start:2" in server.events }
        assertEquals(listOf("start:1", "stop:1", "start:2"), server.events.filterNot { it.startsWith("progress:") })
        assertEquals(listOf("1"), server.counted)
        ui.waitUntil(5000) { library.historyRevision.value == 1L }
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneLateNetworkSwitchKeepsOneListen() = lateNetworkSwitch(false)

    @Test fun tvLateNetworkSwitchKeepsOneListen() = lateNetworkSwitch(true)

    private fun lateNetworkSwitch(tv: Boolean) {
        val formats = java.util.concurrent.CopyOnWriteArrayList<String>()
        val library = failMidSong(tv, formats, switchAfterError = true)
        val position = library.player.currentPosition
        val clock = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        val before = formats.size
        clock.idleFor(2300, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals("Should not retry on the same network", before, formats.size)
        assertNotNull(library.player.playerError)
        route(android.net.NetworkCapabilities.TRANSPORT_CELLULAR)
        clock.idleFor(1500, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertNull("A new route arrived after the transport error", library.player.playerError)
        awaitPlayback(library) { library.player.isPlaying && server.pauses.lastOrNull() == false }
        assertEquals(listOf("original", "format=mp3&max_bitrate=128"), formats.distinct())
        assertEquals("1", library.current?.id)
        assertTrue(library.player.currentPosition in (position - 100)..(position + 2200))
        awaitNaturalEnd(library) { "stop:1" in server.events && "start:2" in server.events }
        assertEquals(listOf("start:1", "stop:1", "start:2"), server.events.filterNot { it.startsWith("progress:") })
        assertEquals(listOf("1"), server.counted)
    }

    @Test fun tvLateNetworkSwitchAfterPauseKeepsMusicStopped() = cancelLateNetworkSwitch(false)

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneLateNetworkSwitchAfterUnplugKeepsMusicStopped() = cancelLateNetworkSwitch(true)

    private fun cancelLateNetworkSwitch(unplug: Boolean) {
        val formats = java.util.concurrent.CopyOnWriteArrayList<String>()
        val library = failMidSong(!unplug, formats, switchAfterError = true)
        if (unplug) unplugHeadphones() else ui.runOnIdle {
            assertTrue(library.mediaKey(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE)))
        }
        route(android.net.NetworkCapabilities.TRANSPORT_CELLULAR)
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(3, java.util.concurrent.TimeUnit.SECONDS)
        assertFalse(library.player.playWhenReady)
        assertNotNull(library.player.playerError)
        assertFalse(library.reconnecting.value)
        assertEquals(listOf("original"), formats.distinct())
        assertEquals(true, server.pauses.last())
    }

    @Test fun tvNetworkSwitchCanBeCancelledWithRemotePause() {
        val formats = java.util.concurrent.CopyOnWriteArrayList<String>()
        val library = failMidSong(true, formats)
        assertTrue(library.reconnecting.value)
        ui.runOnIdle { assertTrue(library.mediaKey(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))) }
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(3, java.util.concurrent.TimeUnit.SECONDS)
        assertFalse(library.reconnecting.value)
        assertFalse(library.player.playWhenReady)
        assertNotNull(library.player.playerError)
        assertEquals(listOf("original"), formats.distinct())
        assertEquals(true, server.pauses.last())
        assertEquals(listOf("start:1"), server.events.filterNot { it.startsWith("progress:") })
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneRetryAfterStreamFailureCountsOneCompleteListen() {
        val library = failMidSong(false)
        val before = library.player.currentPosition
        assertTrue("Unexpected failure position: $before", before in 2500L..7500L)
        ui.onNodeWithContentDescription("Retry").performTouchInput { click() }
        awaitPlayback(library) { library.player.isPlaying && server.pauses.lastOrNull() == false }
        val resumed = library.player.currentPosition
        assertTrue("Retry moved from $before to $resumed", resumed in (before - 100)..(before + 1500))
        val resumedAt = android.os.SystemClock.elapsedRealtime()
        awaitNaturalEnd(library) { "stop:1" in server.events && "start:2" in server.events }
        assertEquals(listOf("start:1", "stop:1", "start:2"), server.events.filterNot { it.startsWith("progress:") })
        val elapsed = android.os.SystemClock.elapsedRealtime() - resumedAt
        assertEquals("Retry at $resumed, elapsed $elapsed, events " + server.events, listOf("1"), server.counted)
    }

    @Test
    fun tvSkipAfterStreamFailureEndsOnlyTheAbandonedListen() {
        val library = failMidSong(true)
        ui.mainClock.advanceTimeBy(15000)
        ui.runOnIdle { assertTrue(library.mediaKey(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT))) }
        awaitPlayback(library) { library.player.isPlaying && "start:2" in server.events }
        assertEquals(listOf("start:1", "stop:1", "start:2"), server.events.filterNot { it.startsWith("progress:") })
        assertTrue(server.counted.isEmpty())
    }

    @Test
    fun tvPausedSkipAfterStreamFailureWaitsForPlay() {
        val library = failMidSong(true)
        fun key(code: Int) = ui.runOnIdle { assertTrue(library.mediaKey(KeyEvent(KeyEvent.ACTION_DOWN, code))) }
        key(KeyEvent.KEYCODE_MEDIA_PAUSE)
        key(KeyEvent.KEYCODE_MEDIA_NEXT)
        ui.waitUntil(5000) { "stop:1" in server.events }
        assertEquals("2", library.current?.id)
        assertFalse(library.player.playWhenReady)
        assertEquals(listOf("start:1", "stop:1"), server.events.filterNot { it.startsWith("progress:") })
        key(KeyEvent.KEYCODE_MEDIA_PLAY)
        awaitPlayback(library) { library.player.isPlaying && "start:2" in server.events }
        assertEquals(listOf("start:1", "stop:1", "start:2"), server.events.filterNot { it.startsWith("progress:") })
        assertTrue(server.counted.isEmpty())
    }

    @Test
    fun remoteStreamsSeeksAndReturnsFromQueue() {
        server.twoTracks = true
        val audio = wave()
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        lateinit var library: LibraryPlayer
        launchLibrary(television = true) { owner ->
            library = owner
            serveAudio(owner, audio, requests)
        }
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        downTo("Morning", 5)
        press(Key.DirectionCenter)
        downTo("Play", 4)
        press(Key.DirectionCenter)
        awaitPlayback(library) { library.player.isPlaying && "start:1" in server.events }
        assertEquals(12000L, library.duration)
        repeat(6) {
            if (ui.onAllNodes(hasText("Now Playing") and isFocused()).fetchSemanticsNodes().isEmpty())
                press(Key.DirectionUp)
        }
        ui.onNodeWithText("Now Playing").assertIsFocused()
        press(Key.DirectionCenter)
        ui.mainClock.advanceTimeBy(400)
        ui.onNodeWithContentDescription("Pause").assertIsFocused()
        press(Key.DirectionCenter)
        assertFalse(library.player.playWhenReady)
        val position = library.player.currentPosition
        press(Key.DirectionUp)
        ui.onNodeWithText("Seek").assertIsFocused()
        press(Key.DirectionCenter)
        val seek = ui.onNodeWithText("Select to seek").assertIsFocused()
        seek.performKeyInput { pressKey(Key.DirectionRight) }
        assertEquals(position, library.player.currentPosition)
        seek.performKeyInput { pressKey(Key.DirectionCenter) }
        ui.waitForIdle()
        assertEquals(position + 5000, library.player.currentPosition)
        ui.onNodeWithText("Seek").assertIsFocused()
        press(Key.DirectionDown)
        ui.onNodeWithContentDescription("Play").assertIsFocused()
        val first = library.occurrence.value
        press(Key.DirectionLeft)
        ui.onNodeWithContentDescription("Previous").assertIsFocused()
        press(Key.DirectionCenter)
        ui.waitForIdle()
        assertEquals(first, library.occurrence.value)
        assertEquals(0L, library.player.currentPosition)
        assertFalse(library.player.playWhenReady)
        ui.onNodeWithContentDescription("Previous").assertIsFocused()
        press(Key.DirectionRight)
        ui.onNodeWithContentDescription("Play").assertIsFocused()
        press(Key.DirectionRight)
        ui.onNodeWithContentDescription("Next").assertIsFocused()
        press(Key.DirectionCenter)
        assertEquals("2", library.current?.id)
        ui.mainClock.advanceTimeBy(400)
        press(Key.DirectionLeft)
        ui.onNodeWithContentDescription("Play").assertIsFocused()
        press(Key.DirectionCenter)
        awaitPlayback(library) { library.player.isPlaying && "start:2" in server.events }
        val second = library.occurrence.value
        ui.runOnIdle { library.seekPosition(5000) }
        awaitPlayback(library) { library.player.isPlaying && library.player.currentPosition >= 5000L }
        ui.runOnIdle {
            assertTrue(library.mediaKey(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PREVIOUS)))
            assertTrue(library.mediaKey(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PREVIOUS)))
            assertEquals(0L, library.player.currentPosition)
        }
        awaitPlayback(library) { library.player.isPlaying && library.player.currentPosition > 0L }
        assertEquals(second, library.occurrence.value)
        assertEquals("2", library.current?.id)
        assertTrue(server.counted.isEmpty())
        assertTrue(requests.containsAll(listOf("/dn/api/v3/stream/local/1", "/dn/api/v3/stream/local/2")))
        assertEquals(listOf("start:1", "stop:1", "start:2"), server.events.filterNot { it.startsWith("progress:") })
        downTo("Full queue", 6)
        press(Key.DirectionCenter)
        ui.onNodeWithText("2 of 2").assertIsDisplayed()
        ui.onNodeWithText("Next").assertIsFocused()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.mainClock.advanceTimeBy(400)
        ui.onNodeWithContentDescription("Pause").assertIsFocused()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("Now Playing").assertIsFocused()
        ui.onNodeWithText("2 in library · 0 new").assertIsDisplayed()
        awaitNaturalEnd(library) { "stop:2" in server.events }
        assertEquals(listOf("2"), server.counted)
        assertEquals(1, server.events.count { it == "stop:2" })
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneSwipeDownOnQueueRowsReturnsOnlyFromTopAndLeavesGripsAlone() {
        val songs = (1..28).map { app.otohari.core.Track("$it", "Song $it", "Band", "Record", "record", 12.0) }
        lateinit var library: LibraryPlayer
        launchLibrary(false) { library = it }
        awaitPlayback(library) { library.savedQueues.value != null }
        ui.runOnIdle {
            library.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "On the road", songs.size),
                app.otohari.core.QueueSnapshot(songs, 0, 2400, 0, null))
        }
        ui.waitForIdle()
        expandPlayer()
        ui.onNodeWithContentDescription("Track position").performTouchInput {
            swipe(center, center.copy(y = center.y - 160f), 220)
        }
        ui.onNodeWithText("On the road").assertIsDisplayed()
        dragGrip("2 · Song 2", "4 · Song 4")
        ui.onNodeWithContentDescription("Move track 4 · Song 2").assertIsDisplayed()
        fun pull(title: String) {
            ui.onNodeWithText(title).performTouchInput {
                swipe(center, center.copy(y = center.y + 240f), 280)
            }
            ui.waitForIdle()
        }
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(2)
        pull("Song 5")
        ui.onNodeWithText("Song 1").assertIsDisplayed()
        ui.onNodeWithText("On the road").assertIsDisplayed()
        pull("Song 3")
        ui.onNodeWithText("On the road").assertDoesNotExist()
        ui.onNodeWithContentDescription("Track position").assertIsDisplayed()
        assertEquals(2400L, library.player.currentPosition)
        assertFalse(library.player.playWhenReady)
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w340dp-h418dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneSwipeScrollsShortPlayerBeforeOpeningQueue() = shortPlayerQueue(false)

    @Test @Config(qualifiers = "w740dp-h330dp-land-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneSwipeScrollsWideControlsBeforeOpeningQueue() = shortPlayerQueue(true)

    private fun shortPlayerQueue(wide: Boolean) {
        capturePhone = captureDirectory != null
        val library = pausedPagedQueue(false)
        expandPlayer()
        ui.mainClock.advanceTimeBy(400)
        val viewport = ui.onNode(hasScrollAction() and hasAnyDescendant(hasContentDescription("Track position")))
        fun upFromBottom() {
            ui.onRoot().performTouchInput {
                val start = center.copy(x = width * (if (wide) .75f else .5f), y = height * .93f)
                swipe(start, start.copy(y = height * .57f), 360)
            }
            ui.mainClock.advanceTimeBy(500)
            ui.waitForIdle()
        }
        viewport.assertExists()
        upFromBottom()
        ui.onNodeWithContentDescription("Back to music").assertIsDisplayed()
        val scroll = viewport.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange]
        assertTrue(scroll.maxValue() > 0 && scroll.value() == scroll.maxValue())
        capture(if (wide) "wide-player-after-scroll" else "short-player-after-scroll")
        // A second upward drag at the end of the player opens Queue.
        upFromBottom()
        ui.waitForIdle()
        ui.onNodeWithText("Earlier").assertIsDisplayed()
        assertEquals(2400L, library.player.currentPosition)
        assertFalse(library.player.playWhenReady)
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneSwipeSeparatesScrubbingDialTurnsAndQueueNavigation() {
        capturePhone = captureDirectory != null
        val library = pausedPagedQueue(false)
        expandPlayer()
        ui.mainClock.advanceTimeBy(400)
        fun scrub() = ui.onNodeWithContentDescription("Track position")
        scrub().performTouchInput {
            swipe(center.copy(x = width * .2f), center.copy(x = width * .67f), 300)
        }
        ui.waitForIdle()
        val paused = library.player.currentPosition
        assertTrue("Scrub to two thirds, got $paused", paused in 7500L..8500L)
        scrub().performTouchInput { swipe(center, center.copy(y = center.y - 140f), 220) }
        ui.waitForIdle()
        // A vertical swipe on the seek rail still opens Queue without changing position.
        ui.onNodeWithText("Earlier").assertIsDisplayed()
        assertEquals(paused, library.player.currentPosition)
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.mainClock.advanceTimeBy(500)
        ui.runOnIdle {
            library.preferences.saveGrid(app.otohari.core.LayoutTarget.PhonePortrait,
                app.otohari.core.PlayerGrid.record(false, false))
            library.setVolume(50)
        }
        ui.mainClock.advanceTimeBy(500)
        ui.onNodeWithContentDescription("Volume").performTouchInput {
            swipe(center.copy(x = width * .8f), center.copy(x = width * .8f, y = center.y - 120f), 350)
        }
        ui.waitForIdle()
        ui.onNodeWithContentDescription("Volume").assertIsDisplayed()
        ui.onNodeWithText("Earlier").assertDoesNotExist()
        assertTrue(library.preferences.volume.value < 50)
        assertEquals(paused, library.player.currentPosition)
        ui.onRoot().performTouchInput {
            swipe(center.copy(y = height * .94f), center.copy(y = height * .65f), 240)
        }
        ui.waitForIdle()
        ui.onNodeWithText("Earlier").assertIsDisplayed()
        assertEquals(paused, library.player.currentPosition)
        assertFalse(library.player.playWhenReady)
        assertTrue(server.events.isEmpty())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneSeeksLoadedQueueWithoutPlayingAndHandlesMissingLengths() {
        val audio = wave()
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        val track = runBlocking { account.discover() }.single().tracks.first()
        val label = app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Test", 2)
        lateinit var library: LibraryPlayer
        launchLibrary(television = false, rememberQueue = true) { owner ->
            library = owner
            serveAudio(owner, audio, requests)
        }
        ui.waitForIdle()
        awaitPlayback(library) { library.savedQueues.value != null }
        ui.runOnIdle {
            library.preferences.setStartScreen(app.otohari.core.StartScreen.Player)
            library.load(label, app.otohari.core.QueueSnapshot(
                listOf(track, track.copy(id = "2", durationSeconds = null)), 0, 1000, 0, null))
            generation++
        }
        ui.waitForIdle()
        awaitPlayback(library) { library.current != null }
        ui.mainClock.advanceTimeBy(400)
        ui.onNodeWithContentDescription("Track position").performTouchInput { click(center) }
        ui.waitForIdle()
        assertTrue(library.player.currentPosition in 5500L..6500L)
        ui.onNodeWithContentDescription("Previous").performTouchInput { click() }
        ui.waitForIdle()
        assertEquals(0L, library.player.currentPosition)
        ui.onNodeWithContentDescription("Track position").performTouchInput { click(center) }
        ui.waitForIdle()
        ui.runOnIdle {
            library.mediaKey(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD))
            assertEquals(11999L, library.player.currentPosition)
            library.player.seekToNextMediaItem()
        }
        ui.mainClock.advanceTimeBy(500)
        assertEquals("2", library.current?.id)
        assertFalse(library.seekable)
        ui.onNodeWithContentDescription("Track position").assertDoesNotExist()
        ui.runOnIdle {
            library.mediaKey(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD))
            assertEquals(0L, library.player.currentPosition)
        }
        assertFalse(library.player.playWhenReady)
        assertTrue(requests.isEmpty())
        assertTrue(server.events.isEmpty())
    }

    @Test
    fun remotePreviousRestartsThenSkipsWithoutStartingTheSavedQueue() {
        val account = runBlocking { server.client().link("TV") {} }
        val song = runBlocking { account.discover() }.single().tracks.first()
        val label = app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Test", 2)
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        val audio = wave()
        ui.setContent { }
        val library = ui.runOnIdle { LibraryPlayer(ui.activity, account, rememberQueue = false) }
        fun previous() {
            assertTrue(library.mediaKey(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PREVIOUS)))
            assertTrue(library.mediaKey(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PREVIOUS)))
        }
        try {
            ui.runOnIdle {
                serveAudio(library, audio, requests)
                // Two occurrences of the same recording must still be navigable.
                val tracks = listOf(song, song)
                library.load(label, app.otohari.core.QueueSnapshot(tracks, 1, 3001, 0, null))
                val occurrence = library.occurrence.value
                previous()
                assertEquals(1, library.player.currentMediaItemIndex)
                assertEquals(occurrence, library.occurrence.value)
                assertEquals(0L, library.player.currentPosition)
                previous()
                assertEquals(0, library.player.currentMediaItemIndex)
                library.seekPosition(2000)
                previous()
                assertEquals(0L, library.player.currentPosition)
                library.load(label, app.otohari.core.QueueSnapshot(tracks, 0, 3000, 2, null))
                previous()
                assertEquals(1, library.player.currentMediaItemIndex)
                library.seekPosition(3000)
                previous()
                assertEquals(0, library.player.currentMediaItemIndex)
                assertFalse(library.player.playWhenReady)
            }
            assertTrue(requests.isEmpty())
            assertTrue(server.events.isEmpty())
        } finally {
            ui.runOnIdle { library.release() }
        }
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneSeeksBeforePrepareThroughTheSpeakerWrapper() {
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        val song = runBlocking { account.discover() }.single().tracks.first()
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        ui.setContent { }
        ui.runOnIdle {
            val library = LibraryPlayer(ui.activity, account, rememberQueue = false)
            try {
                // Like PhoneSpeakers, keep the forwarding player even on local output.
                val routed = object : androidx.media3.common.ForwardingSimpleBasePlayer(library.player) {}
                ReflectionHelpers.setField(library, "engine", routed)
                serveAudio(library, wave(), requests)
                library.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Test", 2),
                    app.otohari.core.QueueSnapshot(listOf(song, song), 1, 4000, 0, null))
                assertTrue(library.seekable)
                assertFalse(routed.isCommandAvailable(androidx.media3.common.Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
                library.seekPosition(9000)
                assertEquals(9000L, routed.currentPosition)
                library.previous()
                assertEquals(0L, routed.currentPosition)
                assertEquals(1, routed.currentMediaItemIndex)
                assertFalse(routed.playWhenReady)
                assertEquals(androidx.media3.common.Player.STATE_IDLE, routed.playbackState)
                assertTrue(requests.isEmpty())
                assertTrue(server.events.isEmpty())
            } finally { library.release() }
        }
    }

    @Test
    fun remoteSeeksRestoredQueueBeforeStartingStream() = remoteSeekRestored(false)

    @Test @Config(qualifiers = "w1280dp-h720dp-land-television-mdpi")
    fun remoteLayoutCaptionsFollowCommittedSeekAndSurviveRestart() = remoteSeekRestored(true)

    private fun remoteSeekRestored(custom: Boolean) {
        val audio = wave()
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        val account = runBlocking { server.client().link("TV") {} }
        val song = runBlocking { account.discover() }.single().tracks.first()
        lateinit var library: LibraryPlayer
        launchLibrary(television = true, rememberQueue = true) { owner ->
            library = owner
            serveAudio(owner, audio, requests)
        }
        ui.waitForIdle()
        awaitPlayback(library) { library.savedQueues.value != null }
        ui.runOnIdle {
            library.preferences.setStartScreen(app.otohari.core.StartScreen.Player)
            if (custom) library.preferences.saveGrid(app.otohari.core.LayoutTarget.TV, captionGrid())
            library.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Test", 2),
                app.otohari.core.QueueSnapshot(listOf(song, song), 1, 2000, 0, null))
            library.checkpoint()
            generation++
        }
        ui.waitForIdle()
        awaitPlayback(library) { library.current != null }
        ui.mainClock.advanceTimeBy(400)
        assertEquals(1, library.player.currentMediaItemIndex)
        assertEquals(12000L, library.duration)
        assertTrue(library.seekable)
        if (custom) {
            ui.onNodeWithText(song.title + " · 2/2").assertIsDisplayed()
            ui.onNodeWithText("0:02 of 0:12 · 0:10 left").assertIsDisplayed()
        }
        ui.onNodeWithContentDescription("Play").assertIsFocused()
        press(Key.DirectionUp)
        ui.onNodeWithText("Seek").assertIsFocused()
        press(Key.DirectionCenter)
        val seek = ui.onNodeWithText("Select to seek").assertIsFocused()
        seek.performKeyInput { pressKey(Key.DirectionRight) }
        assertEquals(2000L, library.player.currentPosition)
        if (custom) ui.onNodeWithText("0:02 of 0:12 · 0:10 left").assertIsDisplayed()
        seek.performKeyInput { pressKey(Key.DirectionCenter) }
        ui.waitForIdle()
        assertEquals(7000L, library.player.currentPosition)
        if (custom) {
            ui.mainClock.advanceTimeBy(400)
            ui.onNodeWithText("0:07 of 0:12 · 0:05 left").assertIsDisplayed()
        }
        ui.runOnIdle { generation++ }
        ui.waitForIdle()
        awaitPlayback(library) { library.current != null }
        ui.mainClock.advanceTimeBy(400)
        assertEquals(1, library.player.currentMediaItemIndex)
        assertEquals(7000L, library.player.currentPosition)
        assertFalse(library.player.playWhenReady)
        if (custom) ui.onNodeWithText("0:07 of 0:12 · 0:05 left").assertIsDisplayed()
        assertTrue(requests.isEmpty())
        assertTrue(server.events.isEmpty())
        ui.onNodeWithContentDescription("Play").assertIsFocused()
        press(Key.DirectionCenter)
        awaitPlayback(library) { library.player.isPlaying && "start:1" in server.events }
        assertTrue(library.player.currentPosition >= 7000L)
        assertEquals(1, server.events.count { it == "start:1" })
        assertTrue(requests.contains("/dn/api/v3/stream/local/1"))
    }


    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneVisualShortcutRestoresTheLayout() = visualShortcut(false, true)

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneVisualLongPressChangesStyleWithoutResizingThePlayer() {
        val song = app.otohari.core.Track("1", "Midnight Lines", "Mira", "Night Signals", "record01", 12.0)
        server.sampleCovers["record01"] = sampleCover(0)
        lateinit var library: LibraryPlayer
        launchLibrary(television = false, rememberQueue = true) { library = it }
        awaitPlayback(library) { library.savedQueues.value != null }
        ui.runOnIdle {
            library.preferences.setVisualizer(Visualizer.None)
            library.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Test", 1),
                app.otohari.core.QueueSnapshot(listOf(song), 0, 2000, 0, null))
        }
        expandPlayer()
        fun geometry() = listOf("Back to music", "Track position", "More actions").map {
            ui.onNodeWithContentDescription(it).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        }
        val before = geometry()
        capture("player-visual-before")
        ui.onNodeWithContentDescription("More actions").performClick()
        ui.onNodeWithText("Audio").performClick()
        ui.onNodeWithText("Playback visualizer").performScrollTo().assertIsDisplayed()
        capture("player-visual-controls")
        ui.onNodeWithText("Playback visualizer").performClick()
        ui.onNodeWithText("Solar Storm").performScrollTo().performClick()
        ui.waitForIdle()
        assertEquals(Visualizer.CoronaHalo, library.preferences.visualizer.value)
        assertEquals(before, geometry())
        fun hold(label: String) {
            ui.onNodeWithText(label).assertDoesNotExist()
            ui.onNodeWithContentDescription(label).performTouchInput { longClick() }
            ui.onNodeWithText("Use layout or cover").assertIsDisplayed()
        }
        capture("player-visual-after")
        hold("Solar Storm")
        fun verifyPreviews(styles: List<Visualizer>) {
            ui.waitUntil(5_000) {
                ui.onAllNodesWithTag("visual-preview", useUnmergedTree = true).fetchSemanticsNodes().size == styles.size
            }
            for (style in styles) ui.onNodeWithText(style.title).assertExists()
        }
        verifyPreviews(Visualizer.immersive)
        capture("player-visual-styles")
        ui.onNodeWithText("Color & motion").performClick()
        ui.onNodeWithText("Motion speed").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Color & motion").performScrollTo().performClick()
        ui.onNodeWithText("Peak Parade").assertDoesNotExist()
        ui.onNodeWithText("Old School").performClick()
        verifyPreviews(Visualizer.oldSchool)
        capture("player-visual-old-school")
        ui.onNodeWithText("Silk Current").assertDoesNotExist()
        ui.onNodeWithText("Twin VU").performScrollTo().performClick()
        assertEquals(Visualizer.TwinVU, library.preferences.visualizer.value)
        assertEquals(before, geometry())
        hold("Twin VU")
        ui.onNodeWithText("Vector Scope").assertExists()
        ui.onNodeWithText("Immersive").performClick()
        for (style in Visualizer.entries.filter { it.disc || it.cassette || it.turntable })
            ui.onNodeWithText(style.title).assertDoesNotExist()
        ui.onNodeWithText("Prism Palace").performScrollTo().performClick()
        assertEquals(Visualizer.Kaleidoscope, library.preferences.visualizer.value)
        assertEquals(before, geometry())
        hold("Prism Palace")
        ui.onNodeWithText("Use layout or cover").performClick()
        assertEquals(before, geometry())
        assertEquals(Visualizer.None, library.preferences.visualizer.value)
        assertEquals(Visualizer.Kaleidoscope, library.preferences.lastSignal)
        assertFalse(library.player.playWhenReady)
        assertEquals(2000L, library.player.currentPosition)
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneVisualWithoutArtworkReturnsToCustomControls() = visualShortcut(false, false)

    @Test @Config(qualifiers = "w1280dp-h720dp-land-television-mdpi")
    fun remoteVisualWithoutArtworkReturnsToCustomControls() = visualShortcut(true, false)

    private fun visualShortcut(tv: Boolean, withArt: Boolean) {
        capturePhone = !tv
        val base = requireNotNull(app.otohari.core.PlayerGrid.decode("""{"format":"droppedneedle-player-layout","version":3,"sections":[
            {"id":"player-artwork","title":"","preview":true,"grid":{"x":2,"y":1,"w":26,"h":22}},
            {"id":"player-title","title":"","preview":true,"grid":{"x":2,"y":24,"w":26,"h":5}},
            {"id":"player-toggle","title":"","preview":true,"grid":{"x":6,"y":30,"w":7,"h":7}},
            {"id":"player-levels","title":"","preview":true,"grid":{"x":17,"y":30,"w":7,"h":7}}
        ]}"""))
        val layout = if (withArt) base else requireNotNull(base.removing(app.otohari.core.PlayerField.Artwork))
        val target = if (tv) app.otohari.core.LayoutTarget.TV else app.otohari.core.LayoutTarget.PhonePortrait
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        val song = app.otohari.core.Track("1", "Midnight Lines", "Mira", "Night Signals", "record01", 12.0)
        server.sampleCovers["record01"] = sampleCover(0)
        lateinit var library: LibraryPlayer
        launchLibrary(television = tv, rememberQueue = true) { owner ->
            library = owner
            serveAudio(owner, wave(), requests)
        }
        awaitPlayback(library) { library.savedQueues.value != null }
        ui.runOnIdle {
            library.preferences.saveGrid(target, layout)
            library.preferences.setStartScreen(app.otohari.core.StartScreen.Player)
            library.preferences.setVisualizer(Visualizer.None)
            library.preferences.rememberSignal(Visualizer.CoronaHalo)
            library.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Test", 1),
                app.otohari.core.QueueSnapshot(listOf(song), 0, 2000, 0, null))
            library.checkpoint()
            generation++
        }
        ui.waitForIdle()
        awaitPlayback(library) { library.current != null }
        ui.mainClock.advanceTimeBy(400)
        fun toggle() {
            val button = ui.onNodeWithContentDescription("Playback visualizer").assertIsDisplayed()
            if (tv) {
                press(Key.DirectionRight)
                button.assertIsFocused()
                press(Key.DirectionCenter)
            } else button.performClick()
        }
        toggle()
        if (withArt) {
            ui.onNodeWithText(song.title).assertIsDisplayed()
            assertEquals(Visualizer.CoronaHalo, library.preferences.visualizer.value)
            toggle()
        } else {
            ui.onNodeWithContentDescription("Next visualizer style · Solar Storm").assertIsDisplayed()
            if (tv) {
                ui.onNodeWithText("Close").assertIsFocused()
                press(Key.DirectionRight)
                press(Key.DirectionCenter)
                press(Key.DirectionLeft)
            } else {
                ui.waitUntil(5_000) {
                    ui.onAllNodes(hasText("♫"), useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
                }
                capture("phone-visual-paused")
                ui.onNodeWithContentDescription("Solar Storm").performTouchInput { longClick() }
                ui.onNodeWithText("Use layout or cover").assertDoesNotExist()
                ui.onNodeWithText("Old School").performClick()
                ui.onNodeWithText("Vector Scope").performScrollTo().performClick()
                ui.onNodeWithContentDescription("Next visualizer style · Vector Scope").assertIsDisplayed()
                ui.onNodeWithContentDescription("Vector Scope").performTouchInput { longClick() }
                ui.onNodeWithText("Immersive").performClick()
                ui.onNodeWithText("Solar Storm").performScrollTo().performClick()
                ui.onNodeWithContentDescription("Next visualizer style · Solar Storm").performClick()
            }
            ui.onNodeWithContentDescription("Next visualizer style · Glass Garden").assertIsDisplayed()
            if (tv) press(Key.DirectionCenter) else ui.onNodeWithText("Close").performClick()
            toggle()
            ui.onNodeWithContentDescription("Next visualizer style · Glass Garden").assertIsDisplayed()
            ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        }
        ui.onNodeWithText(song.title).assertIsDisplayed()
        ui.onNodeWithContentDescription("Playback visualizer").assertIsDisplayed()
        assertEquals(Visualizer.None, library.preferences.visualizer.value)
        assertEquals(layout.tiles, library.preferences.grids.value.getValue(target).tiles)
        assertFalse(library.player.playWhenReady)
        assertTrue(requests.isEmpty())
    }

    @Test @Config(qualifiers = "w1280dp-h720dp-land-television-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun remoteQueueShowsSourceTotalOnRestoredLayoutWithoutFetchingAhead() {
        capturePhone = true // Render the activity's TV palette as well as its remote controls.
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        val song = app.otohari.core.Track("1", "Midnight Lines", "Mira", "Night Signals", "record01", 12.0)
        server.sampleCovers["record01"] = sampleCover(0)
        lateinit var library: LibraryPlayer
        launchLibrary(television = true, rememberQueue = true) { owner ->
            library = owner
            serveAudio(owner, wave(), requests)
        }
        awaitPlayback(library) { library.savedQueues.value != null }
        ui.runOnIdle {
            library.preferences.saveGrid(app.otohari.core.LayoutTarget.TV, captionGrid())
            library.preferences.setStartScreen(app.otohari.core.StartScreen.Player)
            library.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Test", 8),
                app.otohari.core.QueueSnapshot(List(8) { song }, 1, 2000, 0,
                    app.otohari.core.Continuation("page-two", false, false, null,
                        extent = app.otohari.core.QueueExtent.of(8, 500))))
            library.checkpoint()
            generation++
        }
        ui.waitForIdle()
        awaitPlayback(library) { library.current != null }
        ui.mainClock.advanceTimeBy(400)
        ui.onNodeWithText("Midnight Lines · 2/500").assertIsDisplayed()
        ui.onNodeWithText("0:02 of 0:12 · 0:10 left").assertIsDisplayed()
        ui.onNodeWithContentDescription("Play").assertIsFocused()
        ui.waitUntil(5_000) {
            ui.onAllNodes(hasText("♫"), useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
        }
        capture("queue-total-tv")
        assertTrue(requests.isEmpty())
        assertTrue(server.pageReads.isEmpty())
        assertEquals(8, library.queue.size)
        assertEquals(492, library.remainingSongs.value)
        assertFalse(library.player.playWhenReady)
    }

    private fun captionGrid() = requireNotNull(app.otohari.core.PlayerGrid.decode("""{"format":"droppedneedle-player-layout","version":3,"sections":[
        {"id":"player-artwork","title":"","preview":true,"grid":{"x":0,"y":3,"w":14,"h":34},"artworkStyle":"turntable","deckDesign":"listening-room","armDesign":"listening-room"},
        {"id":"player-text","title":"","preview":true,"grid":{"x":15,"y":8,"w":14,"h":5},"template":"{title} · {position}/{count}","infoStyle":"sleeve","textSize":"large"},
        {"id":"player-text-2","title":"","preview":true,"grid":{"x":15,"y":14,"w":14,"h":4},"template":"{elapsed} of {duration} · {remaining} left","maxLines":0},
        {"id":"player-timeline","title":"","preview":true,"grid":{"x":15,"y":19,"w":14,"h":5},"showElapsed":false,"showDuration":false,"controlColorMode":"custom","controlIndicatorColor":"#ffb550"},
        {"id":"player-transport","title":"","preview":true,"grid":{"x":15,"y":26,"w":14,"h":6},"buttonStyle":"push"}
    ]}"""))

    @Test @Config(qualifiers = "w1280dp-h720dp-land-television-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun remoteLayoutPlaysFromFocusedTransportWithLiveCaptions() {
        capturePhone = true // Render the activity's TV palette as well as its remote controls.
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        val song = app.otohari.core.Track("1", "Midnight Lines", "Mira", "Night Signals", "record01", 12.0)
        server.sampleCovers["record01"] = sampleCover(0)
        lateinit var library: LibraryPlayer
        launchLibrary(television = true, rememberQueue = true) { owner ->
            library = owner
            serveAudio(owner, wave(), requests)
        }
        awaitPlayback(library) { library.savedQueues.value != null }
        ui.runOnIdle {
            library.preferences.saveGrid(app.otohari.core.LayoutTarget.TV, captionGrid())
            library.preferences.setStartScreen(app.otohari.core.StartScreen.Player)
            library.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Test", 2),
                app.otohari.core.QueueSnapshot(listOf(song, song), 1, 2000, 0, null))
            library.checkpoint()
            generation++
        }
        ui.waitForIdle()
        awaitPlayback(library) { library.current != null }
        ui.mainClock.advanceTimeBy(400)
        ui.onNodeWithText("Midnight Lines · 2/2").assertIsDisplayed()
        ui.onNodeWithText("0:02 of 0:12 · 0:10 left").assertIsDisplayed()
        ui.onNodeWithContentDescription("Play").assertIsFocused()
        val artwork = ui.onNodeWithText("Artwork").fetchSemanticsNode().boundsInRoot
        val timer = ui.onNodeWithText("Sleep timer").fetchSemanticsNode().boundsInRoot
        assertTrue("TV controls need a visible gap", timer.left > artwork.right)
        ui.waitUntil(5_000) {
            ui.onAllNodes(hasText("♫"), useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
        }
        capture("tv-captions")
        assertTrue(requests.isEmpty())
        press(Key.DirectionCenter)
        awaitPlayback(library) { library.player.isPlaying && "start:1" in server.events }
        assertTrue(requests.contains("/dn/api/v3/stream/local/1"))
        awaitPlayback(library) { library.player.currentPosition >= 3100L }
        ui.mainClock.advanceTimeBy(400)
        ui.onNodeWithText("0:02 of 0:12 · 0:10 left").assertDoesNotExist()
        ui.onNodeWithText("of 0:12", substring = true).assertIsDisplayed()
    }

    @Test
    fun leavingTVDiscardsDelayedMixEvenAfterReturning() {
        val account = runBlocking { server.client().link("TV") {} }
        val home = app.otohari.home.HomeModel(ui.activity.getSharedPreferences("test-mix", 0))
        val song = runBlocking { home.connect(account); account.discover() }.single().tracks.first()
        val artist = "12345678-1234-4234-8234-123456789012"
        home.saveMix(app.otohari.core.LibraryMix("Evening", app.otohari.core.MixMode.Artists,
            listOf(app.otohari.core.MixSeed(artist, "Band", "Band", artist))))
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        val library = LibraryPlayer(ui.activity, account, rememberQueue = false)
        serveAudio(library, wave(), requests)
        library.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Original", 1),
            app.otohari.core.QueueSnapshot(listOf(song), 0, 2000, 0, null))
        var closed = false
        ui.setContent {
            DisposableEffect(library) { onDispose { library.release() } }
            MaterialTheme {
                Column(Modifier.fillMaxSize()) {
                    MixBuilder(account, library, home, true, { error("Sign-out") }, {}) { closed = true }
                }
            }
        }
        fun playMix() {
            ui.onNodeWithText("Play").performScrollTo().requestFocus()
            press(Key.DirectionCenter)
        }
        playMix()
        ui.waitUntil(3000) { server.plans.get() == 1 }
        ui.runOnIdle {
            library.leaveTelevision()
            library.enterTelevision()
            server.finishMix()
        }
        ui.waitUntil(3000) { ui.onAllNodesWithText("Play").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(song, library.current)
        assertEquals(2000L, library.player.currentPosition)
        assertFalse(library.player.playWhenReady)
        assertFalse(closed)
        assertTrue(requests.isEmpty())
        assertTrue(server.events.isEmpty())

        playMix()
        awaitPlayback(library) { library.player.isPlaying && "start:2" in server.events }
        assertTrue(closed)
        assertEquals("Late mix", library.current?.title)
        assertEquals(2, server.plans.get())
        assertEquals(listOf("start:2"), server.events.filter { it.startsWith("start:") })
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun focusLossDiscardsDelayedStartAndHonorsPauseDuringInterruption() {
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        val song = runBlocking { account.discover() }.single().tracks.first()
        val library = LibraryPlayer(ui.activity, account, rememberQueue = false, background = true)
        val manager = ui.activity.application.getSystemService(AudioManager::class.java)
        val audio = org.robolectric.Shadows.shadowOf(manager)
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        serveAudio(library, wave(), requests)
        try {
            library.play(listOf(song), 0)
            awaitPlayback(library) { library.player.isPlaying && "start:1" in server.events }
            val listener = requireNotNull(audio.lastAudioFocusRequest.listener)
            val request = library.requestPlay()
            listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
            awaitPlayback(library) { !library.player.isPlaying }
            assertTrue(library.player.playWhenReady)
            assertFalse("A delayed mix must not take focus back", library.acceptPlay(request))
            listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
            awaitPlayback(library) { library.player.isPlaying }
            listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
            awaitPlayback(library) { !library.player.isPlaying }
            library.mediaKey(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE))
            listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
                .idleFor(500, java.util.concurrent.TimeUnit.MILLISECONDS)
            assertFalse(library.player.playWhenReady)
            assertFalse(library.player.isPlaying)
            assertEquals(song, library.current)
            assertEquals(listOf("start:1"), server.events.filter { it.startsWith("start:") })
            assertEquals(1, requests.size)
        } finally { library.release() }
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun sleepDeadlinePassedDuringFocusLossPreventsAutomaticResume() {
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        val song = runBlocking { account.discover() }.single().tracks.first()
        val library = LibraryPlayer(ui.activity, account, rememberQueue = false, background = true)
        val audio = org.robolectric.Shadows.shadowOf(ui.activity.application.getSystemService(AudioManager::class.java))
        serveAudio(library, wave(), java.util.concurrent.CopyOnWriteArrayList())
        try {
            library.play(listOf(song), 0)
            for (finish in listOf(false, true)) {
                awaitPlayback(library) { library.player.isPlaying && "start:1" in server.events }
                library.sleep.start(1, minutes = true, finish = finish)
                val listener = requireNotNull(audio.lastAudioFocusRequest.listener)
                listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
                awaitPlayback(library) { !library.player.isPlaying }
                assertTrue(library.player.playWhenReady)
                listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
                awaitPlayback(library) { library.player.isPlaying }
                assertNotNull(library.sleep.label.value)
                listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
                awaitPlayback(library) { !library.player.isPlaying }
                org.robolectric.shadows.ShadowSystemClock.simulateDeepSleep(java.time.Duration.ofSeconds(61))
                listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
                awaitPlayback(library) {
                    library.player.playbackSuppressionReason == androidx.media3.common.Player.PLAYBACK_SUPPRESSION_REASON_NONE
                }
                assertFalse("Expired timer resumed with finish=$finish", library.player.playWhenReady)
                assertFalse(library.player.isPlaying)
                assertNull(library.sleep.label.value)
                library.resume()
            }
            awaitPlayback(library) { library.player.isPlaying }
            assertEquals(listOf("start:1"), server.events.filter { it.startsWith("start:") })
        } finally { library.release() }
    }

    @Test
    fun sleepDeadlineCancelsPendingPreviewAndLookupEvenWithQueueAlreadyPaused() {
        server.offerSample = true
        server.includeSuggestion = true
        val account = runBlocking { server.client().link("TV") {} }
        val mix = requireNotNull(runBlocking { account.discover() }.single().mix)
        val sample = requireNotNull(mix.entries.last().sample)
        val library = LibraryPlayer(ui.activity, account, rememberQueue = false)
        try {
            library.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Saved", 1),
                app.otohari.core.QueueSnapshot(mix.tracks, 0, 2000, 0, null))
            library.sleep.start(1, minutes = true, finish = true)
            library.preview.open(sample)
            awaitPlayback(library) { server.sampleRequests.get() == 1 }
            val request = library.requestPlay()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
                .idleFor(61, java.util.concurrent.TimeUnit.SECONDS)
            assertNull(library.sleep.label.value)
            server.finishSample(wave())
            assertNull(library.preview.status.value)
            assertFalse(library.acceptPlay(request))
            assertEquals(2000L, library.player.currentPosition)
            assertFalse(library.player.playWhenReady)
            assertTrue(server.events.isEmpty())
        } finally { library.release() }
    }

    @Test fun signalPathKeepsOriginalRequestAfterConversionIsDeclined() {
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        val library = LibraryPlayer(ui.activity, account, rememberQueue = false)
        try {
            val quality = app.otohari.core.StreamQuality(app.otohari.core.Codec.MP3, 320)
            library.preferences.set(false, quality)
            library.preferences.set(true, quality)
            val transport = ReflectionHelpers.getField<OkHttpClient>(library, "http")
            val calls = java.util.concurrent.CopyOnWriteArrayList<String>()
            val audio = wave()
            ReflectionHelpers.setField(library, "http", transport.newBuilder().addInterceptor { chain ->
                val req = chain.request()
                check(req.url.host == "music.example" && req.url.encodedPath == "/dn/api/v3/stream/local/1")
                val response = Response.Builder().protocol(Protocol.HTTP_1_1).request(req)
                calls.add(req.url.queryParameter("format") ?: "original")
                if (req.url.queryParameter("format") == "mp3") {
                    response.code(409).message("Conversion declined").body(ByteArray(0).toResponseBody()).build()
                } else {
                    response.code(200).message("OK").header("Accept-Ranges", "bytes")
                        .header("Content-Length", audio.size.toString()).header("Content-Type", "audio/wav")
                        .body(audio.toResponseBody("audio/wav".toMediaType())).build()
                }
            }.build())
            library.play(listOf(app.otohari.core.Track("1", "Personal", "Band", "Record", "record", 12.0)), 0)
            awaitPlayback(library) { library.player.isPlaying && library.streamInfo != null }
            assertEquals(listOf("mp3", "raw"), calls.take(2))
            library.preferences.set(false, app.otohari.core.StreamQuality())
            library.preferences.set(true, app.otohari.core.StreamQuality())
            assertEquals("Original stream", library.streamInfo?.source)
            assertEquals("MP3 · 320 kbps", library.streamInfo?.delivery?.requested)
            assertEquals("Original after conversion declined", library.streamInfo?.delivery?.response)
        } finally { library.release() }
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun conversionRecoversDailyMixLengthForSeekingAndPausedRestore() {
        server.discoverDocument = """{"sections":[{"key":"daily_mixes","content":{"shape":"mixes","mixes":[
            {"id":"slot","name":"Morning","tracks":[{"local_track_id":"1","title":"Morning song",
            "artist_name":"Band","file_format":"flac"}]}]}}]}"""
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        val song = requireNotNull(runBlocking { account.discover() }.single().mix).tracks.single()
        assertNull(song.durationSeconds)
        val owner = "test." + "b".repeat(64)
        val library = LibraryPlayer(ui.activity, account, rememberQueue = true)
        try {
            library.connectQueue(owner)
            val profile = app.otohari.core.StreamQuality(app.otohari.core.Codec.MP3, 320)
            library.preferences.set(false, profile)
            library.preferences.set(true, profile)
            val transport = ReflectionHelpers.getField<OkHttpClient>(library, "http")
            val calls = java.util.concurrent.CopyOnWriteArrayList<okhttp3.HttpUrl>()
            // Simulate a pipe with a full-length WAV header and just the first 12s buffered.
            val audio = wave()
            ByteBuffer.wrap(audio).order(ByteOrder.LITTLE_ENDIAN).apply {
                putInt(4, 90 * 88200 + 36)
                putInt(40, 90 * 88200)
            }
            ReflectionHelpers.setField(library, "http", transport.newBuilder().addInterceptor { chain ->
                val req = chain.request()
                check(req.url.host == "music.example" && req.header("Authorization") == "Bearer fixture")
                calls.add(req.url)
                val response = Response.Builder().protocol(Protocol.HTTP_1_1).request(req).code(200).message("OK")
                when (req.url.encodedPath) {
                    "/dn/api/v3/library/tracks" -> response.body("""{"items":[
                        {"id":"other","title":"Morning song","duration_seconds":99},
                        {"id":"1","duration_seconds":90.25}]}""".toResponseBody("application/json".toMediaType())).build()
                    "/dn/api/v3/stream/local/1" -> {
                        check(req.url.queryParameter("format") == "mp3")
                        // Block at 12s like an open transcoder pipe until Media3 cancels this read to seek.
                        val pipe = object : okio.ForwardingSource(okio.Buffer().write(audio)) {
                            override fun read(sink: okio.Buffer, byteCount: Long): Long {
                                val count = super.read(sink, byteCount)
                                if (count >= 0 || req.url.queryParameter("start_seconds") != null) return count
                                try {
                                    java.util.concurrent.CountDownLatch(1).await(10, java.util.concurrent.TimeUnit.SECONDS)
                                } catch (_: InterruptedException) {
                                    throw java.io.InterruptedIOException()
                                }
                                return -1
                            }
                        }
                        response.header("Content-Type", "audio/wav").header("Accept-Ranges", "none")
                            .body(pipe.buffer().asResponseBody("audio/wav".toMediaType())).build()
                    }
                    else -> error("Unexpected request")
                }
            }.build())
            library.play(listOf(song), 0)
            awaitPlayback(library) { library.player.isPlaying && library.duration > 0 }
            assertEquals(90250L, library.duration)
            assertEquals("MP3 · 320 kbps", library.streamInfo?.delivery?.requested)
            assertEquals("Live conversion", library.streamInfo?.delivery?.response)
            assertTrue(library.seekable)
            assertTrue(library.player.currentTracks.isTypeSelected(androidx.media3.common.C.TRACK_TYPE_AUDIO))
            assertTrue(library.player.bufferedPosition < 55123L)
            library.seekPosition(55123)
            awaitPlayback(library) {
                library.player.isPlaying && library.player.currentPosition >= 55123L &&
                    calls.any { it.queryParameter("start_seconds") == "55.123" }
            }
            library.player.pause()
            val saved = requireNotNull(library.snapshot())
            assertEquals(90.25, saved.tracks.single().durationSeconds)
            assertEquals(1, calls.count { it.encodedPath.endsWith("/library/tracks") })
        } finally { library.release() }
        val reopened = LibraryPlayer(ui.activity, account, rememberQueue = true)
        try {
            reopened.connectQueue(owner)
            awaitPlayback(reopened) { reopened.current != null }
            assertFalse(reopened.player.playWhenReady)
            assertTrue(reopened.player.currentPosition >= 55123L)
            assertTrue(reopened.seekable)
            assertEquals(90250L, reopened.duration)
            reopened.seekPosition(23000)
            assertEquals(23000L, reopened.player.currentPosition)
        } finally { reopened.release() }
    }

    private fun unplugHeadphones() {
        ui.activity.application.sendBroadcast(android.content.Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun routeLossDuringFirstLookupAndBetweenPausedSongsDropsBothRequests() {
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        val library = LibraryPlayer(ui.activity, account, rememberQueue = false)
        try {
            val first = library.requestPlay()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertTrue("Idle startup discarded play", library.acceptPlay(first))
            val beforeUnplug = library.requestPlay()
            unplugHeadphones()
            assertFalse("First request survived unplug", library.acceptPlay(beforeUnplug))
            val repeat = library.requestPlay()
            unplugHeadphones()
            assertFalse(library.acceptPlay(repeat))
            val song = runBlocking { account.discover() }.single().tracks.first()
            library.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Saved", 1),
                app.otohari.core.QueueSnapshot(listOf(song), 0, 3000, 0, null))
            val pending = library.requestPlay()
            unplugHeadphones()
            assertFalse(library.acceptPlay(pending))
            assertEquals(3000L, library.player.currentPosition)
            assertFalse(library.player.playWhenReady)
            assertTrue(library.acceptPlay(library.requestPlay()))
            assertTrue(server.events.isEmpty())
        } finally { library.release() }
    }

    @Test
    fun routeLossCancelsPendingDailyMixPreviewAndKeepsQueuePaused() {
        server.offerSample = true
        server.includeSuggestion = true
        val account = runBlocking { server.client().link("TV") {} }
        val mix = requireNotNull(runBlocking { account.discover() }.single().mix)
        val sample = requireNotNull(mix.entries.last().sample)
        val library = LibraryPlayer(ui.activity, account, rememberQueue = false)
        try {
            library.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Saved", 1),
                app.otohari.core.QueueSnapshot(mix.tracks, 0, 2000, 0, null))
            library.preview.open(sample)
            awaitPlayback(library) { server.sampleRequests.get() == 1 }
            assertTrue(library.preview.status.value?.loading == true)
            unplugHeadphones()
            server.finishSample(wave())
            awaitPlayback(library) { library.preview.status.value?.loading != true }
            assertNull("The old preview must be closed", library.preview.status.value)
            assertEquals(2000L, library.player.currentPosition)
            assertFalse(library.player.playWhenReady)
            library.preview.open(sample)
            awaitPlayback(library) { library.preview.status.value?.playing == true }
            unplugHeadphones()
            awaitPlayback(library) { library.preview.status.value?.playing != true }
            assertEquals(2000L, library.player.currentPosition)
            assertFalse(library.player.playWhenReady)
            assertEquals(2, server.sampleRequests.get())
            assertTrue(server.events.isEmpty())
        } finally { library.release() }
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun routeLossDuringPlaybackBlocksResumeAfterFocusGain() {
        server.offerSample = true
        server.includeSuggestion = true
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        val song = runBlocking { account.discover() }.single().tracks.first()
        val library = LibraryPlayer(ui.activity, account, rememberQueue = false, background = true)
        serveAudio(library, wave(), java.util.concurrent.CopyOnWriteArrayList())
        try {
            library.play(listOf(song), 0)
            awaitPlayback(library) { library.player.isPlaying && "start:1" in server.events }
            val audio = org.robolectric.Shadows.shadowOf(ui.activity.application.getSystemService(AudioManager::class.java))
            val listener = requireNotNull(audio.lastAudioFocusRequest.listener)
            val mix = requireNotNull(runBlocking { account.discover() }.single().mix)
            library.preview.open(requireNotNull(mix.entries.last().sample))
            awaitPlayback(library) { server.sampleRequests.get() == 1 }
            listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
            awaitPlayback(library) { !library.player.isPlaying }
            assertNull(library.preview.status.value)
            server.finishSample(wave())
            unplugHeadphones()
            listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
                .idleFor(500, java.util.concurrent.TimeUnit.MILLISECONDS)
            assertFalse(library.player.playWhenReady)
            assertFalse(library.player.isPlaying)
            library.resume()
            awaitPlayback(library) { library.player.isPlaying }
            assertEquals(listOf("start:1"), server.events.filter { it.startsWith("start:") })
        } finally { library.release() }
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun headsetPlayLoadsSavedOccurrenceAndStartsPlayback() = headsetWake("play")

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun headsetUnplugDuringWakeCancelsPlayback() = headsetWake("unplug")

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun headsetPauseDuringWakeCancelsPlayback() = headsetWake("pause")

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun headsetWakeDoesNotLoadAnotherListenersQueue() = headsetWake("another")

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun headsetColdServiceRestoresEncryptedOfflineListenerAndDownloadedAudio() = coldHeadset(true)

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun headsetColdServiceCannotWakeSignedOutListener() = coldHeadset(false)

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun headsetUnplugBeforeTheVaultOpensCancelsTheColdStart() = coldHeadset(true, unplug = true)

    private fun coldHeadset(active: Boolean, unplug: Boolean = false) {
        val application = ui.activity.application
        val session = runBlocking { server.client("otohari").link("Phone") {} }
        val song = runBlocking { session.discover() }.single().tracks.first()
        val owner = app.otohari.home.HomeModel(application.getSharedPreferences("home", 0))
        runBlocking { owner.connect(session, rememberedPhone = true) }
        val key = requireNotNull(owner.storageKey).substringAfterLast('.')
        val saved = app.otohari.core.QueueSnapshot(listOf(song, song), 1, 2500, 1, null)
        File(application.noBackupFilesDir, "queue-$key").writeBytes(saved.recoveryBytes())
        val media = File(application.noBackupFilesDir, "music-" + session.offlineScope + "/song-" + song.id)
        check(media.mkdirs())
        val audio = wave()
        File(media, "audio").writeBytes(audio)
        File(media, "track.json").writeText(JSONObject().put("bytes", audio.size)
            .put("song", Pins.encode(listOf(song.pin()))).toString())
        application.getSharedPreferences("playback", 0).edit().putBoolean("offline." + session.offlineScope, true).apply()
        // Robolectric has no Android Keystore. Substitute only the AES key, leaving the
        // real atomic vault, saved sign-in, receiver, service, queue and Media3 source in use.
        val aes = javax.crypto.KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val release = java.util.concurrent.CountDownLatch(if (unplug) 1 else 0)
        val read = java.util.concurrent.CountDownLatch(1)
        val vault = DeviceVault(application) { create ->
            if (!create && unplug) {
                read.countDown()
                check(release.await(5, java.util.concurrent.TimeUnit.SECONDS))
            }
            aes
        }
        vault.pair("otohari", session, true)
        if (!active) vault.signOut("otohari", session, true)
        org.robolectric.Shadows.shadowOf(application.getSystemService(android.os.UserManager::class.java)).setUserUnlocked(true)
        HeadsetPlayReceiver().onReceive(application, android.content.Intent(android.content.Intent.ACTION_MEDIA_BUTTON)
            .putExtra(android.content.Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY)))
        val request = requireNotNull(org.robolectric.Shadows.shadowOf(application).nextStartedService)
        assertEquals(HeadsetPlayReceiver.RESUME, request.action)
        val service = org.robolectric.Robolectric.buildService(PlaybackService::class.java).create()
        val host = service.get()
        ReflectionHelpers.setField(host, "vault\$delegate", lazyOf(vault))
        try {
            assertNull(host.account)
            host.onStartCommand(request, 0, 27)
            if (unplug) {
                assertTrue(read.await(5, java.util.concurrent.TimeUnit.SECONDS))
                unplugHeadphones()
                release.countDown()
            }
            ui.waitUntil(5000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(10, java.util.concurrent.TimeUnit.MILLISECONDS)
                (host.account != null && !unplug) || org.robolectric.Shadows.shadowOf(host).stopSelfResultId == 27
            }
            if (unplug) {
                assertEquals(27, org.robolectric.Shadows.shadowOf(host).stopSelfResultId)
                val player = host.connect(requireNotNull(host.account), true)
                assertNull(player.current)
                assertFalse(player.player.playWhenReady)
            } else if (active) {
                val restored = requireNotNull(host.account)
                assertTrue(restored.offlineOnly)
                assertEquals(session.offlineScope, restored.offlineScope)
                val player = host.connect(restored, true)
                awaitPlayback(player) { player.player.isPlaying && player.player.currentPosition > 2650 }
                assertEquals(song.id, player.current?.id)
                assertEquals(1, player.player.currentMediaItemIndex)
                assertEquals(1, player.player.repeatMode)
                assertFalse(org.robolectric.Shadows.shadowOf(host).isStoppedBySelf)
            } else {
                assertEquals(27, org.robolectric.Shadows.shadowOf(host).stopSelfResultId)
                assertNull(host.account)
                assertNull(host.carToken)
                assertTrue(org.robolectric.Shadows.shadowOf(host).isForegroundStopped)
            }
        } finally { release.countDown(); service.destroy() }
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun headsetAndBoundCarRecoverAcrossRememberedSignIn() = headsetWake("relogin")

    private fun headsetWake(action: String) {
        val service = org.robolectric.Robolectric.buildService(PlaybackService::class.java).create()
        val host = service.get()
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        val owner = runBlocking { account.homeKey() }
        val song = runBlocking { account.discover() }.single().tracks.first()
        val state = app.otohari.core.QueueSnapshot(listOf(song, song), 1, 2500, 1, null)
        File(host.noBackupFilesDir, "queue-" + owner.substringAfterLast('.')).writeBytes(state.recoveryBytes())
        var previous: android.media.session.MediaSession.Token? = null
        var changes = 0
        if (action == "relogin") {
            previous = host.attachAuto { changes++ }
            host.connect(runBlocking { server.client("otohari").link("Phone") {} }, true)
            assertEquals(previous, host.carToken)
            host.closeAccount()
            assertNull(host.catalog)
            host.connect(runBlocking { server.client("otohari").link("Phone") {} }, false)
            assertNull(host.catalog)
            assertNotEquals(previous, host.carToken)
            host.closeAccount()
        }
        val library = host.connect(account, remember = true)
        if (action == "relogin") {
            assertEquals(previous, host.carToken)
            assertEquals(3, changes)
            assertNotNull(host.catalog)
        }
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        serveAudio(library, wave(), requests)
        org.robolectric.Shadows.shadowOf(host.getSystemService(android.os.UserManager::class.java)).setUserUnlocked(true)
        val request = android.content.Intent(HeadsetPlayReceiver.RESUME)
            .putExtra(HeadsetPlayReceiver.GENERATION, HeadsetPlayReceiver.pauseGeneration)
        server.holdProfile()
        try {
            host.onStartCommand(request, 0, 43)
            assertTrue(org.robolectric.Shadows.shadowOf(host).isLastForegroundNotificationAttached)
            assertFalse(library.player.playWhenReady)
            when (action) {
                "unplug" -> unplugHeadphones()
                "pause" -> host.catalog!!.transport.pause()
            }
            val user = if (action == "another") "other" else "listener"
            server.finishProfile(user)
            if (action == "play" || action == "relogin") {
                awaitPlayback(library) { library.player.isPlaying && "start:1" in server.events }
                assertEquals(1, library.player.currentMediaItemIndex)
                assertEquals(1, library.player.repeatMode)
                assertTrue(library.player.currentPosition >= 2500)
                assertEquals(listOf("start:1"), server.events.filter { it.startsWith("start:") })
                val shadow = org.robolectric.Shadows.shadowOf(host)
                // closeAccount() stops the previous session. Robolectric keeps that
                // flag even when a bound service receives a later start command.
                if (action == "relogin") assertNotEquals(43, shadow.stopSelfResultId)
                else assertFalse(shadow.isStoppedBySelf)
            } else {
                awaitPlayback(library) { org.robolectric.Shadows.shadowOf(host).stopSelfResultId == 43 }
                assertTrue(org.robolectric.Shadows.shadowOf(host).isForegroundStopped)
                if (action == "another") assertNull(library.current)
                else assertEquals(song.id, library.current?.id)
                assertFalse(library.player.playWhenReady)
                assertTrue(requests.isEmpty())
                assertTrue(server.events.isEmpty())
            }
        } finally { service.destroy() }
    }

    class TestPhone : ListeningActivity(television = false)
    class TestTelevision : ListeningActivity(television = true)

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun stoppedPhoneDoesNotPauseOrDiscardRequestedPlayback() {
        val service = org.robolectric.Robolectric.buildService(PlaybackService::class.java).create()
        val host = service.get()
        val account = runBlocking { server.client("otohari").link("Phone") {} }
        val song = runBlocking { account.discover() }.single().tracks.first()
        val library = host.connect(account, remember = false)
        serveAudio(library, wave(), java.util.concurrent.CopyOnWriteArrayList())
        val bind = PlaybackService.intent(host)
        org.robolectric.Shadows.shadowOf(host.application).setComponentNameAndServiceForBindServiceForIntent(
            bind, requireNotNull(bind.component), requireNotNull(host.onBind(bind)))
        val controller = org.robolectric.Robolectric.buildActivity(TestPhone::class.java).setup()
        try {
            library.play(listOf(song), 0)
            awaitPlayback(library) { library.player.isPlaying && "start:1" in server.events }
            val request = library.requestPlay()
            controller.pause().stop()
            val offset = library.player.currentPosition
            awaitPlayback(library) { library.player.currentPosition > offset + 250 }
            assertTrue(library.player.isPlaying)
            assertTrue(library.acceptPlay(request))
            controller.restart().start().resume()
            assertTrue(library.player.isPlaying)
            assertEquals(listOf("start:1"), server.events.filter { it.startsWith("start:") })
        } finally {
            controller.pause().stop().destroy()
            service.destroy()
        }
    }

    @Test
    fun stoppedTVReleasesMediaControlsAndWakesPaused() {
        val controller = org.robolectric.Robolectric.buildActivity(TestTelevision::class.java)
        val activity = controller.create().get()
        val account = runBlocking { server.client().link("TV") {} }
        val song = runBlocking { account.discover() }.single().tracks.first()
        val library = LibraryPlayer(activity, account, rememberQueue = false)
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        serveAudio(library, wave(), requests)
        // Inject the signed-in fixture without a credential store. Exercise the
        // activity's real stop/start callbacks and MediaSession ownership.
        ReflectionHelpers.setField(activity, "audio", library)
        controller.start().resume()
        try {
            library.play(listOf(song), 0)
            awaitPlayback(library) { library.player.isPlaying && "start:1" in server.events }
            val request = library.requestPlay()
            val before = ReflectionHelpers.getField<Any>(activity, "mediaSession")
            assertNotNull(before)
            controller.pause().stop()
            assertFalse(library.player.playWhenReady)
            assertNull(ReflectionHelpers.getField<Any?>(activity, "mediaSession"))
            val position = library.player.currentPosition
            val opens = requests.size
            controller.restart().start().resume()
            assertNotSame(before, ReflectionHelpers.getField<Any>(activity, "mediaSession"))
            assertFalse(library.acceptPlay(request))
            assertEquals(song, library.current)
            assertEquals(position, library.player.currentPosition)
            assertFalse(library.player.playWhenReady)
            assertEquals(opens, requests.size)
            library.mediaKey(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY))
            awaitPlayback(library) { library.player.isPlaying }
            assertEquals(listOf("start:1"), server.events.filter { it.startsWith("start:") })
        } finally {
            controller.pause().stop().destroy()
            library.release()
        }
    }

    @Test fun newerPlayPauseAndSignOutInvalidatePendingRequests() {
        val account = runBlocking { server.client().link("TV") {} }
        val library = LibraryPlayer(ui.activity, account, rememberQueue = false)
        try {
            val first = library.requestPlay()
            val second = library.requestPlay()
            assertFalse(library.acceptPlay(first))
            assertTrue(library.acceptPlay(second))
            assertFalse(library.acceptPlay(second))

            val pending = library.requestPlay()
            library.mediaKey(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE))
            assertFalse(library.acceptPlay(pending))

            library.leaveTelevision()
            val hidden = library.requestPlay()
            library.enterTelevision()
            assertFalse(library.acceptPlay(hidden))

            val replace = library.requestPlay()
            val song = runBlocking { account.discover() }.single().tracks.first()
            library.load(app.otohari.core.QueueName(java.util.UUID.randomUUID(), "Other", 1),
                app.otohari.core.QueueSnapshot(listOf(song), 0, 1000, 0, null))
            assertFalse(library.acceptPlay(replace))

            val last = library.requestPlay()
            library.forgetQueue()
            assertFalse(library.acceptPlay(last))
            assertFalse(library.player.playWhenReady)
            assertTrue(server.events.isEmpty())
        } finally { library.release() }
    }

    @Test fun rotatedMixDoesNotReplaceThePausedMedia3Queue() {
        server.twoTracks = true
        val account = runBlocking { server.client().link("TV") {} }
        val owner = runBlocking { account.homeKey() }
        val pick = runBlocking { account.discover() }.single()
        val layout = HomeLayout.restore().toggle(pick.pin)
        val selection = runBlocking {
            val pinned = QuickMusic.Pins.load(account, layout).single()
            checkNotNull(pinned.folder).load(account, layout).first().selection!!
        }
        ui.setContent { }
        fun restore(): LibraryPlayer {
            val player = ui.runOnIdle {
                LibraryPlayer(ui.activity, account, rememberQueue = true).also { it.connectQueue(owner) }
            }
            val loaded = CoroutineScope(Dispatchers.Main).launch { player.awaitQueueRestore() }
            ui.waitUntil(5000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                loaded.isCompleted
            }
            assertFalse(loaded.isCancelled)
            return player
        }
        val original = restore()
        ui.runOnIdle {
            try {
                original.prepareCarSelection(selection, 0)
                original.player.seekTo(1, 7500)
                original.checkpoint()
            } finally { original.release() }
        }
        server.mix = "Afternoon"
        val today = runBlocking { account.open(pick.pin) }
        assertEquals("Afternoon song", today.tracks.first().title)
        val reopened = restore()
        ui.runOnIdle {
            try {
                assertEquals(pick.tracks, reopened.queue)
                assertEquals("2", reopened.current?.id)
                assertEquals(7500L, reopened.player.currentPosition)
                assertFalse(reopened.player.playWhenReady)
            } finally { reopened.release() }
        }
    }

    // Exercise the phone's real local file reader, extractor, renderers and audio sink.
    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneAheadUsesOnlyTheEnabledNetworkAndCachesTheNextTrack() {
        server.allowDownloads = true
        server.twoTracks = true
        val session = runBlocking { server.client("otohari").link("Phone") {} }
        val songs = runBlocking { session.discover() }.single().tracks
        val audio = wave()
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        ui.setContent { }
        val network = ui.activity.applicationContext.getSystemService(android.net.ConnectivityManager::class.java)!!
        fun connect(type: Int) {
            val capabilities = org.robolectric.shadows.ShadowNetworkCapabilities.newInstance()
            org.robolectric.Shadows.shadowOf(capabilities).addTransportType(type)
            org.robolectric.Shadows.shadowOf(network).setNetworkCapabilities(network.activeNetwork, capabilities)
        }
        connect(android.net.NetworkCapabilities.TRANSPORT_CELLULAR)
        val owner = runBlocking { session.homeKey() }
        val player = ui.runOnIdle {
            LibraryPlayer(ui.activity, session, rememberQueue = true, background = true).also { it.connectQueue(owner) }
        }
        try {
            val store = player.downloads!!
            serveAudio(player, audio, requests)
            // The ahead worker already captured the original client before the fixture was attached.
            val ahead = ReflectionHelpers.getField<Any>(store, "ahead")
            val transfer = ReflectionHelpers.getField<Any>(ahead, "transfer")
            ReflectionHelpers.setField(transfer, "client", ReflectionHelpers.getField<OkHttpClient>(player, "http"))
            awaitPlayback(player) { store.status.value.ready }
            val settings = store.status.value.index!!.policy
            // The current-song default cannot opt in the queue.
            assertTrue(player.preferences.bufferOnCellular.value)
            store.update(emptyList(), emptyList(), settings.copy(aheadWifi = app.otohari.core.ReadAhead(1)))
            awaitPlayback(player) { !store.status.value.busy }
            player.play(songs, 0)
            awaitPlayback(player) { player.player.isPlaying && "start:1" in server.events }
            assertEquals(0, server.downloadChecks.get())
            connect(android.net.NetworkCapabilities.TRANSPORT_WIFI)
            awaitPlayback(player) { store.status.value.songs.isNotEmpty() }
            val cached = store.status.value.songs.single()
            assertEquals("2", cached.track.id)
            assertTrue(cached.cached)
            assertArrayEquals(audio, cached.file.readBytes())
            assertEquals(1, server.downloadChecks.get())
            assertEquals(1, requests.count { it == "/dn/api/v3/download/local/track/2" })
        } finally { player.release() }
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneCachesPlayedAudioAndReopensOffline() {
        server.allowDownloads = true
        val session = runBlocking { server.client("otohari").link("Phone") {} }
        val songs = runBlocking { session.discover() }.single().tracks
        val audio = wave()
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        ui.setContent { }
        fun phone() = ui.runOnIdle {
            LibraryPlayer(ui.activity, session, rememberQueue = true, background = true).also {
                serveAudio(it, audio, requests)
            }
        }
        val player = phone()
        try {
            val store = player.downloads!!
            awaitPlayback(player) { store.status.value.ready }
            val settings = store.status.value.index!!.policy
            assertTrue(settings.cachePlayback)
            assertEquals(2048, settings.cacheMiB)
            store.update(emptyList(), emptyList(), settings.copy(cachePlayback = true, unmetered = false))
            awaitPlayback(player) { !store.status.value.busy }
            assertTrue(store.online)
            player.play(songs, 0)
            awaitPlayback(player) { player.player.isPlaying && store.status.value.songs.isNotEmpty() }
            val cached = store.status.value.songs.single()
            assertTrue(cached.cached)
            assertArrayEquals(audio, cached.file.readBytes())
            assertEquals(1, server.downloadChecks.get())
            assertEquals(listOf("/dn/api/v3/stream/local/1"), requests)
        } finally { player.release() }

        val reopened = phone()
        try {
            val store = reopened.downloads!!
            reopened.setOfflineOnly(true)
            awaitPlayback(reopened) { store.status.value.ready }
            assertTrue(store.status.value.index!!.policy.cachePlayback)
            reopened.play(songs, 0)
            awaitPlayback(reopened) { reopened.player.isPlaying && reopened.streamInfo != null }
            assertEquals("Playback cache", reopened.streamInfo?.source)
            assertNull(reopened.streamInfo?.delivery)
            assertEquals(12000L, reopened.duration)
            reopened.player.seekTo(3000L)
            assertEquals(3000L, reopened.player.currentPosition)
            store.save(songs)
            awaitPlayback(reopened) { !store.status.value.busy }
            assertFalse(store.status.value.songs.single().cached)
            assertEquals("Playback cache", reopened.streamInfo?.source)
            reopened.play(songs, 0)
            awaitPlayback(reopened) { reopened.player.isPlaying && reopened.streamInfo?.source == "Manual download" }
            assertNull(reopened.streamInfo?.delivery)
            assertEquals(1, requests.size)
            assertEquals(1, server.downloadChecks.get())
        } finally { reopened.release() }
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneDownloadNotificationOpensDownloadsOnlyForManualSaves() {
        lateinit var player: LibraryPlayer
        launchLibrary(false, rememberQueue = true, withDownloads = true) { player = it }
        awaitPlayback(player) { player.downloads!!.status.value.ready }
        val manager = ui.activity.getSystemService(android.app.NotificationManager::class.java)!!
        val shadow = org.robolectric.Shadows.shadowOf(manager)
        val alerts = DownloadAlerts(ui.activity, manager::notify)
        val song = app.otohari.core.Track("1", "Private song", "Band", "Record", "record", 12.0)
        val state = app.otohari.playback.DownloadState(busy = true, current = song, remaining = 2, progress = .25f)
        shadow.setNotificationsEnabled(true)
        alerts.update(state)
        assertNull(shadow.getNotification(DownloadAlerts.ID))
        alerts.update(state.copy(manual = true))
        val note = shadow.getNotification(DownloadAlerts.ID)!!
        assertEquals("offline-downloads", note.channelId)
        assertFalse(note.extras.toString().contains(song.title))
        assertEquals(25, note.extras.getInt(android.app.Notification.EXTRA_PROGRESS))
        val open = org.robolectric.Shadows.shadowOf(note.contentIntent).savedIntent
        ui.runOnIdle {
            assertFalse(launches.receive(ui.activity, android.content.Intent(open).setComponent(null)))
            assertTrue(launches.receive(ui.activity, open))
        }
        ui.onNodeWithText("Saved downloads").assertExists()
        assertFalse(launches.downloads)
        assertNull(player.current)
        alerts.update(state.copy(manual = true, busy = false))
        assertNull(shadow.getNotification(DownloadAlerts.ID))
        shadow.setNotificationsEnabled(false)
        alerts.update(state.copy(manual = true))
        assertNull(shadow.getNotification(DownloadAlerts.ID))
        alerts.clear()
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneDownloadNotificationRespectsSystemSettings() {
        val manager = ui.activity.getSystemService(android.app.NotificationManager::class.java)!!
        val shadow = org.robolectric.Shadows.shadowOf(manager)
        val pkg = ui.activity.packageName
        shadow.setNotificationsEnabled(true)
        assertEquals(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS,
            DownloadPermission(true, null).destination(pkg).action)
        assertEquals(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS,
            DownloadPermission(false, 2).destination(pkg).action)
        manager.createNotificationChannel(android.app.NotificationChannel("offline-downloads", "Downloads", 0))
        ui.setContent { MaterialTheme { Column { DownloadNotificationSettings() } } }
        ui.onNodeWithText("Download notifications are off.").assertExists()
        ui.onNodeWithText("Android notification settings").performClick()
        val intent = org.robolectric.Shadows.shadowOf(ui.activity).nextStartedActivity
        assertEquals(android.provider.Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS, intent.action)
        assertEquals(pkg, intent.getStringExtra(android.provider.Settings.EXTRA_APP_PACKAGE))
        assertEquals("offline-downloads", intent.getStringExtra(android.provider.Settings.EXTRA_CHANNEL_ID))
        val song = app.otohari.core.Track("1", "Private song", "Band", "Record", "record", 12.0)
        DownloadAlerts(ui.activity, manager::notify).update(app.otohari.playback.DownloadState(busy = true, manual = true, current = song))
        assertNull(shadow.getNotification(DownloadAlerts.ID))
        shadow.setNotificationsEnabled(false)
        ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
        ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        ui.onNodeWithText("Notifications are off for OtoHari.").assertExists()
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun phoneDiagnosticsRequiresReviewAndExportsOnlyReviewedBytes() {
        lateinit var player: LibraryPlayer
        capturePhone = captureDirectory != null
        launchLibrary(false, rememberQueue = true, withDownloads = true) { player = it }
        awaitPlayback(player) { player.downloads!!.status.value.ready }
        ui.onNodeWithContentDescription("Settings").performClick()
        ui.onNode(hasSetTextAction()).performTextReplacement("diagnostic")
        fun open() {
            ui.onNodeWithText("Troubleshooting").performScrollTo().performClick()
            ui.onNodeWithText("Save file").assertDoesNotExist()
            ui.onNodeWithText("Share report").assertDoesNotExist()
        }
        open()
        ui.onNodeWithText("Review report").performClick()
        val text = ui.onNodeWithText("reportVersion", substring = true).fetchSemanticsNode()
            .config[androidx.compose.ui.semantics.SemanticsProperties.Text].single().text
        capture("diagnostics")
        assertTrue(org.json.JSONObject(text).getBoolean("storageAvailable"))
        assertFalse(text.contains("music.example"))
        assertFalse(text.contains("fixture", ignoreCase = true))
        val host = org.robolectric.Shadows.shadowOf(ui.activity)
        fun choose(uri: android.net.Uri?) {
            ui.onNodeWithText("Save file").performClick()
            ui.runOnIdle {
                val picker = host.nextStartedActivityForResult.intent
                assertEquals(android.content.Intent.ACTION_CREATE_DOCUMENT, picker.action)
                assertEquals("application/json", picker.type)
                if (uri == null) host.receiveResult(picker, android.app.Activity.RESULT_CANCELED, null)
                else host.receiveResult(picker, android.app.Activity.RESULT_OK, android.content.Intent().setData(uri))
            }
        }
        choose(null)
        ui.onNodeWithText("Report saved.").assertDoesNotExist()
        choose(android.net.Uri.parse("file:///should-not-write"))
        ui.waitUntilExactlyOneExists(hasText("Couldn’t save the report.", substring = true), 5000)
        val uri = android.net.Uri.parse("content://test.reports/file")
        val stream = java.io.ByteArrayOutputStream()
        org.robolectric.Shadows.shadowOf(ui.activity.contentResolver).registerOutputStreamSupplier(uri) { stream }
        choose(uri)
        ui.waitUntilExactlyOneExists(hasText("Report saved."), 5000)
        assertEquals(text, stream.toString("UTF-8"))
        ui.onNodeWithText("Share report").performClick()
        val chooser = host.nextStartedActivityForResult.intent
        assertEquals(android.content.Intent.ACTION_CHOOSER, chooser.action)
        val share = chooser.getParcelableExtra(android.content.Intent.EXTRA_INTENT, android.content.Intent::class.java)!!
        assertEquals(android.content.Intent.ACTION_SEND, share.action)
        assertEquals(text, share.getStringExtra(android.content.Intent.EXTRA_TEXT))
        assertNull(share.data)
        ui.onNodeWithText("Close").performClick()
        open()
        ui.onNodeWithText("Close").performClick()
        assertNull(player.current)
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun phoneCacheSettingsRequireSaveAndDeniedAccessStillPlays() {
        val session = runBlocking { server.client("otohari").link("Phone") {} }
        val songs = runBlocking { session.discover() }.single().tracks
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        val player = ui.runOnIdle {
            LibraryPlayer(ui.activity, session, rememberQueue = true, background = true).also {
                serveAudio(it, wave(), requests)
            }
        }
        val store = player.downloads!!
        var open by mutableStateOf(true)
        ui.setContent {
            val status by store.status.collectAsState()
            MaterialTheme {
                Column(Modifier.fillMaxSize()) {
                    val initial = status.index?.policy
                    if (open && initial != null) DownloadOptions(store, initial, emptyList(), emptyList(), television = false, session = session) { open = false }
                }
            }
        }
        try {
            awaitPlayback(player) { store.status.value.ready }
            fun tap(text: String) {
                ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(text))
                ui.onNodeWithText(text).performScrollTo().performClick()
            }
            tap("Upcoming songs")
            ui.onNodeWithText("Wi-Fi tracks ahead").assertExists()
            ui.onNodeWithText("Cellular tracks ahead").assertExists()
            ui.onNodeWithText("Keep completed streams").assertDoesNotExist()
            tap("Upcoming songs")
            tap("Quality and extras")
            ui.onNodeWithText("Save artwork and lyrics").assertIsOn()
            tap("Prepare waveforms")
            tap("Save artwork and lyrics")
            ui.onNodeWithText("Prepare waveforms").assertDoesNotExist()
            tap("Save artwork and lyrics")
            ui.onNodeWithText("Prepare waveforms").assertIsOn()
            tap("Quality and extras")
            tap("Playback cache")
            ui.onNodeWithText("Keep completed streams").assertIsOn()
            tap("Keep completed streams")
            ui.onNodeWithText("Cancel").performClick()
            ui.runOnIdle { assertFalse(open); open = true }
            tap("Quality and extras")
            ui.onNodeWithText("Prepare waveforms").assertIsOff()
            tap("Save artwork and lyrics")
            tap("Quality and extras")
            tap("Playback cache")
            ui.onNodeWithText("Keep completed streams").assertIsOn()
            tap("Playback cache")
            tap("Network and automatic downloads")
            tap("Unmetered networks only")
            ui.onNodeWithText("Save").performClick()
            awaitPlayback(player) { !store.status.value.busy }
            assertTrue(store.status.value.index!!.policy.cachePlayback)
            assertFalse(store.status.value.index!!.policy.completeDownloads)
            assertFalse(store.status.value.index!!.policy.unmetered)
            player.play(songs, 0)
            awaitPlayback(player) { player.player.isPlaying && server.downloadChecks.get() > 0 }
            assertTrue(store.status.value.songs.isEmpty())
            assertEquals(1, requests.size)
            assertNull(player.player.playerError)
        } finally { player.release() }
        val root = File(ui.activity.noBackupFilesDir, "music-" + session.offlineScope)
        assertTrue(app.otohari.core.OfflineLibrary(root).scan().isEmpty())
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun offlineMixWaitsForConsentAfterReconnect() = offlineMixRecovery(pauseHistory = true)

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun offlineMixRetriesUnsentListenWhenReopenedOnline() = offlineMixRecovery(pauseHistory = false)

    @Test fun phoneKeepsOfflineListenWhenOnlyDNIsDown() =
        offlineMixRecovery(pauseHistory = false, cachedProfile = true)

    private fun offlineMixRecovery(pauseHistory: Boolean, cachedProfile: Boolean = false) {
        val attempts = AtomicInteger()
        val sent = java.util.concurrent.CopyOnWriteArrayList<JSONObject>()
        val replay = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("https://music.example/dn/api/v3/scrobble/submit", request.url.toString())
            assertEquals("Bearer fixture", request.header("Authorization"))
            assertEquals("POST", request.method)
            if (attempts.incrementAndGet() == 1 && !pauseHistory) throw java.net.ConnectException("Before body")
            val buffer = okio.Buffer()
            requireNotNull(request.body).writeTo(buffer)
            sent.add(JSONObject(buffer.readUtf8()))
            // A lost response after the body was sent must never duplicate a listen.
            throw java.io.IOException("Response lost")
        }.build()
        val session = runBlocking { server.client("otohari", replay).link("Phone") {} }
        val song = runBlocking { session.discover() }.single().tracks.first()
        val audio = wave()
        val directory = File(ui.activity.noBackupFilesDir, "music-" + session.offlineScope + "/song-" + song.id)
        check(directory.mkdirs())
        File(directory, "audio").writeBytes(audio)
        File(directory, "track.json").writeText(JSONObject().put("bytes", audio.size)
            .put("song", Pins.encode(listOf(song.pin()))).toString())
        ui.setContent { }
        fun phone() = ui.runOnIdle { LibraryPlayer(ui.activity, session, rememberQueue = true, background = true) }
        val first = phone()
        try {
            if (cachedProfile) session.onProfileRestored(app.otohari.core.ListenerProfile("cached", true))
            else first.setOfflineOnly(true)
            awaitPlayback(first) { first.downloads!!.status.value.ready }
            first.play(listOf(song), 0)
            val history = requireNotNull(first.offlineHistory)
            awaitNaturalEnd(first) { history.status.value.pending == 1L }
            assertEquals(0, attempts.get())
            assertTrue(server.events.isEmpty())
            if (pauseHistory) history.setEnabled(false)
            if (cachedProfile) runBlocking { session.discover() } else first.setOfflineOnly(false)
            if (!pauseHistory) awaitPlayback(first) { attempts.get() == 1 }
        } finally { first.release() }

        val reopened = phone()
        try {
            val history = requireNotNull(reopened.offlineHistory)
            if (pauseHistory) {
                awaitPlayback(reopened) { history.status.value.pending == 1L }
                assertFalse(history.status.value.enabled)
                assertEquals(0, attempts.get())
                history.setEnabled(true)
            }
            awaitPlayback(reopened) { sent.isNotEmpty() && history.status.value.pending == 0L }
            val body = sent.single()
            assertEquals(song.id, body.getString("track_id"))
            assertEquals(song.title, body.getString("track_name"))
            assertEquals(12000L, body.getLong("duration_ms"))
            assertTrue(body.getLong("timestamp") > 0)
            assertTrue(body.getLong("sent_at_ms") >= body.getLong("timestamp") * 1000)
            reopened.setOfflineOnly(true)
            reopened.setOfflineOnly(false)
            awaitPlayback(reopened) { reopened.downloads!!.status.value.ready }
            assertEquals(if (pauseHistory) 1 else 2, attempts.get())
            assertTrue(server.events.isEmpty())
        } finally { reopened.release() }
    }

    // ShadowAudioTrack captures PCM in the test process. No speakers or network are used.
    @Test fun downloadedMixReachesAudioTrackAndRespondsToMediaKeys() {
        server.twoTracks = true
        val session = runBlocking { server.client("otohari").link("Phone") {} }
        val songs = runBlocking { session.discover() }.single().tracks
        val owner = runBlocking { session.homeKey() }
        val audio = wave()
        for (song in songs) {
            val directory = File(ui.activity.noBackupFilesDir, "music-" + session.offlineScope + "/song-" + song.id)
            check(directory.mkdirs())
            File(directory, "audio").writeBytes(audio)
            File(directory, "track.json").writeText(JSONObject().put("bytes", audio.size)
                .put("song", Pins.encode(listOf(song.pin()))).toString())
        }
        ui.setContent { }
        val sink = AtomicInteger()
        val listener = ShadowAudioTrack.OnAudioDataWrittenListener { _, data, _ ->
            if (data.any { it.toInt() != 0 }) sink.addAndGet(data.size)
        }
        val library = ui.runOnIdle {
            LibraryPlayer(ui.activity, session, rememberQueue = true, background = true).also {
                it.connectQueue(owner)
                it.setOfflineOnly(true)
            }
        }
        fun key(code: Int) {
            for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                assertTrue(library.mediaKey(KeyEvent(action, code)))
            }
        }
        ShadowAudioTrack.addAudioDataListener(listener)
        try {
            awaitPlayback(library) { library.downloads!!.status.value.ready }
            assertEquals(2, library.downloads!!.status.value.songs.size)
            library.play(songs, 0)
            awaitPlayback(library) { sink.get() > 0 }
            assertTrue(library.seekable)
            assertEquals(12000L, library.duration)
            key(KeyEvent.KEYCODE_MEDIA_PAUSE)
            assertFalse(library.player.playWhenReady)
            library.player.seekTo(2500)
            assertEquals(2500L, library.player.currentPosition)
            key(KeyEvent.KEYCODE_MEDIA_NEXT)
            assertEquals("2", library.current?.id)
            sink.set(0)
            key(KeyEvent.KEYCODE_MEDIA_PLAY)
            awaitPlayback(library) { library.player.isPlaying && sink.get() > 0 }
            assertEquals("2", library.current?.id)
            key(KeyEvent.KEYCODE_MEDIA_PAUSE)
            library.seekPosition(7000)
            key(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            assertEquals("2", library.current?.id)
            assertEquals(0L, library.player.currentPosition)
            assertFalse(library.player.playWhenReady)
            key(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            assertEquals("1", library.current?.id)
            assertFalse(library.player.playWhenReady)
        } finally {
            ShadowAudioTrack.removeAudioDataListener(listener)
            library.release()
        }
    }

    private fun wave(rate: Int = 44100, seconds: Int = 12): ByteArray {
        val samples = rate * seconds
        val bytes = samples * 2
        return ByteBuffer.allocate(44 + bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(bytes + 36); put("WAVEfmt ".toByteArray())
            putInt(16); putShort(1); putShort(1); putInt(rate); putInt(rate * 2)
            putShort(2); putShort(16); put("data".toByteArray()); putInt(bytes)
            repeat(samples) { putShort((600 * kotlin.math.sin(440 * 2 * Math.PI * it / rate)).toInt().toShort()) }
        }.array()
    }

    @Test @Config(qualifiers = "w390dp-h840dp-port-mdpi")
    fun pinAndReopenOnPhone() = pinAndReopen(false)

    @Test @Config(qualifiers = "ja-rJP-w390dp-h840dp-port-mdpi")
    fun japanesePinAndReopenOnPhone() = pinAndReopen(true)

    private fun pinAndReopen(japanese: Boolean) {
        launchLibrary(television = false)
        ui.onNodeWithText(if (japanese) "見つける" else "Discover").performTouchInput { click() }
        ui.onNodeWithText(if (japanese) "ピン留め" else "Pin").performScrollTo().performTouchInput { click() }
        ui.onNodeWithText(if (japanese) "ピン留めを外す" else "Unpin").assertIsDisplayed()
        ui.runOnIdle { server.mix = null; generation++ }
        ui.onNodeWithText("Morning").performTouchInput { click() }
        ui.onNodeWithText(if (japanese) "このデイリーミックスには現在再生できる曲がありません。" else "No playable songs in this daily mix right now.").assertIsDisplayed()
        ui.runOnIdle { server.mix = "Afternoon" }
        ui.onNodeWithText(if (japanese) "ミックスを更新" else "Refresh mix").performTouchInput { click() }
        ui.onNodeWithText("Afternoon song").assertIsDisplayed()
        ui.onNodeWithText(if (japanese) "ホームに戻る" else "Back to Home").performTouchInput { click() }
        ui.onNodeWithText("Afternoon").assertIsDisplayed()
    }
}
