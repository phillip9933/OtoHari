#if defined(__APPLE__)
#import "OtoHariDSP.h"
#import "DNFilterBank.h"
#include <limits.h>
#import "DNLevelReading.h"
#import "DNPlaybackSpectrum.h"
#import <stdatomic.h>
#import <time.h>
#import <MediaToolbox/MediaToolbox.h>

typedef struct { _Atomic(uint32_t) levels; _Atomic(uint64_t) sampledAt, spectrumAt, bands; atomic_bool enabled, spectrum; } DNLevelState;
@implementation DNLevelMeter {
    @public DNLevelState state;
}
- (BOOL)meteringEnabled { return atomic_load(&state.enabled); }
- (void)setMeteringEnabled:(BOOL)value {
    atomic_store(&state.enabled, value);
    if (!value) {
        self.spectrumEnabled = NO;
        atomic_store(&state.sampledAt, 0);
    }
}
- (BOOL)spectrumEnabled { return atomic_load(&state.spectrum); }
- (void)setSpectrumEnabled:(BOOL)value {
    if (!value) atomic_store(&state.spectrumAt, 0);
    atomic_store(&state.spectrum, value);
}
- (NSDictionary<NSString *, id> *)snapshot {
    uint64_t at = atomic_load(&state.sampledAt);
    if (!at || clock_gettime_nsec_np(CLOCK_UPTIME_RAW) - at > NSEC_PER_SEC) return @{};
    uint32_t value = atomic_load(&state.levels);
    NSMutableDictionary *result = [@{@"left": @((value >> 16) / 65535.0), @"right": @((value & 65535) / 65535.0)} mutableCopy];
    uint64_t spectrumAt = atomic_load(&state.spectrumAt);
    if (self.spectrumEnabled && spectrumAt && clock_gettime_nsec_np(CLOCK_UPTIME_RAW) - spectrumAt < NSEC_PER_SEC) {
        uint64_t packed = atomic_load(&state.bands);
        NSMutableArray *bands = [NSMutableArray arrayWithCapacity:DNSpectrumBands];
        for (unsigned b = 0; b < DNSpectrumBands; ++b) [bands addObject:@((packed >> (8 * b)) & 255)];
        result[@"bands"] = bands;
    }
    return result;
}
@end

// The tap owns immutable settings and one set of filter delays per channel.
// The render callback does not allocate or call into Foundation.
typedef struct {
    double levels[DNBandCount], gain;
    DNBand bands[DNBandCount];
    bool usable, filter;
    CFTypeRef meterOwner;
    DNLevelState *meter;
    DNSpectrum *analyzer;
} DNProcessor;

static void tapInit(MTAudioProcessingTapRef tap, void *clientInfo, void **storageOut) {
    *storageOut = clientInfo;
}
static void tapFinalize(MTAudioProcessingTapRef tap) {
    DNProcessor *state = MTAudioProcessingTapGetStorage(tap);
    if (state->meterOwner) CFRelease(state->meterOwner);
    free(state->analyzer);
    free(state);
}
static void tapPrepare(MTAudioProcessingTapRef tap, CMItemCount frames, const AudioStreamBasicDescription *desc) {
    DNProcessor *state = MTAudioProcessingTapGetStorage(tap);
    state->usable = desc->mFormatID == kAudioFormatLinearPCM && (desc->mFormatFlags & kAudioFormatFlagIsFloat)
        && !(desc->mFormatFlags & kAudioFormatFlagIsBigEndian) && desc->mBitsPerChannel == 32
        && desc->mChannelsPerFrame > 0 && desc->mChannelsPerFrame <= DNMaxChannels
        && isfinite(desc->mSampleRate) && desc->mSampleRate >= 1 && desc->mSampleRate <= UINT_MAX;
    if (state->usable && state->analyzer) DNPrepareSpectrum(state->analyzer, (unsigned)desc->mSampleRate);
    if (state->usable) DNPrepareBands(state->bands, state->levels, desc->mSampleRate);
}
static void tapUnprepare(MTAudioProcessingTapRef tap) {}
static void measureSpectrum(DNProcessor *state, AudioBufferList *buffers, size_t frames) {
    DNSpectrum *s = state->analyzer;
    if (!s) return;
    if (!atomic_load(&state->meter->spectrum)) { s->filled = s->skip = 0; return; }
    const float *samples[2];
    unsigned stride[2], n = 0;
    for (unsigned i = 0; i < buffers->mNumberBuffers && n < 2; ++i) {
        AudioBuffer *buffer = &buffers->mBuffers[i];
        unsigned channels = buffer->mNumberChannels;
        if (!channels || channels > DNMaxChannels || !buffer->mData) return;
        frames = MIN(frames, buffer->mDataByteSize / sizeof(float) / channels);
        for (unsigned ch = 0; ch < channels && n < 2; ++ch, ++n) {
            samples[n] = (const float *)buffer->mData + ch;
            stride[n] = channels;
        }
    }
    if (!n) return;
    if (n == 1) { samples[1] = samples[0]; stride[1] = stride[0]; }
    for (size_t f = 0; f < frames; ++f) {
        uint64_t packed;
        if (DNAppendSpectrum(s, samples[0][f * stride[0]], samples[1][f * stride[1]], &packed)) {
            atomic_store(&state->meter->bands, packed);
            atomic_store(&state->meter->spectrumAt, clock_gettime_nsec_np(CLOCK_UPTIME_RAW));
        }
    }
}

static void tapProcess(MTAudioProcessingTapRef tap, CMItemCount requested, MTAudioProcessingTapFlags flags,
                       AudioBufferList *buffers, CMItemCount *frames, MTAudioProcessingTapFlags *flagsOut) {
    if (MTAudioProcessingTapGetSourceAudio(tap, requested, buffers, flagsOut, NULL, frames) != noErr) {
        *frames = 0;
        return;
    }
    DNProcessor *state = MTAudioProcessingTapGetStorage(tap);
    if (!state->usable) return;
    if (*flagsOut & kMTAudioProcessingTapFlag_StartOfStream) {
        if (state->analyzer) state->analyzer->filled = state->analyzer->skip = 0;
        for (int i = 0; i < DNBandCount; ++i) {
            memset(state->bands[i].z1, 0, sizeof(state->bands[i].z1));
            memset(state->bands[i].z2, 0, sizeof(state->bands[i].z2));
        }
    }
    if (*frames <= 0) return;
    const bool measure = state->meter && atomic_load(&state->meter->enabled);
    if (measure) measureSpectrum(state, buffers, (size_t)*frames);
    else if (state->analyzer) state->analyzer->filled = state->analyzer->skip = 0;
    if (!measure && !state->filter) return;
    DNLevelReading reading = {0};
    UInt32 first = 0;
    for (UInt32 i = 0; i < buffers->mNumberBuffers; ++i) {
        AudioBuffer *buffer = &buffers->mBuffers[i];
        UInt32 channels = buffer->mNumberChannels;
        if (!channels || channels > DNMaxChannels - first || !buffer->mData) return;
        float *samples = buffer->mData;
        size_t available = buffer->mDataByteSize / sizeof(float) / channels;
        size_t length = MIN(available, (size_t)*frames);
        if (measure) DNReadLevels(&reading, samples, first, channels, length);
        if (state->filter) {
            for (size_t f = 0; f < length; ++f)
                for (UInt32 ch = 0; ch < channels; ++ch) {
                    size_t at = f * channels + ch;
                    samples[at] = DNFilterSample(state->bands, first + ch, samples[at], state->gain);
                }
        }
        first += channels;
    }
    if (measure && reading.count[0]) {
        atomic_store(&state->meter->levels, DNPackedLevels(&reading));
        atomic_store(&state->meter->sampledAt, clock_gettime_nsec_np(CLOCK_UPTIME_RAW));
    }
}
AVAudioMix *DNProcessingMix(AVAssetTrack *track, NSArray<NSNumber *> *levels, double gain, DNLevelMeter *meter) {
    if (levels.count != DNBandCount || !isfinite(gain) || gain < 0) return nil;
    DNProcessor *state = calloc(1, sizeof(DNProcessor));
    if (!state) return nil;
    state->gain = gain;
    state->filter = gain != 1;
    for (int i = 0; i < DNBandCount; ++i) {
        state->levels[i] = levels[i].doubleValue;
        if (!isfinite(state->levels[i])) { free(state); return nil; }
        state->filter |= state->levels[i] != 0;
    }
    if (meter) {
        state->meterOwner = CFBridgingRetain(meter);
        state->meter = &meter->state;
        state->analyzer = calloc(1, sizeof(DNSpectrum));
    }
    MTAudioProcessingTapCallbacks callbacks = {
        kMTAudioProcessingTapCallbacksVersion_0, state, tapInit, tapFinalize, tapPrepare, tapUnprepare, tapProcess
    };
    MTAudioProcessingTapRef tap = NULL;
    if (MTAudioProcessingTapCreate(kCFAllocatorDefault, &callbacks, kMTAudioProcessingTapCreationFlag_PreEffects, &tap) != noErr) {
        if (state->meterOwner) CFRelease(state->meterOwner);
        free(state->analyzer);
        free(state);
        return nil;
    }
    AVMutableAudioMixInputParameters *parameters = [AVMutableAudioMixInputParameters audioMixInputParametersWithTrack:track];
    parameters.audioTapProcessor = tap;
    CFRelease(tap);
    AVMutableAudioMix *mix = [AVMutableAudioMix audioMix];
    mix.inputParameters = @[parameters];
    return mix;
}

#endif
