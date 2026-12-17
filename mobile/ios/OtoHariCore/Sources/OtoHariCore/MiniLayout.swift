import Foundation

public enum MiniButton: String, CaseIterable, Codable, Sendable {
    case none, previous, next, queue
    public var title: String { rawValue.capitalized }
}

public enum MiniText: String, CaseIterable, Codable, Sendable {
    case artist, album, both = "artist-album", hidden
    public var title: String { self == .both ? "Artist and album" : rawValue.capitalized }

    public func display(artist: String, album: String) -> String {
        switch self {
        case .artist: return artist
        case .album: return album
        case .both: return [artist, album].filter { !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }.joined(separator: " · ")
        case .hidden: return ""
        }
    }
}

public struct MiniLayout: Equatable, Codable, Sendable {
    public var artwork = true
    public var secondary = MiniText.artist
    public var progress = false
    public private(set) var before = MiniButton.none
    public private(set) var after = MiniButton.next
    public init() {}

    public mutating func place(left: Bool, button: MiniButton) {
        if button != .none && button == (left ? after : before) {
            (before, after) = (after, before)
        } else if left { before = button }
        else { after = button }
    }

    public func encode() throws -> Data { try JSONEncoder().encode(self) }

    public init(saved: Data?) {
        self = saved.flatMap { try? JSONDecoder().decode(Self.self, from: $0) } ?? Self()
    }

    // Decode each field independently so an unknown option cannot discard the others.
    public init(from decoder: Decoder) throws {
        let row = try decoder.container(keyedBy: CodingKeys.self)
        artwork = (try? row.decode(Bool.self, forKey: .artwork)) ?? true
        progress = (try? row.decode(Bool.self, forKey: .progress)) ?? false
        secondary = (try? row.decode(MiniText.self, forKey: .secondary)) ?? .artist
        before = (try? row.decode(MiniButton.self, forKey: .before)) ?? .none
        after = (try? row.decode(MiniButton.self, forKey: .after)) ?? .next
        if before == after { after = .none }
    }
}
