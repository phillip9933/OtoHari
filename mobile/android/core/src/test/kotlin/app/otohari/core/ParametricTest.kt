package app.otohari.core

import org.junit.Assert.*
import org.junit.Test

class ParametricTest {
    @Test fun profileLimitCountsUTF8BytesIncludingComments() {
        val line = "#" + "é".repeat(127) + "\n"
        val text = "Preamp: 0 dB".padEnd(255) + "\n" + line.repeat(63)
        assertEquals(16_384, text.toByteArray().size)
        assertTrue(ParametricEQ.fitsProfile(text))
        assertTrue(ParametricEQ.importAPO(text).bands.isEmpty())
        assertFalse(ParametricEQ.fitsProfile(text + "#"))
        val error = assertThrows(ParametricEQ.Problem::class.java) { ParametricEQ.importAPO(text + "#") }
        assertEquals("size", error.reason)
        assertEquals(0, error.line)
    }

    @Test fun activeFilterCountMatchesPreviewSections() {
        val flat = "Filter 1: ON PK Fc 1000 Hz Gain 0 dB Q 1"
        assertEquals(0, ParametricEQ.importAPO(flat).activeFilterCount)
        val profile = ParametricEQ.importAPO(flat + "\nFilter 2: OFF PK Fc 2000 Hz Gain 5 dB Q 2" +
            "\nFilter 3: ON PK Fc 4000 Hz Gain -3 dB Q 1")
        assertEquals(1, profile.activeFilterCount)
        assertEquals(profile.plan(48000, enabled = true).sections.size, profile.activeFilterCount)
        assertEquals(3, ParametricEQ.importAPO(profile.exportAPO()).bands.size)
    }

    @Test fun flatSweepIsLogarithmicAndIgnoresDisabledBands() {
        val flat = ParametricEQ(0.0, emptyList()).filterResponse
        assertEquals(241, flat.size)
        assertEquals(20.0, flat.first().hz, 0.0)
        assertEquals(200.0, flat[80].hz, 1e-8)
        assertEquals(2_000.0, flat[160].hz, 1e-8)
        assertEquals(20_000.0, flat.last().hz, 0.0)
        assertTrue(flat.all { it.db == 0.0 })
        val disabled = ParametricEQ.Band(1, false, 1000.0, 12.0, 1.0)
        assertEquals(flat, ParametricEQ(-3.0, listOf(disabled)).filterResponse)
    }

    @Test fun filtersIncludeNarrowCentersAndIgnorePreamp() {
        val peak = ParametricEQ.Band(1, true, 1000.0, 6.0, 20.0)
        val curve = ParametricEQ(0.0, listOf(peak)).filterResponse
        assertEquals(6.0, curve.single { it.hz == peak.hz }.db, 1e-7)
        assertEquals(curve, ParametricEQ(-12.0, listOf(peak)).filterResponse)
        val cut = peak.copy(number = 2, gainDB = -6.0)
        val notch = ParametricEQ(0.0, listOf(cut)).filterResponse
        assertEquals(-6.0, notch.single { it.hz == cut.hz }.db, 1e-7)
        val pair = ParametricEQ(0.0, listOf(peak, cut)).filterResponse
        assertEquals(curve.size, pair.size)
        assertTrue(pair.all { kotlin.math.abs(it.db) < 1e-7 })
    }

    @Test fun extremeSettingsKeepFiniteOrderedSamples() {
        val bands = (1..10).map {
            if (it % 2 == 0) ParametricEQ.Band(it, true, 20.0, 12.0, 20.0)
            else ParametricEQ.Band(it, true, 20_000.0, -12.0, 0.1)
        }
        val curve = ParametricEQ(12.0, bands).filterResponse
        assertTrue(curve.all { it.hz in 20.0..20_000.0 && it.db.isFinite() })
        assertTrue(curve.zipWithNext().all { (left, right) -> left.hz < right.hz })
        assertTrue(curve.first().db > 59.0)
        assertTrue(curve.last().db < -59.0)
    }

    @Test fun profilePreservesCalibrationAndRejectsUnsafeRates() {
        val eq = ParametricEQ.importAPO("Preamp: -2 dB\nFilter 1: ON PK Fc 9000 Hz Gain 4 dB Q 1")
        assertEquals(eq, ParametricEQ.importAPO(eq.exportAPO()))
        assertEquals(2.0, eq.headroomDB, 0.0)
        assertEquals(ParametricEQ.Bypass.NYQUIST, eq.plan(16000, true).bypass)
        assertTrue(SoundSettings(parametric = eq).hasActiveDsp)
        assertEquals(SoundSettings().json().toString(), SoundSettings(parametric = eq).json().toString())
        assertThrows(ParametricEQ.Problem::class.java) { ParametricEQ.importAPO("Include: test") }
    }
}
