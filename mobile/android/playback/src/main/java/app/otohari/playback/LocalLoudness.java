package app.otohari.playback;

import app.otohari.core.Loudness;
import app.otohari.core.SoundSettings;
import app.otohari.core.ReplayGain;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.LinkedHashMap;

/** Background decoder companion, not an output DSP or network reader. One instance per complete file. */
public final class LocalLoudness {
    private final int rate, channels;
    private final Filter[] shelf, highpass;
    private final double[] steps = new double[4];
    private final ArrayList<Double> blocks = new ArrayList<>();
    private int step, inStep;
    private long frames;
    private double peak;
    private boolean rejected;

    // Two second-order K-weighting stages. Coefficients are rate-specific,
    // histories are channel-specific. Never average channels before filtering.
    private static final class Filter {
        final double b0, b1, b2, a1, a2;
        private double z1, z2;
        Filter(int rate, boolean shelf) {
            double k = Math.tan(Math.PI * (shelf ? 1681.974450955533 : 38.13547087602444) / rate);
            double q = shelf ? 0.7071752369554196 : 0.5003270373238773;
            double d = 1 + k / q + k * k;
            double h = Math.pow(10, 3.999843853973347 / 20);
            double b = Math.pow(h, 0.4996667741545416);
            b0 = shelf ? (h + b * k / q + k * k) / d : 1;
            b1 = shelf ? 2 * (k * k - h) / d : -2;
            b2 = shelf ? (h - b * k / q + k * k) / d : 1;
            a1 = 2 * (k * k - 1) / d;
            a2 = (1 - k / q + k * k) / d;
        }
        double next(double x) {
            double y = b0 * x + z1;
            z1 = b1 * x - a1 * y + z2;
            z2 = b2 * x - a2 * y;
            return y;
        }
    }

    LocalLoudness(int rate, int channels) {
        this.rate = rate;
        this.channels = channels;
        rejected = rate < 32000 || rate > 192000 || rate % 10 != 0 || (channels != 1 && channels != 2);
        shelf = new Filter[rejected ? 0 : channels];
        highpass = new Filter[shelf.length];
        for (int i = 0; i < shelf.length; i++) {
            shelf[i] = new Filter(rate, true);
            highpass[i] = new Filter(rate, false);
        }
    }

    enum PCM {
        S16(2), S24(3), F32(4);
        final int bytes;
        PCM(int bytes) { this.bytes = bytes; }
        double next(ByteBuffer b) {
            switch (this) {
                case S16: return b.getShort() / 32768.0;
                case S24: return ((b.getShort() & 65535) | (b.get() << 16)) / 8388608.0;
                default: return b.getFloat();
            }
        }
    }

    /** firstFrame is on the decoded, gapless source timeline, not wall time. */
    boolean append(ByteBuffer pcm, PCM format, int rate, int channels, long firstFrame) {
        if (rejected || rate != this.rate || channels != this.channels ||
            firstFrame != frames || format == null || pcm.remaining() % (format.bytes * channels) != 0 ||
            frames + pcm.remaining() / (format.bytes * channels) > 7200L * rate) {
            rejected = true;
            return false;
        }
        ByteBuffer b = pcm.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        while (b.hasRemaining()) {
            for (int c = 0; c < channels; c++) {
                double x = format.next(b);
                if (!Double.isFinite(x) || Math.abs(x) > 8) { rejected = true; return false; }
                peak = Math.max(peak, Math.abs(x));
                double y = highpass[c].next(shelf[c].next(x));
                steps[step % 4] += y * y;
            }
            frames++;
            if (++inStep == rate / 10) {
                if (++step >= 4) blocks.add((steps[0] + steps[1] + steps[2] + steps[3]) / (4.0 * inStep));
                steps[step % 4] = 0;
                inStep = 0;
            }
        }
        return true;
    }

    private double meanAbove(double gate) {
        double total = 0;
        int count = 0;
        for (double e : blocks) if (e > gate) { total += e; count++; }
        return count == 0 ? 0 : total / count;
    }

    public static final class Measurement {
        final double lufs, samplePeak;
        private final Cache.Generation generation;
        private Measurement(double lufs, double peak, Cache.Generation generation) {
            this.lufs = lufs;
            this.samplePeak = peak;
            this.generation = generation;
        }

        /** A null result means use the existing playback path, including its untagged preamp. */
        Double scale(boolean enabled, ReplayGain mode, Loudness tags, double preampDB) {
            if (generation != null && !generation.active) return null;
            if (!enabled || mode != ReplayGain.Track || tags.getTrackGain() != null || tags.getAlbumGain() != null ||
                !Double.isFinite(preampDB) || Math.abs(preampDB) > 12) return null;
            double bound = samplePeak;
            for (Double known : new Double[] { tags.getTrackPeak(), tags.getAlbumPeak() }) {
                if (known != null && Double.isFinite(known)) bound = Math.max(bound, known);
            }
            double db = Math.max(-24, Math.min(6, -18 - lufs + preampDB));
            return Math.min(Math.pow(10, db / 20), Math.pow(10, -1.0 / 20) / bound);
        }
    }

    /** Resolve after merging server, library and embedded tags. Never multiply two preamps. */
    static double factor(boolean enabled, SoundSettings settings, Loudness tags, Measurement local) {
        Double scale = local == null ? null :
            local.scale(enabled, settings.getGain(), tags, settings.getReplayGainPreampDb());
        return scale == null ? tags.factor(settings) : scale;
    }

    Measurement finish(boolean complete, long expectedFrames) {
        if (rejected || !complete || frames != expectedFrames || peak <= 0) return null;
        double absolute = Math.pow(10, (-70 + 0.691) / 10);
        double relative = meanAbove(absolute) / 10;
        double gated = meanAbove(Math.max(absolute, relative));
        return gated > 0 && Double.isFinite(gated) ? new Measurement(-0.691 + 10 * Math.log10(gated), peak, null) : null;
    }

    /** One instance per player session, keyed by local asset revision as well as track ID. */
    public static final class Cache {
        Cache() {}
        private final LinkedHashMap<String, Measurement> values = new LinkedHashMap<>(128, 0.75f, true);
        // Shared only by this session's scans and prepared sources. No player or cache
        // reference is retained on the audio thread, and reading the flag never blocks.
        private static final class Generation { volatile boolean active = true; }
        private Generation generation = new Generation();
        enum Source { ORIGINAL_DOWNLOAD, COMPLETE_ORIGINAL_SPOOL, OTHER }
        public static final class Ticket {
            private final Generation generation;
            private final String track, version;
            private Ticket(Cache cache, String track, String version) {
                generation = cache.generation;
                this.track = track;
                this.version = version;
            }
        }

        // Call before an already scheduled whole-file decode. A miss never starts a fetch.
        synchronized Ticket begin(boolean enabled, ReplayGain mode, Loudness tags, Source source,
                                  String track, String version) {
            if (!enabled || mode != ReplayGain.Track || tags.getTrackGain() != null || tags.getAlbumGain() != null ||
                (source != Source.ORIGINAL_DOWNLOAD && source != Source.COMPLETE_ORIGINAL_SPOOL) ||
                track.isEmpty() || version.isEmpty() || get(track, version) != null) return null;
            return new Ticket(this, track, version);
        }
        synchronized void clear() {
            generation.active = false;
            generation = new Generation();
            values.clear();
        }
        // Revocable at source open. Never look up a newer result during playback.
        synchronized Measurement snapshot(String track, String version) {
            Measurement m = get(track, version);
            return m == null ? null : new Measurement(m.lufs, m.samplePeak, generation);
        }
        private String key(String track, String version) { return track.length() + ":" + track + version; }
        synchronized Measurement get(String track, String version) {
            if (track.isEmpty() || version.isEmpty()) return null;
            return values.get(key(track, version));
        }
        synchronized void put(Ticket ticket, Measurement result) {
            if (ticket == null || ticket.generation != generation || result == null) return;
            values.put(key(ticket.track, ticket.version), result);
            if (values.size() > 128) values.remove(values.keySet().iterator().next());
        }
    }
}
