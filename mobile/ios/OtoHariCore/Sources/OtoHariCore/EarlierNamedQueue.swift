import Foundation

public typealias EarlierNamedReader = @MainActor @Sendable (Data, String) async throws -> String

/// 1.8 saved queues index the unshuffled occurrences, even when the same song appears twice.
public struct EarlierNamedQueue: Sendable, Equatable {
    public let item: QueueName
    public let snapshot: QueueSnapshot

    private static func valid(_ item: QueueName) -> Bool {
        (1...QueueSnapshot.restoreLimit).contains(item.count) && (1...100).contains(item.name.utf16.count)
            && item.name == item.name.trimmingCharacters(in: .whitespacesAndNewlines)
            && item.name.rangeOfCharacter(from: .controlCharacters) == nil
    }

    static func names(_ text: String) throws -> [QueueName] {
        guard text.utf8.count <= QueueSnapshot.maxBytes else { throw DNError.invalidResponse }
        let rows = try JSONDecoder().decode([QueueName].self, from: Data(text.utf8))
        guard rows.count <= 10000, rows.allSatisfy(valid), Set(rows.map(\.id)).count == rows.count
        else { throw DNError.invalidResponse }
        return rows.sorted { ($0.name.lowercased(), $0.id.uuidString) < ($1.name.lowercased(), $1.id.uuidString) }
    }

    private struct Record: Decodable {
        let item: QueueName
        let ids: [String]
        let cursor: Int
        let position: Int64
        let order: [Int]?
        let priority: [Int]
        let `repeat`: String
    }

    static func decode(_ text: String, expected: QueueName) throws -> Self {
        guard text.utf8.count <= QueueSnapshot.maxBytes else { throw DNError.invalidResponse }
        let data = Data(text.utf8)
        let row = try JSONDecoder().decode(Record.self, from: data)
        let ids = row.ids
        guard valid(row.item), row.item == expected, ids.count == expected.count,
              ids.indices.contains(row.cursor), (0...604800000).contains(row.position),
              let mode = ["off", "one", "all"].firstIndex(of: row.repeat),
              let object = try JSONSerialization.jsonObject(with: data) as? [String: Any],
              object["order"] != nil, let songs = object["songs"] as? [[String: Any]],
              (1...ids.count).contains(songs.count) else { throw DNError.invalidResponse }
        var catalog = [String: Track]()
        for song in songs {
            try Task.checkCancellation()
            let track = try Track.earlierDownload(song)
            guard track.id.range(of: #"^[a-zA-Z0-9_-]{1,128}\z"#, options: .regularExpression) != nil,
                  catalog.updateValue(track, forKey: track.id) == nil else { throw DNError.invalidResponse }
        }
        let order = row.order ?? Array(ids.indices)
        guard Set(ids) == Set(catalog.keys), order.count == ids.count, Set(order) == Set(ids.indices),
              let index = order.firstIndex(of: row.cursor), row.priority.count <= ids.count,
              row.priority.allSatisfy({ ids.indices.contains($0) }) else { throw DNError.invalidResponse }
        let tracks = try order.map { raw -> Track in
            guard let song = catalog[ids[raw]] else { throw DNError.invalidResponse }
            return song
        }
        var inverse = Array(repeating: 0, count: ids.count)
        for (slot, raw) in order.enumerated() { inverse[raw] = slot }
        let picks = Set(row.priority)
        let ranks = try UpcomingOrder(earlier: ids.count, original: row.order == nil ? nil : inverse,
                                      priority: picks.map { inverse[$0] }, current: index)
        let queue = QueueSnapshot(tracks: tracks, index: index, offsetMs: row.position, repeatMode: mode,
                                  next: nil, order: ranks.snapshot)
        guard queue.encoded(named: true) != nil else { throw DNError.invalidResponse }
        return Self(item: expected, snapshot: queue)
    }
}
