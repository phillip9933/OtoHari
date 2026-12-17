package app.droppedneedle.mobile;

import org.json.JSONObject;

/** RMS windows are ordered from the cut into the song, for both the head and the tail. */
final class SmartFadePlan {
    static final int DEFAULT_LIMIT_MS = 8000;
    static final int BIN_MS = 100;

    static int limit(int value) {
        switch (value) {
            case 2000: case 4000: case 6000: case 8000: case 10000: case 12000: return value;
            default: return DEFAULT_LIMIT_MS;
        }
    }

    static int quiet(float[] bins) {
        // A quiet master still needs a real drop from the local program level.
        // Below -50 dBFS treat the edge as silence even without a louder reference.
        float reference = 0;
        for (float rms : bins) reference = Math.max(reference, rms);
        float threshold = Math.min(.063f, Math.max(.00316f, reference * .45f));
        int ms = 0;
        for (float rms : bins) {
            if (!(rms <= threshold)) break;
            ms += BIN_MS;
        }
        return ms < 200 ? 0 : ms;
    }

    static int overlap(float[] tail, float[] head, long outgoingMs, long incomingMs, int limitMs) {
        long limit = Math.min(limitMs, Math.min(outgoingMs, incomingMs) / 2);
        int ms = (int) Math.min(limit, quiet(tail) + quiet(head));
        return ms >= 400 ? ms : 0;
    }

    static float peak(float[] bins, int overlapMs) {
        float peak = 0;
        int count = Math.min(bins.length, (overlapMs + BIN_MS - 1) / BIN_MS);
        for (int i = 0; i < count; i++) peak = Math.max(peak, bins[i]);
        return peak;
    }

    static final class Levels {
        static final Levels OUTGOING_ONLY = new Levels(1, 0);
        static final Levels INCOMING_ONLY = new Levels(0, 1);

        final float outgoing, incoming;

        Levels(float outgoing, float incoming) {
            this.outgoing = outgoing;
            this.incoming = incoming;
        }
    }

    static final class Handoff {
        private final int overlapMs;
        private final int headMs, tailMs;
        private long anchor = -1;
        private double progress;

        Handoff(int overlapMs, int tailMs, int headMs) {
            this.overlapMs = overlapMs;
            this.tailMs = tailMs;
            this.headMs = headMs;
        }

        Levels blend(long tailElapsed, boolean tailAvailable, boolean incomingPlaying,
                float outgoingPeak, float incomingPeak) {
            // The outgoing clock owns the deadline. An unavailable deck cannot carry any of the mix.
            if (!tailAvailable) return Levels.INCOMING_ONLY;
            if (tailElapsed >= overlapMs) return Levels.INCOMING_ONLY;
            if (!incomingPlaying) {
                anchor = -1;
                progress = 0;
                return Levels.OUTGOING_ONLY;
            }
            if (anchor < 0) anchor = Math.max(0, tailElapsed);
            // Align the taper with the two quiet edges, never with time spent buffering.
            long length = overlapMs - anchor;
            long cut = (Math.min(headMs, length) + length - Math.min(tailMs, length)) / 2;
            int radius = headMs == 0 || tailMs == 0 ? 80 : 180;
            long start = Math.max(0, cut - radius), end = Math.min(length, cut + radius);
            progress = Math.max(progress, (tailElapsed - anchor - start) / (double) (end - start));
            if (progress >= 1) return Levels.INCOMING_ONLY;
            if (progress == 0) return Levels.OUTGOING_ONLY;

            double phase = progress * progress * (3 - 2 * progress) * Math.PI / 2;
            double outgoing = Math.cos(phase), incoming = Math.sin(phase);
            // Keep power steady for unrelated audio. Trim only if measured peaks could sum above full scale.
            double peak = outgoing * outgoingPeak + incoming * incomingPeak;
            double headroom = Math.max(1, peak);
            return new Levels((float) (outgoing / headroom), (float) (incoming / headroom));
        }
    }

    private static double manualScale(long duration, int fadeIn, int fadeOut) {
        int sum = fadeIn + fadeOut;
        return duration > 0 && sum > 0 ? Math.min(1, duration / (double) sum) : 1;
    }

    static int fadeOutAfterIntro(int fadeOut, long duration, long introEnd) {
        if (introEnd <= 0 || duration <= 0) return fadeOut;
        return (int) Math.min(fadeOut, Math.max(0, duration - introEnd));
    }

    static boolean manualTailStarted(long position, long duration, int fadeIn, int fadeOut) {
        return fadeOut > 0 && duration > 0 && duration - position < fadeOut * manualScale(duration, fadeIn, fadeOut);
    }

    static float manual(long position, long duration, int fadeIn, int fadeOut) {
        double scale = manualScale(duration, fadeIn, fadeOut);
        double in = fadeIn > 0 ? position / (fadeIn * scale) : 1;
        double out = fadeOut > 0 && duration > 0 ? (duration - position) / (fadeOut * scale) : 1;
        return (float) Math.max(0, Math.min(1, Math.min(in, out)));
    }

    static boolean albumOrder(JSONObject outgoing, JSONObject incoming) {
        if (outgoing == null || incoming == null) return false;
        String id = outgoing.optString("albumId"), nextId = incoming.optString("albumId");
        if (!id.isEmpty() && !nextId.isEmpty()) {
            if (!id.equals(nextId)) return false;
        } else {
            String album = outgoing.optString("album"), artist = albumArtist(outgoing);
            if (album.isEmpty() || artist.isEmpty() || !album.equalsIgnoreCase(incoming.optString("album"))
                    || !artist.equalsIgnoreCase(albumArtist(incoming))) return false;
        }
        int track = outgoing.optInt("trackNumber"), next = incoming.optInt("trackNumber");
        int disc = outgoing.optInt("discNumber", 1), nextDisc = incoming.optInt("discNumber", 1);
        return track > 0 && next > 0 && (disc == nextDisc && next == track + 1 || nextDisc == disc + 1 && next == 1);
    }

    private static String albumArtist(JSONObject track) {
        String artist = track.optString("albumArtist");
        return artist.isEmpty() ? track.optString("artist") : artist;
    }

    private SmartFadePlan() {}
}
