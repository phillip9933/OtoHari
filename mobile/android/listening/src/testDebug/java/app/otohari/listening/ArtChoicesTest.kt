package app.otohari.listening

import android.graphics.Bitmap
import kotlin.math.abs
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import app.otohari.core.*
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
class ArtChoicesTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun finishOverlaysStudioAndResetRestoresLabelsAndPaint() {
        val original = PlayerTile(PlayerField.Previous, 0, 0, 5, 5,
            appearance = TileAppearance(showLabel = true, labelName = "Back", buttonColor = "#233445"))
        var tile by mutableStateOf(original)
        var active by mutableStateOf(false)
        val skin = PlayerSkin(keys = "silver")
        ui.setContent {
            ListeningTheme(null, ArtworkSurface(), true) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    ArtChoices(tile) { tile = it }
                    Box(Modifier.size(96.dp)) {
                        CompositionLocalProvider(LocalDeckKey provides tile.skinDeckKey(null, skin)) {
                            TransportKey("Previous song", Transport.Previous, active = active) { active = !active }
                        }
                    }
                }
            }
        }
        for (name in KEY_ART) {
            ui.onNodeWithText(name.replaceFirstChar { it.uppercaseChar() }).performClick().assertIsSelected()
            ui.runOnIdle { assertEquals(original.copy(keyArt = name), tile) }
            ui.onNodeWithText("Back", useUnmergedTree = true).assertIsDisplayed()
        }
        ui.onNodeWithContentDescription("Previous song").performClick().assertIsSelected()
        ui.onNodeWithText("Layout default").performClick()
        ui.runOnIdle { assertEquals(original, tile) }
        assertNull(original.copy(appearance = TileAppearance()).skinDeckKey(null, null))
        assertEquals("silver", original.copy(appearance = TileAppearance()).skinDeckKey(null, skin)?.skinKey)
    }

    @Test fun layoutTransportShowsSavedLabelsInPreviewAndPlayback() {
        val skin = PlayerSkin(keys = "silver")
        var look by mutableStateOf(TileAppearance(showLabel = true, labelName = "Back", labelPosition = "above"))
        ui.setContent {
            ListeningTheme(null, ArtworkSurface(), true) {
                val tile = PlayerTile(PlayerField.Previous, 0, 0, 5, 5, appearance = look)
                val deck = tile.skinDeckKey(null, skin)
                Row {
                    Box(Modifier.size(72.dp)) { PhoneTileSample(tile, deck, true) }
                    Box(Modifier.size(72.dp)) {
                        CompositionLocalProvider(LocalDeckKey provides deck) {
                            TransportKey("Previous song", Transport.Previous) {}
                        }
                    }
                }
            }
        }
        fun labels(text: String) = ui.onAllNodesWithText(text, useUnmergedTree = true)
        labels("Back").assertCountEquals(2)
        ui.runOnIdle { look = look.copy(showLabel = false) }
        labels("Back").assertCountEquals(0)
        ui.runOnIdle { look = TileAppearance(showLabel = true) }
        labels("Previous").assertCountEquals(2)
        ui.onNodeWithContentDescription("Previous song").assertHasClickAction()
    }

    @Test fun previewMatchesPlaybackAndLettersFollowArcs() {
        val plain = PlayerTile(PlayerField.Previous, 0, 0, 5, 5)
        val caption = PlayerTile(PlayerField.Title, 5, 0, 20, 5, align = TileAlign.Center)
        val studio = PlayerSkin(keys = "silver")
        ui.setContent {
            ListeningTheme(null, ArtworkSurface(), true) {
                Column(Modifier.fillMaxSize().background(Color(0xff181a1e))) {
                    KEY_ART.forEachIndexed { i, name ->
                        val tile = plain.copy(keyArt = name)
                        val text = caption.copy(typeArt = TYPE_ART[i])
                        Row(Modifier.fillMaxWidth().height(72.dp)) {
                            Box(Modifier.size(72.dp)) { PhoneTileSample(tile, tile.skinDeckKey(null, studio), true) }
                            Box(Modifier.size(72.dp)) {
                                CompositionLocalProvider(LocalDeckKey provides tile.skinDeckKey(null, null)) {
                                    TransportKey("Previous song", Transport.Previous) {}
                                }
                            }
                            Box(Modifier.weight(1f)) { StyledPlayerCaption(text, "Artist", false) }
                            Box(Modifier.weight(1f)) {
                                StyledPlayerCaption(text.copy(curveAngle = 110f), "Track", false)
                            }
                        }
                    }
                }
            }
        }
        ui.onAllNodesWithContentDescription("Track").assertCountEquals(TYPE_ART.size)
        val bitmap = ui.runOnIdle {
            val view = ui.activity.findViewById<View>(android.R.id.content)
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
        System.getenv("OTOHARI_NAV_CAPTURE")?.takeIf { it.isNotBlank() }?.let { path ->
            File(path).mkdirs()
            File(path, "key-art.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        val fingerprint = mutableSetOf<Int>()
        for ((i, name) in KEY_ART.withIndex()) {
            fun sample(x: Int) = IntArray(72 * 72).also { bitmap.getPixels(it, 0, 72, x, i * 72, 72, 72) }
            val key = sample(0)
            // Android can round an antialiased edge differently when rasterizing the
            // same glyph one cell to the right. Allow only two levels per channel.
            val live = sample(72)
            for (pixel in key.indices) for (shift in 0..24 step 8) {
                val difference = abs(((key[pixel] ushr shift) and 255) - ((live[pixel] ushr shift) and 255))
                if (difference > 2) fail("$name changed at pixel $pixel (channel $shift)")
            }
            assertTrue(name, key.distinct().size > 2 && fingerprint.add(key.contentHashCode()))
            assertTrue(TYPE_ART[i], sample(280).distinct().size > 2)
        }
    }

    @Test fun rimFollowsTheRecordEvenWithVerticalImportedCaptions() {
        val source = PlayerTile(PlayerField.Title, 0, 0, 20, 5, align = TileAlign.End, typeArt = "poster",
            infoStyle = InfoStyle.Label, curveRadius = 1.5f, marquee = true,
            appearance = TileAppearance(textOrientation = "vertical", vAlign = "end"))
        ui.setContent {
            Box(Modifier.size(300.dp).background(Color.Black)) {
                StyledPlayerCaption(source.copy(rim = "above", curveAngle = 120f), "Crown", false)
                StyledPlayerCaption(source.copy(rim = "below", curveAngle = -120f), "Base", false)
            }
        }
        ui.onNodeWithContentDescription("Crown").assertIsDisplayed()
        ui.onNodeWithContentDescription("Base").assertIsDisplayed()
        val b = ui.runOnIdle {
            val view = ui.activity.findViewById<View>(android.R.id.content)
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
        fun lit(rows: IntRange) = rows.sumOf { y -> (0 until 300).count { x ->
            android.graphics.Color.red(b.getPixel(x, y)) > 120
        } }
        assertTrue(lit(0..42) > 10)
        assertTrue(lit(258..299) > 10)
        assertEquals(0, lit(43..257))
    }

    @Test fun changingMixedLetteringPreservesTextAndPlacement() {
        val original = PlayerTile(PlayerField.Text, 0, 0, 12, 5, curveAngle = -90f,
            template = "{title}", textOutline = true, fontWeight = "heavy")
        var sample by mutableStateOf(original)
        var mixed by mutableStateOf(true)
        ui.setContent {
            ListeningTheme(null, ArtworkSurface(), true) {
                ArtChoices(sample, mixed) { sample = it; mixed = false }
            }
        }
        ui.onNodeWithText("Layout default").assertIsEnabled()
        for (name in TYPE_ART) {
            ui.onNodeWithText(name.replaceFirstChar { it.uppercaseChar() }).performClick().assertIsSelected()
            ui.runOnIdle { assertEquals(original.copy(typeArt = name), sample) }
        }
        ui.onNodeWithText("Layout default").performClick().assertIsNotEnabled()
        ui.runOnIdle { assertEquals(original, sample) }
    }
}
