package app.droppedneedle.mobile;

import androidx.media3.common.C;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.Test;
import static org.junit.Assert.*;

public final class DecodedLevelMeterTest {
    @Test public void stereoChannelsUseOnlyAcceptedFramesAndNeverModifyPcm() {
        DecodedLevelMeter meter = new DecodedLevelMeter();
        ByteBuffer pcm = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN);
        pcm.putShort((short) 200).putShort((short) 400);
        pcm.putShort((short) 16384).putShort((short) -8192);
        pcm.putShort((short) -16384).putShort((short) 8192).flip();
        byte[] original = pcm.array().clone();
        assertEquals(-1, meter.read(100));
        meter.measure(pcm, 4, 12, C.ENCODING_PCM_16BIT, 2, 105);
        long pair = meter.read(110);
        assertEquals(0.5, DecodedLevelMeter.left(pair), 0.0001);
        assertEquals(0.25, DecodedLevelMeter.right(pair), 0.0001);
        assertEquals(0, pcm.position());
        assertArrayEquals(original, pcm.array());
        meter.stop();
        meter.measure(pcm, 0, 12, C.ENCODING_PCM_16BIT, 2, 120);
        assertEquals(-1, meter.read(125));
    }

    @Test public void floatMonoDuplicatesAndStaleOrCompressedBuffersStayUnavailable() {
        DecodedLevelMeter meter = new DecodedLevelMeter();
        ByteBuffer mono = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
        mono.putFloat(1).putFloat(0).flip();
        meter.read(1);
        meter.measure(mono, 0, 8, C.ENCODING_PCM_FLOAT, 1, 5);
        long levels = meter.read(10);
        assertEquals(Math.sqrt(0.5), DecodedLevelMeter.left(levels), 0.0001);
        assertEquals(DecodedLevelMeter.left(levels), DecodedLevelMeter.right(levels), 0);
        assertEquals(-1, meter.read(2_000_000_000L));
        meter.measure(mono, 0, 8, C.ENCODING_AC3, 1, 2_000_000_001L);
        assertEquals(-1, meter.read(2_000_000_002L));
    }

    @Test public void spectrumCatchesShortAttacksAndStopsBetweenRequests() {
        PlaybackSpectrum spectrum = new PlaybackSpectrum();
        spectrum.configure(48000);
        // First window is quiet. A transient 33 ms later must reach the next
        // reading without waiting for the former 100 ms sampling interval.
        for (int i = 0; i < 1600; ++i) spectrum.append(0, 0, 10);
        assertArrayEquals(new int[8], spectrum.snapshot(11));
        for (int i = 0; i < PlaybackSpectrum.SIZE; ++i) {
            double sample = Math.sin(2 * Math.PI * 1500 * i / 48000);
            spectrum.append(sample, sample, 12);
        }
        assertTrue(spectrum.snapshot(13)[4] > 200);
        DecodedLevelMeter meter = new DecodedLevelMeter();
        meter.read(15);
        assertNull(meter.spectrum(true, 16));
        meter.stop();
        assertNull(meter.spectrum(false, 17));
        assertEquals(-1, meter.read(18));
    }

    @Test public void spectrumFindsToneInOppositePhaseStereoAndDropsStaleReadings() {
        PlaybackSpectrum spectrum = new PlaybackSpectrum();
        spectrum.configure(48000);
        for (int i = 0; i < PlaybackSpectrum.SIZE; i++) {
            double sample = Math.sin(2 * Math.PI * 1500 * i / 48000);
            spectrum.append(sample, -sample, 50);
        }
        int[] bands = spectrum.snapshot(60);
        assertNotNull(bands);
        for (int i = 0; i < bands.length; i++)
            assertEquals(i == 4 ? 242 : 0, bands[i], 1);
        assertNull(spectrum.snapshot(2_000_000_000L));
        spectrum.configure(96000);
        for (int i = 0; i < PlaybackSpectrum.SIZE; i++)
            spectrum.append(0, Math.sin(2 * Math.PI * 6000 * i / 96000), 80);
        assertEquals(229, spectrum.snapshot(90)[6], 1); // single-channel tone averages -6 dBFS
        spectrum.reset();
        assertNull(spectrum.snapshot(90));
    }
}
