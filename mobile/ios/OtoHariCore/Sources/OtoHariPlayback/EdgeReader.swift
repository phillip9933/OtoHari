#if canImport(AVFoundation)
import AVFoundation

/// Reads PCM from dedicated scan assets, including local offline copies.
final class EdgeReader {
    private final class Job: @unchecked Sendable {
        private let lock = NSLock()
        private var stopped = false
        private var reader: AVAssetReader?
        private let deadline: TimeInterval

        init(timeLimit: TimeInterval) {
            deadline = ProcessInfo.processInfo.systemUptime + timeLimit
            DispatchQueue.global(qos: .utility).asyncAfter(deadline: .now() + timeLimit) { [weak self] in self?.cancel() }
        }
        func use(_ reader: AVAssetReader) -> Bool {
            lock.lock(); defer { lock.unlock() }
            guard !stopped else { return false }
            self.reader = reader
            return true
        }
        var cancelled: Bool {
            lock.lock(); defer { lock.unlock() }; return stopped || ProcessInfo.processInfo.systemUptime >= deadline
        }
        func cancel() {
            lock.lock(); stopped = true; let old = reader; lock.unlock()
            old?.cancelReading()
        }
    }
    private let worker = DispatchQueue(label: "app.otohari.edges", qos: .utility)
    private var active: Job?

    func stop() { active?.cancel(); active = nil }
    func overlap(_ outgoing: AVAsset, _ incoming: AVAsset, limit: Int, complete: @escaping @MainActor ((SmartFade.Edge, SmartFade.Edge)?) -> Void) {
        let maximum = Double(limit) / 1000
        stop()
        let job = Job(timeLimit: 30)
        active = job
        worker.async {
            let result: (SmartFade.Edge, SmartFade.Edge)?
            if let tail = try? self.rmsEdge(outgoing, tail: true, maximum: maximum, job: job),
               let head = try? self.rmsEdge(incoming, tail: false, maximum: maximum, job: job) {
                result = (tail, head)
            } else { result = nil }
            DispatchQueue.main.async { if self.active === job { self.active = nil; complete(job.cancelled ? nil : result) } }
        }
    }

    private func rmsEdge(_ asset: AVAsset, tail: Bool, maximum: Double, job: Job) throws -> SmartFade.Edge? {
        let duration = asset.duration.seconds
        guard !job.cancelled, duration.isFinite, duration > 0, duration <= 3600, let track = asset.tracks(withMediaType: .audio).first else { return nil }
        let bins = Int(min(duration / 2, maximum) * 10)
        guard bins > 0 else { return nil }
        let span = Double(bins) / 10, start = tail ? max(0, duration - span) : 0
        var samples = EdgeSamples(bins: bins)
        let range = CMTimeRange(start: CMTime(seconds: start, preferredTimescale: 48000),
                                duration: CMTime(seconds: span, preferredTimescale: 48000))
        let done = try scan(asset, track, job, range: range) { pcm, rate, channels, offset in
            samples.add(pcm, rate: rate, channels: channels, offset: offset - start)
        }
        return done ? samples.finish(tail: tail, duration: duration) : nil
    }

    /// Use a separate reader instance from Smart Fade. Measuring the bar must never cancel a transition.
    @MainActor func waveform(_ asset: AVAsset, duration: Double,
                             onProgress: (@Sendable ([Float]) -> Void)? = nil) async -> [Float] {
        stop()
        let job = Job(timeLimit: 30)
        active = job
        defer { if active === job { active = nil } }
        return await withTaskCancellationHandler {
            await withCheckedContinuation { continuation in
                worker.async {
                    guard !job.cancelled, var samples = TrackPeaks(duration: duration, report: onProgress),
                          let track = asset.tracks(withMediaType: .audio).first else {
                        continuation.resume(returning: [])
                        return
                    }
                    let done = try? self.scanBuffer(asset, track, job, range: nil) { pcm, rate, channels, offset in
                        samples.add(pcm, rate: rate, channels: channels, offset: offset)
                    }
                    continuation.resume(returning: done == true && !job.cancelled ? samples.finish() : [])
                }
            }
        } onCancel: { job.cancel() }
    }

    /// Low-priority background scan for next-track waveform lookahead. Yields if active is busy.
    @MainActor func prefetchWaveform(_ asset: AVAsset, duration: Double) async -> [Float] {
        guard active == nil else { return [] }
        let job = Job(timeLimit: 20)
        active = job
        defer { if active === job { active = nil } }
        return await withTaskCancellationHandler {
            await withCheckedContinuation { continuation in
                worker.async {
                    guard !job.cancelled, var samples = TrackPeaks(duration: duration),
                          let track = asset.tracks(withMediaType: .audio).first else {
                        continuation.resume(returning: [])
                        return
                    }
                    let done = try? self.scanBuffer(asset, track, job, range: nil) { pcm, rate, channels, offset in
                        samples.add(pcm, rate: rate, channels: channels, offset: offset)
                    }
                    continuation.resume(returning: done == true && !job.cancelled ? samples.finish() : [])
                }
            }
        } onCancel: { job.cancel() }
    }

    private func scan(_ asset: AVAsset, _ track: AVAssetTrack, _ job: Job, range: CMTimeRange?,
                      sampleBuffer: ([Int16], Double, Int, Double) -> Bool) throws -> Bool {
        try scanBuffer(asset, track, job, range: range) { ptr, rate, channels, offset in
            sampleBuffer(Array(ptr), rate, channels, offset)
        }
    }

    private func scanBuffer(_ asset: AVAsset, _ track: AVAssetTrack, _ job: Job, range: CMTimeRange?,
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
        guard !job.cancelled, reader.startReading() else { return false }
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
                      let block = CMSampleBufferGetDataBuffer(sample) else { return true }
                let offset = CMSampleBufferGetPresentationTimeStamp(sample).seconds
                let rate = stream.mSampleRate, channels = Int(stream.mChannelsPerFrame)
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
                let sampleCount = size / 2
                if scratch.count < sampleCount {
                    scratch = [Int16](repeating: 0, count: sampleCount)
                }
                let ok: Bool = scratch.withUnsafeMutableBufferPointer { buffer in
                    guard let base = buffer.baseAddress else { return false }
                    let status = CMBlockBufferCopyDataBytes(block, atOffset: 0, dataLength: size, destination: base)
                    guard status == noErr else { return false }
                    let slice = UnsafeBufferPointer(start: base, count: sampleCount)
                    return sampleBuffer(slice, rate, channels, offset)
                }
                guard ok else {
                    reader.cancelReading()
                    return false
                }
                return true
            }
            if !read { break }
        }
        return !job.cancelled && reader.status == .completed
    }
}
#endif
