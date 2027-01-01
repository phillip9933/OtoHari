package app.otohari.listening

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.otohari.core.LayoutTarget
import app.otohari.core.PlayerField
import app.otohari.core.PlayerGrid
import app.otohari.core.SkinPreset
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
class SkinCropTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun tallSleevePansHorizontallyWithoutZooming() = dragToEdge(tall = true)
    @Test fun wideSleevePansVerticallyWithoutZooming() = dragToEdge(tall = false)
    @Test fun tapeKeepsItsOwnLabelShapeInsideTallArtwork() = dragToEdge(tall = true, tape = true)

    @Test @Config(qualifiers = "w568dp-h320dp-land-mdpi")
    fun shortLandscapeKeepsWholeCropReachable() = dragToEdge(tall = true, tape = true, landscape = true)

    @Test @Config(qualifiers = "w320dp-h568dp-port-mdpi")
    fun vinylAndCdStayRoundWhenSwitchingFromSleeveAndReachAllEdges() {
        val layout = SkinPreset.Sleeve.create(false)
        var result: PlayerGrid? = null
        ui.setContent {
            ListeningTheme(null, ArtworkSurface(), true) {
                SkinDesigner(layout, LayoutTarget.PhonePortrait, television = false, previewing = false,
                    preview = {}, cancel = {}, use = { result = it })
            }
        }
        ui.onNodeWithText("Artwork").performScrollTo().performClick()
        val mask = ui.onNodeWithTag("cover-crop")
        for (choice in listOf("CD", "Vinyl")) {
            ui.onNodeWithText(choice).performScrollTo().performClick()
            mask.performScrollTo()
            capture("$choice-full")
            ui.onNodeWithText("Horizontal position").assertDoesNotExist()
            ui.onNodeWithText("Vertical position").assertDoesNotExist()
        }
        ui.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress)).performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { it(175f) }
        ui.onNodeWithText("Horizontal position").assertExists()
        ui.onNodeWithText("Vertical position").assertExists()
        mask.performScrollTo().performTouchInput { swipe(center, center * .15f) }
        capture("vinyl-top-left")
        ui.onNodeWithText("Use changes").performClick()
        val skin = SkinPreset.Sleeve.design.copy(media = "realistic", zoom = 175)
        ui.runOnIdle { assertEquals(skin.copy(cropX = 0, cropY = 0), result?.skin) }
        mask.performTouchInput { swipe(center * .5f, center * 1.85f) }
        capture("vinyl-bottom-right")
        ui.onNodeWithText("Use changes").performClick()
        ui.runOnIdle { assertEquals(skin.copy(cropX = 100, cropY = 100), result?.skin) }
    }

    private fun dragToEdge(tall: Boolean, tape: Boolean = false, landscape: Boolean = false) {
        val preset = if (tape) SkinPreset.Tape else SkinPreset.Sleeve
        val target = if (landscape) LayoutTarget.PhoneLandscape else LayoutTarget.PhonePortrait
        val layout = preset.create(landscape)
        val artwork = requireNotNull(layout.item(PlayerField.Artwork))
        val tile = if (tall) artwork.copy(w = 13, padding = 12) else artwork.copy(h = 11, padding = 12)
        val original = requireNotNull(layout.putting(tile))
        var result: PlayerGrid? = null
        ui.setContent {
            ListeningTheme(null, ArtworkSurface(), true) {
                SkinDesigner(original, target, television = false, previewing = false,
                    preview = {}, cancel = {}, use = { result = it })
            }
        }
        ui.onNodeWithText("Artwork").performScrollTo().performClick()
        val mask = ui.onNodeWithTag("cover-crop").performScrollTo().assertIsDisplayed()
        val name = if (landscape) "landscape" else if (tape) "tape" else if (tall) "tall" else "wide"
        capture("$name-start")
        val bounds = mask.fetchSemanticsNode()
        assertEquals("The whole mask must fit the scroll area", bounds.size.height.toFloat(), bounds.boundsInRoot.height, 1f)
        val horizontal = tall && !tape
        ui.onNodeWithText(if (horizontal) "Horizontal position" else "Vertical position").assertExists()
        ui.onNodeWithText(if (horizontal) "Vertical position" else "Horizontal position").assertDoesNotExist()
        mask.performTouchInput {
            down(if (horizontal) center.copy(x = width * .34f) else center.copy(y = height * .34f))
            moveTo(if (horizontal) center.copy(x = width * .48f) else center.copy(y = height * .48f))
        }
        // Include an actual redraw during a drag. Undo must return to the initial crop.
        ui.waitForIdle()
        mask.performTouchInput {
            moveTo(if (horizontal) center.copy(x = width * .98f) else center.copy(y = height * .98f))
            up()
        }
        capture("$name-end")
        ui.onNodeWithText("Undo").performClick().assertIsNotEnabled()
        ui.onNodeWithText("Redo").performClick()
        ui.onNodeWithText("Use changes").performClick()
        ui.runOnIdle {
            val expected = if (horizontal) preset.design.copy(cropX = 100) else preset.design.copy(cropY = 100)
            assertEquals(original.withSkin(expected), result)
        }
    }

    private fun capture(name: String) {
        val path = System.getenv("OTOHARI_NAV_CAPTURE")?.takeIf { it.isNotBlank() } ?: return
        ui.runOnIdle {
            val view = ui.activity.findViewById<View>(android.R.id.content)
            val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(image))
            File(path).mkdirs()
            File(path, "crop-$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
