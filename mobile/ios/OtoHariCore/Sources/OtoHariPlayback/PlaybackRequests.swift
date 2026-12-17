import Foundation

/// User-initiated queue replacements can finish out of order. Only the latest
/// choice may commit, once, within the same visible TV session. This is
/// independent of the queue revision so ongoing playback and paging survive.
struct PlaybackRequests {
    private var pending: UUID?
    private(set) var away = false
    private var advance: UUID?

    // A manual Next at the loaded edge joins the existing refill. It can advance
    // just once, and only from the occurrence that was visible when pressed.
    mutating func requestNextPage(occurrence: UUID) {
        if !away { pending = nil; advance = occurrence }
    }

    mutating func takeNextPage(occurrence: UUID, stillLast: Bool) -> Bool {
        defer { advance = nil }
        return stillLast && advance == occurrence
    }

    mutating func cancelNextPage() { advance = nil }

    mutating func begin() -> UUID {
        let id = UUID()
        if !away { pending = id; advance = nil }
        return id
    }

    mutating func accept(_ id: UUID) -> Bool {
        guard pending == id else { return false }
        pending = nil
        return true
    }

    mutating func cancel() { pending = nil; advance = nil }

    mutating func leave() {
        away = true
        cancel()
    }

    mutating func enter() { away = false }
}
