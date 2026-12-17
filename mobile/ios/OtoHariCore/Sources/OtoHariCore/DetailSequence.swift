import Foundation

/// Snapshot of one visible shelf. Only a complete library result can follow its parent cursor.
public struct DetailSequence: Sendable {
    public struct Request: Sendable {
        public let id = UUID()
        public let cursor: String
        public let automatic: Bool
    }
    private var entries: [(index: Int, pin: Pin)]
    private var sourceSize: Int
    private var consumed = Set<String>()
    public private(set) var request: Request?
    public private(set) var position: Int

    public init?(_ selected: Pin, pins: [Pin], source: BrowseSource? = nil, picks: [Pick] = [], cursor: String? = nil) {
        guard selected.kind == .artist || selected.kind == .album else { return nil }
        var seen = Set<String>()
        let matches = pins.enumerated().compactMap { index, pin -> (index: Int, pin: Pin)? in
            guard pin.kind == selected.kind, seen.insert(pin.id).inserted else { return nil }
            return (index, pin)
        }
        guard let index = matches.firstIndex(where: { $0.pin.id == selected.id }) else { return nil }
        if let source, let cursor, pins.count == picks.count,
           zip(pins, picks).allSatisfy({ $0.kind == selected.kind && $0.id == $1.pin.id }) {
            let paged = source.detail == nil ? [.albums, .artists, .added].contains(source.destination)
                : source.artistCollections && source.artistSection != .related
            if paged { request = Request(cursor: cursor, automatic: true) }
        }
        guard matches.count > 1 || request != nil else { return nil }
        sourceSize = pins.count
        entries = matches
        position = index
    }

    public var count: Int { entries.count }
    public var current: Pin { entries[position].pin }
    public var sourceIndex: Int { entries[position].index }
    public var previous: Pin? { moved(-1)?.current }
    public var next: Pin? { moved(1)?.current }
    public var nearEnd: Bool { position >= count - 3 }

    public func moved(_ step: Int) -> Self? {
        guard (step == -1 || step == 1), entries.indices.contains(position + step) else { return nil }
        var copy = self
        copy.position += step
        return copy
    }

    /// Apply to the latest position, even if the listener moved during the read.
    public func extending(_ origin: Request, page: BrowsePage) -> (run: Self, fresh: [Pick])? {
        guard origin.id == request?.id else { return nil }
        var copy = self
        copy.consumed.insert(origin.cursor)
        var seen = Set(entries.map { $0.pin.id })
        let fresh = page.picks.filter { $0.pin.kind == current.kind && seen.insert($0.pin.id).inserted }
        for pick in fresh {
            copy.entries.append((copy.sourceSize, pick.pin))
            copy.sourceSize += 1
        }
        // Pause after a sparse batch instead of repeatedly scanning a filtered discography.
        copy.request = nil
        if let cursor = page.next, !copy.consumed.contains(cursor) {
            copy.request = Request(cursor: cursor, automatic: !fresh.isEmpty)
        }
        return (copy, fresh)
    }
}
