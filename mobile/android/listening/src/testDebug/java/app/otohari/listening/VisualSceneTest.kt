package app.otohari.listening

import app.otohari.core.VisualPalette
import org.junit.Assert.*
import org.junit.Test

class VisualSceneTest {
    @Test fun peaksHoldThenFallAcrossTheBoundaryAndReturnImmediatelyWithReducedMotion() {
        val levels = FloatArray(8) { (it + 1) / 8f }
        val quiet = FloatArray(8)
        val meter = VisualBandPeaks()
        assertArrayEquals(levels, meter.step(levels, .01f, false), 0f)
        repeat(4) { assertArrayEquals(levels, meter.step(quiet, .04f, false), 0f) }
        val caps = meter.step(quiet, .07f, false)
        val expected = FloatArray(8) { levels[it] - .05f * .62f }
        assertArrayEquals(expected, caps, 1e-6f)
        val u = FloatArray(40)
        SceneFrame(LiveVisualFrame(bands = quiet, heldBands = caps), VisualPalette.Auto, 0, 640, 640).writeTo(u)
        assertArrayEquals(expected, u.copyOfRange(32, 40), 1e-6f)
        assertArrayEquals(quiet, meter.step(quiet, .02f, true), 0f)
        meter.step(levels, .01f, false)
        meter.reset()
        assertArrayEquals(quiet, meter.step(quiet, .01f, false), 0f)
    }

    @Test fun registersSeparateMusicFromPaletteMotionAndFeedback() {
        val levels = FloatArray(8) { it / 8f }
        val frame = LiveVisualFrame(bands = levels, time = 42f, bass = .1f, mid = .2f, treble = .3f,
            energy = .4f, beatPulse = .5f, centroid = .6f, reducedMotion = true)
        val u = FloatArray(40)
        val original = SceneFrame(frame, VisualPalette.Auto, 0xffff0088.toInt(), 500, 300)
        original.writeTo(u)
        assertEquals(42f, u[2])
        assertArrayEquals(floatArrayOf(.1f,.2f,.3f,.4f,.5f,.6f,0f), u.copyOfRange(4, 11), 0f)
        assertArrayEquals(levels, u.copyOfRange(12, 20), 0f)
        assertArrayEquals(floatArrayOf(1f, 0f, 136f / 255f, 1f), u.copyOfRange(20, 24), 0f)
        assertEquals(0f, u[11])
        original.copy(palette = VisualPalette.Lime, frame = LiveVisualFrame()).writeTo(u)
        assertEquals(1f, u[10])
        assertEquals(0f, u[23])
        assertEquals(0xb8 / 255f, u[20])
        assertEquals(0x52 / 255f, u[24])
        assertEquals(0xd1 / 255f, u[28])
        assertTrue(u.all(Float::isFinite))
    }
}
