package app.droppedneedle.mobile;

/** A music curve stays in DN's ten bands even if switching outputs changes the hardware bands. */
final class MusicCurve {
    private static final int[] CENTERS = {31000, 62000, 125000, 250000, 500000, 1000000, 2000000, 4000000, 8000000, 16000000};
    static final int BAND_COUNT = CENTERS.length;
    private MusicCurve() {}

    private static int sample(int[] music, int center) {
        if (center <= CENTERS[0]) return music[0];
        for (int i = 1; i < CENTERS.length; i++) {
            if (center <= CENTERS[i]) {
                double fraction = Math.log((double) center / CENTERS[i-1]) / Math.log((double) CENTERS[i] / CENTERS[i-1]);
                return (int) Math.round(music[i-1] + (music[i] - music[i-1]) * fraction);
            }
        }
        return music[music.length - 1];
    }

    static int[] mix(int[] centers, int[] output, boolean outputEnabled, int[] music, int minimum, int maximum) {
        int[] result = new int[centers.length];
        int peak = 0;
        for (int i = 0; i < result.length; i++) {
            result[i] = (outputEnabled ? output[i] : 0) + (music == null ? 0 : sample(music, centers[i]));
            peak = Math.max(peak, result[i]);
        }
        int headroom = outputEnabled && music != null ? peak : 0;
        for (int i = 0; i < result.length; i++)
            result[i] = Math.max(minimum, Math.min(maximum, result[i] - headroom));
        return result;
    }
}
