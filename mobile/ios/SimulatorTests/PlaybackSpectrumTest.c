// Portable check: cc -std=c11 -O2 PlaybackSpectrumTest.c -lm -o /tmp/oh-spectrum && /tmp/oh-spectrum
#include <assert.h>
#include "../OtoHariCore/Sources/OtoHariDSP/DNPlaybackSpectrum.h"

static void testCadence(unsigned rate) {
    DNSpectrum s;
    DNPrepareSpectrum(&s, rate);
    unsigned count = 0;
    unsigned period = (rate + 29) / 30;
    if (period < DNSpectrumSize) period = DNSpectrumSize;
    // Opposite polarity must not cancel the two channels. A 1.5 kHz tone
    // lies in band 4 at every sample rate in this test.
    for (unsigned i = 0; i < rate; ++i) {
        float tone = (float)sin((2 * acos(-1) * 1500 * i) / rate);
        uint64_t spectrum;
        if (DNAppendSpectrum(&s, tone, -tone, &spectrum)) {
            assert(i + 1 == DNSpectrumSize + count * period);
            assert(((spectrum >> 32) & 255) > 210);
            ++count;
        }
    }
    assert(count == 1 + (rate - DNSpectrumSize) / period);
    if (rate >= 44100) assert(count == 30);
}

int main(void) {
    testCadence(22050);
    testCadence(44100);
    testCadence(48000);
    testCadence(96000);
    testCadence(192000);
    return 0;
}
