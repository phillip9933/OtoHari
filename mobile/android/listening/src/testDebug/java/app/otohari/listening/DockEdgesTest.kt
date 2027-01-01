package app.otohari.listening

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import app.otohari.core.InterfaceAppearance
import app.otohari.core.PanelSurface
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w390dp-h840dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DockEdgesTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun surfaceReachesBothSidesAndSystemBarWhileButtonsStaySafe() {
        val style = InterfaceAppearance(surface = PanelSurface.Solid)
        ui.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalDockEdges provides DockEdges(36, 16, 28, 390)) {
                    Box(Modifier.fillMaxSize().background(Color.Black)
                        .absolutePadding(left = 36.dp, right = 16.dp, bottom = 28.dp),
                        contentAlignment = Alignment.BottomCenter) {
                        Column {
                            Box(Modifier.fillMaxWidth().dockedBarPanel(Color.Blue, style)) {
                                Box(Modifier.height(48.dp).fillMaxWidth().testTag("mini"))
                            }
                            Box(Modifier.fillMaxWidth().dockedBarPanel(Color.Red, style, bottom = true)) {
                                Box(Modifier.height(48.dp).fillMaxWidth().testTag("nav"))
                            }
                        }
                    }
                }
            }
        }
        val nav = ui.onNodeWithTag("nav").fetchSemanticsNode().boundsInRoot
        val mini = ui.onNodeWithTag("mini").fetchSemanticsNode().boundsInRoot
        assertEquals(36f, nav.left, .5f)
        assertEquals(374f, nav.right, .5f)
        assertEquals(mini.bottom, nav.top, .5f)
        val bmp = ui.runOnIdle {
            val view = ui.activity.findViewById<View>(android.R.id.content)
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
        assertEquals(bmp.height - 28f, nav.bottom, .5f)
        for (x in listOf(0, bmp.width / 2, bmp.width - 1)) {
            assertEquals(Color.Blue.toArgb(), bmp.getPixel(x, mini.center.y.toInt()))
            assertEquals(Color.Red.toArgb(), bmp.getPixel(x, nav.center.y.toInt()))
            assertEquals(Color.Red.toArgb(), bmp.getPixel(x, bmp.height - 1))
        }
        assertFalse(DockEdges(36, 16, 28, 390).fullWidth(192))
    }
}
