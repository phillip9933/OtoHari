package app.otohari.listening

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.audio.AudioSink
import app.droppedneedle.mobile.NativeLevels
import app.otohari.core.PlayerField
import app.otohari.core.PlayerTile
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w390dp-h700dp-port-mdpi")
class StereoVuRenderTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun editorPaintsTwoDialsInsideAnOversizedTile() {
        val tile = PlayerTile(PlayerField.Vu, 0, 0, 18, 6, padding = 0)
        ui.setContent {
            MaterialTheme {
                Box(Modifier.size(360.dp, 240.dp)) {
                    SampleTile(tile, null, preview = true, selected = false, invalid = false, handle = false, phone = true) {}
                }
            }
        }
        ui.onNodeWithContentDescription(tile.field.title).assertIsDisplayed()
        ui.runOnIdle {
            val view = ui.activity.findViewById<View>(android.R.id.content)
            val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(image))
            for (x in listOf(96, 264)) {
                assertEquals(image.getPixel(x, 42), image.getPixel(x, 198))
                assertNotEquals(image.getPixel(x, 42), image.getPixel(x, 110))
                assertTrue((80..155).map { y -> image.getPixel(x, y) }.distinct().size > 18)
            }
        }
    }

    @Test fun stereoReadPreservesConcurrentSpectrum() {
        val tap = NativeLevels()
        val sink = tap.observe(Proxy.newProxyInstance(AudioSink::class.java.classLoader, arrayOf(AudioSink::class.java)) { _, method, args ->
            if (method.name == "handleBuffer") {
                (args!![0] as ByteBuffer).apply { position(limit()) }
                true
            } else null
        } as AudioSink)
        sink.configure(Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).setPcmEncoding(C.ENCODING_PCM_16BIT)
            .setChannelCount(2).setSampleRate(48000).build(), 0, null)
        assertNull(tap.read(true))
        val pcm = ByteBuffer.allocate(4096).order(ByteOrder.LITTLE_ENDIAN)
        repeat(1024) { pcm.putShort(4096).putShort(2048) }
        pcm.flip()
        sink.handleBuffer(pcm, 0, 1)
        val bands = requireNotNull(tap.read(true))
        val levels = requireNotNull(tap.stereo())
        assertArrayEquals(doubleArrayOf(.125, .0625), levels, .001)
        assertArrayEquals(bands, tap.read(true), 0.0)
        tap.stop()
        assertNull(tap.stereo())
    }

    @Test fun twoNeedlesRespondIndependentlyAndParkWithoutPcm() {
        val pcm = doubleArrayOf(.2, .05)
        var value = requireNotNull(vuFrame(null, pcm))
        assertTrue(value[0] in 0.3..0.4)
        repeat(10) { value = requireNotNull(vuFrame(value, pcm)) }
        assertArrayEquals(doubleArrayOf(.8, .2), value, .01)
        assertTrue(vuFrame(value, doubleArrayOf(0.0, 0.0))!![0] in 0.6..0.7)
        assertNull(vuFrame(value, doubleArrayOf(Double.NaN, .1)))
        assertNull(vuFrame(value, null))
        assertNull(vuFrame(value, DoubleArray(8)))
    }
}
