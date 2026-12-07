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

    private static int quiet(float[] bins) {
        int ms = 0;
        for (float rms : bins) {
            if (!(rms <= .063f)) break;
            ms += BIN_MS;
        }
        return ms < 200 ? 0 : ms;
    }

    static int overlap(float[] tail, float[] head, long outgoingMs, long incomingMs, int limitMs) {
        long limit = Math.min(limitMs, Math.min(outgoingMs, incomingMs) / 2);
        int ms = (int) Math.min(limit, quiet(tail) + quiet(head));
        return ms >= 400 ? ms : 0;
    }

    // Use 1 - incoming for the outgoing deck so the combined gains never exceed unity.
    static float incomingGain(double progress) {
        double t = Math.max(0, Math.min(1, progress));
        return (float) (t * t * (3 - 2 * t));
    }

    static final class Handoff {
        private static final int RECOVERY_MS = 250;
        private final int overlapMs;
        private float gain, recoveryGain;
        private long recoveryPosition = -1;

        Handoff(int overlapMs) { this.overlapMs = overlapMs; }

        float blend(long tailElapsed, long incomingPosition, boolean incomingPlaying) {
            if (incomingPlaying) {
                double elapsed = Math.min(tailElapsed, incomingPosition);
                gain = Math.max(gain, incomingGain(elapsed / overlapMs));
            }
            return gain;
        }

        float recover(long incomingPosition, boolean incomingPlaying) {
            if (recoveryPosition < 0) {
                recoveryPosition = incomingPosition;
                recoveryGain = gain;
            }
            if (incomingPlaying) {
                double elapsed = incomingPosition - recoveryPosition;
                gain = Math.max(gain, recoveryGain + (1 - recoveryGain) * incomingGain(elapsed / RECOVERY_MS));
            }
            return gain;
        }
    }

    static float manual(long position, long duration, int fadeIn, int fadeOut) {
        int sum = fadeIn + fadeOut;
        double scale = duration > 0 && sum > 0 ? Math.min(1, duration / (double) sum) : 1;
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
