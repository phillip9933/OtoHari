import Foundation

/// Read-only conversion of the shipping phone's PlaybackArchive. Only the loaded
/// tracks cross over. Never carry a media address, paging token or autoplay state.
public struct EarlierQueue: Equatable, Sendable {
    public let previous: Bool
    private let revision: UUID
    public let snapshot: QueueSnapshot
    public let window: Bool
    public var name: String { previous ? "Previous play queue" : "Earlier play queue" }
    public var current: Track { snapshot.tracks[snapshot.index] }

    private struct Cursor: Decodable {
        let revision: UUID
        let index: Int
        let position: Double
        let repeatMode: String
        var repeatValue: Int? { ["off", "one", "all"].firstIndex(of: repeatMode) }
        func valid(_ count: Int) -> Bool {
            (0..<count).contains(index) && position.isFinite && (0...604800).contains(position) && repeatValue != nil
        }
    }
    private struct Order: Decodable {
        let original: [Int]?
        let priority: [Int]
    }

    static func read(root: URL, scope: String) throws -> [Self] {
        guard scope.range(of: #"^[a-f0-9]{64}\z"#, options: .regularExpression) != nil else { throw DNError.invalidResponse }
        let folder = root.resolvingSymlinksInPath().appendingPathComponent("DNPlayback", isDirectory: true)
            .appendingPathComponent(scope, isDirectory: true)
        let file = folder.appendingPathComponent("queue.json")
        guard FileManager.default.fileExists(atPath: file.path) else { return [] }
        func bytes(_ url: URL, limit: Int) throws -> Data {
            let info = try url.resourceValues(forKeys: [.isRegularFileKey, .fileSizeKey])
            guard url.resolvingSymlinksInPath().path == url.path, info.isRegularFile == true,
                  let size = info.fileSize, (1...limit).contains(size) else { throw DNError.invalidResponse }
            let handle = try FileHandle(forReadingFrom: url)
            defer { try? handle.close() }
            guard let data = try handle.read(upToCount: size + 1), data.count == size else { throw DNError.invalidResponse }
            return data
        }
        let data = try bytes(file, limit: 3_145_728)
        guard let row = try JSONSerialization.jsonObject(with: data) as? [String: Any] else { throw DNError.invalidResponse }
        let latest = try? JSONDecoder().decode(Cursor.self, from: bytes(folder.appendingPathComponent("cursor.json"), limit: 4096))
        var results = [Self]()
        if let active = try? convert(row, latest: latest, previous: false) { results.append(active) }
        if let undo = row["previous"] as? [String: Any], let record = try? convert(undo, latest: nil, previous: true) {
            results.append(record)
        }
        return results
    }

    private static func convert(_ row: [String: Any], latest: Cursor?, previous: Bool) throws -> Self {
        guard let rows = row["tracks"] as? [[String: Any]], (1...QueueSnapshot.restoreLimit).contains(rows.count),
              let base = row["cursor"] as? [String: Any] else { throw DNError.invalidResponse }
        var cursor = try JSONDecoder().decode(Cursor.self, from: JSONSerialization.data(withJSONObject: base))
        if let latest, latest.revision == cursor.revision, latest.valid(rows.count) { cursor = latest }
        guard cursor.valid(rows.count), let mode = cursor.repeatValue else { throw DNError.invalidResponse }
        let tracks = try rows.map { metadata -> Track in
            try Task.checkCancellation()
            let track = try Track.earlierDownload(metadata)
            guard !track.id.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
                  track.id.rangeOfCharacter(from: .controlCharacters) == nil,
                  let path = metadata["streamUrl"] as? String,
                  let url = URLComponents(string: path), url.scheme == nil, url.host == nil,
                  url.path == "/api/v3/stream/local/" + track.id else { throw DNError.invalidResponse }
            return track
        }
        var order: UpcomingOrder?
        if let value = row["order"] {
            guard let saved = value as? [String: Any] else { throw DNError.invalidResponse }
            let old = try JSONDecoder().decode(Order.self, from: JSONSerialization.data(withJSONObject: saved))
            order = try UpcomingOrder(earlier: tracks.count, original: old.original, priority: old.priority, current: cursor.index).snapshot
        }
        let snapshot = QueueSnapshot(tracks: tracks, index: cursor.index,
            offsetMs: Int64((cursor.position * 1000).rounded()), repeatMode: mode, next: nil, order: order)
        guard snapshot.encoded(named: true) != nil else { throw DNError.invalidResponse }
        return Self(previous: previous, revision: cursor.revision, snapshot: snapshot, window: row["continuation"] != nil)
    }
}
