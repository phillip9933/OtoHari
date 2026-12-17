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

    @Test fun invalidInputCannotPopulateTheGraph() {
        val peaks = TrackPeaks(1000000)
        assertThrows(IllegalArgumentException::class.java) { peaks.add(pcm(1), 2, 44100, ENCODING_PCM_16BIT, 0) }
        assertThrows(IllegalArgumentException::class.java) { peaks.add(pcm(1), 1, 0, ENCODING_PCM_16BIT, 0) }
        val data = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).apply { putFloat(0, Float.NaN) }
        assertThrows(IllegalArgumentException::class.java) { peaks.add(data, 1, 44100, ENCODING_PCM_FLOAT, 0) }
        assertThrows(IllegalArgumentException::class.java) { TrackPeaks(3600000001) }
        assertTrue(peaks.finish().isEmpty())
    }
}
