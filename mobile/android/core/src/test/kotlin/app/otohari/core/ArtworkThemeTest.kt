package app.otohari.core

import org.junit.Assert.*
import org.junit.Test

class ArtworkThemeTest {
    private fun sample(primary: Int, alternate: Int = 0, count: Int = 0) =
        requireNotNull(ArtworkTheme.sample(IntArray(1024) { (if (it >= 1024 - count) alternate else primary) or 0xff000000.toInt() }))

    @Test fun matchesShippingArtworkColorsAndPreservesSecondColor() {
        assertEquals(Palette(0x111d32, 0x1d283c, 0xe3e5e8, 0x9aa0ad, 0xf5a247), sample(0x172643, 0xf5a247, 300).colors)
        assertEquals(Palette(0xfff3e8, 0xf2e7dc, 0x1f1d1b, 0x605a54, 0x561249), sample(0xffefe0, 0x561249, 200).colors)
        assertEquals(Palette(0xffd959, 0xf2ce55, 0x1f1804, 0x604d0d, 0x00509f), sample(0x0055aa, 0xffcc22, 512).colors)
        assertEquals(Palette(0x72a87d, 0x6ca077, 0, 0x112314, 0x112314), sample(0x438b51, 0x812372, 48).colors)
        assertEquals(0xf8b975, sample(0x172643, 0xf5a247, 300).glass.accent)
        assertNotEquals(sample(0).glass.accent, sample(0xffffff).glass.accent)
    }

    @Test fun ignoresTransparentPixelsAndRejectsInvalidBuffers() {
        assertNull(ArtworkTheme.sample(IntArray(1023)))
        val pixels = IntArray(1024) { 0x7fffffff }
        assertNull(ArtworkTheme.sample(pixels))
        pixels[0] = 0x80172643.toInt()
        assertEquals(sample(0x172643).colors, ArtworkTheme.sample(pixels)?.colors)
    }

    @Test fun glassAndRegularColorsAreReadableAcrossNeutralCrossover() {
        for (v in 0..255) {
            val result = sample(v * 0x10101)
            assertTrue(result.colors.readable)
            assertTrue(result.glass.readable)
            assertEquals(64, result.backdrop.size)
            val color = result.backdrop.first()
            assertEquals(255, color ushr 24)
            assertTrue(result.glass.copy(canvas = color and 0xffffff).readable)
        }
        val gradient = sample(0, 0xffffff, 512).backdrop
        assertNotEquals(gradient.first(), gradient.last())
        assertTrue(gradient.toSet().size >= 4)
    }

    @Test fun deviceScopesAreIndependentAndUnknownValuesAreOff() {
        assertEquals(ArtworkScope.Off, ArtworkScope.restore("unknown"))
        assertEquals(listOf("off", "player", "app", "frosted", "frosted-app"), ArtworkScope.entries.map { it.key })
        fun active(player: Boolean, queue: Boolean) = ArtworkScope.entries.filter { it.active(player, queue) }
        assertEquals(listOf(ArtworkScope.App, ArtworkScope.FrostedApp), active(false, false))
        assertEquals(listOf(ArtworkScope.Player, ArtworkScope.App, ArtworkScope.FrostedApp), active(false, true))
        assertEquals(ArtworkScope.entries.drop(1), active(true, false))
    }
}
