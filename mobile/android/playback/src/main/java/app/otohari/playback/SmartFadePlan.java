package app.otohari.playback;

/** Cue, envelope and peak calculations use media time. Only stall detection and ceiling
 * recovery use a wall clock. Both edge arrays run inward from the cut. */
final class SmartFadePlan {
    static final int DEFAULT_LIMIT_MS = 8000;
    static final int BIN_MS = 100;

    static int limit(int value) {
        switch (value) {
            case 2000: case 4000: case 6000: case 8000: case 10000: case 12000: return value;
            default: return DEFAULT_LIMIT_MS;
        }
    }

    private static double scale(double value) {
        return Double.isFinite(value) && value > 0 ? value : 1;
    }

    static final class Edge {
        final long duration;
        final int silenceMs, softMs;
        final double body, gain;
        private final float[] rms, peaks;

        Edge(long duration, float[] rms, float[] peaks, Double trackGainDb, double gain) {
            this.duration = duration;
            this.rms = rms;
            this.peaks = peaks;
            this.gain = scale(gain);
            if (trackGainDb != null && Double.isFinite(trackGainDb)) {
                double estimate = Math.pow(10, (-18 - trackGainDb) / 20) * this.gain;
                body = Math.max(.005, Math.min(.5, estimate));
            } else {
                double loudest = 0;
                for (float value : rms) if (Float.isFinite(value)) loudest = Math.max(loudest, value);
                body = loudest * this.gain;
            }
            // Only dead air can be skipped. Require two consecutive bins for music.
            int silent = run(0, Math.min(.0018, body * .01));
            silenceMs = (int) Math.min(silent, Math.max(0, duration - 1) / (4 * BIN_MS)) * BIN_MS;
            // Allow for ReplayGain rounded to a tenth of a dB at the 20% boundary.
            softMs = sustained(Math.min(.126, Math.max(.0056, body * .201)));
        }

        private int run(int start, double limit) {
            int end = start;
            while (end < rms.length && rms[end] >= 0 && rms[end] * gain <= limit) end++;
            return end - start;
        }

        private int sustained(double limit) {
            int count = run(silenceMs / BIN_MS, limit);
            return count < 2 ? 0 : count * BIN_MS;
        }

        private int available() {
            return Math.min(rms.length, peaks.length) * BIN_MS - silenceMs;
        }

        private double peak(long ms, double factor) {
            if (ms < 0 || ms > (long) peaks.length * BIN_MS) return 1;
            int index = Math.min(peaks.length - 1, (int) (ms / BIN_MS));
            double max = 0;
            for (int i = Math.max(0, index - 1); i <= index + 1 && i < peaks.length; i++)
                max = Math.max(max, peaks[i]);
            return Double.isFinite(max) ? Math.min(1, max * scale(factor)) : 1;
        }
    }

    final Edge tail, head;
    final int overlapMs, headStartMs;
    final long tailEndMs;
    private final int fadeOutMs, fadeInMs;

    SmartFadePlan(Edge tail, Edge head, int limitMs) {
        this.tail = tail;
        this.head = head;
        headStartMs = head.silenceMs;
        tailEndMs = tail.duration - tail.silenceMs;
        long window = Math.min(Math.min(tail.duration, head.duration) / 2,
                Math.min(tail.available(), head.available()));
        int max = (int) Math.max(0, Math.min(limitMs, window));
        int overlap, out, in;
        if (tail.softMs > 0 && head.softMs > 0) {
            overlap = Math.min(max, tail.softMs + head.softMs);
            out = Math.min(1500, Math.max(300, tail.softMs / 2));
            in = Math.min(overlap / 4, Math.min(150, Math.max(60, head.softMs / 4)));
        } else if (tail.softMs > 0) {
            int drop = tail.sustained(head.body * .16);
            overlap = Math.min(Math.min(max, tail.softMs), Math.min(3500, Math.max(1500, drop)));
            out = overlap;
            in = 40;
        } else {
            overlap = Math.min(max, Math.min(head.softMs, 3500));
            out = Math.min(250, overlap / 3);
            in = 120;
        }
        if (overlap < 400) {
            overlap = max >= 20 && tail.silenceMs + head.silenceMs >= 200 ? 20 : 0;
            out = in = overlap;
        }
        overlapMs = overlap;
        fadeOutMs = Math.min(overlap, out);
        fadeInMs = in;
    }

    // Four samples per short ramp, including a 20 ms segue at double speed.
    long mixDelay(long elapsed, float speed) {
        if (elapsed >= fadeInMs && overlapMs - elapsed > fadeOutMs) return 15;
        int ramp = elapsed < fadeInMs ? fadeInMs : fadeOutMs;
        double rate = Float.isFinite(speed) ? Math.max(1, speed) : 1;
        return (long) Math.max(3, Math.min(15, ramp / (4 * rate)));
    }

    static final class Levels {
        static final Levels OUTGOING_ONLY = new Levels(1, 0, 1);
        static final Levels INCOMING_ONLY = new Levels(0, 1, 1);
        final float outgoing, incoming, ceiling;

        private Levels(double outgoing, double incoming, double ceiling) {
            this.outgoing = (float) outgoing;
            this.incoming = (float) incoming;
            this.ceiling = (float) ceiling;
        }
    }

    static final class Limiter {
        private double ceiling = 1, output = 1;
        private long lastTick = -1;

        double apply(double peak, long now) {
            double target = Double.isFinite(peak) ? 1 / Math.max(1, peak) : 0;
            long elapsed = lastTick < 0 ? 15 : Math.max(0, now - lastTick);
            lastTick = now;
            double tau = target < ceiling ? 15 : 150;
            ceiling += (target - ceiling) * (1 - Math.exp(-elapsed / tau));
            // Never allow the attack smoother to admit a clipped transient.
            double release = output + (target - output) * (1 - Math.exp(-elapsed / 150.0));
            output = Math.min(target, Math.min(ceiling, release));
            return output;
        }
    }

    private static double phase(long time, long length) {
        double u = Math.min(1, Math.max(0, time / (double) length));
        return u * u * (3 - 2 * u) * Math.PI / 2;
    }

    final class Handoff {
        private final Limiter limiter = new Limiter();
        private long anchor = -1, furthest = -1, lastAdvance, furthestHead;
        private boolean finished;

        private Levels finish() {
            finished = true;
            return Levels.INCOMING_ONLY;
        }

        Levels blend(long tailElapsed, long headElapsed, long uptimeMs, boolean tailAvailable,
                boolean incomingPlaying, double tailGain, double headGain) {
            if (finished || !tailAvailable || overlapMs <= 0 || tailElapsed >= overlapMs) return finish();
            tailElapsed = Math.max(0, tailElapsed);
            if (tailElapsed > furthest) {
                furthest = tailElapsed;
                lastAdvance = uptimeMs;
            } else if (uptimeMs - lastAdvance >= 500) return finish();
            // isPlaying can precede decoded audio. Do not taper the only advancing deck.
            if (incomingPlaying) furthestHead = Math.max(furthestHead, headElapsed);
            if (furthestHead == 0) return Levels.OUTGOING_ONLY;
            if (anchor < 0) anchor = Math.max(0, furthest - furthestHead);
            long length = overlapMs - anchor;
            if (length <= 0 || furthestHead > furthest - anchor + BIN_MS) return finish();
            long played = Math.min(furthest - anchor, furthestHead);
            if (played >= length) return finish();
            if (played == 0) return Levels.OUTGOING_ONLY;

            long out = Math.min(fadeOutMs, length);
            double outgoing = Math.cos(phase(played - (length - out), out));
            double incoming = Math.sin(phase(played, Math.min(fadeInMs, length)));
            double peak = outgoing * tail.peak(tail.silenceMs + overlapMs - furthest, tailGain)
                    + incoming * head.peak(headStartMs + furthestHead, headGain);
            return new Levels(outgoing, incoming, limiter.apply(peak, uptimeMs));
        }
    }

    Handoff begin() { return new Handoff(); }
}
