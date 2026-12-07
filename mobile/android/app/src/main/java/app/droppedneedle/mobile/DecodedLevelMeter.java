package app.droppedneedle.mobile;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.ForwardingAudioSink;
import java.nio.ByteBuffer;
import java.util.concurrent.TimeUnit;

/** Read-only RMS of the first two decoded channels, before output effects and device volume. */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class DecodedLevelMeter {
    // The renderer checks this lease even if the WebView disappears without its cleanup callback.
    private volatile long leaseUntil, sampledAt;
    private volatile long levels;
    // Allocate FFT tables on the UI thread only when spectrum is selected.
    private volatile PlaybackSpectrum spectrum;
    private PlaybackSpectrum rendererSpectrum;
    private int sampleRate;

    int[] spectrum(boolean wanted, long now) {
        if (!wanted) { spectrum = null; return null; }
        if (spectrum == null) spectrum = new PlaybackSpectrum();
        return spectrum.snapshot(now);
    }

    void stop() { spectrum = null; leaseUntil = 0; sampledAt = 0; }

    long read(long now) {
        if (now >= leaseUntil) sampledAt = 0;
        leaseUntil = now + TimeUnit.SECONDS.toNanos(1);
        long sample = sampledAt;
        return sample != 0 && now - sample < TimeUnit.SECONDS.toNanos(1) ? levels : -1;
    }

    static double left(long pair) { return (pair >>> 16) / 65535.0; }
    static double right(long pair) { return (pair & 65535) / 65535.0; }

    void measure(ByteBuffer data, int start, int end, int encoding, int channels, long now) {
        if (now >= leaseUntil || channels < 1 || channels > 32) return;
        int bytes;
        switch (encoding) {
            case C.ENCODING_PCM_8BIT: bytes = 1; break;
            case C.ENCODING_PCM_16BIT: case C.ENCODING_PCM_16BIT_BIG_ENDIAN: bytes = 2; break;
            case C.ENCODING_PCM_24BIT: case C.ENCODING_PCM_24BIT_BIG_ENDIAN: bytes = 3; break;
            case C.ENCODING_PCM_32BIT: case C.ENCODING_PCM_32BIT_BIG_ENDIAN:
            case C.ENCODING_PCM_FLOAT: bytes = 4; break;
            default: return;
        }
        int frame = channels * bytes, count = (end - start) / frame;
        if (count == 0) return;
        PlaybackSpectrum analyzer = spectrum;
        if (rendererSpectrum != analyzer) {
            rendererSpectrum = analyzer;
            if (analyzer != null) analyzer.configure(sampleRate);
        }
        double left = 0, right = 0;
        for (int i = 0; i < count; ++i) {
            int at = start + i * frame;
            double l = sample(data, at, encoding, bytes);
            double r = channels == 1 ? l : sample(data, at + bytes, encoding, bytes);
            if (analyzer != null) analyzer.append(l, r, now);
            left += l * l;
            right += r * r;
        }
        long l = Math.round(Math.min(1, Math.sqrt(left / count)) * 65535);
        long r = Math.round(Math.min(1, Math.sqrt(right / count)) * 65535);
        levels = (l << 16) | r;
        sampledAt = now;
    }

    private static double sample(ByteBuffer data, int at, int encoding, int bytes) {
        if (bytes == 1) return ((data.get(at) & 255) - 128) / 128.0;
        boolean big = encoding == C.ENCODING_PCM_16BIT_BIG_ENDIAN || encoding == C.ENCODING_PCM_24BIT_BIG_ENDIAN
                || encoding == C.ENCODING_PCM_32BIT_BIG_ENDIAN;
        int bits = 0;
        for (int b = 0; b < bytes; ++b)
            bits = (bits << 8) | (data.get(at + (big ? b : bytes - 1 - b)) & 255);
        if (encoding == C.ENCODING_PCM_FLOAT) {
            float value = Float.intBitsToFloat(bits);
            return Float.isFinite(value) ? Math.max(-1, Math.min(1, value)) : 0;
        }
        return (bits << (32 - 8 * bytes)) * 0x1p-31;
    }

    AudioSink observe(AudioSink sink) {
        return new ForwardingAudioSink(sink) {
            private int encoding, channels;

            @Override public void configure(Format format, int size, int[] map) throws ConfigurationException {
                super.configure(format, size, map);
                encoding = MimeTypes.AUDIO_RAW.equals(format.sampleMimeType) ? format.pcmEncoding : C.ENCODING_INVALID;
                channels = format.channelCount;
                sampleRate = format.sampleRate;
                if (rendererSpectrum != null) rendererSpectrum.configure(sampleRate);
                sampledAt = 0;
            }

            @Override public boolean handleBuffer(ByteBuffer data, long timeUs, int units)
                    throws InitializationException, WriteException {
                int start = data.position();
                boolean consumed = super.handleBuffer(data, timeUs, units);
                if (leaseUntil != 0 && start < data.position())
                    measure(data, start, data.position(), encoding, channels, System.nanoTime());
                return consumed;
            }

            @Override public void flush() { sampledAt = 0; if (rendererSpectrum != null) rendererSpectrum.reset(); super.flush(); }
            @Override public void reset() { sampledAt = 0; rendererSpectrum = null; super.reset(); }
        };
    }
}
