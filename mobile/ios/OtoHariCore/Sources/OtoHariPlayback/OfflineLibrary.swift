import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
import OtoHariCore
#if canImport(ImageIO)
import ImageIO
#endif

// Paused requests are not evidence of a failed transfer. Only keep the most
// recent manual batch's failures, and reconcile those IDs against the disk queue.
struct ManualDownloadFailures {
    private var ids = Set<String>()
    mutating func begin() { ids.removeAll() }
    mutating func record(_ track: Track) { ids.insert(track.id) }
    mutating func remaining(_ unfinished: [Track]) -> [Track] {
        guard !ids.isEmpty else { return [] }
        var seen = Set<String>()
        let retry = unfinished.filter { ids.contains($0.id) && seen.insert($0.id).inserted }
        ids = seen
        return retry
    }
}

public struct SavedTrack: Sendable, Equatable {
    public let track: Track
    public let file: URL
    public let bytes: Int64
    public let automatic: Bool
    public private(set) var cached = false

    public var playbackSource: String {
        if cached { return "Playback cache" }
        return automatic ? "Automatic download" : "Manual download"
    }
}

/// A replacement file or change of ownership invalidates the confirmation, even for the same track ID.
public struct SavedCopyBatch: Sendable, Equatable {
    public let files: [SavedTrack]
    public var canKeep: Bool { files.contains { $0.automatic || $0.cached } }

    init?(_ tracks: [Track], local: [String: SavedTrack]) {
        guard !tracks.isEmpty else { return nil }
        var seen = Set<String>(), selected = [SavedTrack]()
        for track in tracks where seen.insert(track.id).inserted {
            guard let song = local[track.id], song.track == track else { return nil }
            selected.append(song)
        }
        files = selected
    }

    func current(in local: [String: SavedTrack]) -> Bool {
        files.allSatisfy { local[$0.track.id] == $0 }
    }
}

/// One serialized store per device session. Use a generated filename even for tracks with unusual IDs.
public actor OfflineLibrary {
    static let limit: Int64 = 1_073_741_824
    private let directory: URL
    private let files = FileManager.default
    private var closed = false
    private struct Record: Codable {
        let track: Track
        let bytes: Int64
        let ext: String
    }

    public init(directory: URL) { self.directory = directory }

    private func length(_ url: URL) throws -> Int64 {
        let values = try url.resourceValues(forKeys: [.fileSizeKey, .isRegularFileKey])
        guard values.isRegularFile == true, let size = values.fileSize else { throw DNError.invalidResponse }
        return Int64(size)
    }

    private func folders() -> [URL] {
        // Darwin may enumerate /var under /private/var. Use the same account root
        // as store() so restored tracks pass the exact companion and removal checks.
        let names = (try? files.contentsOfDirectory(atPath: directory.path)) ?? []
        return names.map { directory.appendingPathComponent($0, isDirectory: $0.hasPrefix("song-")) }
    }

    public func scan() -> [SavedTrack] {
        guard !closed else { return [] }
        var seen = Set<String>()
        return folders().filter { $0.lastPathComponent.hasPrefix("song-") }.compactMap { folder -> SavedTrack? in
            let meta = folder.appendingPathComponent("track.json")
            guard let size = try? length(meta), (1...65536).contains(size),
                  let data = try? Data(contentsOf: meta), let record = try? JSONDecoder().decode(Record.self, from: data),
                  ["mp3", "flac", "m4a", "aac", "wav", "aiff", "caf", "ogg"].contains(record.ext),
                  (1...Self.limit).contains(record.bytes), !record.track.id.isEmpty else { return nil }
            let file = folder.appendingPathComponent("audio." + record.ext)
            guard (try? length(file)) == record.bytes, seen.insert(record.track.id).inserted else { return nil }
            return SavedTrack(track: record.track, file: file, bytes: record.bytes,
                              automatic: files.fileExists(atPath: folder.appendingPathComponent("automatic").path),
                              cached: files.fileExists(atPath: folder.appendingPathComponent("cached").path))
        }.sorted { $0.track.title.localizedCaseInsensitiveCompare($1.track.title) == .orderedAscending }
    }

    private func fileExtension(_ url: URL) throws -> String {
        let file = try FileHandle(forReadingFrom: url)
        defer { try? file.close() }
        let bytes = try file.read(upToCount: 16) ?? Data()
        guard bytes.count >= 12 else { throw DNError.invalidResponse }
        if bytes.starts(with: "fLaC".utf8) { return "flac" }
        if bytes.starts(with: "RIFF".utf8) && bytes.dropFirst(8).starts(with: "WAVE".utf8) { return "wav" }
        if bytes.starts(with: "FORM".utf8) { return "aiff" }
        if bytes.starts(with: "caff".utf8) { return "caf" }
        if bytes.starts(with: "OggS".utf8) { return "ogg" }
        if bytes.dropFirst(4).starts(with: "ftyp".utf8) { return "m4a" }
        if bytes.starts(with: "ID3".utf8) { return "mp3" }
        if bytes[0] == 0xff && bytes[1] & 0xe0 == 0xe0 {
            return bytes[1] & 0x06 == 0 ? "aac" : "mp3"
        }
        throw DNError.invalidResponse
    }

    private func prepareDirectory() throws {
        try files.createDirectory(at: directory, withIntermediateDirectories: true, attributes: AudioStorage.attributes(directory: true))
        #if os(iOS)
        var attributes = URLResourceValues()
        attributes.isExcludedFromBackup = true
        var root = directory
        try root.setResourceValues(attributes)
        #endif
    }

    private struct Matches: Codable {
        let list: DeviceList
        let ids: [String]
    }

    private func matchesFile(_ list: DeviceList) -> URL {
        directory.appendingPathComponent("matches-" + list.id.uuidString + ".json")
    }

    // Only generated device-list UUIDs become filenames. Never retain the stream URLs.
    public func rememberMatches(_ list: DeviceList, songs: [Track]) throws {
        guard !closed, list.valid else { return }
        let file = matchesFile(list)
        if songs.isEmpty { try? files.removeItem(at: file); return }
        let ids = songs.map { $0.id }
        guard ids.count <= 10000, Set(ids).count == ids.count else { throw DNError.invalidResponse }
        let data = try JSONEncoder().encode(Matches(list: list, ids: ids))
        guard data.count <= 1048576 else { throw DNError.invalidResponse }
        try prepareDirectory()
        try data.write(to: file, options: AudioStorage.write)
        let old = folders().filter { $0.lastPathComponent.hasPrefix("matches-") && $0.lastPathComponent != file.lastPathComponent }
        func modified(_ url: URL) -> Date {
            (try? url.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate) ?? .distantPast
        }
        for url in old.sorted(by: { modified($0) > modified($1) }).dropFirst(15) { try? files.removeItem(at: url) }
    }

    public func matches(_ list: DeviceList) -> [String] {
        let file = matchesFile(list)
        guard !closed, let size = try? length(file), (1...1048576).contains(size),
              let data = try? Data(contentsOf: file), let result = try? JSONDecoder().decode(Matches.self, from: data),
              result.list.valid, result.list.id == list.id, result.list.rules == list.rules,
              result.ids.count <= 10000, Set(result.ids).count == result.ids.count else { return [] }
        return result.ids
    }

    func store(_ track: Track, from temporary: URL, expected: Int64, automaticBudget: Int64? = nil,
               copySource: Bool = false, cached: Bool = false) throws -> SavedTrack {
        guard !closed, (1...Self.limit).contains(expected), try length(temporary) == expected else { throw DNError.invalidResponse }
        if let automaticBudget, expected > automaticBudget { throw DownloadLimit() }
        let ext = try fileExtension(temporary)
        let data = try JSONEncoder().encode(Record(track: track, bytes: expected, ext: ext))
        guard data.count <= 65536 else { throw DNError.invalidResponse }
        try prepareDirectory()
        let id = UUID().uuidString
        let staging = directory.appendingPathComponent(".saving-" + id)
        try files.createDirectory(at: staging, withIntermediateDirectories: false, attributes: AudioStorage.attributes(directory: true))
        defer { try? files.removeItem(at: staging) }
        let audio = staging.appendingPathComponent("audio." + ext)
        if copySource {
            let attributes = try files.attributesOfFileSystem(forPath: staging.path)
            guard let available = attributes[.systemFreeSize] as? NSNumber,
                  available.int64Value >= expected + 64 * 1024 * 1024 else { throw DownloadLimit() }
            try Task.checkCancellation()
            try files.copyItem(at: temporary, to: audio)
            guard try length(audio) == expected, try audio.resourceValues(forKeys: [.isSymbolicLinkKey]).isSymbolicLink == false
            else { throw DNError.invalidResponse }
        } else {
            try files.moveItem(at: temporary, to: audio)
        }
        // A move or copy may preserve the URLSession temporary file's original attributes.
        try files.setAttributes(AudioStorage.attributes(directory: false), ofItemAtPath: audio.path)
        try data.write(to: staging.appendingPathComponent("track.json"), options: AudioStorage.write)
        if cached { try Data().write(to: staging.appendingPathComponent("cached"), options: AudioStorage.write) }
        if automaticBudget != nil { try Data().write(to: staging.appendingPathComponent("automatic"), options: AudioStorage.write) }
        try Task.checkCancellation()
        let target = directory.appendingPathComponent("song-" + id)
        try files.moveItem(at: staging, to: target)
        return SavedTrack(track: track, file: target.appendingPathComponent("audio." + ext), bytes: expected, automatic: automaticBudget != nil, cached: cached)
    }

    public func download(session: DroppedNeedle.LibrarySession, track: Track, automaticBudget: Int64? = nil,
                         unmetered: Bool = false, quality: StreamQuality = StreamQuality(), opusSupported: Bool = true,
                         progress: @escaping @Sendable (Double) -> Void) async throws -> SavedTrack {
        let config = URLSessionConfiguration.ephemeral
        config.urlCache = nil
        config.httpCookieStorage = nil
        config.urlCredentialStorage = nil
        #if os(iOS)
        if unmetered {
            config.allowsCellularAccess = false
            config.allowsExpensiveNetworkAccess = false
            config.allowsConstrainedNetworkAccess = false
        }
        #endif
        return try await downloadWith(session: session, track: track, automaticBudget: automaticBudget,
                                      quality: quality, opusSupported: opusSupported) { request, converted in
            let delegate = Transfer(budget: automaticBudget, converted: converted, progress)
            let connection = URLSession(configuration: config, delegate: delegate, delegateQueue: nil)
            defer { connection.invalidateAndCancel() }
            do { return try await connection.download(for: request, delegate: delegate) }
            catch {
                if delegate.tooLarge { throw DownloadLimit() }
                throw error
            }
        }
    }

    func downloadWith(session: DroppedNeedle.LibrarySession, track: Track, automaticBudget: Int64?,
                      quality: StreamQuality, opusSupported: Bool,
                      fetch: @Sendable (URLRequest, Bool) async throws -> (URL, URLResponse)) async throws -> SavedTrack {
        try await retrieve(session: session, track: track, quality: quality, opusSupported: opusSupported, fetch: fetch) { url, expected in
            try store(track, from: url, expected: expected, automaticBudget: automaticBudget)
        }
    }

    func upcomingAudio(session: DroppedNeedle.LibrarySession, track: Track, profile: AheadProfile,
                       room: Int64, opusSupported: Bool) async throws -> CapturedAudio {
        let config = URLSessionConfiguration.ephemeral
        config.urlCache = nil
        config.httpCookieStorage = nil
        config.urlCredentialStorage = nil
        #if os(iOS)
        config.allowsCellularAccess = profile.cellular
        #endif
        let budget = min(room, Self.limit)
        guard budget > 0, profile.settings.valid, profile.settings.count > 0 else { throw DownloadLimit() }
        let start = ProcessInfo.processInfo.systemUptime
        let audio = try await retrieve(session: session, track: track, quality: profile.quality,
                                       opusSupported: opusSupported, fetch: { request, converted in
            let delegate = Transfer(budget: budget, converted: converted, pace: profile.settings) { _ in }
            let connection = URLSession(configuration: config, delegate: delegate, delegateQueue: nil)
            defer { connection.invalidateAndCancel() }
            return try await connection.download(for: request, delegate: delegate)
        }) { url, bytes in
            guard bytes <= budget, try length(url) == bytes else { throw DownloadLimit() }
            return try CapturedAudio(bytes: bytes, link: url)
        }
        // A short file can arrive in one callback. Pace the start of the next song too.
        let remaining = profile.settings.delay(bytes: audio.bytes, elapsed: ProcessInfo.processInfo.systemUptime - start)
        if remaining > 0 { try await Task.sleep(nanoseconds: UInt64(remaining * 1_000_000_000)) }
        return audio
    }

    private func retrieve<Result: Sendable>(session: DroppedNeedle.LibrarySession, track: Track,
                    quality: StreamQuality, opusSupported: Bool,
                    fetch: @Sendable (URLRequest, Bool) async throws -> (URL, URLResponse),
                    finish: (URL, Int64) throws -> Result) async throws -> Result {
        var profile = quality
        while true {
            try Task.checkCancellation()
            guard !closed else { throw CancellationError() }
            let request = try await session.downloadRequest(track, quality: profile, opusSupported: opusSupported)
            try Task.checkCancellation()
            let converted = profile.codec != .original
            let (url, response) = try await fetch(request, converted)
            defer { try? files.removeItem(at: url) }
            guard let http = response as? HTTPURLResponse else { throw DNError.invalidResponse }
            if http.statusCode == 401 { throw DNError.signedOut }
            if http.statusCode == 403 { throw DNError.denied }
            if converted && http.statusCode == 409 {
                // Recheck the download grant before falling back to the original once.
                profile = StreamQuality()
                continue
            }
            guard http.statusCode == 200, http.value(forHTTPHeaderField: "Content-Range") == nil,
                  (http.value(forHTTPHeaderField: "Content-Encoding") ?? "identity").lowercased() == "identity",
                  StreamRange.audio(http.mimeType)
            else { throw DNError.invalidResponse }
            // Only accept a missing size on a successfully completed conversion.
            var expected = response.expectedContentLength
            if converted && expected == NSURLSessionTransferSizeUnknown { expected = try length(url) }
            try Task.checkCancellation()
            guard !closed else { throw CancellationError() }
            return try finish(url, expected)
        }
    }

    // Keep the optional files inside the same account and song directory as the audio.
    private func companion(_ song: SavedTrack, _ name: String) throws -> URL {
        let folder = song.file.deletingLastPathComponent()
        guard !closed, folder.deletingLastPathComponent().path == directory.path,
              folder.lastPathComponent.hasPrefix("song-"), try length(song.file) == song.bytes
        else { throw DNError.invalidResponse }
        return folder.appendingPathComponent(name)
    }

    func refreshDetails(_ song: SavedTrack, updated: Track) throws {
        try Task.checkCancellation()
        let url = try companion(song, "track.json")
        guard updated.id == song.track.id, !updated.albumId.isEmpty,
              song.track.albumId.isEmpty || song.track.albumId == updated.albumId,
              (1...65536).contains(try length(url)) else { throw DNError.invalidResponse }
        let previous = try JSONDecoder().decode(Record.self, from: Data(contentsOf: url))
        guard previous.track == song.track, previous.bytes == song.bytes,
              song.file.lastPathComponent == "audio." + previous.ext else { throw DNError.invalidResponse }
        let data = try JSONEncoder().encode(Record(track: updated, bytes: song.bytes, ext: previous.ext))
        guard data.count <= 65536, try JSONDecoder().decode(Record.self, from: data).track == updated
        else { throw DNError.invalidResponse }
        try data.write(to: url, options: AudioStorage.write)
    }

    // One unsigned byte per shaped RMS bar, scoped to this copy of the audio.
    func saveWaveform(_ peaks: [Float], for song: SavedTrack) throws {
        guard peaks.count == 112, peaks.allSatisfy({ (0...1).contains($0) }) else { throw DNError.invalidResponse }
        let data = Data(peaks.map { UInt8(($0 * 255).rounded()) })
        try data.write(to: companion(song, "peaks-v2"), options: AudioStorage.write)
    }

    func savedWaveform(_ song: SavedTrack) -> [Float]? {
        guard let url = try? companion(song, "peaks-v2"), (try? length(url)) == 112,
              let data = try? Data(contentsOf: url), data.count == 112 else { return nil }
        return data.map { Float($0) / 255 }
    }

    func removeLyrics(_ song: SavedTrack) throws {
        try Task.checkCancellation()
        try files.removeItem(at: companion(song, "lyrics.json"))
    }

    func saveLyrics(_ lines: [LyricLine], for song: SavedTrack) throws {
        guard (1...10000).contains(lines.count) else { throw DNError.invalidResponse }
        let data = try JSONEncoder().encode(lines)
        guard data.count <= 524288 else { throw DNError.invalidResponse }
        try Task.checkCancellation()
        try data.write(to: companion(song, "lyrics.json"), options: AudioStorage.write)
    }

    func savedLyrics(_ song: SavedTrack) -> [LyricLine]? {
        guard let url = try? companion(song, "lyrics.json"),
              let size = try? length(url), (1...524288).contains(size),
              let data = try? Data(contentsOf: url),
              let lines = try? JSONDecoder().decode([LyricLine].self, from: data),
              (1...10000).contains(lines.count),
              lines.allSatisfy({ $0.start.map { (0...86400).contains($0) } ?? true }) else { return nil }
        return lines
    }

    func saveCover(_ data: Data, for song: SavedTrack) throws {
        guard (1...2097152).contains(data.count) else { throw DNError.invalidResponse }
        try Task.checkCancellation()
        try data.write(to: companion(song, "cover"), options: AudioStorage.write)
    }

    func savedCover(_ song: SavedTrack) -> Data? {
        guard let url = try? companion(song, "cover"), let size = try? length(url),
              (1...2097152).contains(size) else { return nil }
        return try? Data(contentsOf: url)
    }

    func shareCover(from song: SavedTrack, to target: SavedTrack) -> Bool {
        guard !song.track.albumId.isEmpty, song.track.albumId == target.track.albumId,
              let url = try? companion(song, "cover"), let size = try? length(url),
              (1...2097152).contains(size) else { return false }
        do {
            try files.linkItem(at: url, to: companion(target, "cover"))
            return true
        } catch { return false }
    }

    func makeManual(_ song: SavedTrack) throws {
        guard song.automatic || song.cached else { throw DNError.invalidResponse }
        try files.removeItem(at: companion(song, song.cached ? "cached" : "automatic"))
    }

    func promoteCache(_ song: SavedTrack) throws {
        guard song.cached, !song.automatic else { throw DNError.invalidResponse }
        try files.moveItem(at: companion(song, "cached"), to: companion(song, "automatic"))
    }

    func touchCache(_ song: SavedTrack) throws {
        guard song.cached else { return }
        try files.setAttributes([.modificationDate: Date()], ofItemAtPath: companion(song, "cached").path)
    }

    /// Only a complete capture may become a cache entry. Re-read policy and existing
    /// files here so a concurrent manual save, removal or sign-out always wins.
    func installCache(_ audio: CapturedAudio, track: Track, protected: Set<String>,
                      ahead: AheadProfile? = nil) throws -> [SavedTrack]? {
        try Task.checkCancellation()
        let index = try loadIndex()
        let enabled = ahead.map { profile in
            profile.settings.count > 0 && profile.settings == (profile.cellular ? index.policy.aheadCellular : index.policy.aheadWifi)
        } ?? index.policy.cachePlayback
        guard track.hasDownloadID, enabled, !index.excluded.contains(track.id),
              audio.bytes <= index.policy.cacheBytes else { return nil }
        let saved = scan()
        guard !saved.contains(where: { $0.track.id == track.id }) else { return nil }
        let targets = try evictions(saved, limit: index.policy.cacheBytes - audio.bytes, protected: protected)
        let added = try store(track, from: audio.url, expected: audio.bytes, cached: true)
        do {
            for row in targets { try remove(row) }
        } catch {
            try? remove(added)
            throw error
        }
        let gone = Set(targets.map { $0.track.id })
        return (saved.filter { !gone.contains($0.track.id) } + [added]).sorted {
            $0.track.title.localizedCaseInsensitiveCompare($1.track.title) == .orderedAscending
        }
    }

    private func evictions(_ saved: [SavedTrack], limit: Int64, protected: Set<String>) throws -> [SavedTrack] {
        let cached = saved.filter { $0.cached && !$0.automatic }
        var excess = cached.reduce(-limit) { $0 + $1.bytes }
        if excess <= 0 { return [] }
        let candidates = try cached.filter { !protected.contains($0.track.id) }.map { song in
            (song, try companion(song, "cached").resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate ?? .distantPast)
        }
        var result = [SavedTrack]()
        for (song, _) in candidates.sorted(by: { $0.1 < $1.1 }) where excess > 0 {
            result.append(song)
            excess -= song.bytes
        }
        guard excess <= 0 else { throw DownloadLimit() }
        return result
    }

    // Manual cleanup may make partial progress. New captures still require enough
    // space for the entire new file, even when some older entries are protected.
    @discardableResult
    func trimCache(limit: Int64, protected: Set<String> = []) throws -> Bool {
        guard !closed, limit >= 0 else { throw DNError.invalidResponse }
        let saved = scan()
        let reserved = saved.filter { $0.cached && protected.contains($0.track.id) }.reduce(Int64(0)) { $0 + $1.bytes }
        for row in try evictions(saved, limit: max(limit, reserved), protected: protected) { try remove(row) }
        return reserved <= limit
    }

    func removeAutomatic(_ song: SavedTrack) throws {
        guard song.automatic, files.fileExists(atPath: try companion(song, "automatic").path) else { throw DNError.invalidResponse }
        try remove(song)
    }

    // Use generated directory names so replaced downloads cannot inherit an old play.
    private var playedFile: URL { directory.appendingPathComponent("recent-downloads.json") }

    func savePlayed(_ songs: [String: SavedTrack], times: [String: Double]) throws -> Int {
        try Task.checkCancellation()
        guard !closed else { throw CancellationError() }
        let ordered = times.sorted { $0.value == $1.value ? $0.key < $1.key : $0.value > $1.value }
        let rows = try ordered.prefix(100).map { id, _ -> String in
            guard let song = songs[id], song.track.id == id else { throw DNError.invalidResponse }
            return try companion(song, "track.json").deletingLastPathComponent().lastPathComponent
        }
        if rows.isEmpty { try clearPlayed() }
        else {
            let data = try JSONEncoder().encode(rows)
            guard data.count <= 16384 else { throw DNError.invalidResponse }
            try data.write(to: playedFile, options: AudioStorage.write)
        }
        return rows.count
    }

    func loadPlayed(_ songs: [SavedTrack]) throws -> [String]? {
        guard !closed, files.fileExists(atPath: playedFile.path) else { return nil }
        guard (1...16384).contains(try length(playedFile)) else { throw DNError.invalidResponse }
        let rows = try JSONDecoder().decode([String].self, from: Data(contentsOf: playedFile))
        guard rows.count <= 100 else { throw DNError.invalidResponse }
        let names = Set(rows)
        var ids = [String: String]()
        // scan() already validated the audio. Never open a path read from this index.
        for song in songs {
            let folder = song.file.deletingLastPathComponent()
            let name = folder.lastPathComponent
            if names.contains(name), folder.deletingLastPathComponent().path == directory.path {
                ids[name] = song.track.id
            }
        }
        return rows.compactMap { ids.removeValue(forKey: $0) }
    }

    func clearPlayed() throws {
        guard !closed else { throw CancellationError() }
        if files.fileExists(atPath: playedFile.path) { try files.removeItem(at: playedFile) }
    }

    private var feedbackFile: URL { directory.appendingPathComponent("feedback.json") }
    private var ledger: FeedbackLedger?

    func loadFeedback() throws -> FeedbackLedger {
        guard !closed else { throw CancellationError() }
        if let ledger { return ledger }
        let result: FeedbackLedger
        if files.fileExists(atPath: feedbackFile.path) {
            guard (1...8388608).contains(try length(feedbackFile)) else { throw DNError.invalidResponse }
            result = try FeedbackLedger(data: Data(contentsOf: feedbackFile))
        } else { result = FeedbackLedger() }
        ledger = result
        return result
    }

    func updateFeedback(_ update: @Sendable (FeedbackLedger) throws -> FeedbackLedger) throws -> FeedbackLedger {
        let current = try loadFeedback()
        let next = try update(current)
        if next.generation != current.generation {
            let data = try next.encoded()
            guard data.count <= 8388608 else { throw DNError.invalidResponse }
            try prepareDirectory()
            try data.write(to: feedbackFile, options: AudioStorage.write)
            ledger = next
        }
        return next
    }

    private var unfinished: URL { directory.appendingPathComponent("manual-v1.json") }

    // The atomic song directory is the completion marker if the app exits before bookkeeping.
    func manualQueue(completed: Set<String>, adding: [Track] = []) throws -> [Track] {
        guard !closed else { throw CancellationError() }
        var previous = [Track]()
        if files.fileExists(atPath: unfinished.path) {
            guard (1...8388608).contains(try length(unfinished)) else { throw DNError.invalidResponse }
            previous = try JSONDecoder().decode([Track].self, from: Data(contentsOf: unfinished))
        }
        var seen = completed
        let remaining = (previous + adding).filter { seen.insert($0.id).inserted }
        guard remaining.count <= 10000, remaining.allSatisfy(\.hasDownloadID) else { throw DNError.invalidResponse }
        if remaining.isEmpty { try discardManualQueue() }
        else if remaining != previous {
            let data = try JSONEncoder().encode(remaining)
            guard data.count <= 8388608 else { throw DNError.invalidResponse }
            try prepareDirectory()
            try data.write(to: unfinished, options: AudioStorage.write)
        }
        return remaining
    }

    func discardManualQueue() throws {
        guard !closed else { throw CancellationError() }
        if files.fileExists(atPath: unfinished.path) { try files.removeItem(at: unfinished) }
    }

    private var indexFile: URL { directory.appendingPathComponent("collections.json") }
    func loadIndex() throws -> DownloadIndex {
        guard !closed else { throw CancellationError() }
        if !files.fileExists(atPath: indexFile.path) { return DownloadIndex() }
        guard (1...8388608).contains(try length(indexFile)) else { throw DNError.invalidResponse }
        let value = try JSONDecoder().decode(DownloadIndex.self, from: Data(contentsOf: indexFile))
        guard value.valid else { throw DNError.invalidResponse }
        return value
    }

    func saveIndex(_ index: DownloadIndex) throws {
        guard !closed else { throw DNError.invalidResponse }
        let data = try index.encodedForStorage()
        try prepareDirectory()
        try data.write(to: indexFile, options: AudioStorage.write)
    }

    public func remove(_ item: SavedTrack) throws {
        let folder = item.file.deletingLastPathComponent()
        guard !closed, folder.deletingLastPathComponent().path == directory.path,
              folder.lastPathComponent.hasPrefix("song-") else { throw DNError.invalidResponse }
        try files.removeItem(at: folder)
    }

    public func discardPartial() {
        for url in folders() where url.lastPathComponent.hasPrefix(".saving-") { try? files.removeItem(at: url) }
    }

    public func clear() throws {
        closed = true
        ledger = nil
        if files.fileExists(atPath: directory.path) { try files.removeItem(at: directory) }
    }
}

private final class Transfer: NSObject, URLSessionDownloadDelegate, @unchecked Sendable {
    private let progress: @Sendable (Double) -> Void
    private let converted: Bool
    private var lastPercent = -2 // URLSession's serial delegate queue
    private let budget: Int64?
    private let lock = NSLock()
    private var exceeded = false
    var tooLarge: Bool { lock.withLock { exceeded } }
    private let pace: ReadAhead
    private let start = ProcessInfo.processInfo.systemUptime
    init(budget: Int64?, converted: Bool, pace: ReadAhead = ReadAhead(), _ progress: @escaping @Sendable (Double) -> Void) {
        self.pace = pace
        self.converted = converted
        self.budget = budget
        self.progress = progress
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }

    func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask, didFinishDownloadingTo location: URL) {}

    func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask, didWriteData bytesWritten: Int64,
                    totalBytesWritten total: Int64, totalBytesExpectedToWrite expected: Int64) {
        if let response = downloadTask.response as? HTTPURLResponse, response.statusCode != 200 {
            if total > 65536 { downloadTask.cancel() }
            return
        }
        if let budget, expected > budget || total > budget {
            lock.withLock { exceeded = true }
            downloadTask.cancel()
            return
        }
        let wait = pace.delay(bytes: total, elapsed: ProcessInfo.processInfo.systemUptime - start)
        if wait > 0.05 && downloadTask.state == .running {
            downloadTask.suspend()
            DispatchQueue.global(qos: .utility).asyncAfter(deadline: .now() + wait) { [weak downloadTask] in
                if downloadTask?.state == .suspended { downloadTask?.resume() }
            }
        }
        if converted && expected == NSURLSessionTransferSizeUnknown {
            guard total <= OfflineLibrary.limit else { downloadTask.cancel(); return }
            if lastPercent != -1 { lastPercent = -1; progress(-1) }
            return
        }
        guard (1...OfflineLibrary.limit).contains(expected), total <= expected else {
            downloadTask.cancel()
            return
        }
        let percent = Int(100 * total / expected)
        if percent != lastPercent { lastPercent = percent; progress(Double(percent) / 100) }
    }
}

/// Read-only import from DeviceOffline. A review is scoped to one verified listener and exact source files.
public struct EarlierDownloads: Equatable, Sendable {
    fileprivate let folder: URL
    fileprivate let rows: [SavedTrack]
    fileprivate let jobs: [Track]
    public var pending: Int { jobs.count }
    public let queueUnavailable: Bool
    public let skipped: Int
    public var count: Int { rows.count }
    public var bytes: Int64 { rows.reduce(0) { $0 + $1.bytes } }
    public var automatic: Int { rows.filter(\.automatic).count }
}

extension OfflineLibrary {
    private func regularSource(_ url: URL) throws -> Int64 {
        guard try url.resourceValues(forKeys: [.isSymbolicLinkKey]).isSymbolicLink == false else {
            throw DNError.invalidResponse
        }
        return try length(url)
    }

    private func earlierIndex(owner: String) throws -> (URL, [String: Any]?) {
        guard !closed, owner.utf8.count == 64, owner.utf8.allSatisfy({ (48...57).contains($0) || (97...102).contains($0) })
        else { throw DNError.invalidResponse }
        let root = directory.deletingLastPathComponent().resolvingSymlinksInPath()
        let folder = root.appendingPathComponent("DNOffline", isDirectory: true).appendingPathComponent(owner, isDirectory: true)
        let index = folder.appendingPathComponent("library.json")
        guard files.fileExists(atPath: index.path) else { return (folder, nil) }
        guard folder.resolvingSymlinksInPath().path == folder.path, try regularSource(index) <= 32 * 1024 * 1024,
              let json = try JSONSerialization.jsonObject(with: Data(contentsOf: index)) as? [String: Any],
              json["rows"] is [String: Any] else { throw DNError.invalidResponse }
        return (folder, json)
    }

    func earlierRules(owner: String, filters: [FilteredSection]) throws -> EarlierDownloadRules? {
        guard let json = try earlierIndex(owner: owner).1 else { return nil }
        return try EarlierDownloadRules.read(owner: owner, index: json, filters: filters)
    }

    func inspectEarlier(owner: String, excluded: Set<String>, queued: Set<String> = []) throws -> EarlierDownloads {
        let (folder, json) = try earlierIndex(owner: owner)
        guard let entries = json?["rows"] as? [String: Any] else {
            return EarlierDownloads(folder: folder, rows: [], jobs: [], queueUnavailable: false, skipped: 0)
        }
        var rows = [SavedTrack](), skipped = 0
        for (id, value) in entries where !excluded.contains(id) {
            try Task.checkCancellation()
            if (value as? [String: Any])?["origin"] as? String == "cached" { continue }
            guard let item = value as? [String: Any], let origin = item["origin"] as? String,
                  origin == "downloaded" || origin == "automatic",
                  let name = item["name"] as? String, name.utf8.count <= 45,
                  name.range(of: #"^[a-fA-F0-9-]{36}\.[a-zA-Z0-9]{1,8}$"#, options: .regularExpression) != nil,
                  UUID(uuidString: String(name.prefix(36))) != nil,
                  let bytes = item["bytes"] as? Int64, (1...Self.limit).contains(bytes),
                  let metadata = item["track"] as? [String: Any],
                  let track = try? Track.earlierDownload(metadata), track.id == id else { skipped += 1; continue }
            let file = folder.appendingPathComponent(name)
            guard (try? regularSource(file)) == bytes, (try? fileExtension(file)) != nil else { skipped += 1; continue }
            rows.append(SavedTrack(track: track, file: file, bytes: bytes, automatic: origin == "automatic"))
        }
        var seen = excluded.union(queued).union(rows.map { $0.track.id })
        var jobs = [Track]()
        var unavailable = false
        if let manual = json?["manual"] {
            if let items = (manual as? [String: Any])?["jobs"] as? [Any] {
                for item in items {
                    try Task.checkCancellation()
                    guard let metadata = (item as? [String: Any])?["track"] as? [String: Any],
                          let track = try? Track.earlierDownload(metadata) else { skipped += 1; continue }
                    if seen.insert(track.id).inserted { jobs.append(track) }
                    if jobs.count > 10000 { jobs.removeAll(); unavailable = true; break }
                }
            } else { unavailable = true }
        }
        return EarlierDownloads(folder: folder, rows: rows.sorted { $0.track.id < $1.track.id },
                                jobs: jobs, queueUnavailable: unavailable, skipped: skipped)
    }

    // Each sidecar belongs to the UUID-named audio in this verified account directory.
    private func earlierData(_ row: SavedTrack, _ suffix: String, limit: Int64) -> Data? {
        let url = row.file.appendingPathExtension(suffix)
        guard let size = try? regularSource(url), (1...limit).contains(size),
              let data = try? Data(contentsOf: url), data.count == size else { return nil }
        return data
    }

    private func earlierCover(_ row: SavedTrack) -> Data? {
        guard let raw = earlierData(row, "artwork", limit: 1048640),
              let text = String(data: raw, encoding: .utf8), let comma = text.firstIndex(of: ","),
              ["data:image/jpeg;base64", "data:image/png;base64", "data:image/webp;base64", "data:image/avif;base64"]
                .contains(String(text[..<comma])),
              let data = Data(base64Encoded: String(text[text.index(after: comma)...])), !data.isEmpty else { return nil }
        #if canImport(ImageIO)
        guard let source = CGImageSourceCreateWithData(data as CFData, nil),
              let properties = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
              let width = properties[kCGImagePropertyPixelWidth] as? Int, (1...4096).contains(width),
              let height = properties[kCGImagePropertyPixelHeight] as? Int, (1...4096).contains(height) else { return nil }
        #else
        guard data.starts(with: [137,80,78,71,13,10,26,10]) || data.starts(with: [255,216,255]) ||
              data.starts(with: "RIFF".utf8) && data.dropFirst(8).starts(with: "WEBP".utf8) ||
              data.dropFirst(4).starts(with: "ftypavif".utf8) else { return nil }
        #endif
        return data
    }

    private func copyExtras(_ row: SavedTrack, to saved: SavedTrack) {
        if let data = earlierData(row, "lyrics", limit: 262144),
           let lines = try? LyricLine.decoded(data), !lines.isEmpty { try? saveLyrics(lines, for: saved) }
        if let data = earlierData(row, "peaks", limit: 8192),
           let peaks = try? JSONDecoder().decode([Float].self, from: data) { try? saveWaveform(peaks, for: saved) }
        if let cover = earlierCover(row) { try? saveCover(cover, for: saved) }
    }

    func importEarlier(_ plan: EarlierDownloads, includePending: Bool = false, progress: @Sendable (Track, Int) -> Void) throws {
        for (index, row) in plan.rows.enumerated() {
            try Task.checkCancellation()
            guard plan.folder.resolvingSymlinksInPath().path == plan.folder.path,
                  try regularSource(row.file) == row.bytes else { throw DNError.invalidResponse }
            progress(row.track, plan.count - index)
            let saved = try store(row.track, from: row.file, expected: row.bytes, copySource: true)
            copyExtras(row, to: saved)
        }
        try Task.checkCancellation()
        if includePending && !plan.jobs.isEmpty {
            _ = try manualQueue(completed: Set(scan().map { $0.track.id }), adding: plan.jobs)
        }
    }
}
