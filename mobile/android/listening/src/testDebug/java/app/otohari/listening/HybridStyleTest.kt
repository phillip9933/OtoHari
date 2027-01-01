package app.otohari.listening

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.runBlocking
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w390dp-h844dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HybridStyleTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val target = LayoutTarget.PhonePortrait
    private val studio = SkinPreset.Studio.create(false)
    private var applied: PlayerGrid? = null

    private fun edit(grid: PlayerGrid = studio) {
        ui.setContent {
            ListeningTheme(null, ArtworkSurface(), true) {
                Box(Modifier.fillMaxSize().padding(horizontal = 14.dp)) {
                    SkinDesigner(grid, target, false, false, {}, {}, { applied = it })
                }
            }
        }
    }

    private fun choose(name: String) = ui.onNodeWithText(name).performScrollTo().assertIsDisplayed().performClick()
    private fun tap(name: String) = ui.onNodeWithText(name).performClick()

    @Test @Config(qualifiers = "w320dp-h568dp-port-mdpi")
    fun stackMovesMixedRowsWithoutDisturbingLocks() {
        val locked = studio.withSkin(SkinPreset.Studio.design.copy(locks = setOf("media")))
        edit(locked)
        choose("Stack sections")
        ui.onNodeWithContentDescription("Move section 1 down").assertIsNotEnabled()
        ui.onNodeWithContentDescription("Move section 2 up").assertIsNotEnabled()
        ui.onNodeWithContentDescription("Move section 3 up").performScrollTo().performClick()
        capture("stack-compact")
        tap("Use changes")
        val result = requireNotNull(applied)
        assertEquals(locked.moveStack(2, -1), result)
        assertEquals(locked.item(PlayerField.Artwork), result.item(PlayerField.Artwork))
        assertEquals(result.item(PlayerField.Shuffle)?.y, result.item(PlayerField.Toggle)?.y)
        tap("Undo")
        tap("Use changes")
        assertEquals(locked, applied)
    }

    @Test fun groupRecalledWithLockedMembersOnlyPaintsAvailableButtons() {
        val ids = studio.tiles.filter { it.field in listOf(PlayerField.Previous, PlayerField.Next, PlayerField.Shuffle) }
            .map { it.id }.toSet()
        val grouped = requireNotNull(studio.saveGroup("Keys", ids))
        val locked = grouped.withSkin(SkinPreset.Studio.design.copy(locks = setOf("shortcuts")))
        edit(locked)
        tap("Select items")
        choose("Keys")
        ui.onNodeWithText("2 selected").assertIsDisplayed()
        choose("Enamel")
        ui.onNodeWithText("Key color").assertDoesNotExist()
        ui.onNodeWithText("Icon color").assertExists()
        capture("brush")
        tap("Use changes")
        assertEquals(locked.styleItems(ids) { it.copy(keyArt = "enamel") }, applied)
        assertNull(applied?.item(PlayerField.Shuffle)?.keyArt)
        ui.onNodeWithContentDescription("Delete group Keys").performScrollTo().performClick()
        tap("Delete")
        tap("Use changes")
        assertTrue(requireNotNull(applied).studio.groups.isEmpty())
        assertEquals("enamel", applied?.item(PlayerField.Previous)?.keyArt)
        tap("Undo")
        tap("Use changes")
        assertEquals(grouped.studio.groups, applied?.studio?.groups)
    }

    @Test fun groupSavedByNameStylesTextAndKeepsGeometry() {
        edit()
        tap("Select items")
        choose("Text")
        choose("Save group")
        ui.onNode(hasSetTextAction()).performTextInput("Labels")
        tap("Save")
        choose("Select all")
        choose("Labels")
        choose("Typewriter")
        capture("lettering")
        tap("Use changes")
        val ids = studio.tiles.filter { it.field.metadata }.map { it.id }.toSet()
        assertEquals(requireNotNull(studio.saveGroup("Labels", ids)).styleItems(ids) { it.copy(typeArt = "typewriter") }, applied)
    }

    @Test fun curvedTextPicksTheVisibleArcAndRetainsItsHiddenPanel() {
        val original = requireNotNull(studio.item(PlayerField.Title))
        val title = original.copy(rim = "above", appearance = original.appearance.copy(lcdPanel = LcdPanel.Cyan))
        val positioned = requireNotNull(studio.putting(title))
        edit(positioned)
        tap("Select items")
        val sample = ui.onNodeWithTag("skin-group-canvas")
        sample.performTouchInput {
            click(androidx.compose.ui.geometry.Offset(width * (title.x + title.w / 2f) / 30f,
                height * (title.y + title.h / 2f) / 40f))
        }
        ui.onNodeWithText("0 selected").assertIsDisplayed()
        sample.performTouchInput {
            val frame = requireNotNull(positioned.rimFrame(title, width.toFloat(), height.toFloat(),
                target.sampleDensity(width.toFloat())))
            click(androidx.compose.ui.geometry.Offset(frame.cx, frame.cy - frame.size * .43f))
        }
        ui.onNodeWithText("1 selected").assertIsDisplayed()
        ui.onNodeWithText("Green").assertDoesNotExist()
        ui.onNodeWithText("Vertical alignment").assertDoesNotExist()
        choose("Slab")
        capture("rim-selection")
        choose("Select all")
        choose("Green")
        tap("Use changes")
        val result = requireNotNull(applied)
        assertEquals(title.copy(typeArt = "slab"), result.item(PlayerField.Title))
        assertEquals("lcd-green", result.skin?.card)
    }

    @Test fun preservePlayOnlyAffectsBulkEditsWhileEnabled() {
        edit()
        tap("Select items")
        choose("Transport")
        ui.onNodeWithContentDescription("Keep play / pause finish").performScrollTo().performClick()
        choose("Chrome")
        tap("Use changes")
        assertEquals("chrome", applied?.item(PlayerField.Previous)?.keyArt)
        assertNull(applied?.item(PlayerField.Toggle)?.keyArt)
        tap("Remix")
        ui.onNodeWithText("Buttons with individual finishes keep their look.").performScrollTo().assertIsDisplayed()
        tap("Select items")
        ui.onNodeWithContentDescription("Keep play / pause finish").assertIsOff()
        choose("Bakelite")
        tap("Use changes")
        assertEquals("bakelite", applied?.item(PlayerField.Toggle)?.keyArt)
    }

    @Test fun designerControlsPersistAndListenerUsesOnlyExposedFields() {
        val grid = studio.withSkin(SkinPreset.Studio.design.copy(locks = setOf("controls")))
        edit(grid)
        tap("Remix")
        ui.onNodeWithText("Playback buttons").assertDoesNotExist()
        tap("Designer")
        ui.onNodeWithContentDescription("Track card").performScrollTo().assertIsOn().performClick()
        capture("remix-designer")
        choose("Try listener controls")
        ui.onNodeWithText("Track card").assertDoesNotExist()
        choose("Full disc")
        ui.onNodeWithContentDescription("Tonearm follows the song").performScrollTo().assertIsOn().performClick()
        capture("remix-listener")
        tap("Use changes")
        val result = requireNotNull(applied)
        assertTrue(result.item(PlayerField.Artwork)!!.artwork.fullRecord)
        assertFalse(result.studio.followArm)
        assertFalse("card" in requireNotNull(result.studio.remix))
        assertEquals(grid.skin, result.skin)
        assertFalse(result.withStudio(result.studio.copy(remix = emptyList())).hasRemix())
        assertFalse(PlayerGrid.studio(false).hasRemix())
    }

    @Test @Config(qualifiers = "w320dp-h568dp-port-mdpi")
    fun libraryRemixOnlyChangesTheProposedDraftAndResets() {
        val session = runBlocking { JourneyServer().client("otohari").link("Phone") {} }
        val player = LibraryPlayer(ui.activity, session, rememberQueue = true)
        player.connectQueue("test.remix")
        val prefs = player.preferences
        val current = PlayerGrid.studio(false)
        prefs.saveGrid(target, current)
        ui.setContent {
            DisposableEffect(player) { onDispose { player.release() } }
            ListeningTheme(player, ArtworkSurface(), true) {
                LayoutBrowser(prefs, target, current, false, {}, {}) { applied = it }
            }
        }
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Studio 33"))
        tap("Studio 33")
        choose("Remix")
        choose("Leather")
        capture("remix-library")
        tap("Apply to draft")
        assertEquals(studio.withSkin(SkinPreset.Studio.design.copy(surface = "leather")), applied)
        assertEquals(current, prefs.grids.value[target])
        choose("Reset remix")
        tap("Apply to draft")
        assertEquals(studio, applied)
        assertEquals(current, prefs.grids.value[target])
    }

    @Test fun editItemOverridesOnlyOnePlaybackKeyAndKeepsTheArtworkSwitchReversible() {
        val session = runBlocking { JourneyServer().client("otohari").link("Phone") {} }
        val player = LibraryPlayer(ui.activity, session, rememberQueue = true)
        player.connectQueue("test.item.style")
        val prefs = player.preferences
        prefs.saveGrid(target, studio)
        ui.setContent {
            DisposableEffect(player) { onDispose { player.release() } }
            ListeningTheme(player, ArtworkSurface(), true, false) { GridEditor(prefs, target, false) {} }
        }

        tap("Edit item")
        choose("Customize this button")
        choose("Button style")
        choose("Rocker")
        choose("Details")
        choose("Base material")
        choose("Bronze")
        ui.onNodeWithContentDescription("Show label").performScrollTo().performClick()
        ui.onNode(hasSetTextAction()).performScrollTo().performTextReplacement("Listen")
        choose("Icon")
        choose("Music")
        capture("item-key")
        tap("Apply item")
        val result = requireNotNull(prefs.draft(target))
        val key = requireNotNull(result.item(PlayerField.Toggle))
        assertTrue(key.appearance.customKey)
        assertEquals("music", key.appearance.glyph)
        assertEquals("Listen", key.buttonLabel)
        assertEquals(DeckKeyStyle.Rocker, key.skinDeckKey(null, result.skin)?.style)
        assertEquals(DeckKeyFinish.Bronze, key.skinDeckKey(null, result.skin)?.finish)
        assertNull(key.skinDeckKey(null, result.skin)?.skinKey)
        assertEquals(studio.item(PlayerField.Previous), result.item(PlayerField.Previous))

        tap("Selected item")
        choose("Artwork")
        tap("Edit item")
        choose("Record artwork")
        choose("Full record")
        choose("Use original artwork settings")
        tap("Cancel")
        assertEquals(result, prefs.draft(target))
        tap("Edit item")
        choose("Use original artwork settings")
        choose("Style")
        choose("Turntable")
        choose("Record artwork")
        choose("Full record")
        capture("item-turntable")
        tap("Apply item")
        val changed = requireNotNull(prefs.draft(target))
        assertTrue(changed.item(PlayerField.Artwork)!!.artwork.fullRecord)
        assertEquals("original", changed.skin?.media)
        tap("Undo")
        assertEquals(result, prefs.draft(target))
        assertEquals(studio, prefs.grids.value[target])
    }

    @Test fun classicArtworkChangesCoverageFromTheStyleInspectorWithoutConvertingTheGrid() {
        val classic = PlayerGrid.classicRecord(false)
        edit(classic)
        choose("Artwork")
        choose("Record artwork")
        choose("Center label")
        tap("Use changes")
        assertEquals("label", applied?.item(PlayerField.Artwork)?.artwork?.recordCoverage)
        assertNull(applied?.skin)
        choose("Record artwork")
        choose("Full record")
        capture("classic-coverage")
        tap("Use changes")
        assertEquals(classic, applied)
    }

    @Test fun importedCaptionKeepsItsLabelAndWidthInsideTheSelectedTile() {
        val tile = PlayerTile(PlayerField.Title, 0, 0, 15, 5, align = TileAlign.End,
            appearance = TileAppearance(contentWidth = 70, glyph = "music", labelName = "Song title",
                labelPosition = "above", showLabel = true, vAlign = "end"))
        ui.setContent {
            ListeningTheme(null, ArtworkSurface(), true) {
                Box(Modifier.fillMaxSize()) { TileContent(tile) { androidx.compose.material3.Text("Track") } }
            }
        }
        val top = ui.onNodeWithText("Song title").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val lower = ui.onNodeWithText("Track").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(top.bottom <= lower.top)
        assertTrue(top.left >= 117f)
        assertEquals(top.right, lower.right, 1f)
    }

    @Test fun narrowCustomKeyStillRespondsAcrossItsWholeSlot() {
        val tile = PlayerTile(PlayerField.Next, 0, 0, 5, 5, align = TileAlign.End,
            appearance = TileAppearance(contentWidth = 20, glyph = "star"))
        var presses = 0
        ui.setContent {
            ListeningTheme(null, ArtworkSurface(), true) {
                DeckButton(requireNotNull(tile.skinDeckKey(null, null)), "Next song", click = { presses++ }) {}
            }
        }
        ui.onNodeWithContentDescription("Next song").performTouchInput { click(centerLeft) }
        assertEquals(1, presses)
    }

    @Test fun iconPaintAndCustomStyleBothOverrideTheGroupMaterial() {
        val original = requireNotNull(studio.item(PlayerField.Toggle))
        val painted = original.copy(appearance = original.appearance.copy(buttonIconColor = "#2288ff"))
        val customized = original.copy(appearance = original.appearance.copy(customKey = true))
        assertNotNull(original.skinDeckKey(null, studio.skin)?.skinKey)
        assertNull(painted.skinDeckKey(null, studio.skin)?.skinKey)
        assertNull(customized.skinDeckKey(null, studio.skin)?.skinKey)
    }

    private fun capture(name: String) {
        val folder = System.getenv("OTOHARI_NAV_CAPTURE")?.takeIf { it.isNotBlank() } ?: return
        ui.runOnIdle {
            val view = ui.activity.findViewById<View>(android.R.id.content)
            val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(image))
            File(folder).mkdirs()
            File(folder, "hybrid-$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
