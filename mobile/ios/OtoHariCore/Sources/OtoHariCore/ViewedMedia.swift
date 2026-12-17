import Foundation
#if canImport(CryptoKit)
import CryptoKit
#endif

/// In-memory artwork never crosses a sign-in or a switch into offline mode.
package struct QueueCoverKey: Hashable {
    private let scope: UUID
    private let album: String
    package let offline: Bool

    package init?(_ session: DroppedNeedle.LibrarySession, album: String, online: Bool) {
        guard validID(album), album.utf16.count <= 256 else { return nil }
        self.album = album
        scope = session.sessionScope
        offline = session.offlineOnly || !online
    }
}

public enum ViewedKind: String, CaseIterable, Sendable {
    case artwork = "Artwork", lyrics = "Lyrics"
    public var limits: [Int] { self == .artwork ? [0, 32, 64, 128, 256, 512, 1024, 2048, 4096] : [0, 2, 8, 32] }
    var defaultMiB: Int { self == .artwork ? 64 : 8 }
    var maxItem: Int { self == .artwork ? 4 << 20 : 512 << 10 }

    func accepts(_ data: Data) -> Bool {
        guard !data.isEmpty, data.count <= maxItem else { return false }
        if self == .lyrics {
            guard let row = try? JSONSerialization.jsonObject(with: data) as? Row else { return false }
            return row["text"] is String || row["lines"] is [Row]
        }
        guard data.count >= 12 else { return false }
        return data.starts(with: [255, 216, 255]) || data.starts(with: [137, 80, 78, 71, 13, 10, 26, 10]) ||
            data.starts(with: "GIF87a".utf8) || data.starts(with: "GIF89a".utf8) ||
            (data.starts(with: "RIFF".utf8) && data.dropFirst(8).starts(with: "WEBP".utf8))
    }
}

public struct ViewedUsage: Sendable {
    public let limitMiB: Int
    public let bytes: Int
    public let count: Int
}

/// Per remembered sign-in. Keep fetch time in the file and use modification time for eviction.
public actor ViewedMedia {
    private let root: URL
    private let preference: String
    private let digest: @Sendable (String) -> String
    private let now: @Sendable () -> Int64
    private let files = FileManager.default
    private var closed = false
    // Separate from the ticket epoch, which also rotates during normal cache eviction.
    private var artworkConfiguration = UUID()
    func artworkRevision() -> UUID? {
        guard !closed, bucket(.artwork).limit > 0 else { return nil }
        return artworkConfiguration
    }

    private var buckets = [ViewedKind: Bucket]()
    private final class Bucket {
        var epoch = 0
        var sequence = 0
        // Include 404s so an older success cannot restore a deleted item.
        var completed = [URL: Int]()
        func invalidate() { epoch += 1; completed.removeAll() }
        var limit: Int
        var total = 0
        var entries = [URL: (size: Int, last: Date)]()
        init(_ limit: Int) { self.limit = limit }
        func drop(_ url: URL) {
            total -= entries.removeValue(forKey: url)?.size ?? 0
            try? FileManager.default.removeItem(at: url)
        }
        func trim() {
            guard total > limit * 1048576 || entries.count > 8192 else { return }
            for (url, _) in entries.sorted(by: { $0.value.last < $1.value.last }) {
                if total <= limit * 1048576 && entries.count <= 8192 { break }
                drop(url)
            }
        }
    }

    #if canImport(CryptoKit)
    package init(directory: URL) {
        self.init(directory: directory, digest: { key in
            SHA256.hash(data: Data(key.utf8)).map { String(format: "%02x", $0) }.joined()
        })
    }
    #endif
    init(directory: URL, digest: @escaping @Sendable (String) -> String,
         now: @escaping @Sendable () -> Int64 = { Int64(Date().timeIntervalSince1970) }) {
        root = directory
        preference = "viewed-v1." + directory.lastPathComponent + "."
        self.digest = digest
        self.now = now
    }

    private func directory(_ kind: ViewedKind) -> URL { root.appendingPathComponent(kind.rawValue, isDirectory: true) }
    private func bucket(_ kind: ViewedKind) -> Bucket {
        if let b = buckets[kind] { return b }
        let value = UserDefaults.standard.object(forKey: preference + kind.rawValue) as? Int ?? kind.defaultMiB
        let b = Bucket(kind.limits.contains(value) ? value : kind.defaultMiB)
        let keys: Set<URLResourceKey> = [.fileSizeKey, .contentModificationDateKey, .isRegularFileKey]
        for url in (try? files.contentsOfDirectory(at: directory(kind), includingPropertiesForKeys: Array(keys))) ?? [] {
            let name = url.lastPathComponent
            guard name.count == 64, name.allSatisfy(\.isHexDigit),
                  let info = try? url.resourceValues(forKeys: keys), info.isRegularFile == true,
                  let size = info.fileSize, (9...kind.maxItem + 8).contains(size) else {
                try? files.removeItem(at: url)
                continue
            }
            b.entries[url] = (size, info.contentModificationDate ?? .distantPast)
            b.total += size
        }
        b.trim()
        buckets[kind] = b
        return b
    }
    public func usage(_ kind: ViewedKind) -> ViewedUsage {
        guard !closed else { return .init(limitMiB: 0, bytes: 0, count: 0) }
        let b = bucket(kind)
        for url in b.entries.keys where !files.fileExists(atPath: url.path) { b.drop(url) }
        return .init(limitMiB: b.limit, bytes: b.total, count: b.entries.count)
    }
    public func configure(_ kind: ViewedKind, limitMiB: Int, clear: Bool = false) throws {
        guard !closed, kind.limits.contains(limitMiB) else { return }
        let b = bucket(kind)
        b.invalidate()
        if kind == .artwork { artworkConfiguration = UUID() }
        b.limit = limitMiB
        UserDefaults.standard.set(limitMiB, forKey: preference + kind.rawValue)
        if clear || limitMiB == 0 {
            b.total = 0
            b.entries.removeAll()
            if files.fileExists(atPath: directory(kind).path) { try files.removeItem(at: directory(kind)) }
        } else { b.trim() }
    }
    public func forget() {
        closed = true
        buckets.removeAll()
        try? files.removeItem(at: root)
        for kind in ViewedKind.allCases { UserDefaults.standard.removeObject(forKey: preference + kind.rawValue) }
    }

    struct Ticket: Sendable {
        let kind: ViewedKind
        let file: URL
        let epoch: Int
        let sequence: Int
        let data: Data?
        let fresh: Bool
    }
    func lookup(_ kind: ViewedKind, _ key: String, readExisting: Bool = true) -> Ticket? {
        guard !closed else { return nil }
        let b = bucket(kind)
        guard b.limit > 0 else { return nil }
        b.sequence += 1
        let name = digest(key)
        guard name.count == 64 && name.allSatisfy(\.isHexDigit) else { return nil }
        let url = directory(kind).appendingPathComponent(name, isDirectory: false)
        if readExisting, let entry = b.entries[url] {
            if let handle = try? FileHandle(forReadingFrom: url) {
                defer { try? handle.close() }
                if let raw = try? handle.read(upToCount: entry.size + 1), raw.count == entry.size {
                    let stamp = raw.prefix(8).reduce(Int64(0)) { ($0 << 8) | Int64($1) }
                    let data = Data(raw.dropFirst(8))
                    if stamp >= 0 && kind.accepts(data) {
                        let time = Date()
                        try? files.setAttributes([.modificationDate: time], ofItemAtPath: url.path)
                        b.entries[url]?.last = time
                        let current = now()
                        return Ticket(kind: kind, file: url, epoch: b.epoch, sequence: b.sequence, data: data,
                                      fresh: stamp <= current && stamp > current - 604800)
                    }
                }
            }
            b.drop(url)
        }
        return Ticket(kind: kind, file: url, epoch: b.epoch, sequence: b.sequence, data: nil, fresh: false)
    }
    @discardableResult func store(_ ticket: Ticket, _ data: Data?) -> Bool {
        guard !closed, !Task.isCancelled, let b = buckets[ticket.kind], b.limit > 0, b.epoch == ticket.epoch else { return false }
        guard (b.completed[ticket.file] ?? 0) < ticket.sequence else { return false }
        if b.completed.count >= 8192 { b.invalidate() }
        b.completed[ticket.file] = ticket.sequence
        guard let data else { b.drop(ticket.file); return false }
        guard ticket.kind.accepts(data) else { return false }
        do {
            try files.createDirectory(at: directory(ticket.kind), withIntermediateDirectories: true)
            var raw = withUnsafeBytes(of: now().bigEndian) { Data($0) }
            raw.append(data)
            try raw.write(to: ticket.file, options: .atomic)
            b.total += raw.count - (b.entries.updateValue((raw.count, Date()), forKey: ticket.file)?.size ?? 0)
            b.trim()
            return b.entries[ticket.file] != nil
        } catch { return false }
    }
}

extension DroppedNeedle.LibrarySession {
    func viewed(_ kind: ViewedKind, _ key: String, refresh: Bool = false, fetch: () async throws -> Reply) async throws -> Reply {
        guard let cache = viewedMedia, let ticket = await cache.lookup(kind, key) else { return try await fetch() }
        try Task.checkCancellation()
        let cached = ticket.data.map { Reply(status: 200, data: $0) }
        if let cached, offlineOnly || (ticket.fresh && !refresh) { return cached }
        // An explicit lyric refresh must report failure while the view keeps its current sheet.
        let fallback = refresh && kind == .lyrics ? nil : cached
        let response: Reply
        do { response = try await fetch() }
        catch let error as URLError {
            try Task.checkCancellation()
            guard let fallback, [.notConnectedToInternet, .timedOut, .cannotFindHost, .cannotConnectToHost,
                               .dnsLookupFailed, .networkConnectionLost].contains(error.code) else { throw error }
            return fallback
        }
        try Task.checkCancellation()
        switch response.status {
        case 200: await cache.store(ticket, response.data)
        case 404: await cache.store(ticket, nil)
        case 500...599: if let fallback { return fallback }
        default: break
        }
        return response
    }

    func image(_ path: String, cache: Bool = true, refresh: Bool = false) async throws -> Reply {
        var url = request(path, query: [.init(name: "size", value: "500")])
        if refresh { url.setValue("no-cache", forHTTPHeaderField: "Cache-Control") }
        if !cache { return try await client.fetch(url, 2_097_152) }
        return try await viewed(.artwork, path, refresh: refresh) { try await client.fetch(url, 2_097_152) }
    }

    public func cachedArtwork(_ album: String, artist: Pin?, tile: String?) async -> Data? {
        guard let cache = viewedMedia else { return nil }
        if let tile, let path = CollectionArt.path(tile) { return await cache.lookup(.artwork, path)?.data }
        if let artist {
            if let id = artist.radioID.flatMap(UUID.init(uuidString:)),
               let data = await cache.lookup(.artwork, "covers/artist/" + id.uuidString.lowercased())?.data { return data }
            return await cache.lookup(.artwork, "library/artists/" + artist.key + "/artwork")?.data
        }
        return await cache.lookup(.artwork, "covers/album/" + album)?.data
    }
}
