package app.otohari.playback

import android.media.AudioFormat.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TrackPeaksTest {
    @get:Rule val temp = TemporaryFolder()

    private fun pcm(vararg samples: Short) = ByteBuffer.allocate(samples.size * 2)
        .order(ByteOrder.LITTLE_ENDIAN).apply { asShortBuffer().put(samples) }

    @Test fun rmsEnergyUsesBothChannelsAndAudioTimestamps() {
        val peaks = TrackPeaks(1000000)
        assertTrue(peaks.finish().isEmpty())
        peaks.add(pcm(0, Short.MIN_VALUE), 2, 44100, ENCODING_PCM_16BIT, 0)
        peaks.add(pcm(-16384, 16384, -16384, 16384), 2, 44100, ENCODING_PCM_16BIT, 500000)
        peaks.add(pcm(8192), 1, 48000, ENCODING_PCM_16BIT, 999999)
        peaks.add(pcm(32767), 1, 48000, ENCODING_PCM_16BIT, 1000000)
        val rms = peaks.rawRms()
        assertEquals(112, rms.size)
        assertEquals(sqrt(0.5).toFloat(), rms.first(), 0.002f)
        assertEquals(0.5f, rms[56], 0.002f)
        assertEquals(0.25f, rms.last(), 0.002f)
        assertEquals(3, rms.count { it > 0f })
        val shaped = peaks.finish()
        assertEquals(112, shaped.size)
        assertTrue(shaped.first() > shaped[56])
        assertTrue(shaped[56] > shaped.last())
    }

    @Test fun packedBinsMatchFrameTimestampsAcrossPrimingAndBufferOffsets() {
        val duration = 55001L
        for (rate in listOf(8000, 44100, 48000, 192000)) {
            val sumSq = DoubleArray(112)
            val counts = LongArray(112)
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
                    val s = sample.toDouble() / 32768.0
                    sumSq[bin] += s * s
                    counts[bin] += 2L
                }
            }
            buffer.position(4)
            assertTrue(peaks.add(buffer, 2, rate, ENCODING_PCM_16BIT, start))
            val expected = FloatArray(112) { i ->
                if (counts[i] == 0L) 0f else sqrt(sumSq[i] / counts[i]).toFloat()
            }
            val actual = peaks.rawRms()
            for (i in 0 until 112) assertEquals(expected[i], actual[i], 0.0005f)
        }
    }

    @Test fun integerEnergyHandlesFullScaleSignedSamplesAndOddPackedOffsets() {
        val peaks = TrackPeaks(112000L)
        val full = ByteBuffer.allocateDirect(2 * 192 * 8).order(ByteOrder.LITTLE_ENDIAN)
        repeat(192 * 8) { full.putShort(Short.MIN_VALUE) }
        full.flip()
        peaks.add(full, 8, 192000, ENCODING_PCM_16BIT, 0)
        assertEquals(1f, peaks.rawRms()[0], 0f)

        val packed = ByteBuffer.allocateDirect(1 + 3 * 8).order(ByteOrder.LITTLE_ENDIAN)
        packed.put(0)
        val values = intArrayOf(-8388608, 8388607, 0, -1, 17, -1234567, 111111, -7654321)
        for (sample in values) {
            packed.put(sample.toByte()).putShort((sample shr 8).toShort())
        }
        packed.position(1)
        peaks.add(packed, 1, 8000, ENCODING_PCM_24BIT_PACKED, 1000)
        assertFalse(packed.hasRemaining())
        val expected = sqrt(values.sumOf { it.toDouble() * it } / values.size) / 8388608.0
        assertEquals(expected.toFloat(), peaks.rawRms()[1], 0f)
        val last = ByteBuffer.wrap(byteArrayOf(0, 0, -128))
        peaks.add(last, 1, 8000, ENCODING_PCM_24BIT_PACKED, 2000)
        assertEquals(1f, peaks.rawRms()[2], 0f)
    }

    @Test fun floatingPointLosslessAudioUsesTheSameBinBoundaries() {
        val peaks = TrackPeaks(112000L)
        val data = ByteBuffer.allocate(192 * 2 * 4).order(ByteOrder.LITTLE_ENDIAN)
        data.putFloat(0, -.75f)
        data.putFloat(192 * 4, .5f)
        peaks.add(data, 1, 192000, ENCODING_PCM_FLOAT, 0)
        val rms = peaks.rawRms()
        assertTrue(rms[0] > rms[1])
        assertTrue(rms[1] > 0f)
    }

    @Test fun loudModernMasterRetainsDistinctVerseAndChorusContrast() {
        // Simulate a modern -8 LUFS track: quiet intro (0.09), verse (0.21), pre-chorus (0.30), chorus (0.42).
        val raw = FloatArray(112) { i ->
            when {
                i < 8 -> 0.0003f // silence
                i < 24 -> 0.09f  // quiet intro
                i < 56 -> 0.21f  // verse
                i < 76 -> 0.30f  // pre-chorus
                else -> 0.42f    // brickwalled chorus
            }
        }
        val shaped = WaveformEnvelope.shape(raw)
        assertEquals(0f, shaped[2], 0.001f)
        assertTrue("Intro should be low (<0.15), got ${shaped[14]}", shaped[14] < 0.15f)
        assertTrue("Verse should sit mid-low (0.18..0.45), got ${shaped[40]}", shaped[40] in 0.18f..0.45f)
        assertTrue("Pre-chorus should rise above verse (${shaped[66]} vs ${shaped[40]})", shaped[66] > shaped[40] + 0.15f)
        assertTrue("Chorus should hit near peak (>0.95), got ${shaped[96]}", shaped[96] > 0.95f)
    }

    @Test fun quietClassicalRecordingNormalizesAndConstantToneDoesNotBlowUpNoise() {
        val classical = FloatArray(112) { i -> if (i < 56) 0.02f else 0.08f }
        val shapedClassical = WaveformEnvelope.shape(classical)
        assertTrue("Classical fortissimo should reach near full height", shapedClassical[90] > 0.95f)
        assertTrue("Classical pianissimo should remain clearly lower", shapedClassical[20] < 0.25f)

        val constantTone = FloatArray(112) { 0.707f }
        val shapedTone = WaveformEnvelope.shape(constantTone)
        assertTrue("Constant tone should stay uniformly full", shapedTone.all { it > 0.95f })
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

    @Test fun progressivePeaksAdvanceMonotonicallyAndDiskCacheRoundTrips() {
        val updates = mutableListOf<List<Float>>()
        val peaks = TrackPeaks(112000L) { updates.add((it as WaveformProgress.Decoding).prefix) }
        repeat(112) { i ->
            peaks.add(pcm((1000 + i * 200).toShort()), 1, 44100, ENCODING_PCM_16BIT, i * 1000L)
        }
        val complete = peaks.finish()
        assertEquals(112, complete.size)
        assertEquals(1, updates.first().size)
        assertTrue(updates.size in 2..30)
        assertTrue(updates.zipWithNext().all { (a, b) -> a.size < b.size })

        val cache = WaveformDiskCache(temp.newFolder("waveforms"), "https://example.test|device")
        assertNull(cache.get("track-1"))
        cache.put("track-1", complete)
        val restored = requireNotNull(cache.get("track-1"))
        assertEquals(112, restored.size)
        for (i in 0 until 112) assertEquals(complete[i], restored[i], 0.005f)
    }
}
