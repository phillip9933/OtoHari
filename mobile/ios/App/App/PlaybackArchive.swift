import Foundation

/// The catalogue and cursor carry the same revision. A partially updated cursor
/// can never move an older playlist, even across a process restart.
final class PlaybackArchive {
    struct Cursor: Codable {
        var revision: UUID, index: Int, position: Double, repeatMode: String
    }
    struct Previous: Codable {
        let tracks: [OfflineFiles.Track], cursor: Cursor, continuation: LibraryContinuation?
        let order: PlayerQueueOrder.Saved?, playing: Bool
    }
    struct Record: Codable {
        let tracks: [OfflineFiles.Track]
        var cursor: Cursor
        var continuation: LibraryContinuation?
        var order: PlayerQueueOrder.Saved?
        var previous: Previous?
    }
    struct Prepared {
        let data: Data, revision: UUID, keepsPrevious: Bool
    }
    static let maxBytes = 3_145_728
    let smartFiles: SmartQueueFiles
    private let queueURL: URL, cursorURL: URL
    private let files = FileManager.default
    init(folder: URL) throws {
        try files.createDirectory(at: folder, withIntermediateDirectories: true)
        smartFiles = SmartQueueFiles(root: folder.appendingPathComponent("smart", isDirectory: true))
        queueURL = folder.appendingPathComponent("queue.json")
        cursorURL = folder.appendingPathComponent("cursor.json")
    }
    private static func valid(_ cursor: Cursor, count: Int) -> Bool {
        return cursor.index >= 0 && cursor.index < count && cursor.position.isFinite && cursor.position >= 0 &&
            ["one", "all", "off"].contains(cursor.repeatMode)
    }
    /// Persist the typed catalogue whitelist and only relative DN resource paths.
    private static func safe(_ input: OfflineFiles.Track) throws -> OfflineFiles.Track {
        var track = input
        guard !track.id.isEmpty, track.id != ".", track.id != "..", !track.id.contains("/"), !track.id.contains("\\"),
              let stream = URLComponents(string: track.streamUrl), stream.scheme == nil, stream.host == nil,
              stream.path == "/api/v3/stream/local/" + track.id else { throw OfflineFiles.Failure("Invalid saved track.") }
        track.streamUrl = stream.percentEncodedPath
        if let art = track.artworkUrl, let url = URLComponents(string: art), url.scheme == nil, url.host == nil,
           url.path.hasPrefix("/api/v3/"), !url.path.split(separator: "/").contains("..") {
            let size = url.queryItems?.first { $0.name == "size" }?.value.flatMap(Int.init)
            track.artworkUrl = url.percentEncodedPath
            if let size, (1...9999).contains(size) { track.artworkUrl = url.percentEncodedPath + "?size=" + String(size) }
        } else { track.artworkUrl = nil }
        return track
    }
    private static func checked(_ tracks: [OfflineFiles.Track], _ cursor: Cursor, _ continuation: LibraryContinuation?,
                         _ order: PlayerQueueOrder.Saved?) throws -> [OfflineFiles.Track] {
        guard valid(cursor, count: tracks.count) else { throw OfflineFiles.Failure("Invalid saved queue.") }
        let extras = Set(order?.extras ?? [])
        try continuation?.validate(window: tracks.indices.filter { !extras.contains($0) }.map { tracks[$0].id })
        return try tracks.map(safe)
    }
    private static func checkedPrevious(_ previous: Previous) throws -> Previous {
        return Previous(tracks: try checked(previous.tracks, previous.cursor, previous.continuation, previous.order),
                        cursor: previous.cursor, continuation: previous.continuation, order: previous.order, playing: previous.playing)
    }
    static func prepare(_ tracks: [OfflineFiles.Track], cursor: Cursor, continuation: LibraryContinuation? = nil,
                        order: PlayerQueueOrder.Saved? = nil, previous: Previous? = nil) throws -> Prepared {
        var record = Record(tracks: try checked(tracks, cursor, continuation, order), cursor: cursor,
                            continuation: continuation, order: order, previous: nil)
        let encoder = JSONEncoder()
        if let previous, let undo = try? checkedPrevious(previous) {
            record.previous = undo
            let withUndo = try encoder.encode(record)
            if withUndo.count <= maxBytes { return Prepared(data: withUndo, revision: cursor.revision, keepsPrevious: true) }
            record.previous = nil
        }
        let current = try encoder.encode(record)
        guard current.count <= maxBytes else { throw OfflineFiles.Failure("The queue is too large to save on this iPhone.", code: "QUEUE_TOO_LARGE") }
        return Prepared(data: current, revision: cursor.revision, keepsPrevious: false)
    }
    func write(_ record: Prepared) throws { try write(record.data, to: queueURL) }

    // Write the large payload off the UI thread. Only the final same-directory
    // rename runs alongside the player's generation check and in-memory commit.
    final class Replacement {
        private let pending: URL, destination: URL
        private var committed = false

        fileprivate init(_ record: Prepared, archive: PlaybackArchive) throws {
            destination = archive.queueURL
            pending = destination.deletingLastPathComponent()
                .appendingPathComponent(".queue-" + UUID().uuidString)
            try archive.write(record.data, to: pending)
        }

        func commit() throws {
            guard !committed, rename(pending.path, destination.path) == 0 else {
                throw OfflineFiles.Failure("Could not save the queue on this iPhone.")
            }
            committed = true
        }

        deinit {
            if !committed { try? FileManager.default.removeItem(at: pending) }
        }
    }

    func stageReplacement(_ prepared: Prepared) throws -> Replacement {
        try Replacement(prepared, archive: self)
    }
    func save(_ tracks: [OfflineFiles.Track], cursor: Cursor, continuation: LibraryContinuation? = nil,
              order: PlayerQueueOrder.Saved? = nil, previous: Previous? = nil) throws {
        try write(Self.prepare(tracks, cursor: cursor, continuation: continuation, order: order, previous: previous))
    }
    func checkpoint(_ cursor: Cursor) throws {
        guard cursor.position.isFinite, cursor.position >= 0 else { return }
        try write(JSONEncoder().encode(cursor), to: cursorURL)
    }
    private func write(_ data: Data, to url: URL) throws {
        #if os(iOS)
        try data.write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        #else
        try data.write(to: url, options: .atomic)
        #endif
    }
    func load() throws -> Record? {
        guard try OfflineIndex.exists(queueURL) else { return nil }
        guard let size = try queueURL.resourceValues(forKeys: [.fileSizeKey]).fileSize, size <= Self.maxBytes else { throw OfflineFiles.Failure("Invalid saved queue.") }
        var record = try JSONDecoder().decode(Record.self, from: Data(contentsOf: queueURL))
        record = Record(tracks: try Self.checked(record.tracks, record.cursor, record.continuation, record.order),
                        cursor: record.cursor, continuation: record.continuation, order: record.order,
                        previous: record.previous.flatMap { try? Self.checkedPrevious($0) })
        if let data = try? Data(contentsOf: cursorURL), let cursor = try? JSONDecoder().decode(Cursor.self, from: data),
           cursor.revision == record.cursor.revision && Self.valid(cursor, count: record.tracks.count) { record.cursor = cursor }
        return record
    }
    // The web view may miss the acknowledgement of a successful activation.
    // Protect both the live queue and the last durable queue, including Undo.
    func discardStage(_ id: String, retaining live: Set<String>) throws {
        var keep = live
        if let saved = try load() {
            keep.formUnion([saved.continuation?.smartSnapshot,
                            saved.previous?.continuation?.smartSnapshot].compactMap { $0 })
        }
        try smartFiles.discard(id, retaining: keep)
    }

    func erase() throws {
        try smartFiles.erase()
        for url in [queueURL, cursorURL] where files.fileExists(atPath: url.path) { try files.removeItem(at: url) }
    }
}

struct PlaybackSleep {
    private(set) var endsAt: Double?, track: UUID?
    private(set) var remaining = 0, finishLast = false
    mutating func minutes(_ n: Int, now: Double, finishLast: Bool = false) throws {
        guard (1...240).contains(n) else { throw OfflineFiles.Failure("Choose a timer from 1 to 240 minutes.") }
        cancel(); endsAt = now + Double(n) * 60_000; self.finishLast = finishLast
    }
    mutating func after(_ id: UUID, count: Int = 1) { cancel(); track = id; remaining = count }
    mutating func cancel() { endsAt = nil; track = nil; remaining = 0; finishLast = false }
    mutating func finishCurrent(now: Double, track id: UUID?) -> Bool {
        guard finishLast, let id, let endsAt, now >= endsAt else { return false }
        after(id); return true
    }
    mutating func expire(now: Double) -> Bool {
        guard let deadline = endsAt, now >= deadline else { return false }
        cancel(); return true
    }
    mutating func reachedEnd(_ id: UUID) -> Bool {
        guard track == id else { return false }
        if remaining > 1 { remaining -= 1; track = nil; return false }
        cancel(); return true
    }
    mutating func moved(to id: UUID?) {
        if let track, track != id { cancel() }
        else if remaining > 0 { track = id }
    }
    var state: [String: Any]? {
        if let endsAt { return ["mode": "minutes", "endsAt": endsAt, "finishTrack": finishLast] }
        return remaining == 0 ? nil : ["mode": "track", "remaining": remaining]
    }
}

/// Limit retries across replacement AVPlayerItems for the same play of a track.
struct PlaybackReconnect {
    private var occurrence: UUID?, attempts = 0
    func delay(for id: UUID) -> TimeInterval? {
        let delays: [TimeInterval] = [1, 2, 4]
        let used = occurrence == id ? attempts : 0
        return used < delays.count ? delays[used] : nil
    }

    mutating func started(_ id: UUID) {
        attempts = occurrence == id ? attempts + 1 : 1
        occurrence = id
    }

    static func recoverable(_ error: Error?) -> Bool {
        var cause = error as NSError?
        for _ in 0..<5 {
            guard let current = cause else { return false }
            if current.domain == NSURLErrorDomain {
                switch URLError.Code(rawValue: current.code) {
                case .networkConnectionLost, .notConnectedToInternet, .timedOut, .cannotFindHost,
                     .cannotConnectToHost, .dnsLookupFailed: return true
                default: return false
                }
            }
            cause = current.userInfo[NSUnderlyingErrorKey] as? NSError
        }
        return false
    }
}

/// Tracks the listener's request across audio session interruptions and asynchronous item changes.
struct PlaybackIntent {
    enum Permission { case play, hold, timerExpired }
    private(set) var requested = false, interrupted = false
    var sleep = PlaybackSleep()
    var canPlay: Bool { requested && !interrupted }

    // Only a newly requested Play that successfully activated the audio session can supersede a missing end.
    mutating func userActivated() { requested = true; interrupted = false }
    mutating func pause() { requested = false }
    mutating func beginInterruption() { interrupted = true }
    mutating func endInterruption(recommended: Bool, now: Double) -> Permission {
        guard interrupted else { return .hold }
        interrupted = false
        if !recommended { pause() }
        return permission(now: now)
    }
    mutating func permission(now: Double) -> Permission {
        if sleep.expire(now: now) { pause(); return .timerExpired }
        return canPlay ? .play : .hold
    }
    mutating func reachedEnd(_ track: UUID) -> Bool {
        guard sleep.reachedEnd(track) else { return false }
        pause(); return true
    }
}
