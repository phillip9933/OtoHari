package app.otohari.listening

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.otohari.core.GridBackground
import app.otohari.core.InfoStyle
import app.otohari.core.LayoutTarget
import app.otohari.core.LcdPanel
import app.otohari.core.PlayerField
import app.otohari.core.PlayerGrid
import app.otohari.core.PlayerTile
import app.otohari.core.SkinPreset
import app.otohari.core.StudioFraming
import app.otohari.core.TileAlign
import app.otohari.core.TileAppearance
import app.otohari.playback.LibraryPlayer
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w568dp-h320dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SkinCaptionTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun portraitPreviewOnAShortLandscapePhone() = preview(LayoutTarget.PhonePortrait, 1f)

    @Test @Config(qualifiers = "w320dp-h568dp-port-mdpi")
    fun landscapePreviewOnANarrowPortraitPhone() = preview(LayoutTarget.PhoneLandscape, 1f)

    @Test @Config(qualifiers = "w568dp-h256dp-land-mdpi")
    fun editorKeepsActionsReachableInShortLandscape() = preview(LayoutTarget.PhonePortrait, 1.6f)

    @Test @Config(qualifiers = "w320dp-h568dp-port-mdpi")
    fun editorKeepsActionsReachableInNarrowPortrait() = preview(LayoutTarget.PhoneLandscape, 1.6f)

    @Test @Config(qualifiers = "w320dp-h568dp-port-mdpi")
    fun editorKeepsActionsReachableAtDoubleSize() = preview(LayoutTarget.PhoneLandscape, 2f)

    @Test fun landscapePreviewOnLandscapePhone() = preview(LayoutTarget.PhoneLandscape, 1f)

    @Test fun cornerHeaderIsLimitedToWidePhoneDecks() {
        val wide = SkinPreset.Studio.create(true)
        assertEquals(PhoneHeaderMode.Corner, wide.phoneHeader(LayoutTarget.PhoneLandscape))
        assertEquals(PhoneHeaderMode.Corner, SkinPreset.Tape.create(true).phoneHeader(LayoutTarget.PhoneLandscape))
        assertEquals(PhoneHeaderMode.Separate, wide.phoneHeader(LayoutTarget.PhoneLandscape, lyrics = true))
        assertEquals(PhoneHeaderMode.Separate, wide.phoneHeader(LayoutTarget.TabletLandscape))
        assertEquals(PhoneHeaderMode.Separate, wide.phoneHeader(LayoutTarget.TV))
        assertEquals(PhoneHeaderMode.Separate, wide.phoneHeader(LayoutTarget.PhonePortrait))
        assertEquals(PhoneHeaderMode.Cover, SkinPreset.Studio.create(false).phoneHeader(LayoutTarget.PhonePortrait))
    }

    @Test fun librarySampleUsesTheTargetDeckFraming() {
        var target by mutableStateOf(LayoutTarget.PhoneLandscape)
        var observed: StudioFraming? = null
        val grid = SkinPreset.Studio.create(true)
        ui.setContent {
            ListeningTheme(null, ArtworkSurface(), true) {
                val cover = LocalSkinCover.current
                val inspect: @Composable (Modifier) -> Unit = { modifier ->
                    val frame = studioFraming
                    SideEffect { observed = frame }
                    cover(modifier)
                }
                CompositionLocalProvider(LocalSkinCover provides inspect) {
                    LayoutSample(grid, target, Modifier.fillMaxSize(), phone = true)
                }
            }
        }
        capture("library-studio-landscape")
        ui.runOnIdle {
            assertEquals(StudioFraming.FullDeck, observed)
            target = LayoutTarget.TabletLandscape
        }
        ui.runOnIdle { assertEquals(StudioFraming.CloseUp, observed) }
    }

    @Test fun librarySampleRestoresTheSelectedBackdrop() {
        // Leave the top left open to measure the backdrop without covering it with a tile.
        val grid = requireNotNull(PlayerGrid.starter(true).removing(PlayerField.Artwork))
        var treatment by mutableStateOf(GridBackground.OledBlack)
        ui.setContent {
            ListeningTheme(null, ArtworkSurface(), true) {
                val sample = requireNotNull(grid.withBackground(treatment.key, dim = 0, blur = 0))
                LayoutSample(sample, LayoutTarget.PhoneLandscape, Modifier.fillMaxSize(), phone = true)
            }
        }
        val black = capture("library-oled")
        assertEquals(Color.BLACK, black.getPixel(12, 12))
        ui.runOnIdle { treatment = GridBackground.AlbumGradient }
        val gradient = capture("library-album-gradient")
        assertNotEquals(Color.BLACK, gradient.getPixel(12, 12))
        assertNotEquals(gradient.getPixel(12, 12), gradient.getPixel(gradient.width / 3, gradient.height / 3))
    }

    private fun preview(target: LayoutTarget, scale: Float) {
        val session = runBlocking { JourneyServer().client("otohari").link("Phone") {} }
        val player = LibraryPlayer(ui.activity, session, rememberQueue = true)
        player.connectQueue("test.sample")
        val prefs = player.preferences
        val grid = SkinPreset.Studio.create(target.wide)
        prefs.saveGrid(target, grid)
        ui.setContent {
            DisposableEffect(player) { onDispose { player.release() } }
            CompositionLocalProvider(LocalDensity provides Density(1f, scale)) {
                ListeningTheme(player, ArtworkSurface(), true, false) {
                    var mode by remember { mutableStateOf(PhoneHeaderMode.Separate) }
                    Box(Modifier.fillMaxSize().listeningInsets(false) { mode != PhoneHeaderMode.Separate }) {
                        GridEditor(prefs, target, false, onFullPreview = { mode = it }) {}
                    }
                }
            }
        }
        val where = target.id + "-" + scale + if (target.wide && ui.activity.resources.configuration.screenWidthDp == 568) "-wide" else ""
        capture("editor-" + where)
        val picker = ui.onNodeWithText(target.title, useUnmergedTree = true).textLayout()
        assertFalse("Profile should fit the screen picker",
            (0 until picker.lineCount).any(picker::isLineEllipsized))
        val preview = ui.onNodeWithText("Preview").performScrollTo().assertIsDisplayed()
        capture("scrolled-" + where)
        preview.performClick()
        val back = ui.onNodeWithContentDescription("Back to editing").assertIsDisplayed()
        capture("preview-" + where)
        fun title(text: String) = ui.onNode(hasText(text) and hasAnyAncestor(hasTestTag("preview-player-title")),
            useUnmergedTree = true).assertIsDisplayed()
        val label = title("Midnight Lines")
        val layout = label.textLayout()
        assertFalse("Clipped title at " + layout.size, layout.hasVisualOverflow || layout.isLineEllipsized(0))
        val sample = ui.onNodeWithTag("player-sample-text")
        val button = sample.fetchSemanticsNode().boundsInRoot
        assertTrue("Sample text target", button.width >= 48f && button.height >= 48f)
        sample.assertHasClickAction().assertIsDisplayed().performClick()
        ui.onNodeWithText("Standard").assertIsDisplayed().assertIsSelected()
        ui.onNodeWithText("Long title").performClick()
        val longTitle = "A bright new morning in a small room overlooking the Pacific"
        title(longTitle)
        capture("long-" + where)
        sample.performClick()
        ui.onNodeWithText("Special characters").performClick()
        title("Soft Focus")
        ui.onNode(hasText("Ink & Glass") and hasAnyAncestor(hasTestTag("preview-player-artist")),
            useUnmergedTree = true).assertIsDisplayed()
        sample.performClick()
        ui.onNodeWithText("Missing tags").performClick()
        title("Unknown track")
        back.performClick()
        ui.onNodeWithText("Apply layout").assertIsDisplayed()
        val styleTool = ui.onNode(hasContentDescription("Style") or hasText("Style")).assertIsDisplayed()
        val bounds = styleTool.fetchSemanticsNode().boundsInRoot
        assertTrue("Style needs a touch target at " + bounds, bounds.width >= 48f && bounds.height >= 48f)
        styleTool.performClick()
        capture("style-" + where)
        ui.onNodeWithContentDescription("Preview").assertIsDisplayed().performClick()
        title("Unknown track")
        ui.onNodeWithContentDescription("Back to designer").performClick()
        ui.onNodeWithText("Use changes").assertIsDisplayed()
        val profile = ui.onNodeWithText(target.title, useUnmergedTree = true).assertIsDisplayed().textLayout()
        assertFalse("Profile should fit the designer header",
            (0 until profile.lineCount).any(profile::isLineEllipsized))
        assertEquals(target.title.length, profile.getLineEnd(profile.lineCount - 1))
        assertTrue(profile.getLineBottom(profile.lineCount - 1) <= profile.size.height + .5f)
        ui.runOnIdle {
            assertEquals(grid, prefs.grids.value[target])
            assertNull(prefs.draft(target))
        }
    }

    private fun SemanticsNodeInteraction.textLayout(): TextLayoutResult {
        val result = mutableListOf<TextLayoutResult>()
        performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(result) }
        return result.single()
    }

    @Test @Config(qualifiers = "w320dp-h568dp-port-mdpi")
    fun livePortraitCaptionsRespectTileHeight() = liveCaptions(false)

    @Test @Config(qualifiers = "w568dp-h256dp-land-mdpi")
    fun liveLandscapeCaptionsRespectTileHeight() = liveCaptions(true)

    private fun liveCaptions(wide: Boolean) {
        val grid = SkinPreset.Studio.create(wide)
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1.6f)) {
                ListeningTheme(null, ArtworkSurface(), true) {
                    PhoneGridFrame(grid, grid.phoneHeader(windowTarget(false)), header = {
                        PhoneGridHeader(grid, back = { Spacer(Modifier.size(48.dp)) }, queue = {}, output = {})
                    }) {
                        PlayerCanvas(grid, Modifier.fillMaxSize()) { tile ->
                            when (tile.field) {
                                PlayerField.Title -> StyledPlayerCaption(tile, "Hag", false)
                                PlayerField.Artist -> StyledPlayerCaption(tile.copy(fontWeight = "medium"), "Joey", false)
                                else -> SampleTile(tile, null, true, false, false, false, phone = true) {}
                            }
                        }
                    }
                }
            }
        }
        capture("live-" + if (wide) "landscape" else "portrait")
        val labels = listOf("Hag", "Joey") + if (wide) listOf("1:24 / 3:42") else listOf("1:24", "3:42")
        for (label in labels) {
            val text = ui.onNode(hasText(label),
                useUnmergedTree = true).assertIsDisplayed().textLayout()
            assertEquals(1, text.lineCount)
            assertTrue("Clipped " + label + " line " + text.getLineBottom(0) + " > " + text.size.height,
                text.getLineBottom(0) <= text.size.height + .5f)
            assertFalse(text.isLineEllipsized(0))
            assertTrue("Keep large text where space permits", text.getLineBottom(0) >= 16f)
        }
    }

    @Test @Config(qualifiers = "w320dp-h568dp-port-mdpi")
    fun straightTextAnchorsTheReservedBlockAndWrapsLongCaptions() {
        val edges = listOf("start", "center", "end")
        val tile = PlayerTile(PlayerField.Text, 0, 0, 30, 8, align = TileAlign.Center, maxLines = 2)
        ui.setContent {
            ListeningTheme(null, ArtworkSurface(), true) {
                Column(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black)) {
                    for (edge in edges) {
                        Box(Modifier.height(100.dp).fillMaxWidth()) {
                            StyledPlayerCaption(tile.copy(appearance = TileAppearance(vAlign = edge, reserveLines = true)),
                                "Mira · " + edge, false)
                        }
                    }
                    Box(Modifier.height(88.dp).width(160.dp)) {
                        StyledPlayerCaption(tile.copy(fontWeight = "medium", appearance = TileAppearance(vAlign = "end")),
                            CaptionSample.Long.title, false)
                    }
                    Box(Modifier.height(160.dp).width(56.dp)) {
                        StyledPlayerCaption(tile.copy(fontWeight = "medium", appearance = TileAppearance(
                            textOrientation = "vertical", vAlign = "end")), "Ink & Glass", false)
                    }
                }
            }
        }
        capture("straight")
        for ((i, edge) in edges.withIndex()) {
            val frame = ui.onNodeWithText("Mira · " + edge).fetchSemanticsNode().boundsInRoot
            assertTrue("Two lines reserved", frame.height >= 30f)
            assertEquals(2f + i * (96f - frame.height) / 2f, frame.top - i * 100f, 1f)
        }
        val title = ui.onNodeWithText(CaptionSample.Long.title).assertIsDisplayed().textLayout()
        assertEquals(2, title.lineCount)
        assertTrue(title.isLineEllipsized(1))
        val vertical = ui.onNodeWithText("Ink & Glass").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("Vertical bottom is on the left after clockwise rotation", vertical.left < 5f && vertical.width < 22f)
    }

    @Test @Config(qualifiers = "w320dp-h568dp-port-mdpi")
    fun narrowInlineTimelineLeavesRoomForScrubbingWithAllTimes() {
        val tile = PlayerTile(PlayerField.Timeline, 0, 0, 19, 4,
            timeline = app.otohari.core.TimelineOptions(showRemaining = true))
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 1.6f)) {
                ListeningTheme(null, ArtworkSurface(), true) {
                    Box(Modifier.size(164.dp, 40.dp)) {
                        PlaybackBarPreview(tile.timeline, tile)
                    }
                }
            }
        }
        capture("fader")
        val stamp = ui.onNodeWithText("1:24 / 3:42 / −2:18").assertIsDisplayed()
        val text = stamp.textLayout()
        assertFalse("All selected times should remain visible", text.isLineEllipsized(0))
        assertTrue("Keep times readable", text.getLineBottom(0) >= 11f)
        assertTrue("Keep a usable rail", stamp.fetchSemanticsNode().boundsInRoot.left >= 48f)
    }

    @Test fun sampleCaptionFieldsMatchTheInspector() {
        val tile = PlayerTile(PlayerField.Text, 0, 0, 30, 10,
            template = "{title} · {artist} · {album} · {position}/{count} · {elapsed} · {remaining} · {duration}")
        assertEquals("Midnight Lines · Mira · After Hours · 1/4 · 1:24 · 2:18 · 3:42",
            CaptionSample.Standard.caption(tile))
        assertEquals("Soft Focus · Ink & Glass · Live · 3/4 · 1:24 · 2:18 · 3:42",
            CaptionSample.Symbols.caption(tile))
        assertEquals("Unknown track · Unknown artist · No cover · 4/4 · 1:24 · 2:18 · 3:42",
            CaptionSample.Missing.caption(tile))
    }

    @Test fun joinedLcdCaptionsUseTheFullPanelWidth() {
        val tile = PlayerTile(PlayerField.Text, 0, 0, 30, 8, infoStyle = InfoStyle.Display)
        ui.setContent {
            ListeningTheme(null, ArtworkSurface(), true) {
                Column {
                    Box(Modifier.size(180.dp, 50.dp)) {
                        StyledPlayerCaption(tile, "Standalone", false)
                    }
                    Box(Modifier.size(180.dp, 50.dp)) {
                        StyledPlayerCaption(tile.copy(appearance = TileAppearance(lcdPanel = LcdPanel.Green)),
                            "Shared panel", false)
                    }
                }
            }
        }
        val standalone = ui.onNodeWithText("Standalone").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val joined = ui.onNodeWithText("Shared panel").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertEquals(176f, joined.width, .5f)
        assertEquals(16f, joined.width - standalone.width, .5f)
    }

    @Test fun curvedCaptionsHonorBothVerticalEdges() {
        var angle by mutableFloatStateOf(90f)
        val tile = PlayerTile(PlayerField.Text, 0, 0, 30, 10, align = TileAlign.Center)
        ui.setContent {
            ListeningTheme(null, ArtworkSurface(), true) {
                Column(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black)) {
                    for (edge in listOf("start", "center", "end")) {
                        Box(Modifier.height(100.dp).width(240.dp)) {
                            StyledPlayerCaption(tile.copy(appearance = TileAppearance(vAlign = edge),
                                curveAngle = angle), "Moon over the city", false)
                        }
                    }
                }
            }
        }
        for (direction in listOf(90f, -90f)) {
            ui.runOnIdle { angle = direction }
            val image = capture("curved-" + direction)
            val ranges = (0..2).map { i ->
                val lit = (0..99).filter { y -> (0..239).any { x -> Color.green(image.getPixel(x, y + 100 * i)) >= 96 } }
                assertTrue("Empty curve", lit.isNotEmpty())
                lit.first()..lit.last()
            }
            assertTrue("Curves should move with vertical alignment: " + ranges,
                ranges[0].first + 8 < ranges[1].first && ranges[1].first + 8 < ranges[2].first)
        }
    }

    private fun capture(name: String): Bitmap = ui.runOnIdle {
        val view = ui.activity.findViewById<View>(android.R.id.content)
        val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(image))
        System.getenv("OTOHARI_NAV_CAPTURE")?.takeIf { it.isNotBlank() }?.let {
            File(it).mkdirs()
            File(it, name + ".png").outputStream().use { out -> image.compress(Bitmap.CompressFormat.PNG, 100, out) }
        }
        image
    }
}
