package app.otohari.playback;

import android.media.AudioFormat;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.Test;
import static org.junit.Assert.*;

public class SmartFadeAudioTest {
    @Test public void stereoTailBinsFromTheCutAndWavePlaysForward() throws Exception {
        SmartFadeAudio.Edge edge = new SmartFadeAudio.Edge(60000, 500, 59500000, true);
        ByteBuffer tone = ByteBuffer.allocate(2400 * 4).order(ByteOrder.LITTLE_ENDIAN);
        while (tone.hasRemaining()) tone.putShort((short) 16384).putShort((short) -16384);
        int pcm = AudioFormat.ENCODING_PCM_16BIT;
        tone.flip();
        assertTrue(edge.sample(tone, 8000, 2, pcm, 59500000));
        assertThrows(IOException.class, edge::finish);
        ByteBuffer silence = ByteBuffer.allocate(1600 * 4);
        assertThrows(IOException.class, () -> edge.sample(silence, 16000, 2, pcm, 59800000));
        assertTrue(edge.sample(silence, 8000, 2, pcm, 59800000));
        edge.finish();
        assertEquals(200, new SmartFadePlan.Edge(edge.duration, edge.rms, edge.peaks, null, 1).silenceMs);
        assertArrayEquals(new float[]{0, 0, .5f, .5f, .5f}, edge.peaks, 0);
        ByteBuffer wave = ByteBuffer.wrap(edge.wave).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(8000, wave.getInt(24));
        assertEquals(16000, wave.getInt(40));
        assertEquals(16384, wave.getShort(44));
        assertEquals(-16384, wave.getShort(46));
        assertEquals(0, wave.getShort(44 + 2400 * 4));
        silence.rewind();
        assertTrue(edge.sample(silence, 8000, 2, pcm, 59800000));
        assertThrows(IOException.class, edge::finish);
    }

    @Test public void eofToleranceRejectsResumedAudioAndRepeatedShortPackets() throws Exception {
        int pcm = AudioFormat.ENCODING_PCM_16BIT;
        SmartFadeAudio.Edge resumed = new SmartFadeAudio.Edge(60000, 1200, 58800000, true);
        assertTrue(resumed.sample(ByteBuffer.allocate(8000 * 2), 8000, 1, pcm, 58800000));
        assertTrue(resumed.sample(ByteBuffer.allocate(800 * 2), 8000, 1, pcm, 59900000));
        assertThrows(IOException.class, resumed::finish);

        SmartFadeAudio.Edge duplicate = new SmartFadeAudio.Edge(60000, 1200, 0, false);
        for (int n = 0; n < 60; n++) {
            assertTrue(duplicate.sample(ByteBuffer.allocate(160 * 2), 8000, 1, pcm, n * 20000L));
        }
        duplicate.finish();
        assertTrue(duplicate.sample(ByteBuffer.allocate(160 * 2), 8000, 1, pcm, 1180000));
        assertThrows(IOException.class, duplicate::finish);
    }

    @Test public void badPcmIsNotSilence() {
        SmartFadeAudio.Edge head = new SmartFadeAudio.Edge(60000, 500, 0, false);
        ByteBuffer invalid = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(Float.NaN);
        invalid.flip();
        assertThrows(IOException.class, () -> head.sample(invalid, 44100, 1, AudioFormat.ENCODING_PCM_FLOAT, 0));
        assertThrows(IOException.class, () -> head.sample(ByteBuffer.allocate(3), 44100, 1, AudioFormat.ENCODING_PCM_16BIT, 0));
        assertNull(head.wave);
    }

    @Test public void fullWindowToleratesShortContainerEofWithoutAdmittingInteriorGaps() throws Exception {
        // 1.2s tail window (12 bins) where the final 150ms ends early (container EOF padding).
        SmartFadeAudio.Edge tail = new SmartFadeAudio.Edge(60000, 1200, 58800000, true);
        int pcm = AudioFormat.ENCODING_PCM_16BIT;
        ByteBuffer body = ByteBuffer.allocate(8400 * 2).order(ByteOrder.LITTLE_ENDIAN); // 1.05s at 8kHz mono
        while (body.hasRemaining()) body.putShort((short) 12000);
        body.flip();
        assertTrue(tail.sample(body, 8000, 1, pcm, 58800000));
        tail.finish();
        assertEquals(0f, tail.rms[0], 0.0001f);
        assertTrue(tail.rms[1] > 0f);
        assertTrue(tail.rms[2] > 0.3f);

        // Interior gap on a 1.2s window must still fail.
        SmartFadeAudio.Edge gapped = new SmartFadeAudio.Edge(60000, 1200, 58800000, true);
        ByteBuffer partA = ByteBuffer.allocate(4000 * 2).order(ByteOrder.LITTLE_ENDIAN);
        while (partA.hasRemaining()) partA.putShort((short) 12000);
        partA.flip();
        assertTrue(gapped.sample(partA, 8000, 1, pcm, 58800000)); // 58.8s..59.3s
        ByteBuffer partB = ByteBuffer.allocate(4000 * 2).order(ByteOrder.LITTLE_ENDIAN);
        while (partB.hasRemaining()) partB.putShort((short) 12000);
        partB.flip();
        assertTrue(gapped.sample(partB, 8000, 1, pcm, 59500000)); // skips 59.3s..59.5s (interior)
        assertThrows(IOException.class, gapped::finish);
    }

    @Test public void longWindowToleratesUpTo500MsEofPaddingWithoutAdmittingInteriorGaps() throws Exception {
        // 4.0s tail window (40 bins) where the final 450ms ends early (container EOF padding).
        SmartFadeAudio.Edge tail = new SmartFadeAudio.Edge(60000, 4000, 56000000, true);
        int pcm = AudioFormat.ENCODING_PCM_16BIT;
        ByteBuffer body = ByteBuffer.allocate(28400 * 2).order(ByteOrder.LITTLE_ENDIAN); // 3.55s at 8kHz mono
        while (body.hasRemaining()) body.putShort((short) 10000);
        body.flip();
        assertTrue(tail.sample(body, 8000, 1, pcm, 56000000));
        tail.finish();
        for (int i = 0; i < 4; i++) assertEquals(0f, tail.rms[i], 0.0001f);
        assertTrue(tail.rms[4] > 0f);
        assertTrue(tail.rms[5] > 0.25f);

        // Interior gap after a partial boundary bin must still fail.
        SmartFadeAudio.Edge interiorGap = new SmartFadeAudio.Edge(60000, 4000, 56000000, true);
        ByteBuffer first = ByteBuffer.allocate(24000 * 2).order(ByteOrder.LITTLE_ENDIAN); // 3.0s
        while (first.hasRemaining()) first.putShort((short) 10000);
        first.flip();
        assertTrue(interiorGap.sample(first, 8000, 1, pcm, 56000000)); // 56.0s..59.0s
        ByteBuffer end = ByteBuffer.allocate(3200 * 2).order(ByteOrder.LITTLE_ENDIAN); // 0.4s
        while (end.hasRemaining()) end.putShort((short) 10000);
        end.flip();
        assertTrue(interiorGap.sample(end, 8000, 1, pcm, 59500000)); // 59.5s..59.9s (gap at 59.0..59.5 and 59.9..60.0)
        assertThrows(IOException.class, interiorGap::finish);
    }
}
