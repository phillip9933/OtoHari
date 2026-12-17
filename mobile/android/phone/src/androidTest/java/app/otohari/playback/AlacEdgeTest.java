package app.otohari.playback;

import static org.junit.Assert.*;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.exoplayer.audio.DefaultAudioSink;
import androidx.media3.exoplayer.audio.ForwardingAudioSink;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import app.otohari.core.Loudness;
import app.otohari.core.ReplayGain;
import app.otohari.core.SoundSettings;
import app.otohari.core.Track;
import app.otohari.core.TrackFades;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Collections;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Decode actual bundled ALAC, then place the PCM on synthetic 20s and 40s timelines.
 * No output reaches a speaker or the listener's queue. */
@RunWith(AndroidJUnit4.class)
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
public final class AlacEdgeTest {
    @Test public void androidAlacReuseUpdatesSoundAndFades() throws Exception {
        var instrument = InstrumentationRegistry.getInstrumentation();
        var context = instrument.getTargetContext();
        File fixture = File.createTempFile("alac-edge-", ".m4a", context.getCacheDir());
        try {
            try (InputStream data = instrument.getContext().getAssets().open("offline/tone-alac-16.m4a");
                 FileOutputStream file = new FileOutputStream(fixture)) {
                byte[] block = new byte[8192];
                int n;
                while ((n = data.read(block)) >= 0) file.write(block, 0, n);
            }
            SmartFadeAudio.Edge tail = SmartFadeAudio.alac(fixture, null, 2000, true, 800, new AnalysisJob());
            ByteBuffer wave = ByteBuffer.wrap(tail.wave).order(ByteOrder.LITTLE_ENDIAN);
            assertEquals(44100, wave.getInt(24));
            wave.position(44);
            float peak = 0;
            while (wave.hasRemaining()) peak = Math.max(peak, Math.abs(wave.getShort() / 32768f));
            assertTrue(peak > 0);

            float[] result = new float[2];
            var capture = new ForwardingAudioSink(new DefaultAudioSink.Builder(context).build()) {
                int index;
                @Override public void configure(Format format, int size, int[] channels) {
                    assertEquals(C.ENCODING_PCM_FLOAT, format.pcmEncoding);
                }
                @Override public boolean handleBuffer(ByteBuffer pcm, long pts, int units) {
                    result[index++] = pcm.order(ByteOrder.LITTLE_ENDIAN).getFloat();
                    return true;
                }
            };
            var gain = new PlaybackSound.GainProcessor();
            gain.fades = gain.fades.changing(null, new TrackFades(0, 2000));
            gain.frame = new SoundFrame(new SoundSettings(ReplayGain.Track, false, gain.settings.levels),
                    Collections.emptyMap(), null, new Loudness(), 0);
            var sink = new PrecisionAudioSink(new FadingAudioSink(capture, gain), gain, (rate, channels) -> true);
            Format format = new Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).setSampleRate(44100)
                    .setChannelCount(1).setPcmEncoding(C.ENCODING_PCM_FLOAT).build();
            StreamSound first = song("first", 20.0, -12.0);
            StreamSound second = song("second", 40.0, -2.0);
            assertNotEquals(first.getOccurrence(), second.getOccurrence());
            sink.configure(format.buildUpon().setCustomData(first).build(), 0, null);
            assertTrue(sink.handleBuffer(sample(peak), 19_000_000, 1));
            assertEquals(first.getOccurrence(), gain.currentSettings().occurrence);
            sink.configure(format.buildUpon().setCustomData(second).build(), 0, null);
            assertTrue(sink.handleBuffer(sample(peak), 25_000_000, 1));
            assertEquals(second.getOccurrence(), gain.currentSettings().occurrence);
            assertEquals(Math.pow(10, -2.0 / 20), gain.currentSettings().scale, .00001);
            assertEquals(.5 * peak * Math.pow(10, -12.0 / 20), result[0], .00001);
            assertEquals(peak * Math.pow(10, -2.0 / 20), result[1], .00001);
            assertTrue(result[1] > 0);
        } finally { fixture.delete(); }
    }

    private StreamSound song(String id, double duration, double db) {
        return new StreamSound(new Track(id, id, "", "", "", duration,
                new Loudness(db, null, null, null), null, null, null));
    }

    private ByteBuffer sample(float value) {
        ByteBuffer frame = ByteBuffer.allocateDirect(4).order(ByteOrder.LITTLE_ENDIAN);
        frame.putFloat(value).flip();
        return frame;
    }
}
