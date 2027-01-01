#if canImport(AVFoundation)
import AVFoundation
#endif
import OtoHariCore

public struct StreamInfo: Equatable {
    public let source: String
    let decoder: DecoderFormat?
    public let delivery: StreamDelivery?
    public var format: String { decoder?.text ?? "" }
    public var fidelity: SignalFidelity { decoder?.fidelity ?? .unknown }
    public var local: Bool { source == "Playback cache" || source == "Automatic download" || source == "Manual download" }
    public var converted: Bool { source == "Converted stream" || delivery?.response == StreamDelivery.Response.converted.rawValue }
    public var original: Bool { source == "Original stream" }

    // Check the playing copy rather than applying a library file's rate to
    // a conversion or reporting an unsupported filter as active.
    static func signalSettings(_ configured: SoundSettings, decoder: DecoderFormat?) -> SoundSettings {
        var result = configured
        let rate = decoder?.rate ?? 0
        let channels = decoder?.channels ?? 0
        // DNPrepareBands skips individual zero-gain and out-of-band graphic filters.
        // Parametric filters are accepted or bypassed together.
        result.enabled = configured.enabled && channels > 0 &&
            zip(SoundSettings.bandFrequencies, configured.levels).contains { hz, gain in
                gain != 0 && 2 * hz < rate
            }
        if let profile = configured.parametric,
           !(1...8).contains(channels) || profile.plan(sampleRate: rate, enabled: true).bypass != nil {
            result.parametric = nil
        }
        return result
    }

    struct DecoderFormat: Equatable {
        let text: String
        let fidelity: SignalFidelity
        let rate: Int
        let channels: Int

        init(_ codec: String, rate: Int, channels: Int, depth: Int, kbps: Int) {
            self.rate = rate
            self.channels = channels
            text = audioDescription(codec, rate: rate, channels: channels, depth: depth, kbps: kbps)
            fidelity = SignalFidelity(codec, rate: rate, depth: depth)
        }
    }

    #if canImport(AVFoundation)
    @MainActor static func format(_ item: AVPlayerItem) -> DecoderFormat? {
        guard let track = item.tracks.first(where: { $0.isEnabled && $0.assetTrack?.mediaType == .audio })?.assetTrack,
              let raw = track.formatDescriptions.first,
              CFGetTypeID(raw as CFTypeRef) == CMFormatDescriptionGetTypeID() else { return nil }
        let desc = raw as! CMAudioFormatDescription
        guard let audio = CMAudioFormatDescriptionGetStreamBasicDescription(desc)?.pointee else { return nil }
        let codec: String
        switch audio.mFormatID {
        case kAudioFormatLinearPCM: codec = "PCM"
        case kAudioFormatFLAC: codec = "FLAC"
        case kAudioFormatAppleLossless: codec = "ALAC"
        case kAudioFormatMPEGLayer3: codec = "MP3"
        case kAudioFormatOpus: codec = "Opus"
        case kAudioFormatMPEG4AAC, kAudioFormatMPEG4AAC_HE, kAudioFormatMPEG4AAC_HE_V2: codec = "AAC"
        default:
            let id = audio.mFormatID.bigEndian
            guard let name = withUnsafeBytes(of: id, { String(bytes: $0, encoding: .ascii) })?.trimmingCharacters(in: .whitespacesAndNewlines),
                  !name.isEmpty else { return nil }
            codec = name
        }
        let depth: UInt32
        switch audio.mFormatID {
        case kAudioFormatAppleLossless:
            switch audio.mFormatFlags {
            case kAppleLosslessFormatFlag_16BitSourceData: depth = 16
            case kAppleLosslessFormatFlag_20BitSourceData: depth = 20
            case kAppleLosslessFormatFlag_24BitSourceData: depth = 24
            case kAppleLosslessFormatFlag_32BitSourceData: depth = 32
            default: depth = audio.mBitsPerChannel
            }
        case kAudioFormatLinearPCM, kAudioFormatFLAC: depth = audio.mBitsPerChannel
        default: depth = 0
        }
        let rate = (1...1_000_000).contains(audio.mSampleRate) ? Int(audio.mSampleRate.rounded()) : 0
        let bitrate = track.estimatedDataRate
        let kbps = (1...100_000_000).contains(bitrate) ? Int((bitrate / 1000).rounded()) : 0
        return DecoderFormat(codec, rate: rate, channels: Int(audio.mChannelsPerFrame), depth: Int(depth), kbps: kbps)
    }
    #endif
}
