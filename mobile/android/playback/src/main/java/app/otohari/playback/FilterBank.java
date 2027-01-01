package app.otohari.playback;

import app.otohari.core.SoundSettings;
import app.otohari.core.ParametricEQ;

/** Render-thread only. Same octave filters as DNFilterBank on Apple. */
final class FilterBank {

    private static final class Band {
        double b0, b1, b2, a2;
        final double[] z1, z2;

        Band(int count) {
            z1 = new double[count];
            z2 = new double[count];
        }

        double sample(int channel, double value) {
            double out = b0 * value + z1[channel];
            z1[channel] = b1 * (value - out) + z2[channel];
            z2[channel] = b2 * value - a2 * out;
            if (Double.isFinite(out) && Double.isFinite(z1[channel]) && Double.isFinite(z2[channel])) return out;
            z1[channel] = z2[channel] = 0;
            return 0;
        }
    }

    private final Band[] bands = new Band[10];
    private FilterSettings previous;
    private int channels, rate, channel, count, remaining;
    private double gain, step;
    private ParametricEQ.Processor peaks, fading;
    private double trim = 1, priorTrim = 1;
    private int ramp, duration;

    void reset() { previous = null; }

    boolean prepare(FilterSettings value, int sampleRate, int channelCount) {
        if (previous != value || channels != channelCount || rate != sampleRate) {
            boolean reset = previous == null || previous.occurrence != value.occurrence
                    || channels != channelCount || rate != sampleRate;
            channels = channelCount;
            rate = sampleRate;
            if (reset) {
                gain = value.scale;
                remaining = channel = 0;
            } else if (previous.scale != value.scale) {
                // Ramp an explicit change of ReplayGain mode without a click.
                remaining = Math.max(1, rate / 10);
                step = (value.scale - gain) / remaining;
            }
            if (reset || !previous.levels.equals(value.levels)) {
                count = 0;
                for (int i = 0; i < value.levels.size(); i++) {
                    int hz = SoundSettings.Companion.getBands().get(i);
                    int db = value.levels.get(i);
                    if (db == 0 || 2 * hz >= rate) continue;
                    Band b = bands[count];
                    if (b == null || b.z1.length != channels) {
                        b = new Band(channels);
                        bands[count] = b;
                    } else {
                        java.util.Arrays.fill(b.z1, 0);
                        java.util.Arrays.fill(b.z2, 0);
                    }
                    double omega = 2 * Math.PI * hz / rate;
                    double a = Math.pow(10, db / 40.0), alpha = Math.sin(omega) / (2 * Math.sqrt(2));
                    double a0 = 1 + alpha / a;
                    b.b0 = (1 + alpha * a) / a0;
                    b.b1 = -2 * Math.cos(omega) / a0;
                    b.b2 = (1 - alpha * a) / a0;
                    b.a2 = (1 - alpha / a) / a0;
                    count++;
                }
            }
            if (reset || !java.util.Objects.equals(previous.parametric, value.parametric)) {
                fading = reset ? null : peaks;
                priorTrim = trim;
                ParametricEQ.Plan plan = value.parametric == null || channels > 8 || channels < 1
                        ? null : value.parametric.plan(rate, true);
                peaks = plan == null || plan.getBypass() != null ? null : new ParametricEQ.Processor(plan, channels);
                trim = peaks == null ? 1 : Math.pow(10, -plan.getPossibleBoostDB() / 20.0);
                duration = Math.max(1, rate / 50);
                ramp = !reset && (peaks != null || fading != null) ? duration : 0;
            }
            previous = value;
        }
        return count != 0 || gain != 1 || remaining > 0 || peaks != null || ramp > 0;
    }

    float sample(double value) {
        if (!Double.isFinite(value)) value = 0;
        for (int i = 0; i < count; i++) value = bands[i].sample(channel, value);
        double input = value;
        if (peaks != null) value = peaks.sample(channel, input) * trim;
        if (ramp > 0) {
            double prior = fading == null ? input : fading.sample(channel, input) * priorTrim;
            value += (prior - value) * ((double)ramp / duration);
            if (channel == channels - 1 && --ramp == 0) fading = null;
        }
        value *= gain;
        if (++channel == channels) {
            channel = 0;
            if (remaining > 0) gain = --remaining == 0 ? previous.scale : gain + step;
        }
        return (float) Math.max(-1, Math.min(1, value));
    }
}
