#if canImport(AVFoundation)
import AVFoundation
import OtoHariCore
#if canImport(OtoHariDSP)
import OtoHariDSP
#endif

@MainActor
final class ItemSound {
    private struct Request: Equatable {
        let options: SoundSettings
        let tags: Loudness
        let fades: FadeWindow
        let external: Bool
    }

    private var requested: Request?
    private var task: Task<Void, Never>?
    private var applied: (levels: [Int], gain: Double, fades: FadeWindow)?
    private var pendingStart: (@MainActor () -> Void)?
    #if canImport(OtoHariDSP)
    private var meter: DNLevelMeter?
    private var needsMeter = false
    private var processor: AVAudioMix?
    #endif

    func sample(bands: Bool) -> [Double]? {
        #if canImport(OtoHariDSP)
        guard let meter, needsMeter else { return nil }
        meter.spectrumEnabled = bands
        let frame = meter.snapshot()
        if bands {
            guard let bytes = frame["bands"] as? [NSNumber], bytes.count == 8 else { return nil }
            return bytes.map { $0.doubleValue / 255 }
        }
        guard let left = frame["left"] as? NSNumber, let right = frame["right"] as? NSNumber else { return nil }
        return [left.doubleValue, right.doubleValue]
        #else
        return nil
        #endif
    }
    private var embedded: Loudness?
    private var level = PlaybackGain()

    var gain: Double { applied?.gain ?? (requested?.external == false ? level.factor : 1) }
    var fadeReference: SmartFade.Reference {
        SmartFade.Reference(gain: gain, trackGainDB: requested?.tags.trackGain ?? embedded?.trackGain)
    }
    var ready: Bool { requested != nil && task == nil }

    // External playback bypasses our gain processor, so it has no local
    // listening level to preserve when the device route changes.
    var gainForRetry: PlaybackGain? { requested?.external == true ? nil : level.forRetry }

    func restoreGain(_ previous: PlaybackGain) {
        level = previous
    }

    func started() { level.started() }

    /// Only hold an initial play for this item's gain analysis. A replacement
    /// request inherits the pending start, but removing the item cancels it.
    func startWhenPrepared(_ start: @escaping @MainActor () -> Void) {
        if task != nil, applied == nil, let requested, requested.options.gain != .off {
            pendingStart = start
        } else { start() }
    }

    private func prepared() {
        task = nil
        let start = pendingStart
        pendingStart = nil
        start?()
    }

    func reset() {
        pendingStart = nil
        task?.cancel()
        requested = nil
        task = nil
        applied = nil
        #if canImport(OtoHariDSP)
        meter = nil
        processor = nil
        needsMeter = false
        #endif
        embedded = nil
        level = PlaybackGain()
    }

    func apply(_ item: AVPlayerItem, _ options: SoundSettings, _ tags: Loudness, fades: FadeWindow, external: Bool,
               metering: Bool = false) {
        let request = Request(options: options, tags: tags, fades: fades, external: external)
        #if canImport(OtoHariDSP)
        needsMeter = metering && !external
        meter?.meteringEnabled = needsMeter
        // Enabling a visualizer on a bare item needs a first tap. Once installed,
        // toggle measurements atomically without replacing the mix or its EQ state.
        guard requested != request || (needsMeter && meter == nil && task == nil) else { return }
        #endif
        requested = request
        // AVQueuePlayer can promote a cached item before asynchronous track loading returns.
        level.prepare(options.gain, tags: tags.filling(embedded ?? Loudness()))
        task?.cancel()
        #if canImport(OtoHariDSP)
        let levels = options.active
        let filter = levels.contains { $0 != 0 }
        if external || (!filter && options.gain == .off && !fades.enabled && !needsMeter && processor == nil) {
            meter = nil
            processor = nil
            if applied != nil { item.audioMix = nil }
            applied = nil
            prepared()
            return
        }
        task = Task { [weak item, weak self] in
            defer { if !Task.isCancelled { self?.prepared() } }
            guard let asset = item?.asset,
                  let track = try? await asset.loadTracks(withMediaType: .audio).first,
                  let item, let self, !Task.isCancelled else {
                if !Task.isCancelled { self?.requested = nil }
                return
            }
            let album = options.gain == .album
            if options.gain != .off, !level.held, embedded == nil,
               album ? (tags.albumGain == nil || tags.albumPeak == nil) : (tags.trackGain == nil || tags.trackPeak == nil) {
                let fields = await Self.embeddedGain(asset, missingFrom: [:])
                guard !Task.isCancelled else { return }
                embedded = Loudness(trackGain: fields["replayGainTrackDb"], trackPeak: fields["replayGainTrackPeak"],
                                    albumGain: fields["replayGainAlbumDb"], albumPeak: fields["replayGainAlbumPeak"])
            }
            let gain = level.resolve(tags.filling(embedded ?? Loudness()))
            let sameSound = applied?.levels == levels && applied?.gain == gain
            if sameSound && applied?.fades.sameRamps(as: fades) == true && (!needsMeter || meter != nil) { return }
            // Smart Fade changes the timeline, not the filter. Keep the same
            // processing tap for ramp changes on this AVPlayerItem.
            if !sameSound || processor == nil {
                if filter || gain != 1 || needsMeter {
                    let candidate = DNLevelMeter()
                    candidate.meteringEnabled = needsMeter
                    let millibels = levels.map { NSNumber(value: $0 * 100) }
                    guard let dsp = DNProcessingMix(track, millibels, gain, candidate) else {
                        self.requested = nil
                        return
                    }
                    processor = dsp
                    meter = candidate
                } else {
                    processor = nil
                    meter = nil
                }
            }
            if fades.enabled {
                // Keep a single processing tap. Each prepared item owns its timeline,
                // so advancing or seeking cannot leave the whole queue at zero volume.
                let params = AVMutableAudioMixInputParameters(track: track)
                params.audioTapProcessor = processor?.inputParameters.first?.audioTapProcessor
                func time(_ us: Int64) -> CMTime { CMTime(value: us, timescale: 1_000_000) }
                fades.ramps { start, stop, from, to in
                    params.setVolumeRamp(fromStartVolume: from, toEndVolume: to,
                                         timeRange: CMTimeRange(start: time(start), end: time(stop)))
                }
                let mix = AVMutableAudioMix()
                mix.inputParameters = [params]
                item.audioMix = mix
            } else { item.audioMix = processor }
            applied = (levels, gain, fades)
        }
        #endif
    }

    private static let metadataKeys = ["REPLAYGAIN_ALBUM_GAIN": "replayGainAlbumDb", "REPLAYGAIN_TRACK_GAIN": "replayGainTrackDb",
                                       "REPLAYGAIN_ALBUM_PEAK": "replayGainAlbumPeak", "REPLAYGAIN_TRACK_PEAK": "replayGainTrackPeak"]
    private static func gainKey(_ raw: String?) -> String? {
        guard let name = raw?.uppercased() else { return nil }
        return metadataKeys.first { name == $0.key || name.hasSuffix("/" + $0.key) || name.hasSuffix(":" + $0.key) }?.value
    }
    /// AVFoundation can expose a Vorbis comment or an ID3 TXXX / freeform iTunes field.
    /// Read only scalar gain fields and skip attached images and other binary metadata.
    private static func embeddedGain(_ asset: AVAsset, missingFrom tags: [String: Double]) async -> [String: Double] {
        var result = tags
        guard let items = try? await asset.load(.metadata) else { return result }
        for item in items {
            let name = item.key as? String, identifier = item.identifier?.rawValue
            var field = gainKey(name) ?? gainKey(identifier)
            var raw: String?
            if field == nil {
                let kind = [name, identifier].compactMap { $0?.uppercased() }
                guard kind.contains(where: { $0 == "TXXX" || $0.hasSuffix("/TXXX") || $0.contains("----") }) else { continue }
                if let fields = (try? await item.load(.value)) as? [String: Any] {
                    field = gainKey(fields["description"] as? String) ?? gainKey(fields["info"] as? String) ?? gainKey(fields["name"] as? String)
                    raw = fields["value"] as? String ?? fields["text"] as? String ?? (fields["values"] as? [String])?.first
                }
                if field == nil, let extra = try? await item.load(.extraAttributes) {
                    field = extra.values.compactMap { gainKey($0 as? String) }.first
                }
            }
            guard let field, result[field] == nil else { continue }
            if raw == nil { raw = try? await item.load(.stringValue) }
            guard var value = raw?.trimmingCharacters(in: .whitespacesAndNewlines) else { continue }
            if value.lowercased().hasSuffix("db") { value = String(value.dropLast(2)).trimmingCharacters(in: .whitespaces) }
            if let number = Double(value), number.isFinite { result[field] = number }
        }
        return result
    }
}
#endif
