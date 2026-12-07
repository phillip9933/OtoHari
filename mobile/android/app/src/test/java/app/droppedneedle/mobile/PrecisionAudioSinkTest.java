package app.droppedneedle.mobile;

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

    @Test public void partialWritesKeep24BitDetailAndApplyGainOncePerBuffer() throws Exception {
        sink.configure(format(C.ENCODING_PCM_24BIT), 0, null);
        gain.factor = .5f;
        // Both values would disappear on conversion to signed 16-bit. Include a nonzero input offset.
        ByteBuffer source = ByteBuffer.wrap(new byte[]{77, 77, 1, 0, 0, -1, -1, -1,
                3, 0, 0, -3, -1, -1});
        source.position(2);
        output.writeLimit = 8;
        assertFalse(sink.handleBuffer(source, PTS, 1));
        assertEquals(8, source.position());
        gain.factor = 2;
        assertTrue(sink.handleBuffer(source, PTS, 1));
        assertEquals(source.limit(), source.position());
        assertArrayEquals(new float[]{0x1p-24f, -0x1p-24f, 3 * 0x1p-24f, -3 * 0x1p-24f},
                output.floats(), 0f);
        assertEquals(Arrays.asList(PTS, PTS), output.times);
        assertEquals(Arrays.asList(C.ENCODING_PCM_FLOAT), output.encodings);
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
            gain.factor = 2;
            assertTrue(sink.handleBuffer(source, PTS, 1));
            assertArrayEquals(new float[]{0x1p-22f, -1f}, output.floats(), 0f);
            output.written.reset();
        }
    }

    @Test public void aTrimmedTrackRetainsPaddingChannelsSessionAndTheStandardGainStage() throws Exception {
        Format trimmed = format(C.ENCODING_PCM_FLOAT).buildUpon().setEncoderDelay(3).setEncoderPadding(5).build();
        sink.setAudioSessionId(42);
        gain.factor = .5f;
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
        gain.factor = .5f;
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
        boolean rejectNext, skip;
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

        @Override public boolean handleBuffer(ByteBuffer data, long pts, int units) throws InitializationException {
            assertEquals(1, units);
            times.add(pts);
            if (rejectNext) {
                rejectNext = false;
                throw new InitializationException("Fixture output rejected initialization", 0, format, false, null);
            }
            int count = Math.min(writeLimit, data.remaining());
            for (int i = 0; i < count; i++) written.write(data.get());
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
        @Override public void flush() {}
    }
}
