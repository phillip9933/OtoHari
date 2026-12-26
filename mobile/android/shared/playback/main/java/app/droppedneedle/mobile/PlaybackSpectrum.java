package app.droppedneedle.mobile;

/** Hann-windowed stereo FFT. Complex input packs left and right to transform both at once. */
final class PlaybackSpectrum {
    static final int SIZE = 1024, BANDS = 8;
    private final double[] real = new double[SIZE], imag = new double[SIZE], window = new double[SIZE];
    private final double[] cos = new double[SIZE / 2], sin = new double[SIZE / 2], power = new double[BANDS];
    private final int[] reverse = new int[SIZE], band = new int[SIZE / 2];
    private int filled, rate, skip;
    private volatile long bands, sampledAt;

    PlaybackSpectrum() {
        for (int i = 0; i < SIZE; i++) {
            reverse[i] = Integer.reverse(i) >>> (32 - 10);
            window[i] = 0.5 - 0.5 * Math.cos(2 * Math.PI * i / SIZE);
        }
        for (int i = 0; i < cos.length; i++) {
            cos[i] = Math.cos(2 * Math.PI * i / SIZE);
            sin[i] = -Math.sin(2 * Math.PI * i / SIZE);
        }
    }

    void reset() { filled = skip = 0; sampledAt = 0; }
    void configure(int sampleRate) {
        reset();
        rate = sampleRate;
        for (int k = 1, b = 0; k < band.length; k++) {
            while (b < BANDS - 1 && (double) k * rate / SIZE >= (125 << b)) b++;
            band[k] = b;
        }
    }

    void append(double left, double right, long now) {
        if (rate <= 0) return;
        if (skip > 0) { skip--; return; }
        int i = reverse[filled];
        real[i] = left * window[filled];
        imag[i] = right * window[filled];
        if (++filled != SIZE) return;
        filled = 0;
        // Only an active meter requests FFT windows. Catch short attacks between
        // display frames, without overlapping transforms or queuing audio work.
        skip = Math.max(0, rate / 30 - SIZE);
        for (int span = 2; span <= SIZE; span *= 2) {
            int half = span / 2, stride = SIZE / span;
            for (int start = 0; start < SIZE; start += span) {
                for (int n = 0; n < half; n++) {
                    int a = start + n, b = a + half, phase = n * stride;
                    double re = cos[phase] * real[b] - sin[phase] * imag[b];
                    double im = sin[phase] * real[b] + cos[phase] * imag[b];
                    real[b] = real[a] - re; imag[b] = imag[a] - im;
                    real[a] += re; imag[a] += im;
                }
            }
        }
        java.util.Arrays.fill(power, 0);
        for (int k = 1; k < band.length; k++) {
            int mirror = SIZE - k;
            power[band[k]] += real[k] * real[k] + imag[k] * imag[k]
                    + real[mirror] * real[mirror] + imag[mirror] * imag[mirror];
        }
        long packed = 0;
        for (int b = 0; b < BANDS; b++) {
            // One byte per band encodes -60..0 dBFS, averaged across channels.
            double db = 10 * Math.log10(power[b] / (0.75 * SIZE * SIZE));
            int value = (int)Math.round(255 * Math.max(0, Math.min(1, (db + 60) / 60)));
            packed |= (long)value << (b * 8);
        }
        bands = packed;
        sampledAt = now;
    }

    int[] snapshot(long now) {
        long at = sampledAt;
        if (at == 0 || now - at >= 1_000_000_000L) return null;
        long packed = bands;
        int[] result = new int[BANDS];
        for (int b = 0; b < BANDS; b++) result[b] = (int)(packed >>> (b * 8)) & 255;
        return result;
    }
}
