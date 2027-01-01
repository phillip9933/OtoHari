#if canImport(AVFoundation)
import AVFoundation
import AudioToolbox

/// Reads PCM from dedicated scan assets, including local offline copies.
final class EdgeReader {
    private final class Job: @unchecked Sendable {
        private let lock = NSLock()
        private var stopped = false
        private var expired = false
        private var readers: [AVAssetReader] = []
        private var assets: [AVAsset] = []
        private let deadline: TimeInterval

        init(timeLimit: TimeInterval) {
            deadline = ProcessInfo.processInfo.systemUptime + timeLimit
            DispatchQueue.global(qos: .utility).asyncAfter(deadline: .now() + timeLimit) { [weak self] in self?.timeout() }
        }
        func use(_ reader: AVAssetReader) -> Bool {
            lock.lock(); defer { lock.unlock() }
            guard !stopped else { return false }
            readers.append(reader)
            return true
        }
        func use(_ asset: AVAsset) -> Bool {
            lock.lock(); defer { lock.unlock() }
            guard !stopped else { return false }
            assets.append(asset)
            return true
        }
        var cancelled: Bool {
            lock.lock(); defer { lock.unlock() }; return stopped || ProcessInfo.processInfo.systemUptime >= deadline
        }
        var timedOut: Bool {
            lock.lock(); defer { lock.unlock() }; return expired || (!stopped && ProcessInfo.processInfo.systemUptime >= deadline)
        }
        private func timeout() {
            lock.lock()
            let shouldExpire = !stopped
            if shouldExpire { expired = true; stopped = true }
            let oldReaders = readers; readers.removeAll()
            let oldAssets = assets; assets.removeAll()
            lock.unlock()
            for reader in oldReaders { reader.cancelReading() }
            for asset in oldAssets { asset.cancelLoading() }
        }
        func cancel() {
            lock.lock()
            stopped = true
            let oldReaders = readers; readers.removeAll()
            let oldAssets = assets; assets.removeAll()
            lock.unlock()
            for reader in oldReaders { reader.cancelReading() }
            for asset in oldAssets { asset.cancelLoading() }
        }
    }
    private let worker = DispatchQueue(label: "app.otohari.edges", qos: .utility)
    private let parallel = DispatchQueue(label: "app.otohari.edges.parallel", qos: .userInitiated, attributes: .concurrent)
    private var active: Job?

    private enum EdgeOutcome {
        case ok(SmartFade.Edge)
        case failed(String)
    }

    private enum ScanFailure: Error {
        case readerFailed
    }

    var isScanning: Bool { active != nil }

    func stop() { active?.cancel(); active = nil }
    func overlap(_ outgoing: AVAsset, _ incoming: AVAsset, duration: Double, queuedDuration: Double?, limit: Int,
                 bufferedTail: CapturedAudio?, bufferedHead: CapturedAudio?, timing: AudioAssetUse,
                 preciseTail: AVAsset? = nil, preciseHead: AVAsset? = nil,
                 localTail: URL? = nil, localHead: URL? = nil,
                 complete: @escaping @MainActor ((SmartFade.Edge, SmartFade.Edge)?, String?) -> Void) {
        let maximum = Double(SmartFade.analysisWindow(limit)) / 1000
        stop()
        let job = Job(timeLimit: 30)
        active = job
        let safeTailDuration = SmartFade.validDuration(duration)
        let safeHeadDuration = SmartFade.validDuration(queuedDuration)
        parallel.async {
            defer { withExtendedLifetime((bufferedTail, bufferedHead)) {} }
            func tryLocal(_ url: URL, tail: Bool, playback: Double?) -> EdgeOutcome? {
                guard !job.cancelled else { return nil }
                let initial = self.rmsEdge((tail ? timing : .analysis).asset(at: url),
                                           tail: tail, playback: playback, maximum: maximum, job: job)
                if case .ok = initial { return initial }
                guard !job.cancelled, (tail ? timing : .analysis) == .analysis else { return nil }
                let precise = self.rmsEdge(AudioAssetUse.preciseTail.asset(at: url),
                                           tail: tail, playback: playback, maximum: maximum, job: job)
                if case .ok = precise { return precise }
                return nil
            }
            // A completed transfer has no need
            // to enqueue reads on the playback loader. If a format requires a MIME
            // hint, fall back only on that side, inside the original time budget.
            func edge(_ asset: AVAsset, precise: AVAsset?, localURL: URL?, buffered: CapturedAudio?, tail: Bool) -> EdgeOutcome {
                let playback = tail ? safeTailDuration : safeHeadDuration
                if let localURL, let ok = tryLocal(localURL, tail: tail, playback: playback) {
                    return ok
                }
                if let buffered, buffered.url != localURL, let ok = tryLocal(buffered.url, tail: tail, playback: playback) {
                    return ok
                }
                let primary = self.rmsEdge(asset, tail: tail, playback: playback, maximum: maximum, job: job)
                if case .ok = primary { return primary }
                if let precise, !job.cancelled, (tail ? timing == .analysis : true) {
                    let fallback = self.rmsEdge(precise, tail: tail, playback: playback, maximum: maximum, job: job)
                    if case .ok = fallback { return fallback }
                    if case .failed(let reason) = fallback, !job.timedOut { return .failed(reason) }
                }
                return primary
            }
            let lock = NSLock()
            var tailOutcome: EdgeOutcome?
            var headOutcome: EdgeOutcome?
            let group = DispatchGroup()
            group.enter()
            self.parallel.async {
                let outcome = edge(outgoing, precise: preciseTail, localURL: localTail, buffered: bufferedTail, tail: true)
                lock.lock(); tailOutcome = outcome; lock.unlock()
                group.leave()
            }
            group.enter()
            self.parallel.async {
                let outcome = edge(incoming, precise: preciseHead, localURL: localHead, buffered: bufferedHead, tail: false)
                lock.lock(); headOutcome = outcome; lock.unlock()
                group.leave()
            }
            group.wait()
            let result: (SmartFade.Edge, SmartFade.Edge)?
            let failureReason: String?
            if case .ok(let tail) = tailOutcome, case .ok(let head) = headOutcome {
                result = (tail, head)
                failureReason = nil
            } else {
                result = nil
                if job.timedOut {
                    failureReason = "Timed out while reading audio for edge analysis."
                } else if case .failed(let reason) = tailOutcome {
                    failureReason = reason
                } else if case .failed(let reason) = headOutcome {
                    failureReason = reason
                } else {
                    failureReason = "Couldn't read enough audio from both tracks to plan a crossfade."
                }
            }
            DispatchQueue.main.async {
                if self.active === job {
                    self.active = nil
                    let cancelled = job.cancelled && !job.timedOut
                    complete(cancelled ? nil : result, cancelled ? nil : failureReason)
                }
            }
        }
    }

    private func rmsEdge(_ asset: AVAsset, tail: Bool, playback: Double? = nil,
                         maximum: Double, job: Job) -> EdgeOutcome {
        guard !job.cancelled, job.use(asset) else { return .failed("Edge analysis was interrupted.") }
        let estimate = asset.duration.seconds
        let length = tail ? SmartFade.scanDuration(estimate: estimate, playback: playback)
                          : SmartFade.introDuration(estimate: estimate, queued: playback)
        guard let duration = length else {
            return .failed("Track duration couldn't be verified for edge analysis.")
        }
        guard let track = asset.tracks(withMediaType: .audio).first else {
            return .failed("No readable audio track found for edge analysis.")
        }
        let bins = Int(min(duration / 2, maximum) * 10)
        guard bins > 0 else {
            return .failed("Track is too short to measure a crossfade.")
        }
        let span = Double(bins) / 10, start = tail ? max(0, duration - span) : 0
        var samples = EdgeSamples(bins: bins)
        let range = CMTimeRange(start: CMTime(seconds: start, preferredTimescale: 48000),
                                duration: CMTime(seconds: span, preferredTimescale: 48000))
        let done: Bool
        do {
            done = try scanBuffer(asset, track, job, range: range) { pcm, rate, channels, offset in
                samples.add(pcm, rate: rate, channels: channels, offset: offset - start)
            }
        } catch {
            return .failed("Audio format couldn't be decoded for edge analysis.")
        }
        guard done else {
            return .failed(job.timedOut ? "Timed out while reading audio for edge analysis."
                                        : "Couldn't finish reading the audio edge in time.")
        }
        guard let finished = samples.finish(tail: tail, duration: duration) else {
            return .failed("Decoded audio edge ended earlier than the container duration.")
        }
        return .ok(finished)
    }

    /// Use a separate reader instance from Smart Fade. Measuring the bar must never cancel a transition.
    @MainActor func waveform(_ asset: AVAsset, duration: Double, capture: LocalLoudness.Cache.Capture? = nil,
                             prefetch: Bool = false, onProgress: (@Sendable ([Float]) -> Void)? = nil) async -> [Float] {
        if prefetch {
            guard active == nil else { return [] }
        } else { stop() }
        let job = Job(timeLimit: prefetch ? 20 : 30)
        active = job
        defer { if active === job { active = nil } }
        let file = capture?.file
        let result: ([Float], LocalLoudness.Measurement?) = await withTaskCancellationHandler {
            await withCheckedContinuation { continuation in
                // Run on the concurrent queue so a cancelled/slow prior track can never
                // serialize or stall subsequent forward/backward track scans.
                let work = DispatchWorkItem(qos: prefetch ? .utility : .userInitiated, flags: .enforceQoS) {
                    guard !job.cancelled, job.use(asset), var samples = TrackPeaks(duration: duration, report: onProgress),
                          let track = asset.tracks(withMediaType: .audio).first, !job.cancelled else {
                        continuation.resume(returning: ([], nil))
                        return
                    }
                    let recording = file.flatMap { Self.recording(asset, track, file: $0) }
                    let done = try? self.scanBuffer(asset, track, job, range: nil, recording: recording) { pcm, rate, channels, offset in
                        samples.add(pcm, rate: rate, channels: channels, offset: offset)
                    }
                    let complete = done == true && !job.cancelled
                    continuation.resume(returning: (complete ? samples.finish() : [], recording?.finish(complete: complete)))
                }
                (prefetch ? worker : parallel).async(execute: work)
            }
        } onCancel: { job.cancel() }
        if !Task.isCancelled, !job.cancelled, !result.0.isEmpty { capture?.finish(result.1) }
        return result.0
    }

    /// Low-priority background scan for next-track waveform lookahead. Yields if active is busy.
    @MainActor func prefetchWaveform(_ asset: AVAsset, duration: Double,
                                     capture: LocalLoudness.Cache.Capture? = nil) async -> [Float] {
        await waveform(asset, duration: duration, capture: capture, prefetch: true)
    }

    private static func recording(_ asset: AVAsset, _ track: AVAssetTrack, file: URL) -> LocalLoudness.Recording? {
        guard file.isFileURL, (asset as? AVURLAsset)?.url == file,
              let descriptions = track.formatDescriptions as? [CMAudioFormatDescription],
              descriptions.count == 1, let format = descriptions.first,
              let source = CMAudioFormatDescriptionGetStreamBasicDescription(format)?.pointee,
              source.mFormatID == kAudioFormatFLAC || source.mFormatID == kAudioFormatLinearPCM else { return nil }
        // No rounded duration, codec priming, edit offset or library estimate.
        let range = track.timeRange
        guard range.start.isNumeric, range.start.value == 0, range.start.epoch == 0,
              range.duration.isNumeric, range.duration.epoch == 0, !range.duration.flags.contains(.hasBeenRounded),
              track.naturalTimeScale == range.duration.timescale else { return nil }
        return LocalLoudness.Recording(duration: range.duration.value, timescale: range.duration.timescale,
                                       rate: source.mSampleRate, channels: Int(source.mChannelsPerFrame))
    }

    private func scanBuffer(_ asset: AVAsset, _ track: AVAssetTrack, _ job: Job, range: CMTimeRange?,
                            recording: LocalLoudness.Recording? = nil,
                            sampleBuffer: (UnsafeBufferPointer<Int16>, Double, Int, Double) -> Bool) throws -> Bool {
        guard !job.cancelled else { return false }
        let reader = try AVAssetReader(asset: asset)
        if let range { reader.timeRange = range }
        let output = AVAssetReaderTrackOutput(track: track, outputSettings: [
            AVFormatIDKey: kAudioFormatLinearPCM, AVLinearPCMBitDepthKey: 16,
            AVLinearPCMIsFloatKey: false, AVLinearPCMIsBigEndianKey: false, AVLinearPCMIsNonInterleaved: false
        ])
        output.alwaysCopiesSampleData = false
        guard reader.canAdd(output), job.use(reader) else { return false }
        reader.add(output)
        guard !job.cancelled, reader.startReading() else {
            if !job.cancelled && reader.status == .failed { throw ScanFailure.readerFailed }
            return false
        }
        defer { if reader.status == .reading { reader.cancelReading() } }
        let enforceBudget = range != nil
        var remainingBytes = 48 * 1024 * 1024
        var remainingFrames = 4_000_000
        var scratch = [Int16]()
        while !job.cancelled {
            let read: Bool = autoreleasepool {
                guard let sample = output.copyNextSampleBuffer() else { return false }
                guard let format = CMSampleBufferGetFormatDescription(sample),
                      let stream = CMAudioFormatDescriptionGetStreamBasicDescription(format)?.pointee,
                      let block = CMSampleBufferGetDataBuffer(sample) else { recording?.reject(); return true }
                let timestamp = CMSampleBufferGetPresentationTimeStamp(sample)
                let offset = timestamp.seconds
                let rate = stream.mSampleRate, channels = Int(stream.mChannelsPerFrame)
                func consume(_ pcm: UnsafeBufferPointer<Int16>) -> Bool {
                    if let recording {
                        if timestamp.isNumeric && timestamp.epoch == 0 && !timestamp.flags.contains(.hasBeenRounded) {
                            recording.add(pcm, rate: rate, channels: channels, timestamp: timestamp.value,
                                          timescale: timestamp.timescale, frames: CMSampleBufferGetNumSamples(sample))
                        } else { recording.reject() }
                    }
                    return sampleBuffer(pcm, rate, channels, offset)
                }
                let size = CMBlockBufferGetDataLength(block)
                guard offset.isFinite, abs(offset) <= 3601, (8000...192000).contains(rate),
                      (1...8).contains(channels), size >= 2, size % (2 * channels) == 0, size <= 4 * 1024 * 1024,
                      (!enforceBudget || size <= remainingBytes) else {
                    reader.cancelReading()
                    return false
                }
                if enforceBudget {
                    remainingBytes -= size
                    remainingFrames -= size / (2 * channels)
                    guard remainingFrames >= 0 else { reader.cancelReading(); return false }
                }
                // Both scans can read aligned contiguous PCM directly. Borrow
                // only while the owner is alive and keep the copy path for other blocks.
                var bytes: UnsafeMutablePointer<Int8>?
                var contiguous = 0
                if CMBlockBufferGetDataPointer(block, atOffset: 0, lengthAtOffsetOut: &contiguous,
                                               totalLengthOut: nil, dataPointerOut: &bytes) == noErr,
                   contiguous >= size, let bytes,
                   Int(bitPattern: bytes).isMultiple(of: MemoryLayout<Int16>.alignment) {
                    let ok = withExtendedLifetime(block) {
                        UnsafeRawBufferPointer(start: bytes, count: size).withMemoryRebound(to: Int16.self) {
                            consume($0)
                        }
                    }
                    if !ok { reader.cancelReading() }
                    return ok
                }
                let sampleCount = size / 2
                if scratch.count < sampleCount {
                    scratch = [Int16](repeating: 0, count: sampleCount)
                }
                let ok: Bool = scratch.withUnsafeMutableBufferPointer { buffer in
                    guard let base = buffer.baseAddress else { return false }
                    let status = CMBlockBufferCopyDataBytes(block, atOffset: 0, dataLength: size, destination: base)
                    guard status == noErr else { return false }
                    let slice = UnsafeBufferPointer(start: base, count: sampleCount)
                    return consume(slice)
                }
                guard ok else {
                    reader.cancelReading()
                    return false
                }
                return true
            }
            if !read { break }
        }
        if !job.cancelled && reader.status == .failed { throw ScanFailure.readerFailed }
        return !job.cancelled && reader.status == .completed
    }
}
#endif
