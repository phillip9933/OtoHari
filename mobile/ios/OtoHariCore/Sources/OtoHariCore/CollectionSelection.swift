import Foundation

public extension Pin {
    var selectableCollection: Bool {
        switch kind {
        case .artist, .album, .genre, .playlist, .smart, .localSmart: return true
        default: return false
        }
    }
}

public enum CollectionIssue: Error, Equatable {
    case empty(String), limit
}

/// A snapshot of the visible collections. Preserve tap order and repeated tracks across releases.
public struct CollectionSelection: Sendable {
    public let rows: [Pin]
    private var selected: [Int] = []
    private var positions = IndexSet()

    public init?(_ picks: [Pick], start: Pin? = nil) {
        var seen = Set<String>()
        rows = picks.map(\.pin).filter { $0.selectableCollection && seen.insert($0.id).inserted }
        guard !rows.isEmpty else { return nil }
        if let start {
            guard let index = rows.firstIndex(where: { $0.id == start.id }) else { return nil }
            toggle(index)
        }
    }

    public var count: Int { selected.count }
    public var first: Int? { selected.first }
    public func contains(_ i: Int) -> Bool { positions.contains(i) }
    public mutating func toggle(_ i: Int) {
        guard rows.indices.contains(i) else { return }
        if contains(i) {
            positions.remove(i)
            selected.removeAll { $0 == i }
        } else {
            positions.insert(i)
            selected.append(i)
        }
    }

    public mutating func all() {
        positions = IndexSet(integersIn: rows.indices)
        selected = Array(rows.indices)
    }

    private init(rows: [Pin]) {
        self.rows = rows
        self.positions = IndexSet(integersIn: rows.indices)
        self.selected = Array(rows.indices)
    }

    /// Shuffle collection order while preserving each collection's internal track order.
    public func shuffledAll() -> Self {
        Self(rows: rows.shuffled())
    }

    public mutating func clear() {
        positions.removeAll()
        selected.removeAll()
    }

    public func review(_ session: DroppedNeedle.LibrarySession, layout: HomeLayout) async throws -> TrackSelection {
        try await review { pin, cursor in
            if pin.kind == .localSmart {
                guard let list = layout.smart.first(where: { $0.pin.id == pin.id }) else { throw DNError.invalidResponse }
                return TrackPage(items: try await session.resolveSmart(rules: list.rules), next: nil)
            }
            return try await session.open(pin, cursor: cursor)
        }
    }

    // A failed page, empty item or cancellation must never enqueue a partial selection.
    func review(_ load: (Pin, String?) async throws -> TrackPage) async throws -> TrackSelection {
        guard !selected.isEmpty else { throw DNError.invalidResponse }
        var songs = [Track]()
        var pages = 0
        for i in selected {
            let item = rows[i]
            let start = songs.count
            var cursors = Set<String>()
            var cursor: String?
            repeat {
                try Task.checkCancellation()
                pages += 1
                guard pages <= 500 else { throw CollectionIssue.limit }
                let page = try await load(item, cursor)
                try Task.checkCancellation()
                guard page.items.count <= 10_000 - songs.count else { throw CollectionIssue.limit }
                songs += page.items
                cursor = page.next
                if let cursor, cursor.isEmpty || !cursors.insert(cursor).inserted { throw DNError.invalidResponse }
            } while cursor != nil
            guard songs.count > start else { throw CollectionIssue.empty(item.title) }
        }
        var result = TrackSelection(songs)
        result.all()
        return result
    }
}
