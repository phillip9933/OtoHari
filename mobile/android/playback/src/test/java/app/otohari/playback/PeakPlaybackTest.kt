package app.otohari.playback

import app.otohari.core.*
import org.junit.Assert.*
import org.junit.Test

class PeakPlaybackTest {
    @Test fun profileBypassesOnUnsupportedRateAndLimiterFollowsAllFilters() {
        val eq = ParametricEQ.importAPO("Preamp: -3 dB\nFilter 1: ON PK Fc 9000 Hz Gain 3 dB Q 1")
        val settings = FilterSettings(SoundSettings().active, 1.0, 1L, parametric = eq)
        val bank = FilterBank()
        assertFalse(bank.prepare(settings, 16000, 2))
        assertTrue(bank.prepare(settings, 44100, 2))
        val ref = ParametricEQ.Processor(eq.plan(44100, true), 2)
        for (i in 0..2047) {
            val sample = if (i == 0) 0.5 else 0.0
            assertEquals(ref.sample(0, sample), bank.sample(sample).toDouble(), 1e-6)
            assertEquals(0f, bank.sample(0.0), 0f)
        }
        val off = FilterSettings(SoundSettings().active, 1.0, 1L)
        assertTrue(bank.prepare(off, 44100, 2))
        repeat(2000) { assertTrue(bank.sample(2.0) <= 1) }
        assertFalse(bank.prepare(off, 44100, 2))
    }
}
