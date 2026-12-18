package app.otohari.playback

import android.media.AudioFormat.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class TrackPeaksTest {
    private fun pcm(vararg samples: Short) = ByteBuffer.allocate(samples.size * 2)
        .order(ByteOrder.LITTLE_ENDIAN).apply { asShortBuffer().put(samples) }

    @Test fun amplitudesUseBothChannelsAndAudioTimestamps() {
        val peaks = TrackPeaks(1000000)
        assertTrue(peaks.finish().isEmpty())
        peaks.add(pcm(0, Short.MIN_VALUE), 2, 44100, ENCODING_PCM_16BIT, 0)
        peaks.add(pcm(-16384, 16384, 100, 100), 2, 44100, ENCODING_PCM_16BIT, 500000)
        peaks.add(pcm(8192), 1, 48000, ENCODING_PCM_16BIT, 999999)
        peaks.add(pcm(32767), 1, 48000, ENCODING_PCM_16BIT, 1000000)
        val bins = peaks.finish()
        assertEquals(112, bins.size)
        assertEquals(1f, bins.first())
        assertEquals(.5f, bins[56])
        assertEquals(.25f, bins.last())
        assertEquals(3, bins.count { it > 0f })
    }

    @Test fun packedBinsMatchFrameTimestampsAcrossPrimingAndBufferOffsets() {
        val duration = 55001L
        for (rate in listOf(8000, 44100, 48000, 192000)) {
            val expected = FloatArray(112)
            val peaks = TrackPeaks(duration)
            val start = -2134L
            val buffer = ByteBuffer.allocateDirect(4 + rate / 12 * 4).order(ByteOrder.LITTLE_ENDIAN)
            buffer.putInt(-1)
            repeat(rate / 12) { frame ->
                val sample = ((frame * 1031) % 65536 - 32768).toShort()
                buffer.putShort(0).putShort(sample)
                val at = start + frame * 1000000L / rate
                if (at in 0 until duration) {
                    val bin = (at * 112 / duration).toInt()
                    expected[bin] = maxOf(expected[bin], kotlin.math.abs(sample.toInt()) / 32768f)
                }
            }
            buffer.position(4)
            assertTrue(peaks.add(buffer, 2, rate, ENCODING_PCM_16BIT, start))
            assertEquals(expected.toList(), peaks.finish())
        }
    }

    @Test fun floatingPointLosslessAudioUsesTheSameBinBoundaries() {
        val peaks = TrackPeaks(112000L)
        val data = ByteBuffer.allocate(192 * 2 * 4).order(ByteOrder.LITTLE_ENDIAN)
        data.putFloat(0, -.75f)
        data.putFloat(192 * 4, .5f)
        peaks.add(data, 1, 192000, ENCODING_PCM_FLOAT, 0)
        assertEquals(listOf(.75f, .5f), peaks.finish().take(2))
    }

    @Test fun invalidInputCannotPopulateTheGraph() {
        val peaks = TrackPeaks(1000000)
        assertThrows(IllegalArgumentException::class.java) { peaks.add(pcm(1), 2, 44100, ENCODING_PCM_16BIT, 0) }
        assertThrows(IllegalArgumentException::class.java) { peaks.add(pcm(1), 1, 0, ENCODING_PCM_16BIT, 0) }
        val data = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).apply { putFloat(0, Float.NaN) }
        assertThrows(IllegalArgumentException::class.java) { peaks.add(data, 1, 44100, ENCODING_PCM_FLOAT, 0) }
        assertThrows(IllegalArgumentException::class.java) { TrackPeaks(3600000001) }
        assertTrue(peaks.finish().isEmpty())
    }

    @Test fun progressivePeaksAreStableAndDoNotStretchOrReplaceTheFinalResult() {
        val updates = mutableListOf<List<Float>>()
        val peaks = TrackPeaks(112000L) { updates.add((it as WaveformProgress.Decoding).prefix) }
        repeat(112) { i ->
            peaks.add(pcm((100 + i).toShort()), 1, 44100, ENCODING_PCM_16BIT, i * 1000L)
        }
        val complete = peaks.finish()
        assertEquals(112, complete.size)
        assertEquals(1, updates.first().size)
        assertTrue(updates.size in 2..30)
        assertTrue(updates.zipWithNext().all { (a, b) -> a.size < b.size })
        updates.forEach { assertEquals(complete.take(it.size), it) }
    }
}
