#if defined(__APPLE__)
#import <AVFoundation/AVFoundation.h>

NS_ASSUME_NONNULL_BEGIN
@interface DNLevelMeter : NSObject
@property(nonatomic) BOOL meteringEnabled;
@property(nonatomic) BOOL spectrumEnabled;
- (NSDictionary<NSString *, id> *)snapshot;
@end

/// Millibels in the DN equalizer's ten increasing frequency bands.
AVAudioMix * _Nullable DNProcessingMix(AVAssetTrack *track, NSArray<NSNumber *> *levels, double gain, DNLevelMeter * _Nullable meter);

/// Full real-time DSP mix supporting crossfeed, mono downmix, L/R balance, EQ, ReplayGain preamp, and soft-knee limiting.
AVAudioMix * _Nullable DNProcessingMixDSP(
    AVAssetTrack *track,
    NSArray<NSNumber *> *levels,
    double gain,
    double crossfeedCutoffHz,
    double crossfeedDirect,
    double crossfeedFeed,
    BOOL monoDownmix,
    double balance,
    BOOL preventClipping,
    NSArray<NSNumber *> *peaks,
    double peakPreamp,
    DNLevelMeter * _Nullable meter
);
NS_ASSUME_NONNULL_END

#endif
