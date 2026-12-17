#if canImport(AVFoundation)
import AVFoundation
import OtoHariCore

public struct StreamInfo: Equatable {
    public let source, format: String
    public let delivery: StreamDelivery?

    @MainActor static func format(_ item: AVPlayerItem) -> String {
        guard let track = item.tracks.first(where: { $0.isEnabled && $0.assetTrack?.mediaType == .audio })?.assetTrack,
              let raw = track.formatDescriptions.first,
              CFGetTypeID(raw as CFTypeRef) == CMFormatDescriptionGetTypeID() else { return "" }
        let desc = raw as! CMAudioFormatDescription
        guard let audio = CMAudioFormatDescriptionGetStreamBasicDescription(desc)?.pointee else { return "" }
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
                  !name.isEmpty else { return "" }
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
        return audioDescription(codec, rate: rate, channels: Int(audio.mChannelsPerFrame), depth: Int(depth), kbps: kbps)
    }
}
#endif
