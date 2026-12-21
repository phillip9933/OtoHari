import Foundation

/// Displayed positions include the playing prefix and unavailable playlist entries.
public struct MoveRange: Sendable {
    public let number, first, last: Int
    private(set) var offset = 0

    public func shifted(_ start: Int) -> Self {
        Self(number: number + start, first: first + start, last: last + start, offset: start)
    }

    /// A window offset alone does not restrict moves to upcoming tracks.
    public var startsAfterCurrent: Bool { first > offset + 1 }

    public func displayedPosition(_ index: Int) -> Int { index + 1 + offset }

    /// Keep draft positions one-based, including played rows and unavailable entries.
    public func step(_ text: String, by delta: Int) -> String {
        let from = index(text).map { displayedPosition($0) } ?? number
        return String(from + min(last - from, max(first - from, delta)))
    }

    /// The old destination follows a song moved up and precedes a song moved down.
    public func preview(_ text: String, language: AppLanguage, entry: (Int) -> String) -> String? {
        guard let to = index(text) else { return nil }
        return language[displayedPosition(to) < number ? .placeBefore : .placeAfter] + " · " + entry(to)
    }

    public func index(_ text: String) -> Int? {
        let digits = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard digits.utf8.count <= String(last).count, digits.utf8.allSatisfy({ (48...57).contains($0) }),
              let value = Int(digits), (first...last).contains(value), value != number else { return nil }
        return value - 1 - offset
    }
}

public extension PlaylistDocument {
    func moves(_ row: PlaylistEntry) -> MoveRange? {
        guard canEdit, entries.count > 1, entries.indices.contains(row.position), entries[row.position] == row else { return nil }
        return MoveRange(number: row.position + 1, first: 1, last: entries.count)
    }
}

/// A drag belongs to one displayed list revision. No song or account data is transferred.
public struct RowDrag: Codable, Sendable {
    public let scope: UUID
    public let index: Int

    public init(scope: UUID, index: Int) {
        self.scope = scope
        self.index = index
    }

    public static func source(_ items: [Self], scope: UUID, target: Int, editable: Range<Int>) -> Int? {
        guard items.count == 1, let item = items.first, item.scope == scope,
              editable.contains(item.index), editable.contains(target), item.index != target else { return nil }
        return item.index
    }
}
