#include "../../../ios/App/App/DNLevelReading.h"
#include "../../../ios/App/App/DNPlaybackSpectrum.h"
#include <assert.h>
#include <string.h>
int main(void) {
    const float interleaved[] = {0.5f, -0.25f, -0.5f, 0.25f};
    float copy[4];
    memcpy(copy, interleaved, sizeof(copy));
    DNLevelReading both = {0}, planar = {0};
    DNReadLevels(&both, copy, 0, 2, 2);
    assert(memcmp(copy, interleaved, sizeof(copy)) == 0);
    assert(DNPackedLevels(&both) == 0x80004000);
    const float left[] = {0.5f, -0.5f}, right[] = {-0.25f, 0.25f};
    DNReadLevels(&planar, left, 0, 1, 2);
    assert(DNPackedLevels(&planar) == 0x80008000);
    DNReadLevels(&planar, right, 1, 1, 2);
    assert(DNPackedLevels(&planar) == DNPackedLevels(&both));
    DNLevelReading zero = {0};
    const float invalid[] = {NAN, INFINITY};
    DNReadLevels(&zero, invalid, 0, 1, 2);
    assert(DNPackedLevels(&zero) == 0);
    DNSpectrum spectrum;
    DNPrepareSpectrum(&spectrum, 48000);
    uint64_t packed = 0;
    for (unsigned i = 0; i < DNSpectrumSize; ++i) {
        float value = sin(2 * acos(-1) * 1500 * i / 48000);
        assert(DNAppendSpectrum(&spectrum, value, -value, &packed) == (i + 1 == DNSpectrumSize));
    }
    for (unsigned b = 0; b < DNSpectrumBands; ++b) {
        double actual = (packed >> (8 * b)) & 255;
        assert(fabs(actual - (b == 4 ? 242 : 0)) <= 1);
    }
    DNPrepareSpectrum(&spectrum, 96000);
    for (unsigned i = 0; i < DNSpectrumSize; ++i)
        DNAppendSpectrum(&spectrum, 0, sin(2 * acos(-1) * 6000 * i / 96000), &packed);
    assert(fabs((double)((packed >> 48) & 255) - 229) <= 1);
    return 0;
}
