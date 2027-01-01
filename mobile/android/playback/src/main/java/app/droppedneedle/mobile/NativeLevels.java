package app.droppedneedle.mobile;

import androidx.media3.exoplayer.audio.AudioSink;

/** Keep decoded samples on the renderer thread. Only bounded readings cross to the UI. */
@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
public final class NativeLevels {
    private final DecodedLevelMeter meter = new DecodedLevelMeter();

    public AudioSink observe(AudioSink sink) { return meter.observe(sink); }

    // A passive meter can be on screen alongside an FFT visualizer. Unlike
    // switching the visualizer mode, sampling must leave its FFT lease alone.
    public double[] stereo() {
        long pair = meter.read(System.nanoTime());
        return pair == -1 ? null : new double[]{DecodedLevelMeter.left(pair), DecodedLevelMeter.right(pair)};
    }

    public double[] read(boolean spectrum) {
        long now = System.nanoTime();
        long pair = meter.read(now);
        int[] bands = meter.spectrum(spectrum, now);
        if (pair == -1) return null;
        if (!spectrum) return new double[]{DecodedLevelMeter.left(pair), DecodedLevelMeter.right(pair)};
        if (bands == null) return null;
        double[] result = new double[bands.length];
        for (int i = 0; i < bands.length; ++i) result[i] = bands[i] / 255.0;
        return result;
    }

    public void stop() { meter.stop(); }
}
