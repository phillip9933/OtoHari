package app.otohari.listening

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.otohari.core.DeviceList
import app.otohari.core.LibraryMix
import app.otohari.core.MixMode
import app.otohari.core.MixSeed
import app.otohari.core.SmartRules
import app.otohari.core.TrackFilter
import app.otohari.home.DiscoverEditor
import app.otohari.home.HomeEditor
import app.otohari.home.HomeModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w420dp-h840dp-port-mdpi")
class EarlierPinsEditorTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @OptIn(ExperimentalTestApi::class)
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    @Test fun remoteCanRenameAndRestoreHeadingWithoutPhoneImporter() {
        val prefs = ui.activity.getSharedPreferences("discover-heading", 0)
        val session = runBlocking { JourneyServer().client("otohari").link("TV") {} }
        fun load() = HomeModel(prefs).also { runBlocking { it.connect(session) } }
        val home = load()
        val order = home.discover.order
        var generation by mutableIntStateOf(0)
        ui.setContent {
            key(generation) {
                MaterialTheme {
                    val input = androidx.compose.ui.platform.LocalInputModeManager.current
                    LaunchedEffect(Unit) { input.requestInputMode(androidx.compose.ui.input.InputMode.Keyboard) }
                    Column(Modifier.fillMaxSize()) {
                        DiscoverEditor(home, { title, action -> Key(title, click = action) }) { generation++ }
                    }
                }
            }
        }
        fun activate(label: String) {
            val button = ui.onAllNodesWithText(label).onFirst()
            if (label == "Rename") button.performScrollTo()
            button.requestFocus()
            ui.waitForIdle()
            ui.onNode(isFocused() and hasText(label)).performKeyInput { pressKey(Key.DirectionCenter) }
            ui.waitForIdle()
        }
        ui.waitForIdle()
        ui.onNodeWithText("Review earlier Discover").assertDoesNotExist()
        activate("Rename")
        ui.onNode(hasSetTextAction()).assertIsFocused().performTextReplacement(" My music ")
        activate("Apply")
        activate("Save layout")
        assertEquals("My music", load().discover.titles.values.single())
        ui.onNodeWithText("My music").assertExists()
        activate("Rename")
        ui.onNode(hasSetTextAction()).performTextClearance()
        activate("Apply")
        activate("Save layout")
        assertTrue(load().discover.titles.isEmpty())
        assertEquals(order, load().discover.order)
    }

    @Test fun unreadableCollectionsStayIntactAndLeaveOtherHomeEditsAvailable() {
        val prefs = ui.activity.getSharedPreferences("recover-home", 0)
        val session = runBlocking { JourneyServer().client("otohari").link("Test") {} }
        fun load() = HomeModel(prefs).also { runBlocking { it.connect(session) } }
        val first = load()
        val owner = checkNotNull(first.storageKey)
        val id = java.util.UUID.randomUUID().toString()
        val mix = LibraryMix("Morning", MixMode.Artists, listOf(MixSeed(id, "Band", "Band", id)))
        val list = DeviceList("Top", SmartRules(TrackFilter(rating = 5)))
        val unsupported = """[{"version":99,"kind":"Future"}]"""
        first.saveSmart(list)
        prefs.edit().putString(owner, unsupported).putString("$owner.mixes", unsupported).apply()
        val second = load()
        assertFalse(second.canPin)
        assertFalse(second.canSaveMixes)
        assertTrue(second.canSaveSmart)
        assertEquals(listOf(list), second.savedLayout().smart)
        second.toggle(list.pin)
        second.saveMix(mix)
        second.saveSmart(list.copy(title = "Best"))
        assertEquals("Best", load().layout.smart.single().title)
        assertEquals(unsupported, prefs.getString(owner, null))
        assertEquals(unsupported, prefs.getString("$owner.mixes", null))
        prefs.edit().remove(owner).remove("$owner.mixes").putString("$owner.smart", unsupported).apply()
        val third = load()
        assertTrue(third.canPin && third.canSaveMixes)
        assertFalse(third.canSaveSmart)
        third.saveSmart(list)
        third.saveMix(mix)
        third.toggle(mix.pin)
        val fourth = load()
        assertEquals(listOf(mix.pin), fourth.layout.pins)
        assertEquals(listOf(mix), fourth.layout.mixes)
        assertTrue(fourth.layout.smart.isEmpty())
        assertEquals(unsupported, prefs.getString("$owner.smart", null))
    }

    @Test fun reviewDiscoverUndoCancelAndSave() {
        val prefs = ui.activity.getSharedPreferences("earlier-discover", 0)
        val session = runBlocking { JourneyServer().client("otohari").link("Phone") {} }
        fun load() = HomeModel(prefs).also { runBlocking { it.connect(session, rememberedPhone = true) } }
        val home = load()
        val initial = home.discover
        var generation by mutableIntStateOf(0)
        var reads = 0
        ui.setContent {
            key(generation) {
                MaterialTheme {
                    Column(Modifier.fillMaxSize()) {
                        DiscoverEditor(home, { title, action -> Button(onClick = action) { Text(title) } }, readEarlier = {
                            reads++
                            """{"modern":true,"hidden":[],"sections":[{"id":"discover-weekly_set","title":"My week","preview":false}]}"""
                        }) { generation++ }
                    }
                }
            }
        }
        fun review() {
            ui.onNodeWithText("Review earlier Discover").performClick()
            ui.waitUntil(5000) { ui.onAllNodesWithText("Use in draft").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("Use in draft").performClick()
            ui.waitForIdle()
        }
        ui.waitForIdle()
        assertEquals(0, reads)
        review()
        ui.onNodeWithText("Undo import").performClick()
        ui.onNodeWithText("Undo import").assertDoesNotExist()
        review()
        ui.onNodeWithText("Cancel").performClick()
        ui.waitForIdle()
        assertEquals(initial, load().discover)
        review()
        ui.onAllNodesWithText("Save layout").onFirst().performClick()
        ui.waitForIdle()
        val restored = load().discover
        assertEquals("preview_week", restored.order)
        assertEquals("My week", restored.titles.values.single())
        assertFalse(restored.displays.values.single().preview)
        assertEquals(3, reads)
    }

    @Test fun earlierHomeReviewIsOptionalAndChangesOnlyTheDraftUntilSave() {
        val prefs = ui.activity.getSharedPreferences("earlier-home", 0)
        val session = runBlocking { JourneyServer().client("otohari").link("Phone") {} }
        fun load() = HomeModel(prefs).also { runBlocking { it.connect(session, rememberedPhone = true) } }
        val home = load()
        val original = home.layout.shelves
        var generation by mutableIntStateOf(0)
        var reads = 0
        val id = "library-filter-ccc00001-a312-4fec-91c3-234560000000"
        val source = """{"modern":true,"layouts":{"home":[{"id":"discover-top_picks","title":"Weekly finds"}],
            "library":[{"id":"$id"}]},"filters":[{"id":"$id","kind":"songs","name":"Rated songs","rating":4}]}"""
        ui.setContent {
            key(generation) {
                MaterialTheme {
                    Column(Modifier.fillMaxSize()) {
                        HomeEditor(home, { label, action -> Button(onClick = action) { Text(label) } }, { _, _ -> },
                            readLayout = { reads++; source }) { generation++ }
                    }
                }
            }
        }
        fun tap(label: String) {
            ui.onNodeWithText(label).performScrollTo().performClick()
            ui.waitForIdle()
        }
        fun review() {
            tap("Review earlier Home")
            ui.waitUntil(5000) { ui.onAllNodesWithText("Use in draft").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("Weekly finds").assertExists()
        }
        tap("Layouts and sharing")
        assertEquals(0, reads)
        review()
        tap("Use in draft")
        tap("Undo layout")
        ui.onNodeWithText("Undo layout").assertDoesNotExist()
        review()
        tap("Include Library filters · 1")
        tap("Use in draft")
        ui.onAllNodesWithText("Cancel").onFirst().performClick()
        ui.waitForIdle()
        assertEquals(original, load().layout.shelves)
        assertTrue(load().filters.isEmpty())
        tap("Layouts and sharing")
        review()
        tap("Use in draft")
        ui.onAllNodesWithText("Save layout").onFirst().performClick()
        ui.waitForIdle()
        val restored = load()
        assertEquals(listOf(app.otohari.core.HomeShelf.Week), restored.layout.shelves)
        assertEquals("Weekly finds", restored.layout.titles.values.single())
        assertTrue(restored.filters.isEmpty())
        assertEquals(3, reads)
    }

    @Test fun reviewCancelThenSaveAndReopen() {
        val prefs = ui.activity.getSharedPreferences("earlier-pins", 0)
        val session = runBlocking { JourneyServer().client("otohari").link("Phone") {} }
        fun load() = HomeModel(prefs).also { runBlocking { it.connect(session, rememberedPhone = true) } }
        val home = load()
        var generation by mutableIntStateOf(0)
        var reads = 0
        ui.setContent {
            key(generation) {
                MaterialTheme {
                    Column(Modifier.fillMaxSize()) {
                        HomeEditor(home, { title, action -> Button(onClick = action) { Text(title) } }, { _, _ -> },
                            downloads = {
                                val id = "ab000000-0000-0000-0000-000000000001"
                                app.otohari.core.Pins.decode("""[{"kind":"Track","id":"song","title":"Track",
                                    "albumId":"local","radio":{"release_group_mbid":"$id"}}]""").map { it.track() }
                            },
                            readEarlier = {
                                reads++
                                """{"pins":[{"kind":"genre","id":"Jazz","title":"Jazz"},
                                    {"kind":"album","id":"ab000000-0000-0000-0000-000000000001",
                                     "mbid":"ab000000-0000-0000-0000-000000000001","title":"Album"},
                                    {"kind":"smart","id":"smart-ab000000-0000-0000-0000-000000000001","title":"Old"}],
                                    "mixes":[],"smartLists":[{"id":"smart-ab000000-0000-0000-0000-000000000001",
                                    "name":"Great songs","limit":100,"sort":"artist","order":"desc",
                                    "rules":{"match":"all","rules":[{"field":"rating","op":"atLeast","value":4}]}}]}"""
                            }) { generation++ }
                    }
                }
            }
        }
        fun review() {
            ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Review earlier pins"))
            ui.onNodeWithText("Review earlier pins").performClick()
            ui.waitUntil(5000) { ui.onAllNodesWithText("Add to draft").fetchSemanticsNodes().isNotEmpty() }
            ui.waitForIdle()
            ui.onNodeWithText("Add to draft").assertIsDisplayed().performClick()
            ui.waitForIdle()
        }
        ui.waitForIdle()
        assertEquals(0, reads)
        review()
        ui.onNodeWithText("Cancel").performClick()
        ui.waitForIdle()
        assertTrue(load().layout.pins.isEmpty())
        assertTrue(load().layout.smart.isEmpty())
        review()
        ui.onAllNodesWithText("Save layout").onFirst().performClick()
        ui.waitForIdle()
        val saved = load().layout
        assertEquals(listOf("Jazz", "Album", "Great songs"), saved.pins.map { it.title })
        assertEquals("local", saved.pins[1].id)
        assertEquals(saved.smart.single().pin.key, saved.pins.last().key)
        assertEquals(4, saved.smart.single().rules.filter.rating)
        assertTrue(saved.smart.single().rules.filter.descending)
        assertEquals(2, reads)
    }

    @Test fun previewRejectsManualReadsBeforeConstructingAWebView() {
        assertFalse(ui.activity.canReadEarlierWebStorage)
        val session = runBlocking { JourneyServer().client("otohari").link("Phone") {} }
        val model = HomeModel(ui.activity.getSharedPreferences("preview-home", 0))
        runBlocking {
            model.connect(session, rememberedPhone = true)
            val owner = requireNotNull(session.earlierPlaybackOwner(requireNotNull(model.storageKey)))
            assertTrue(runCatching { readEarlierPins(ui.activity, owner) }.exceptionOrNull() is IllegalStateException)
            // Separate previews have no scripts. Reject them before opening assets or WebView.
            assertTrue(runCatching { earlierLayouts(ui.activity, owner, false, 0) }.exceptionOrNull() is IllegalStateException)
            assertTrue(runCatching { earlierSavedQueues(ui.activity, owner, "") }.exceptionOrNull() is IllegalStateException)
        }
    }

    @Test fun rememberedPhoneRecoversPlaylistPinsOncePerLiveListenerWithoutOverwritingEdits() {
        val prefs = ui.activity.getSharedPreferences("recover-playlist-pins", 0)
        val server = JourneyServer()
        val session = runBlocking { server.client("otohari").link("Phone") {} }
        val raw = """{"pins":[{"kind":"playlist","id":"p","title":"Old title"},
            {"kind":"dn-smart","id":"s","title":"Weekly"}],"mixes":[]}"""
        var reads = 0
        fun load(remembered: Boolean = true, data: String = raw) = HomeModel(prefs).also { model ->
            runBlocking {
                model.connect(session, rememberedPhone = remembered)
                model.recoverPlaylistPins(session) { identity ->
                    assertEquals("https://music.example/dn", identity.server.trimEnd('/'))
                    assertEquals(server.listener, identity.user)
                    reads++
                    data
                }
            }
        }
        val original = load(remembered = false)
        assertEquals(0, reads)
        val edited = app.otohari.core.Pin(app.otohari.core.Kind.Playlist, "p", "New name")
        original.toggle(edited)
        assertEquals(listOf(edited), load(data = "{").layout.pins)
        val upgraded = load()
        assertEquals(listOf("New name", "Weekly"), upgraded.layout.pins.map { it.title })
        upgraded.toggle(upgraded.layout.pins.last())
        assertEquals(listOf(edited), load().layout.pins)
        assertEquals(2, reads)

        server.listener = "other"
        val fresh = load()
        assertEquals(listOf("Old title", "Weekly"), fresh.layout.pins.map { it.title })
        assertEquals(3, reads)
        server.listener = "listener"
        assertEquals(listOf(edited), load().layout.pins)
        assertEquals(3, reads)
    }

    @Test fun interruptedPinReadRetriesOnceAndAnEmptyResultSkipsLaterReads() {
        val prefs = ui.activity.getSharedPreferences("recover-empty", 0)
        val server = JourneyServer()
        val session = runBlocking { server.client("otohari").link("Phone") {} }
        var attempts = 0
        fun launch() = runBlocking {
            val model = HomeModel(prefs)
            model.connect(session, rememberedPhone = true)
            model.recoverPlaylistPins(session) {
                attempts++
                if (attempts == 1) throw java.io.IOException("Reader timed out")
                null
            }
            model
        }
        val original = launch()
        val pin = app.otohari.core.Pin(app.otohari.core.Kind.Playlist, "current", "Current")
        original.toggle(pin)
        assertEquals(listOf(pin), launch().layout.pins)
        assertEquals(listOf(pin), launch().layout.pins)
        assertEquals(2, attempts)
        server.listener = "other"
        assertTrue(launch().layout.pins.isEmpty())
        assertEquals(3, attempts)
    }

    @Test fun changedOwnerDuringPlaylistRecoveryDoesNotConsumeAttemptOrWritePins() {
        val prefs = ui.activity.getSharedPreferences("recover-playlist-owner", 0)
        val session = runBlocking { JourneyServer().client("otohari").link("Phone") {} }
        val raw = """{"pins":[{"kind":"playlist","id":"p","title":"Road"}],"mixes":[]}"""
        val interrupted = HomeModel(prefs)
        runBlocking {
            interrupted.connect(session, rememberedPhone = true)
            interrupted.recoverPlaylistPins(session) { session.offlineOnly = true; raw }
        }
        assertTrue(interrupted.layout.pins.isEmpty())
        session.offlineOnly = false
        val next = HomeModel(prefs)
        runBlocking {
            next.connect(session, rememberedPhone = true)
            next.recoverPlaylistPins(session) {
                next.toggle(app.otohari.core.Pin(app.otohari.core.Kind.Playlist, "native", "New pin"))
                raw
            }
        }
        assertEquals(listOf("New pin", "Road"), next.layout.pins.map { it.title })
        val restored = HomeModel(prefs)
        runBlocking { restored.connect(session, rememberedPhone = true) }
        assertEquals(next.layout.pins, restored.layout.pins)
    }
}
