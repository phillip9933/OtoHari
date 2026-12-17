import Foundation

/// Use loaded row positions so repeated playlist tracks remain independent choices.
public struct TrackSelection: Sendable {
    public let rows: [Track]
    private var positions = IndexSet()

    public init(_ rows: [Track], start: Int? = nil) {
        self.rows = rows
        if let start, rows.indices.contains(start) { positions.insert(start) }
    }

    public var count: Int { positions.count }
    public func contains(_ index: Int) -> Bool { positions.contains(index) }
    public mutating func toggle(_ index: Int) {
        guard rows.indices.contains(index) else { return }
        if contains(index) { positions.remove(index) } else { positions.insert(index) }
    }
    public mutating func all() { positions = IndexSet(integersIn: rows.indices) }
    public mutating func clear() { positions.removeAll() }
    public func selected() -> [Track] { positions.map { rows[$0] } }
}
