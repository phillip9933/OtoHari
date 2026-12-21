import Foundation

extension StreamRange {
    static func strongTag(_ tag: String?) -> String? {
        guard let tag = tag?.trimmingCharacters(in: .whitespaces) else { return nil }
        let raw = tag.utf8
        guard (2...1024).contains(raw.count), raw.first == 34, raw.last == 34,
              raw.dropFirst().dropLast().allSatisfy({ $0 == 33 || (35...126).contains($0) || $0 >= 128 })
        else { return nil }
        return tag
    }

    /// Never join different transfers by size alone. DN sends strong tags on ranged files.
    func cacheIdentity(tag: String?, modified: String?, date: String?, request: Int) -> String? {
        if let strong = Self.strongTag(tag) { return "etag:" + strong }
        if tag == nil, let modified, let date {
            let parser = DateFormatter()
            parser.locale = Locale(identifier: "en_US_POSIX")
            parser.timeZone = TimeZone(secondsFromGMT: 0)
            parser.dateFormat = "EEE, dd MMM yyyy HH:mm:ss 'GMT'"
            if let changed = parser.date(from: modified), let sent = parser.date(from: date),
               sent.timeIntervalSince(changed) >= 60 { return "modified:" + modified }
        }
        return start == 0 && end == total ? "request:" + String(request) : nil
    }
}

/// Staging only. Dropping the last reference discards a rejected, canceled or superseded transfer.
final class CapturedAudio: Sendable {
    let url: URL
    let bytes: Int64
    private static let folder = AudioStorage.Staging(
        FileManager.default.temporaryDirectory.appendingPathComponent("otohari-playback-capture", isDirectory: true))

    /// Transfer ownership only after ConvertedTrack has validated and closed its private file.
    /// A scan may outlive the player item, so the last reader handles removal.
    init(completedConversion: URL, bytes: Int64) {
        url = completedConversion
        self.bytes = bytes
    }

    init(bytes: Int64, link: URL? = nil) throws {
        guard (1...OfflineLibrary.limit).contains(bytes) else { throw DownloadLimit() }
        let folder = try Self.folder.ready()
        self.bytes = bytes
        url = folder.appendingPathComponent(UUID().uuidString)
        let files = FileManager.default
        if let link {
            // ConvertedTrack owns the original until the last decoder releases it.
            try files.linkItem(at: link, to: url)
        } else {
            let info = try files.attributesOfFileSystem(forPath: folder.path)
            guard let free = info[.systemFreeSize] as? NSNumber, free.int64Value > bytes + 64 * 1024 * 1024,
                  files.createFile(atPath: url.path, contents: nil, attributes: AudioStorage.attributes(directory: false))
            else { throw DownloadLimit() }
        }
    }
    deinit { try? FileManager.default.removeItem(at: url) }
}

/// AVFoundation may read the header, the tail and overlapping seek ranges in any order.
/// All file work runs on one serial queue. Saturation abandons caching, never playback.
final class PlaybackCapture: @unchecked Sendable {
    private let worker = DispatchQueue(label: "app.otohari.playback-capture", qos: .utility)
    private let budget: Int64
    private let complete: @Sendable (CapturedAudio) -> Void
    private let lock = NSLock()
    private var queued = 0
    private var stopped = false

    // Worker only.
    private var playing = false
    private var waiting: CapturedAudio?
    private var file: CapturedAudio?
    private var output: FileHandle?
    private var validator: String?
    private var spans = [Range<Int64>]()

    init(budget: Int64, complete: @escaping @Sendable (CapturedAudio) -> Void) {
        self.budget = min(budget, OfflineLibrary.limit)
        self.complete = complete
    }

    private func reset() {
        try? output?.close()
        output = nil
        file = nil
        validator = nil
        spans.removeAll()
    }

    // A prefetched decoder may never play. Do not install its audio until it starts.
    func activate() {
        worker.async { [self] in
            playing = true
            if let waiting {
                self.waiting = nil
                complete(waiting)
            }
        }
    }

    func close() {
        worker.async { [self] in
            lock.withLock { stopped = true }
            waiting = nil
            reset()
        }
    }

    /// Called on the conversion worker before the staged file can be unlinked.
    func staged(_ source: URL, bytes: Int64) {
        guard bytes <= budget, let staged = try? CapturedAudio(bytes: bytes, link: source) else { return }
        worker.async { self.finish(staged) }
    }

    private func finish(_ audio: CapturedAudio) {
        let publish = lock.withLock {
            if stopped { return false }
            stopped = true
            return true
        }
        reset()
        if publish {
            if playing { complete(audio) }
            else { waiting = audio }
        }
    }

    func receive(_ bytes: Data, at start: Int64, total: Int64, identity: String) {
        guard !bytes.isEmpty, start >= 0, total <= budget, start < total,
              Int64(bytes.count) <= total - start else { return }
        let accepted = lock.withLock {
            guard !stopped else { return false }
            if bytes.count > 4 * 1024 * 1024 - queued {
                stopped = true
                worker.async { self.reset() }
                return false
            }
            queued += bytes.count
            return true
        }
        guard accepted else { return }
        worker.async { [self] in
            defer { lock.withLock { queued -= bytes.count } }
            guard !lock.withLock({ stopped }) else { return }
            do {
                if validator != identity || file?.bytes != total {
                    reset()
                    let fresh = try CapturedAudio(bytes: total)
                    output = try FileHandle(forWritingTo: fresh.url)
                    file = fresh
                    validator = identity
                }
                guard let output, let file else { return }
                try output.seek(toOffset: UInt64(start))
                try output.write(contentsOf: bytes)
                var range = start..<(start + Int64(bytes.count))
                spans.removeAll { span in
                    guard span.lowerBound <= range.upperBound && span.upperBound >= range.lowerBound else { return false }
                    range = min(span.lowerBound, range.lowerBound)..<max(span.upperBound, range.upperBound)
                    return true
                }
                if range == 0..<total {
                    try output.close()
                    self.output = nil
                    finish(file)
                } else if spans.count < 512 {
                    spans.append(range)
                } else {
                    lock.withLock { stopped = true }
                    reset()
                }
            } catch {
                lock.withLock { stopped = true }
                reset()
            }
        }
    }
}
