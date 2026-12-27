package app.otohari.listening

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalLayoutDirection
import app.otohari.core.GridArtwork
import app.otohari.core.Visualizer
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w390dp-h700dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MediaDeckRenderTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun savedDecksKeepMovingPartsAndWindowsClearWhenRepaintedOrCropped() {
        var mode by mutableStateOf(Visualizer.Tape)
        var paint by mutableStateOf(false)
        var keys by mutableStateOf(true)
        var vertical by mutableStateOf(false)
        ui.setContent {
            val tape = mode.cassette
            val layout = GridArtwork(style = if (tape) "cassette" else "cd",
                deckColor = if (paint) "#4864ae" else null, tapeColor = if (tape && paint) "#821644" else null,
                orientation = if (vertical) "vertical" else "horizontal")
            CompositionLocalProvider(LocalDeckKeys provides keys, LocalLayoutDirection provides LayoutDirection.Ltr) {
                Box(Modifier.fillMaxSize().background(Color(0xff0a1010))) {
                    SampleDeck(mode, layout, Modifier.size(380.dp))
                }
            }
        }
        val faces = mutableSetOf<Int>()
        for (model in listOf(Visualizer.Tape, Visualizer.Portable, Visualizer.Deck, Visualizer.ClearCD, Visualizer.PortableCD)) {
            ui.runOnIdle { mode = model; paint = false; keys = true; vertical = false }
            val original = capture(model.key)
            ui.runOnIdle { paint = true }
            val custom = capture(model.key + "-paint")
            val px = if (model.cassette) 111 else 170
            val py = if (model.cassette) 174 else 125
            val window = samples(original, px, py)
            assertTrue("Blank window on ${model.key}", window.distinct().size > 30)
            assertEquals("Tint covered the window on ${model.key}", window, samples(custom, px, py))
            val body = samples(original, 99, 39)
            assertNotEquals(model.key, body, samples(custom, 99, 39))
            assertTrue("Duplicate finish on ${model.key}", faces.add(body.hashCode()))
            ui.runOnIdle { keys = false; paint = false }
            val hidden = capture(model.key + "-cropped")
            assertEquals(window, samples(hidden, px, py))
            assertEquals(hidden.getPixel(12, 420), hidden.getPixel(190, 348))
            assertNotEquals(original.getPixel(190, 348), hidden.getPixel(190, 348))
            if (model.cassette) {
                ui.runOnIdle { vertical = true }
                val rotated = capture(model.key + "-vertical")
                assertEquals(rotated.getPixel(12, 420), rotated.getPixel(348, 190))
                assertTrue(samples(rotated, py, 380 - px).distinct().size > 30)
            }
        }
    }

    private fun samples(b: Bitmap, x: Int, y: Int) =
        (-14..14 step 2).flatMap { dy -> (-14..14 step 2).map { dx -> b.getPixel(x + dx, y + dy) } }

    private fun capture(name: String): Bitmap {
        ui.waitForIdle()
        val b = ui.runOnIdle {
            val v = ui.activity.findViewById<View>(android.R.id.content)
            Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)) }
        }
        System.getenv("OTOHARI_NAV_CAPTURE")?.takeIf { it.isNotBlank() }?.let { path ->
            File(path).mkdirs()
            File(path, "face-$name.png").outputStream().use {
                Bitmap.createBitmap(b, 0, 0, 380, 380).compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        }
        return b
    }
}
