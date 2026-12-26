#ifndef DN_PLAYBACK_SPECTRUM_H
#define DN_PLAYBACK_SPECTRUM_H
#include <math.h>
#include <stdint.h>
#include <stdbool.h>
#include <string.h>
enum { DNSpectrumSize = 1024, DNSpectrumBands = 8 };
typedef struct {
    double re[DNSpectrumSize], im[DNSpectrumSize], window[DNSpectrumSize];
    double cosTable[DNSpectrumSize / 2], sinTable[DNSpectrumSize / 2];
    unsigned reverse[DNSpectrumSize], band[DNSpectrumSize / 2], filled, skip, rate;
} DNSpectrum;

static inline void DNPrepareSpectrum(DNSpectrum *s, unsigned rate) {
    s->filled = s->skip = 0;
    s->rate = rate;
    for (unsigned i = 0; i < DNSpectrumSize; ++i) {
        unsigned reverse = 0;
        for (unsigned bits = 0; bits < 10; ++bits) reverse = (reverse << 1) | ((i >> bits) & 1);
        s->reverse[i] = reverse;
        double angle = 2 * acos(-1) * i / DNSpectrumSize;
        s->window[i] = 0.5 - 0.5 * cos(angle);
        if (i < DNSpectrumSize / 2) { s->cosTable[i] = cos(angle); s->sinTable[i] = -sin(angle); }
    }
    for (unsigned k = 1, b = 0; k < DNSpectrumSize / 2; ++k) {
        while (b < DNSpectrumBands - 1 && (double)k * rate / DNSpectrumSize >= (125u << b)) b++;
        s->band[k] = b;
    }
}

// A stereo complex FFT preserves energy in both channels, including opposite-phase stereo.
static inline bool DNAppendSpectrum(DNSpectrum *s, float left, float right, uint64_t *packed) {
    if (s->skip) { s->skip--; return false; }
    unsigned i = s->reverse[s->filled];
    s->re[i] = isfinite(left) ? left * s->window[s->filled] : 0;
    s->im[i] = isfinite(right) ? right * s->window[s->filled] : 0;
    if (++s->filled != DNSpectrumSize) return false;
    s->filled = 0;
    // Only called while a visible visualizer requests spectrum data. At up
    // to 30 updates/second short attacks are not lost in 100 ms gaps.
    unsigned period = (s->rate + 29u) / 30u;
    s->skip = period > DNSpectrumSize ? period - DNSpectrumSize : 0;
    for (unsigned span = 2; span <= DNSpectrumSize; span *= 2) {
        unsigned half = span / 2, stride = DNSpectrumSize / span;
        for (unsigned start = 0; start < DNSpectrumSize; start += span) {
            for (unsigned n = 0; n < half; ++n) {
                unsigned a = start + n, b = a + half, phase = n * stride;
                double re = s->cosTable[phase] * s->re[b] - s->sinTable[phase] * s->im[b];
                double im = s->sinTable[phase] * s->re[b] + s->cosTable[phase] * s->im[b];
                s->re[b] = s->re[a] - re; s->im[b] = s->im[a] - im;
                s->re[a] += re; s->im[a] += im;
            }
        }
    }
    double power[DNSpectrumBands] = {0};
    for (unsigned k = 1; k < DNSpectrumSize / 2; ++k) {
        unsigned mirror = DNSpectrumSize - k;
        power[s->band[k]] += s->re[k] * s->re[k] + s->im[k] * s->im[k]
                            + s->re[mirror] * s->re[mirror] + s->im[mirror] * s->im[mirror];
    }
    *packed = 0;
    for (unsigned b = 0; b < DNSpectrumBands; ++b) {
        double db = 10 * log10(power[b] / (0.75 * DNSpectrumSize * DNSpectrumSize));
        uint64_t value = (uint64_t)lround(255 * fmax(0, fmin(1, (db + 60) / 60)));
        *packed |= value << (8 * b);
    }
    return true;
}
#endif
