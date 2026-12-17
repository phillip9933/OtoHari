package app.otohari.playback

import app.otohari.core.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class SoundTest {
    @Test fun eqMatchesCenterFrequencyAndIsolatesChannels() {
        val bank = FilterBank()
        val settings = FilterSettings(List(10) { if (it == 5) 6 else 0 }, 0.5, 1)
        assertTrue(bank.prepare(settings, 48000, 2))
        var peak = 0.0
        repeat(4800) {
            val sample = bank.sample(.5 * sin(2 * PI * it / 48))
            assertEquals(0f, bank.sample(0.0), 0f)
            if (it >= 2400) peak = max(peak, abs(sample.toDouble()))
        }
        assertEquals(.25 * 10.0.pow(6.0/20), peak, .00001)
        bank.prepare(FilterSettings(settings.levels, 1.0, 2), 48000, 2)
        assertEquals(0f, bank.sample(0.0), 0f)
        assertEquals(0f, bank.sample(Double.NaN), 0f)
    }

    @Test fun gainRampsOnTheSameOccurrenceAndResetsOnSkip() {
        val bank = FilterBank()
        val flat = SoundSettings().levels
        assertFalse(bank.prepare(FilterSettings(flat, 1.0, 1), 48000, 2))
        bank.prepare(FilterSettings(flat, .5, 1), 48000, 2)
        repeat(4800) {
            val left = bank.sample(1.0)
            assertEquals(left, bank.sample(1.0), 0f)
            assertEquals(1.0 - .5 * it / 4800, left.toDouble(), .00001)
        }
        assertEquals(.5f, bank.sample(1.0), 0f)
        bank.prepare(FilterSettings(flat, 2.0, 2), 48000, 2)
        assertEquals(1f, bank.sample(.9), 0f)
        assertEquals(-1f, bank.sample(-.9), 0f)
    }

    @Test fun prefetchIsReusedAndOldResponsesCannotChangeNewSong() = runBlocking {
        val a = Track("a", "A", "", "", "")
        val b = a.copy(id = "b")
        val tags = listOf(a, b).associate { it.id to CompletableDeferred<Loudness>() }
        val calls = mutableListOf<String>()
        val factors = mutableListOf<Double>()
        val output = SoundController(this, { calls += it; tags.getValue(it).await() }) { factors += it.resolve(null, Loudness()).scale }
        val on = SoundSettings(ReplayGain.Track)
        output.update(a, b, SoundSettings(), null, true, true)
        output.update(a, b, on, null, false, false)
        yield()
        assertTrue(calls.isEmpty())
        output.update(a, b, on, null, false, true)
        yield()
        assertEquals(listOf("a", "b"), calls)
        output.update(b, null, on, null, true, true)
        tags.getValue("a").complete(Loudness(-20.0))
        yield()
        assertEquals(1.0, factors.last(), 0.0)
        tags.getValue("b").complete(Loudness(-6.0206))
        yield()
        assertEquals(.5, factors.last(), .00001)
        output.update(b, null, SoundSettings(), null, false, true)
        assertEquals(1.0, factors.last(), 0.0)
        assertEquals(2, calls.size)
    }
}
