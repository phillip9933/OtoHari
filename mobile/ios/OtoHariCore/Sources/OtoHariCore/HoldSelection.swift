import Foundation

/// Ordered selection of loaded row positions. Two occurrences of one song are distinct.
/// Each drag replays against its own initial snapshot so reversing restores prior picks.
public struct HoldSelection: Equatable, Sendable {
    public private(set) var order: [Int] = []
    private var selected = IndexSet()
    private var prior: [Int] = []
    private var origin: Int?
    private var skipped = IndexSet()

    /// Mixed search pages can contain direct songs, stations and repeated collection cards.
    /// Retain the visible indices so drag hit testing never selects an invisible entry.
    public mutating func useCollections(_ picks: [Pick]) {
        var ids = Set<String>()
        skipped = IndexSet(picks.indices.filter {
            let pin = picks[$0].pin
            return !pin.selectableCollection || !ids.insert(pin.id).inserted
        })
        order.removeAll { skipped.contains($0) }
        selected = IndexSet(order)
        end()
    }

    public init() {}

    public func contains(_ row: Int) -> Bool { selected.contains(row) }

    public mutating func selectLoaded(_ count: Int) {
        end()
        order += (0..<count).filter { !skipped.contains($0) && !selected.contains($0) }
        selected = IndexSet(order)
    }

    public mutating func begin(_ row: Int) {
        guard !skipped.contains(row) else { end(); return }
        prior = order
        origin = row
        extend(to: row)
    }

    public mutating func extend(to row: Int) {
        guard let origin else { return }
        let range = min(row, origin)...max(row, origin)
        selected = IndexSet(prior)
        if selected.contains(origin) {
            order = prior.filter { !range.contains($0) }
            selected.remove(integersIn: range)
        } else {
            order = prior + stride(from: origin, through: row, by: row < origin ? -1 : 1).filter {
                !skipped.contains($0) && !selected.contains($0)
            }
            selected = IndexSet(order)
        }
    }

    public mutating func end() {
        prior = []
        origin = nil
    }
}
