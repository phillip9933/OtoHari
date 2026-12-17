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

    @Test public void badPcmIsNotSilence() {
        SmartFadeAudio.Edge head = new SmartFadeAudio.Edge(60000, 500, 0, false);
        ByteBuffer invalid = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(Float.NaN);
        invalid.flip();
        assertThrows(IOException.class, () -> head.sample(invalid, 44100, 1, AudioFormat.ENCODING_PCM_FLOAT, 0));
        assertThrows(IOException.class, () -> head.sample(ByteBuffer.allocate(3), 44100, 1, AudioFormat.ENCODING_PCM_16BIT, 0));
        assertNull(head.wave);
    }
}
