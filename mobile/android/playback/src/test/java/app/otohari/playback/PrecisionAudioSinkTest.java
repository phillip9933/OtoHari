package app.otohari.playback;

import static org.junit.Assert.*;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.ForwardingAudioSink;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;

@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
public final class PrecisionAudioSinkTest {
    private static final long PTS = 2_300_000;
    private static final int RATE = 96_000;
    private final RecordingSink output = new RecordingSink();
    private final PlaybackSound.GainProcessor gain = new PlaybackSound.GainProcessor();
    private final PrecisionAudioSink sink = new PrecisionAudioSink(output, gain,
            (rate, channels) -> rate == RATE && channels == 2);

    @Test public void visualizerObservesOnlyConsumedFramesThroughPrecisionAndFades() throws Exception {
        AudioSink monitored = gain.levels.observe(new PrecisionAudioSink(
                new FadingAudioSink(output, gain), gain, (rate, channels) -> true));
        monitored.configure(format(C.ENCODING_PCM_24BIT), 0, null);
        assertNull(gain.levels.read(false));
        ByteBuffer data = ByteBuffer.wrap(new byte[]{0, 0, 64, 0, 0, -32, 0, 0, -8, 0, 0, 16});
        byte[] original = data.array().clone();
        output.writeLimit = 8;
        assertFalse(monitored.handleBuffer(data, PTS, 1));
        assertArrayEquals(new double[]{0.5, 0.25}, gain.levels.read(false), 0.0001);
        assertTrue(monitored.handleBuffer(data, PTS, 1));
        assertArrayEquals(new double[]{0.0625, 0.125}, gain.levels.read(false), 0.0001);
        assertArrayEquals(original, data.array());
        assertArrayEquals(new float[]{0.5f, -0.25f, -0.0625f, 0.125f}, output.floats(), 0f);
        monitored.flush();
        assertNull(gain.levels.read(false));
    }

    @Test public void visualizerSeparatesRmsAndFftAndDropsSamplesOnStop() throws Exception {
        AudioSink monitored = gain.levels.observe(sink);
        monitored.configure(format(C.ENCODING_PCM_FLOAT), 0, null);
        assertNull(gain.levels.read(true));
        ByteBuffer pcm = ByteBuffer.allocate(1024 * 8).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < 1024; i++) {
            float value = (float)Math.sin(2 * Math.PI * 6000 * i / RATE);
            pcm.putFloat(value).putFloat(-value);
        }
        pcm.flip();
        assertTrue(monitored.handleBuffer(pcm, PTS, 1));
        double[] bands = gain.levels.read(true);
        assertNotNull(bands);
        assertEquals(8, bands.length);
        assertEquals(242.0 / 255, bands[6], 0.005);
        assertArrayEquals(new double[]{Math.sqrt(0.5), Math.sqrt(0.5)}, gain.levels.read(false), 0.0001);
        assertNull(gain.levels.read(true));
        gain.levels.stop();
        pcm.rewind();
        assertTrue(monitored.handleBuffer(pcm, PTS, 1));
        assertNull(gain.levels.read(false));
    }

    @Test public void partialWritesKeep24BitDetailAndApplyGainOncePerBuffer() throws Exception {
        sink.configure(format(C.ENCODING_PCM_24BIT), 0, null);
        gain.settings = new FilterSettings(gain.settings.levels, .5f, 0);
        // Both values would disappear on conversion to signed 16-bit. Include a nonzero input offset.
        ByteBuffer source = ByteBuffer.wrap(new byte[]{77, 77, 1, 0, 0, -1, -1, -1,
                3, 0, 0, -3, -1, -1});
        source.position(2);
        output.writeLimit = 8;
        assertFalse(sink.handleBuffer(source, PTS, 1));
        assertEquals(8, source.position());
        gain.settings = new FilterSettings(gain.settings.levels, 2, 0);
        assertTrue(sink.handleBuffer(source, PTS, 1));
        assertEquals(source.limit(), source.position());
        assertArrayEquals(new float[]{0x1p-24f, -0x1p-24f, 3 * 0x1p-24f, -3 * 0x1p-24f},
                output.floats(), 0f);
        assertEquals(Arrays.asList(PTS, PTS), output.times);
        assertEquals(Arrays.asList(C.ENCODING_PCM_FLOAT), output.encodings);
    }

    @Test public void consecutiveOccurrencesRebindFadesAndGainWithoutChangingPcmFormat() throws Exception {
        PrecisionAudioSink monitored = new PrecisionAudioSink(new FadingAudioSink(output, gain), gain,
                (rate, channels) -> true);
        gain.fades = gain.fades.changing(null, new app.otohari.core.TrackFades(0, 2000));
        gain.frame = new SoundFrame(new app.otohari.core.SoundSettings(app.otohari.core.ReplayGain.Track,
                false, gain.settings.levels), java.util.Collections.emptyMap(), null, new app.otohari.core.Loudness(), 0);
        Format pcm = format(C.ENCODING_PCM_FLOAT);
        StreamSound first = new StreamSound(new app.otohari.core.Track("one", "First", "", "", "", 20.0,
                new app.otohari.core.Loudness(-12.0412, null, null, null), null, null, null));
        StreamSound second = new StreamSound(new app.otohari.core.Track("two", "Second", "", "", "", 40.0,
                new app.otohari.core.Loudness(-6.0206, null, null, null), null, null, null));
        monitored.configure(pcm.buildUpon().setCustomData(first).build(), 0, null);
        assertTrue(monitored.handleBuffer(floats(1, -1), 19000000, 1));
        assertEquals(first.getOccurrence(), gain.currentSettings().occurrence);
        monitored.configure(pcm.buildUpon().setCustomData(second).build(), 0, null);
        assertTrue(monitored.handleBuffer(floats(1, -1), 21000000, 1));
        assertEquals(second.getOccurrence(), gain.currentSettings().occurrence);
        assertArrayEquals(new float[]{.125f, -.125f, .5f, -.5f}, output.floats(), .00001f);
    }

    @Test public void partialFailureAdvancesCompleteSourceFramesAndAllowsANewBuffer() throws Exception {
        PrecisionAudioSink monitored = new PrecisionAudioSink(new FadingAudioSink(output, gain), gain,
                (rate, channels) -> true);
        gain.fades = gain.fades.changing(null, new app.otohari.core.TrackFades(2000, 0));
        monitored.configure(song(C.ENCODING_PCM_24BIT, 10.0), 0, null);
        ByteBuffer samples = ByteBuffer.wrap(new byte[]{1, 2, 0, 0, 64, 0, 0, -64, 0, 0, 32, 0, 0, -32});
        samples.position(2);
        output.writeLimit = 8;
        output.failWrite = true;
        assertThrows(AudioSink.WriteException.class, () -> monitored.handleBuffer(samples, 1000000, 1));
        assertEquals(8, samples.position());
        output.failWrite = false;
        assertTrue(monitored.handleBuffer(samples.slice(), 1000010, 1));
        assertArrayEquals(new float[]{.25f, -.25f, .125f, -.125f}, output.floats(), .00001f);
    }

    @Test public void highResolutionFormatsPreserveEndianAndClampFiniteBoosts() throws Exception {
        for (int encoding : new int[]{C.ENCODING_PCM_24BIT_BIG_ENDIAN, C.ENCODING_PCM_32BIT,
                C.ENCODING_PCM_32BIT_BIG_ENDIAN, C.ENCODING_PCM_FLOAT}) {
            sink.configure(format(encoding), 0, null);
            ByteBuffer source;
            if (encoding == C.ENCODING_PCM_24BIT_BIG_ENDIAN) {
                source = ByteBuffer.wrap(new byte[]{0, 0, 1, (byte) 0x80, 0, 0});
            } else if (encoding == C.ENCODING_PCM_FLOAT) {
                source = floats(0x1p-23f, -1);
            } else {
                ByteOrder order = encoding == C.ENCODING_PCM_32BIT ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN;
                source = ByteBuffer.allocate(8).order(order).putInt(256).putInt(Integer.MIN_VALUE);
                source.flip();
            }
            gain.settings = new FilterSettings(gain.settings.levels, 2, 0);
            assertTrue(sink.handleBuffer(source, PTS, 1));
            assertArrayEquals(new float[]{0x1p-22f, -1f}, output.floats(), 0f);
            output.written.reset();
        }
    }

    @Test public void aTrimmedTrackRetainsPaddingChannelsSessionAndTheStandardGainStage() throws Exception {
        Format trimmed = format(C.ENCODING_PCM_FLOAT).buildUpon().setEncoderDelay(3).setEncoderPadding(5).build();
        sink.setAudioSessionId(42);
        gain.settings = new FilterSettings(gain.settings.levels, .5f, 0);
        sink.configure(trimmed, 0, new int[]{1, 0});
        assertEquals(3, output.format.encoderDelay);
        assertEquals(5, output.format.encoderPadding);
        assertEquals(C.ENCODING_PCM_16BIT, output.format.pcmEncoding);
        assertArrayEquals(new int[]{1, 0}, output.channels);
        sink.setPlaybackParameters(new PlaybackParameters(1.5f));
        assertTrue(sink.handleBuffer(floats(.25f, -.5f), PTS, 1));
        sink.setPlaybackParameters(PlaybackParameters.DEFAULT);
        assertTrue(sink.handleBuffer(floats(.25f, -.5f), PTS + 100, 1));
        // Trimming belongs to Media3. Changing speed never configures these trim values twice.
        assertEquals(Arrays.asList(C.ENCODING_PCM_16BIT), output.encodings);
        assertEquals(Arrays.asList(42), output.sessions);
        assertArrayEquals(new short[]{8192, -16384, 8192, -16384}, output.shorts());
        gain.configure(new AudioProcessor.AudioFormat(RATE, 2, C.ENCODING_PCM_16BIT));
        gain.flush();
        gain.queueInput(output.bytes());
        short[] adjusted = new short[4];
        gain.getOutput().asShortBuffer().get(adjusted);
        assertArrayEquals(new short[]{4096, -8192, 4096, -8192}, adjusted);
    }

    @Test public void aSpeedChangeDuringBackpressureFinishesTheBufferBeforeSwitching() throws Exception {
        sink.configure(format(C.ENCODING_PCM_FLOAT), 0, null);
        sink.setAudioSessionId(8);
        output.writeLimit = 8;
        ByteBuffer original = floats(.5f, -.5f, .25f, -.25f);
        assertFalse(sink.handleBuffer(original, PTS, 1));
        PlaybackParameters fast = new PlaybackParameters(1.5f);
        sink.setPlaybackParameters(fast);
        assertTrue(sink.handleBuffer(original, PTS, 1));
        assertArrayEquals(new float[]{.5f, -.5f, .25f, -.25f}, output.floats(), 0f);
        output.written.reset();
        assertTrue(sink.handleBuffer(floats(.5f, -.5f), PTS + 100, 1));
        assertEquals(fast, output.parameters);
        assertArrayEquals(new short[]{16384, -16384}, output.shorts());
        sink.setPlaybackParameters(PlaybackParameters.DEFAULT);
        sink.setSkipSilenceEnabled(true);
        assertTrue(sink.handleBuffer(floats(.25f, -.25f), PTS + 200, 1));
        assertTrue(output.skip);
        sink.setSkipSilenceEnabled(false);
        assertTrue(sink.handleBuffer(floats(.25f, -.25f), PTS + 300, 1));
        assertEquals(Arrays.asList(C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_16BIT, C.ENCODING_PCM_FLOAT), output.encodings);
        assertEquals(Arrays.asList(8), output.sessions);
    }

    @Test public void aRejectedFloatInitializationRetriesExactlyTheUnconsumedSamples() throws Exception {
        Format pcm = format(C.ENCODING_PCM_FLOAT);
        assertEquals(AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY, sink.getFormatSupport(pcm));
        assertEquals(AudioSink.SINK_FORMAT_SUPPORTED_WITH_TRANSCODING,
                sink.getFormatSupport(pcm.buildUpon().setSampleRate(8000).build()));
        sink.configure(pcm, 0, new int[]{1, 0});
        sink.setAudioSessionId(12);
        gain.settings = new FilterSettings(gain.settings.levels, .5f, 0);
        output.rejectNext = true;
        ByteBuffer source = floats(.875f, -.875f, .75f, -.25f);
        source.position(8);
        assertTrue(sink.handleBuffer(source, PTS, 1));
        assertEquals(source.limit(), source.position());
        assertEquals(Arrays.asList(C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_16BIT), output.encodings);
        assertArrayEquals(new short[]{24576, -8192}, output.shorts());
        assertEquals(Arrays.asList(PTS, PTS), output.times);
        assertEquals(Arrays.asList(12), output.sessions);
        assertArrayEquals(new int[]{1, 0}, output.channels);
        assertEquals(AudioSink.SINK_FORMAT_SUPPORTED_WITH_TRANSCODING, sink.getFormatSupport(pcm));
    }

    @Test public void anErrorAfterSomeSamplesWereWrittenCannotReplayThem() throws Exception {
        sink.configure(format(C.ENCODING_PCM_FLOAT), 0, null);
        output.writeLimit = 8;
        ByteBuffer source = floats(.25f, -.25f, .75f, -.75f);
        assertFalse(sink.handleBuffer(source, PTS, 1));
        output.rejectNext = true;
        assertThrows(AudioSink.InitializationException.class, () -> sink.handleBuffer(source, PTS, 1));
        assertEquals(Arrays.asList(C.ENCODING_PCM_FLOAT), output.encodings);
        assertArrayEquals(new float[]{.25f, -.25f}, output.floats(), 0f);
        sink.flush();
        output.written.reset();
        assertTrue(sink.handleBuffer(floats(.5f, -.5f), PTS + 100, 1));
        assertArrayEquals(new float[]{.5f, -.5f}, output.floats(), 0f);
    }

    private static Format song(int encoding, Double length) {
        return format(encoding).buildUpon().setCustomData(new StreamSound(
                new app.otohari.core.Track("a", "Song", "", "", "", length,
                        new app.otohari.core.Loudness(), null, null, null))).build();
    }

    @Test public void usbDirectModeRespectsManualFadesAndPerSongOverride() throws Exception {
        gain.usbExclusiveMode = true;
        PrecisionAudioSink full = new PrecisionAudioSink(new FadingAudioSink(output, gain), gain,
                (r, c) -> true, (r, c, e) -> new PrecisionAudioSink.UsbDirectProbe(true, true, "DAC", null));
        full.configure(song(C.ENCODING_PCM_FLOAT, 10.0), 0, null);
        full.setOutputStreamOffsetUs(PTS);
        assertTrue(gain.usbOutput.getValue().getBitPerfectActive());

        gain.fades = gain.fades.changing(null, new app.otohari.core.TrackFades(500, 0));
        assertTrue(full.handleBuffer(floats(1, -1), PTS + 250000, 1));
        assertFalse(gain.usbOutput.getValue().getBitPerfectActive());
        assertArrayEquals(new float[]{.5f, -.5f}, output.floats(), 0f);

        gain.fades = gain.fades.changing("a", new app.otohari.core.TrackFades());
        output.written.reset();
        assertTrue(full.handleBuffer(floats(1, -1), PTS + 250000, 1));
        assertTrue(gain.usbOutput.getValue().getBitPerfectActive());
        assertArrayEquals(new float[]{1, -1}, output.floats(), 0f);
    }

    @Test public void albumJoinBypassesBothRampsAndASeekRestoresTheIntro() throws Exception {
        checkProtectedEdge(false);
    }

    @Test public void measuredShuffleProtectsBothRampsAndASeekRestoresTheIntro() throws Exception {
        checkProtectedEdge(true);
    }

    private void checkProtectedEdge(boolean smartShuffle) throws Exception {
        FadingAudioSink fades = new FadingAudioSink(output, gain);
        gain.fades = gain.fades.changing(null, new app.otohari.core.TrackFades(2000, 2000));
        AudioEntry a = new AudioEntry(new app.otohari.core.Track("a", "First", "Band", "Live", "album", 10.0,
                new app.otohari.core.Loudness(), null, 1, 1));
        AudioEntry b = new AudioEntry(new app.otohari.core.Track("b", "Second", "Band", "Live", "album", 10.0,
                new app.otohari.core.Loudness(), null, 2, 1));
        gain.joins = gain.joins.prepare(a, b, smartShuffle, smartShuffle);
        Format pcm = format(C.ENCODING_PCM_FLOAT);
        fades.configure(pcm.buildUpon().setCustomData(new StreamSound(a)).build(), 0, null);
        assertTrue(fades.handleBuffer(floats(.5f, -.5f), 1000000, 1));
        assertTrue(fades.handleBuffer(floats(.5f, -.5f), 9900000, 1));
        fades.configure(pcm.buildUpon().setCustomData(new StreamSound(b)).build(), 0, null);
        assertTrue(fades.handleBuffer(floats(.5f, -.5f), 0, 1));
        gain.joins = gain.joins.arrive(b, true);
        assertTrue(fades.handleBuffer(floats(.5f, -.5f), 100000, 1));
        gain.joins = gain.joins.restarted();
        assertTrue(fades.handleBuffer(floats(.5f, -.5f), 1000000, 1));
        assertArrayEquals(new float[]{.25f,-.25f, .5f,-.5f, .5f,-.5f, .5f,-.5f, .25f,-.25f}, output.floats(), 0f);
    }

    @Test public void mediaTimeAndPartialWritesKeepStereoFramesAligned() throws Exception {
        FadingAudioSink fades = new FadingAudioSink(output, gain);
        gain.fades = new app.otohari.core.FadeProfile().changing(null, new app.otohari.core.TrackFades(500, 2000));
        fades.configure(song(C.ENCODING_PCM_16BIT, 10.0), 0, null);
        fades.setOutputStreamOffsetUs(PTS);
        output.writeLimit = 4;
        ByteBuffer pcm = ByteBuffer.allocate(10).order(ByteOrder.LITTLE_ENDIAN);
        pcm.putShort((short) 123);
        for (int i = 0; i < 2; i++) pcm.putShort((short) 24000).putShort((short) -24000);
        pcm.flip().position(2);
        assertFalse(fades.handleBuffer(pcm, PTS + 250000, 1));
        assertEquals(6, pcm.position());
        gain.fades = gain.fades.changing("a", new app.otohari.core.TrackFades());
        assertTrue(fades.handleBuffer(pcm, PTS + 250000, 1));
        assertArrayEquals(new short[]{12000, -12000, 12001, -12001}, output.shorts());
        assertEquals(24000, pcm.getShort(2));
        output.written.reset();
        pcm.position(2);
        output.writeLimit = 100;
        assertTrue(fades.handleBuffer(pcm, PTS, 1));
        assertEquals(24000, output.shorts()[0]);
        gain.fades = gain.fades.changing("a", null);
        pcm.position(2);
        assertTrue(fades.handleBuffer(pcm, PTS + 9000000, 1));
        assertEquals(12000, output.shorts()[4]);
    }

    @Test public void replayGainAndFadesComposeOnceAcrossFloatAndFallback() throws Exception {
        PrecisionAudioSink full = new PrecisionAudioSink(new FadingAudioSink(output, gain), gain, (r,c) -> true);
        gain.fades = new app.otohari.core.FadeProfile().changing(null, new app.otohari.core.TrackFades(2000, 8000));
        gain.settings = new FilterSettings(gain.settings.levels, .5f, 0);
        full.configure(song(C.ENCODING_PCM_FLOAT, 2.5), 0, null);
        full.setOutputStreamOffsetUs(PTS);
        for (long at : new long[]{0,250000,500000,1500000,2500000,500000})
            assertTrue(full.handleBuffer(floats(1,-1), PTS + at, 1));
        assertArrayEquals(new float[]{0,0,.25f,-.25f,.5f,-.5f,.25f,-.25f,0,0,.5f,-.5f}, output.floats(), 0f);
        output.written.reset();
        output.rejectNext = true;
        assertTrue(full.handleBuffer(floats(.5f,-.5f), PTS + 250000, 1));
        // In 16-bit mode the standard GainProcessor is downstream of the fade.
        assertArrayEquals(new short[]{8192,-8192}, output.shorts());
    }

    @Test public void noDurationNeverMutesAnUnknownTailAndFlushAbandonsPartialWrites() throws Exception {
        FadingAudioSink fades = new FadingAudioSink(output, gain);
        gain.fades = new app.otohari.core.FadeProfile().changing(null, new app.otohari.core.TrackFades(500, 8000));
        fades.configure(song(C.ENCODING_PCM_FLOAT, null), 0, null);
        output.writeLimit = 0;
        assertFalse(fades.handleBuffer(floats(1, -1), 0, 1));
        fades.flush();
        output.writeLimit = 16;
        assertTrue(fades.handleBuffer(floats(1, -1), 90000000, 1));
        assertTrue(fades.handleBuffer(floats(1, -1), 250000, 1));
        assertArrayEquals(new float[]{1,-1,.5f,-.5f}, output.floats(), 0f);
    }

    private static Format format(int encoding) {
        return new Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).setSampleRate(RATE)
                .setChannelCount(2).setPcmEncoding(encoding).build();
    }

    private static ByteBuffer floats(float... values) {
        ByteBuffer samples = ByteBuffer.allocate(values.length * Float.BYTES).order(ByteOrder.LITTLE_ENDIAN);
        for (float value : values) samples.putFloat(value);
        samples.flip();
        return samples;
    }

    private static final class RecordingSink extends ForwardingAudioSink {
        final List<Integer> encodings = new ArrayList<>(), sessions = new ArrayList<>();
        final List<Long> times = new ArrayList<>();
        final ByteArrayOutputStream written = new ByteArrayOutputStream();
        Format format;
        int[] channels;
        int writeLimit = Integer.MAX_VALUE;
        boolean rejectNext, failWrite, skip;
        PlaybackParameters parameters = PlaybackParameters.DEFAULT;

        RecordingSink() {
            super((AudioSink) Proxy.newProxyInstance(AudioSink.class.getClassLoader(), new Class<?>[]{AudioSink.class},
                    (proxy, method, args) -> { throw new AssertionError("Unexpected sink call: " + method.getName()); }));
        }

        @Override public void configure(Format format, int size, int[] channels) {
            this.format = format;
            this.channels = channels;
            encodings.add(format.pcmEncoding);
        }

        @Override public boolean handleBuffer(ByteBuffer data, long pts, int units) throws InitializationException, WriteException {
            assertEquals(1, units);
            times.add(pts);
            if (rejectNext) {
                rejectNext = false;
                throw new InitializationException("Fixture output rejected initialization", 0, format, false, null);
            }
            int count = Math.min(writeLimit, data.remaining());
            for (int i = 0; i < count; i++) written.write(data.get());
            if (failWrite) throw new WriteException(-6, format, true);
            return !data.hasRemaining();
        }

        ByteBuffer bytes() { return ByteBuffer.wrap(written.toByteArray()).order(ByteOrder.LITTLE_ENDIAN); }
        float[] floats() {
            float[] values = new float[written.size() / Float.BYTES];
            bytes().asFloatBuffer().get(values);
            return values;
        }
        short[] shorts() {
            short[] values = new short[written.size() / Short.BYTES];
            bytes().asShortBuffer().get(values);
            return values;
        }
        @Override public int getFormatSupport(Format format) { return SINK_FORMAT_SUPPORTED_DIRECTLY; }
        @Override public void setAudioSessionId(int sessionId) { sessions.add(sessionId); }
        @Override public void setPlaybackParameters(PlaybackParameters value) { parameters = value; }
        @Override public PlaybackParameters getPlaybackParameters() { return parameters; }
        @Override public void setSkipSilenceEnabled(boolean value) { skip = value; }
        @Override public boolean getSkipSilenceEnabled() { return skip; }
        @Override public void setOutputStreamOffsetUs(long offset) {}
        @Override public void flush() {}
    }
}
