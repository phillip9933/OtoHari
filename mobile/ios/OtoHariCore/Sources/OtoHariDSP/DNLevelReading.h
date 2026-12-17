#ifndef DN_LEVEL_READING_H
#define DN_LEVEL_READING_H
#include <math.h>
#include <stdint.h>
#include <stddef.h>

// Accept planar and interleaved decoded PCM without modifying the source buffer.
typedef struct { double power[2]; size_t count[2]; } DNLevelReading;
static inline void DNReadLevels(DNLevelReading *reading, const float *samples,
                                unsigned firstChannel, unsigned channels, size_t frames) {
    for (unsigned c = 0; c < channels && firstChannel + c < 2; ++c) {
        unsigned channel = firstChannel + c;
        for (size_t i = 0; i < frames; ++i) {
            float value = samples[i * channels + c];
            if (isfinite(value)) reading->power[channel] += (double)value * value;
        }
        reading->count[channel] += frames;
    }
}
static inline uint32_t DNPackedLevels(const DNLevelReading *reading) {
    uint32_t levels[2] = {0, 0};
    for (unsigned ch = 0; ch < 2; ++ch) {
        if (reading->count[ch]) levels[ch] = (uint32_t)lround(fmin(1, sqrt(reading->power[ch] / reading->count[ch])) * 65535);
    }
    return (levels[0] << 16) | (reading->count[1] ? levels[1] : levels[0]);
}
#endif
