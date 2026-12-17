import Foundation

/// Files are immutable per snapshot and serialized on the player's archive worker.
struct SmartQueueFiles {
    let root: URL
    private let fm = FileManager.default
    static let limit = 512 * 1024
    // 100 immutable pages plus two small markers per snapshot. Reserve the
    // maximum up front so concurrent stages cannot exhaust the store mid-queue.
    private static let maxSnapshots = (256 * 1024 * 1024) / (100 * limit + 10)
    var hasRoom: (URL, Int64) -> Bool = OfflineFiles.hasDiskRoom(at:for:)
    private var full: Error { OfflineFiles.Failure("Free up space to prepare this play queue.") }
    private var invalid: Error { OfflineFiles.Failure("The saved queue page is invalid or incomplete.") }
    private func directory(_ id: String) throws -> URL {
        guard let uuid = UUID(uuidString: id), uuid.uuidString.lowercased() == id else { throw invalid }
        return root.appendingPathComponent(id, isDirectory: true)
    }
    private func check(_ start: Int, _ total: Int) throws {
        guard (1...10_000).contains(total), (0..<total).contains(start), start % 100 == 0 else { throw invalid }
    }
    private func write(_ data: Data, _ file: URL) throws {
        #if os(iOS)
        try data.write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        #else
        try data.write(to: file, options: .atomic)
        #endif
    }
    private func boundedRead(_ url: URL, limit: Int = Self.limit) throws -> Data {
        guard let size = try url.resourceValues(forKeys: [.fileSizeKey]).fileSize, size > 0, size <= limit else { throw invalid }
        return try Data(contentsOf: url)
    }
    func stage(id: String, start: Int, total: Int, tracks: [OfflineFiles.Track], retaining: Set<String>) throws {
        try check(start, total)
        guard tracks.count == min(100, total - start) else { throw invalid }
        let folder = try directory(id)
        let encoder = JSONEncoder(); encoder.outputFormatting = .sortedKeys
        let data = try encoder.encode(tracks)
        guard data.count <= Self.limit else { throw invalid }
        let totalFile = folder.appendingPathComponent("total"), count = Data(String(total).utf8)
        if start == 0 && !fm.fileExists(atPath: folder.path) {
            try fm.createDirectory(at: root, withIntermediateDirectories: true)
            func modified(_ folder: URL) -> Date {
                (try? folder.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate) ?? .distantPast
            }
            let others = try fm.contentsOfDirectory(at: root, includingPropertiesForKeys: [.contentModificationDateKey])
                .filter { !retaining.contains($0.lastPathComponent) && UUID(uuidString: $0.lastPathComponent) != nil }
                .sorted { modified($0) > modified($1) }
            for orphan in others.dropFirst(1) { try fm.removeItem(at: orphan) }
            let snapshots = try fm.contentsOfDirectory(atPath: root.path).filter { UUID(uuidString: $0) != nil }
            guard snapshots.count < Self.maxSnapshots else { throw full }
            try fm.createDirectory(at: folder, withIntermediateDirectories: false)
        }
        let target = folder.appendingPathComponent(String(start))
        if !fm.fileExists(atPath: target.path) && !hasRoom(root, Int64(data.count + 10)) {
            if start == 0 && !fm.fileExists(atPath: totalFile.path) { try? fm.removeItem(at: folder) }
            throw full
        }
        if start == 0 && !fm.fileExists(atPath: totalFile.path) { try write(count, totalFile) }
        guard try boundedRead(totalFile, limit: 5) == count,
              start == 0 || fm.fileExists(atPath: folder.appendingPathComponent(String(start - 100)).path) else { throw invalid }
        if fm.fileExists(atPath: target.path) {
            guard try boundedRead(target) == data else { throw invalid }
        } else { try write(data, target) }
        let marker = folder.appendingPathComponent("complete")
        if start + tracks.count == total && !fm.fileExists(atPath: marker.path) {
            guard hasRoom(root, Int64(count.count)) else { throw full }
            try write(count, marker)
        }
    }
    func requireComplete(_ id: String, total: Int) throws {
        try check(0, total)
        guard try boundedRead(directory(id).appendingPathComponent("complete"), limit: 5) == Data(String(total).utf8) else { throw invalid }
    }
    func page(id: String, start: Int, total: Int) throws -> [OfflineFiles.Track] {
        try check(start, total)
        let url = try directory(id).appendingPathComponent(String(start))
        let tracks = try JSONDecoder().decode([OfflineFiles.Track].self, from: boundedRead(url))
        guard tracks.count == min(100, total - start) else { throw invalid }
        return tracks
    }
    func window(_ cursor: LibraryContinuation, from first: Int, count: Int) throws -> [OfflineFiles.Track] {
        guard let id = cursor.smartSnapshot, (1...100).contains(count), first >= 0,
              first <= cursor.total - count else { throw invalid }
        try requireComplete(id, total: cursor.total)
        let order = try cursor.ranks()
        let ranks = (first..<first + count).map { order?[$0] ?? $0 }
        var rows = [Int: OfflineFiles.Track]()
        // A shuffled window can reference 100 different pages; release each page before decoding another.
        for (pageStart, indices) in Dictionary(grouping: ranks, by: { $0 / 100 * 100 }) {
            let page = try page(id: id, start: pageStart, total: cursor.total)
            for index in indices {
                var row = page[index % 100]; row.smartIndex = index; rows[index] = row
            }
        }
        return try ranks.map { guard let row = rows[$0] else { throw invalid }; return row }
    }
    func discard(_ id: String, retaining: Set<String>) throws {
        let folder = try directory(id)
        guard !retaining.contains(id), fm.fileExists(atPath: folder.path) else { return }
        try fm.removeItem(at: folder)
    }

    func erase() throws {
        if fm.fileExists(atPath: root.path) { try fm.removeItem(at: root) }
    }
}
