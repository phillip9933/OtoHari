package app.otohari.playback;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.ForwardingAudioSink;
import app.otohari.core.FadeProfile;
import app.otohari.core.TrackFades;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Between precision conversion and Media3. Scale only PCM near a track edge, once
 * per frame. The media timestamp survives seeks, speed changes and decoding ahead
 * of the current item. Never change player volume or touch the decoder's buffer.
 */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class FadingAudioSink extends ForwardingAudioSink {
    private final PlaybackSound.GainProcessor gain;
    private StreamSound stream;
    private long offsetUs;
    private int channels, rate;
    private boolean floats;
    private ByteBuffer input, pending;
    private ByteBuffer copy = ByteBuffer.allocateDirect(0).order(ByteOrder.LITTLE_ENDIAN);
    private int start;
    private FadeProfile applied;
    private AlbumJoins joins;
    private long duration, introEnd, tailStart;
    private boolean enabled;

    FadingAudioSink(AudioSink sink, PlaybackSound.GainProcessor gain) {
        super(sink);
        this.gain = gain;
    }

    @Override public void configure(Format format, int size, int[] mapping) throws ConfigurationException {
        super.configure(format, size, mapping);
        applied = null;
        channels = format.channelCount;
        rate = format.sampleRate;
        floats = format.pcmEncoding == C.ENCODING_PCM_FLOAT;
        stream = channels > 0 && rate > 0 && MimeTypes.AUDIO_RAW.equals(format.sampleMimeType)
                && (floats || format.pcmEncoding == C.ENCODING_PCM_16BIT)
                && format.customData instanceof StreamSound ? (StreamSound) format.customData : null;
    }

    @Override public void setOutputStreamOffsetUs(long value) {
        super.setOutputStreamOffsetUs(value);
        offsetUs = value;
    }

    private void update() {
        FadeProfile profile = gain.fades;
        long length = stream.getDurationUs();
        AlbumJoins boundaries = gain.joins;
        if (profile == applied && duration == length && joins == boundaries) return;
        joins = boundaries;
        applied = profile;
        duration = length;
        TrackFades pair = profile.resolve(stream.getTrack().getId());
        long in = joins.keepIntro(stream.getEntry()) ? 0 : pair.getInput() * 1000L;
        long out = joins.keepTail(stream.getEntry()) ? 0 : pair.getOutput() * 1000L;
        enabled = in > 0 || (out > 0 && duration > 0);
        if (duration > 0 && in + out > duration) {
            introEnd = (in * duration + (in + out) / 2) / (in + out);
            tailStart = introEnd;
        } else {
            introEnd = in;
            tailStart = out == 0 || duration <= 0 ? Long.MAX_VALUE : duration - out;
        }
    }

    private ByteBuffer scaled(ByteBuffer data, long timeUs) {
        if (stream == null || timeUs == C.TIME_UNSET || offsetUs == C.TIME_UNSET) return data;
        update();
        if (!enabled) return data;
        long position = timeUs - offsetUs;
        int bytes = channels * (floats ? 4 : 2);
        int frames = data.remaining() / bytes;
        if (frames == 0 || data.remaining() % bytes != 0
                || (position >= introEnd && position + frames * 1000000L / rate < tailStart)) return data;
        if (copy.capacity() < data.remaining()) copy = ByteBuffer.allocateDirect(data.remaining()).order(ByteOrder.LITTLE_ENDIAN);
        copy.clear();
        ByteBuffer samples = data.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < frames; i++) {
            double at = position + i * 1000000.0 / rate;
            double level = introEnd > 0 && at < introEnd ? Math.max(0, at / introEnd)
                    : at >= tailStart && duration > tailStart ? Math.max(0, (duration - at) / (duration - tailStart)) : 1;
            // Smoothstep has zero slope at the join and costs no trig per PCM frame.
            level = level * level * (3 - 2 * level);
            for (int c = 0; c < channels; c++) {
                if (floats) copy.putFloat((float) (samples.getFloat() * level));
                else copy.putShort((short) Math.round(samples.getShort() * level));
            }
        }
        copy.flip();
        return copy;
    }

    @Override public boolean handleBuffer(ByteBuffer data, long pts, int units) throws InitializationException, WriteException {
        if (input == null) {
            start = data.position();
            pending = scaled(data, pts);
            input = data;
        } else if (input != data) {
            throw new IllegalStateException("Changed PCM buffer during a partial write");
        }
        try {
            boolean done = super.handleBuffer(pending, pts, units);
            if (pending != data) data.position(start + pending.position());
            if (done) input = pending = null;
            return done;
        } catch (InitializationException | WriteException error) {
            if (pending != data) data.position(start + pending.position());
            input = pending = null;
            throw error;
        }
    }

    @Override public void flush() {
        input = pending = null;
        super.flush();
    }

    @Override public void reset() {
        input = pending = null;
        stream = null;
        offsetUs = 0;
        super.reset();
    }
}
