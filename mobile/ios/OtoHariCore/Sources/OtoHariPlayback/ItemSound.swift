#if canImport(AVFoundation)
import AVFoundation
import CoreMedia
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
        let estimate: LocalLoudness.Measurement?
    }

    private struct Applied: Equatable {
        let levels: [Int]
        let peaks: ParametricEQ?
        let gain: Double
        let crossfeed: CrossfeedParameters
        let monoDownmix: Bool
        let balance: Double
        let preventClipping: Bool
        let fades: FadeWindow

        func sameSound(as other: Applied) -> Bool {
            peaks == other.peaks && levels == other.levels &&
            gain == other.gain &&
            crossfeed == other.crossfeed &&
            monoDownmix == other.monoDownmix &&
            balance == other.balance &&
            preventClipping == other.preventClipping
        }
    }

    private struct SilenceScanKey: Equatable {
        let url: URL
        let thresholdDB: Double
        let minMs: Int
    }

    private var requested: Request?
    private var task: Task<Void, Never>?
    private var applied: Applied?
    private var pendingStart: (@MainActor () -> Void)?
    #if canImport(OtoHariDSP)
    private var meter: DNLevelMeter?
    private var needsMeter = false
    private var processor: AVAudioMix?
    #endif

    private var silenceKey: SilenceScanKey?
    private var silenceTask: Task<Void, Never>?
    private(set) var silenceSpans: [SilenceSpan]?
    var lastSkippedSilenceEnd: Double?

    func stopSpectrum() {
        #if canImport(OtoHariDSP)
        meter?.spectrumEnabled = false
        #endif
    }

    func sample(bands: Bool) -> [Double]? {
        #if canImport(OtoHariDSP)
        guard let meter, needsMeter else { return nil }
        // Reading stereo must not reset the FFT used by a simultaneous visual.
        if bands { meter.spectrumEnabled = true }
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
    private var resolvedTags = Loudness()
    private var lockedTags: Loudness?
    private var restoredHeldGain = false
    private var estimate: LocalLoudness.Measurement?

    private func inferredScale(_ options: SoundSettings, _ tags: Loudness) -> Double? {
        if restoredHeldGain && level.held { return level.inferredForRetry }
        return estimate?.scale(enabled: true, mode: options.gain, tags: tags, preampDB: options.replayGainPreampDB)
    }

    private func effectiveGain(options: SoundSettings, tags: Loudness) -> Double {
        if let inferred = inferredScale(options, tags) { return inferred }
        if restoredHeldGain && level.held && options.gain != .off {
            let preampScale = pow(10, options.replayGainPreampDB / 20)
            return level.factor * preampScale
        }
        return options.gainFactor(for: tags)
    }

    var gain: Double {
        if let applied { return applied.gain }
        guard let requested, !requested.external else { return 1 }
        return effectiveGain(options: requested.options, tags: lockedTags ?? resolvedTags)
    }

    var fadeReference: SmartFade.Reference {
        // Match the existing fade plan without manufacturing a ReplayGain tag
        // or feeding the optional local estimate back into the detector.
        let tags = lockedTags ?? resolvedTags
        let reference: Double
        if let requested, !requested.external, inferredScale(requested.options, tags) != nil {
            reference = requested.options.gainFactor(for: tags)
        } else { reference = gain }
        return SmartFade.Reference(gain: reference, trackGainDB: requested?.tags.trackGain ?? embedded?.trackGain)
    }

    var ready: Bool { requested != nil && task == nil }

    // External playback bypasses our gain processor, so it has no local
    // listening level to preserve when the device route changes.
    var gainForRetry: PlaybackGain? {
        guard let requested, !requested.external else { return nil }
        return level.forRetry(inferredScale: inferredScale(requested.options, lockedTags ?? resolvedTags))
    }

    func restoreGain(_ previous: PlaybackGain) {
        level = previous
        restoredHeldGain = true
    }

    func started() {
        if !level.held {
            lockedTags = resolvedTags
        }
        level.started()
    }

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
        silenceTask?.cancel()
        silenceTask = nil
        silenceKey = nil
        silenceSpans = nil
        lastSkippedSilenceEnd = nil
        embedded = nil
        estimate = nil
        level = PlaybackGain()
        resolvedTags = Loudness()
        lockedTags = nil
        restoredHeldGain = false
    }

    func updateSilenceScan(localURL: URL?, settings: SoundSettings, external: Bool) {
        guard settings.skipSilence, !external, let localURL else {
            silenceTask?.cancel()
            silenceTask = nil
            silenceKey = nil
            silenceSpans = nil
            lastSkippedSilenceEnd = nil
            return
        }
        let adjusting = silenceKey?.url == localURL
        let key = SilenceScanKey(url: localURL, thresholdDB: settings.silenceThresholdDB, minMs: settings.silenceMinMs)
        guard silenceKey != key else { return }
        silenceTask?.cancel()
        silenceKey = key
        silenceSpans = nil
        lastSkippedSilenceEnd = nil
        let thresholdDB = settings.silenceThresholdDB
        let minMs = settings.silenceMinMs
        silenceTask = Task { [weak self] in
            // Keep initial playback immediate. Coalesce repeated threshold edits for the same file.
            if adjusting { try? await Task.sleep(nanoseconds: 200_000_000) }
            guard !Task.isCancelled else { return }
            let spans = await Self.scanSilence(url: localURL, thresholdDB: thresholdDB, minMs: minMs)
            guard !Task.isCancelled, let self, self.silenceKey == key else { return }
            self.silenceSpans = spans
            self.silenceTask = nil
        }
    }

    private static func scanSilence(url: URL, thresholdDB: Double, minMs: Int) async -> [SilenceSpan] {
        let worker = Task.detached(priority: .utility) { () -> [SilenceSpan] in
            guard !Task.isCancelled else { return [] }
            let asset = AudioAssetUse.analysis.asset(at: url)
            guard let track = try? await asset.loadTracks(withMediaType: .audio).first,
                  !Task.isCancelled, let reader = try? AVAssetReader(asset: asset) else { return [] }
            let settings: [String: Any] = [
                AVFormatIDKey: kAudioFormatLinearPCM,
                AVLinearPCMBitDepthKey: 32,
                AVLinearPCMIsFloatKey: true,
                AVLinearPCMIsBigEndianKey: false,
                AVLinearPCMIsNonInterleaved: false
            ]
            let output = AVAssetReaderTrackOutput(track: track, outputSettings: settings)
            output.alwaysCopiesSampleData = false
            guard reader.canAdd(output) else { return [] }
            reader.add(output)
            guard reader.startReading() else { return [] }
            defer { if reader.status == .reading { reader.cancelReading() } }

            var scanner = SilenceScanner(thresholdDB: thresholdDB, minMs: minMs)
            var rate: Double = 0
            var channels: Int = 0

            while !Task.isCancelled, let buffer = output.copyNextSampleBuffer() {
                if rate == 0, let formatDesc = CMSampleBufferGetFormatDescription(buffer),
                   let asbd = CMAudioFormatDescriptionGetStreamBasicDescription(formatDesc) {
                    rate = asbd.pointee.mSampleRate
                    channels = Int(asbd.pointee.mChannelsPerFrame)
                }
                guard rate > 0, channels > 0 else { continue }
                var blockBuffer: CMBlockBuffer?
                var bufferList = AudioBufferList(mNumberBuffers: 1, mBuffers: AudioBuffer(mNumberChannels: 0, mDataByteSize: 0, mData: nil))
                let listSize = MemoryLayout<AudioBufferList>.size
                let status = CMSampleBufferGetAudioBufferListWithRetainedBlockBuffer(
                    buffer,
                    bufferListSizeNeededOut: nil,
                    bufferListOut: &bufferList,
                    bufferListSize: listSize,
                    blockBufferAllocator: nil,
                    blockBufferMemoryAllocator: nil,
                    flags: kCMSampleBufferFlag_AudioBufferList_Assure16ByteAlignment,
                    blockBufferOut: &blockBuffer
                )
                guard status == noErr, let rawData = bufferList.mBuffers.mData else { continue }
                let count = Int(bufferList.mBuffers.mDataByteSize) / MemoryLayout<Float>.size
                let floatPtr = rawData.assumingMemoryBound(to: Float.self)
                scanner.addSamples(UnsafeBufferPointer(start: floatPtr, count: count), rate: rate, channels: channels)
            }
            guard !Task.isCancelled, reader.status == .completed else { return [] }
            return scanner.finish()
        }
        return await withTaskCancellationHandler {
            await worker.value
        } onCancel: {
            worker.cancel()
        }
    }

    func apply(_ item: AVPlayerItem, _ options: SoundSettings, _ tags: Loudness, fades: FadeWindow, external: Bool,
               metering: Bool = false, local: LocalLoudness.Measurement? = nil) {
        // A late waveform result belongs to a later occurrence, even if this
        // processor is reconfigured by a meter, EQ, fade or route change.
        if requested == nil && !level.held { estimate = local }
        if !level.held && local == nil { estimate = nil }
        let modeChanged = requested != nil && requested?.options.gain != options.gain
        if modeChanged {
            restoredHeldGain = false
            lockedTags = nil
            estimate = nil
        }
        let request = Request(options: options, tags: tags, fades: fades, external: external, estimate: estimate)
        #if canImport(OtoHariDSP)
        needsMeter = metering && !external
        meter?.meteringEnabled = needsMeter
        // Enabling a visualizer on a bare item needs a first tap. Once installed,
        // toggle measurements atomically without replacing the mix or its EQ state.
        guard requested != request || (needsMeter && meter == nil && task == nil) else { return }
        #endif
        requested = request
        let seededTags = tags.filling(embedded ?? Loudness())
        if !level.held { resolvedTags = seededTags }
        // AVQueuePlayer can promote a cached item before asynchronous track loading returns.
        level.prepare(options.gain, tags: seededTags)
        task?.cancel()
        #if canImport(OtoHariDSP)
        let levels = options.active
        let filter = options.parametric != nil || levels.contains { $0 != 0 }
        let crossfeed = options.crossfeedParameters
        let hasStereoDSP = options.monoDownmix || crossfeed.isActive || options.balanceParameters.isActive
        let hasGain = options.gain != .off
        if external || (!filter && !hasGain && !hasStereoDSP && !fades.enabled && !needsMeter && processor == nil) {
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
            let resolved = tags.filling(embedded ?? Loudness())
            if !level.held { resolvedTags = resolved }
            _ = level.resolve(resolved)
            let gain = effectiveGain(options: options, tags: lockedTags ?? resolvedTags)
            let target = Applied(
                levels: levels,
                peaks: options.parametric,
                gain: gain,
                crossfeed: crossfeed,
                monoDownmix: options.monoDownmix,
                balance: options.balance,
                preventClipping: options.preventClipping,
                fades: fades
            )
            let sameSound = applied?.sameSound(as: target) == true
            if sameSound && applied?.fades.sameRamps(as: fades) == true && (!needsMeter || meter != nil) { return }
            // Smart Fade changes the timeline, not the filter. Keep the same
            // processing tap for ramp changes on this AVPlayerItem.
            if !sameSound || processor == nil {
                if filter || gain != 1 || hasStereoDSP || needsMeter {
                    let candidate = DNLevelMeter()
                    candidate.meteringEnabled = needsMeter
                    let millibels = levels.map { NSNumber(value: $0 * 100) }
                    let peaks: [NSNumber] = (options.parametric?.bands ?? []).filter { $0.enabled && $0.gainDB != 0 }
                        .flatMap { [NSNumber(value: $0.hz), NSNumber(value: $0.gainDB), NSNumber(value: $0.q)] }
                    guard let dsp = DNProcessingMixDSP(
                        track,
                        millibels,
                        gain,
                        crossfeed.cutoffHz,
                        crossfeed.directLevel,
                        crossfeed.feedLevel,
                        options.monoDownmix,
                        options.balance,
                        options.preventClipping,
                        peaks, options.parametric?.preampDB ?? 0,
                        candidate
                    ) else {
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
            applied = target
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
