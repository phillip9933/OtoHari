#ifndef DN_FILTER_BANK_H
#define DN_FILTER_BANK_H
#include <math.h>
#include <stdbool.h>
#include <string.h>

enum { DNBandCount = 10, DNMaxChannels = 8 };
typedef struct {
    double b0, b1, b2, a1, a2;
    double z1[DNMaxChannels], z2[DNMaxChannels];
    int active;
} DNBand;

typedef struct {
    double b0, a1;
    double zL, zR;
    double direct, feed;
    int active;
} DNCrossfeed;

typedef struct {
    double hz[DNBandCount], db[DNBandCount], q[DNBandCount], preamp;
    unsigned count;
} DNPeaks;

static inline double DNPreparePeaks(DNBand *bands, const DNPeaks *profile, double rate) {
    memset(bands, 0, sizeof(DNBand) * DNBandCount);
    if (!isfinite(rate) || rate < 8000 || rate > 384000 || profile->count > DNBandCount ||
        !isfinite(profile->preamp) || fabs(profile->preamp) > 12) return 1;
    double boost = profile->preamp;
    for (unsigned i = 0; i < profile->count; i++) {
        double hz = profile->hz[i], db = profile->db[i], q = profile->q[i];
        if (!isfinite(hz) || !isfinite(db) || !isfinite(q) || hz < 20 || hz > 20000 ||
            hz * 2 >= rate || fabs(db) > 12 || q < .1 || q > 20) {
            memset(bands, 0, sizeof(DNBand) * DNBandCount);
            return 1;
        }
        double omega = 2 * acos(-1) * hz / rate;
        double A = pow(10, db / 40), alpha = sin(omega) / (2 * q), a0 = 1 + alpha / A;
        DNBand *b = &bands[i];
        b->b0 = (1 + alpha * A) / a0;
        b->b1 = b->a1 = -2 * cos(omega) / a0;
        b->b2 = (1 - alpha * A) / a0;
        b->a2 = (1 - alpha / A) / a0;
        if (!(fabs(b->a2) < 1 && fabs(b->a1) < 1 + b->a2)) {
            memset(bands, 0, sizeof(DNBand) * DNBandCount);
            return 1;
        }
        b->active = 1;
        boost += fmax(0, db);
    }
    return pow(10, (profile->preamp - fmax(0, boost)) / 20);
}

static inline void DNPrepareBands(DNBand *bands, const double *levels, double rate) {
    static const double frequencies[DNBandCount] = {31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000};
    memset(bands, 0, sizeof(DNBand) * DNBandCount);
    if (!isfinite(rate) || rate <= 0) return;
    for (int i = 0; i < DNBandCount; ++i) {
        if (!isfinite(levels[i]) || levels[i] == 0 || frequencies[i] >= rate / 2) continue;
        const double omega = 2 * acos(-1) * frequencies[i] / rate;
        // Peaking EQ for logarithmically spaced, one-octave bands.
        const double A = pow(10, levels[i] / 4000), alpha = sin(omega) / (2 * sqrt(2.0));
        const double a0 = 1 + alpha / A;
        DNBand *b = &bands[i];
        b->b0 = (1 + alpha * A) / a0;
        b->b1 = b->a1 = -2 * cos(omega) / a0;
        b->b2 = (1 - alpha * A) / a0;
        b->a2 = (1 - alpha / A) / a0;
        b->active = 1;
    }
}

static inline void DNPrepareCrossfeed(DNCrossfeed *cf, double cutoffHz, double directLevel, double feedLevel, double rate) {
    memset(cf, 0, sizeof(DNCrossfeed));
    cf->direct = 1.0;
    if (!isfinite(cutoffHz) || cutoffHz <= 0 || !isfinite(feedLevel) || feedLevel <= 0 ||
        !isfinite(rate) || rate <= 0 || cutoffHz >= rate * 0.45) {
        return;
    }
    const double x = exp(-2.0 * acos(-1.0) * cutoffHz / rate);
    cf->b0 = 1.0 - x;
    cf->a1 = x;
    cf->direct = isfinite(directLevel) ? fmax(0.0, fmin(1.0, directLevel)) : 1.0;
    cf->feed = fmax(0.0, fmin(1.0, feedLevel));
    cf->active = 1;
}

static inline void DNProcessStereoSamples(DNCrossfeed *cf, bool monoDownmix, double leftGain, double rightGain,
                                          double *left, double *right) {
    double l = isfinite(*left) ? *left : 0.0;
    double r = isfinite(*right) ? *right : 0.0;
    if (monoDownmix) {
        const double m = 0.5 * (l + r);
        l = m;
        r = m;
    } else if (cf && cf->active) {
        double lpL = cf->b0 * l + cf->a1 * cf->zL;
        double lpR = cf->b0 * r + cf->a1 * cf->zR;
        if (!isfinite(lpL)) lpL = 0.0;
        if (!isfinite(lpR)) lpR = 0.0;
        cf->zL = lpL;
        cf->zR = lpR;
        const double outL = cf->direct * l + cf->feed * lpR;
        const double outR = cf->direct * r + cf->feed * lpL;
        l = outL;
        r = outR;
    }
    *left = l * leftGain;
    *right = r * rightGain;
}

static inline float DNLimitSample(double scaled, bool softLimit) {
    if (!isfinite(scaled)) return 0.0f;
    if (!softLimit) return (float)fmax(-1.0, fmin(1.0, scaled));
    // Soft-knee limiter above -1.0 dBFS keeps normal signals bit-transparent
    // and smoothly compresses positive preamp / EQ peaks without hard clipping.
    const double threshold = 0.8912509381337456;
    const double mag = fabs(scaled);
    if (mag <= threshold) return (float)scaled;
    const double headroom = 1.0 - threshold;
    const double limited = threshold + headroom * tanh((mag - threshold) / headroom);
    return (float)copysign(fmin(1.0, limited), scaled);
}

static inline double DNCascade(DNBand *bands, int channel, double value) {
    if (!isfinite(value)) value = 0;
    for (int i = 0; i < DNBandCount; ++i) {
        DNBand *b = &bands[i];
        if (!b->active) continue;
        double out = b->b0 * value + b->z1[channel];
        b->z1[channel] = b->b1 * value - b->a1 * out + b->z2[channel];
        b->z2[channel] = b->b2 * value - b->a2 * out;
        if (!isfinite(out) || !isfinite(b->z1[channel]) || !isfinite(b->z2[channel])) {
            b->z1[channel] = b->z2[channel] = 0;
            out = 0;
        }
        value = out;
    }
    return value;
}

static inline float DNFilterSampleLimited(DNBand *bands, int channel, double value, double gain, bool softLimit) {
    return DNLimitSample(DNCascade(bands, channel, value) * gain, softLimit);
}

static inline float DNFilterSample(DNBand *bands, int channel, double value, double gain) {
    return DNFilterSampleLimited(bands, channel, value, gain, false);
}
#endif
