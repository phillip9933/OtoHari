import Foundation

public enum FeedbackField: String, Codable, Sendable { case favorite, rating }
public enum FeedbackState: String, Codable, Sendable { case waiting, blocked, confirmed }
public struct FeedbackRejected: Error {}

/// A missing target asks for an explicit choice in the song menu.
public struct PlaybackMark: Sendable {
    public let id: String
    public let field: FeedbackField
    public let value: Int?
    public let state: FeedbackState?

    public init(id: String, field: FeedbackField, value: Int?, state: FeedbackState? = nil) {
        self.id = id
        self.field = field
        self.value = value
        self.state = state
    }

    public func target(current: String?, star: Int? = nil) -> Int? {
        guard current == id, let value, state != .blocked else { return nil }
        if field == .favorite { return value == 1 ? 0 : 1 }
        guard let star, (1...5).contains(star) else { return nil }
        return star == value ? 0 : star
    }

    public func label(_ star: Int?) -> String {
        if state == .blocked { return "Review declined changes" }
        if field == .favorite {
            guard let value else { return "Choose favorite status" }
            return value == 1 ? "Remove favorite" : "Add to favorites"
        }
        guard let star, let value else { return "Rate song" }
        if star == value { return "Clear rating" }
        return star == 1 ? "Rate 1 star" : "Rate \(star) stars"
    }
}
public struct SongEdit: Codable, Equatable, Sendable {
    public let id: String
    public let field: FeedbackField
    public let value: Int
    public fileprivate(set) var state: FeedbackState
    public let revision: UUID

    fileprivate var valid: Bool {
        validID(id) && id.utf8.count <= 512 && !id.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty &&
            (0...(field == .rating ? 5 : 1)).contains(value)
    }
}

/// A late read or write can only replace the exact field revision it started with.
public struct FeedbackLedger: Sendable {
    private struct Key: Hashable, Sendable { let id: String; let field: FeedbackField }
    private struct Archive: Codable { let version: Int; let rows: [SongEdit] }
    private var entries = [Key: SongEdit]()
    public private(set) var generation = 0
    public init() {}

    public subscript(_ id: String, _ field: FeedbackField) -> SongEdit? { entries[Key(id: id, field: field)] }
    public var outstanding: [SongEdit] { entries.values.filter { $0.state != .confirmed } }
    public func batch(manual: Bool) -> [SongEdit] {
        outstanding.filter { manual || $0.state == .waiting }
    }
    public func summary(_ id: String) -> String {
        var parts = [String]()
        if self[id, .favorite]?.value == 1 { parts.append("♥") }
        if let stars = self[id, .rating]?.value, stars > 0 { parts.append(String(repeating: "★", count: stars)) }
        return parts.joined(separator: "  ")
    }

    private func replacing(_ edit: SongEdit) throws -> Self {
        guard edit.valid else { throw DNError.invalidResponse }
        var next = self
        next.entries[Key(id: edit.id, field: edit.field)] = edit
        guard next.entries.count <= 20000 else { throw DNError.invalidResponse }
        next.generation += 1
        return next
    }

    public func editing(_ id: String, _ field: FeedbackField, _ value: Int) throws -> Self {
        try replacing(SongEdit(id: id, field: field, value: value, state: .waiting, revision: UUID()))
    }

    public func observed(_ id: String, _ field: FeedbackField, _ value: Int, before: SongEdit?) throws -> Self {
        guard self[id, field] == before, before == nil || before?.state == .confirmed && before?.value != value else { return self }
        return try replacing(SongEdit(id: id, field: field, value: value, state: .confirmed, revision: UUID()))
    }

    // Only merge a complete favorites list. The automatic source is truncated to 25.
    public func refreshed(before: Self, ratings: [String: Int], favorites: Set<String>) throws -> Self {
        var next = self
        for (id, stars) in ratings {
            for field in [FeedbackField.rating, .favorite] {
                let key = Key(id: id, field: field)
                let old = entries[key]
                guard old == before[id, field], old == nil || old?.state == .confirmed else { continue }
                let value = field == .rating ? stars : (favorites.contains(id) ? 1 : 0)
                if old?.value == value { continue }
                let edit = SongEdit(id: id, field: field, value: value, state: .confirmed, revision: UUID())
                guard edit.valid else { throw DNError.invalidResponse }
                next.entries[key] = edit
                next.generation = generation + 1
            }
        }
        guard next.entries.count <= 20000 else { throw DNError.invalidResponse }
        return next
    }

    public func settled(_ edit: SongEdit, accepted: Bool) throws -> Self {
        guard self[edit.id, edit.field] == edit, edit.state != .confirmed else { return self }
        var updated = edit
        updated.state = accepted ? .confirmed : .blocked
        return try replacing(updated)
    }

    public func encoded() throws -> Data {
        try JSONEncoder().encode(Archive(version: 1, rows: Array(entries.values)))
    }

    public init(data: Data) throws {
        let archive = try JSONDecoder().decode(Archive.self, from: data)
        guard archive.version == 1, archive.rows.count <= 20000 else { throw DNError.invalidResponse }
        for edit in archive.rows {
            let key = Key(id: edit.id, field: edit.field)
            guard edit.valid, entries[key] == nil else { throw DNError.invalidResponse }
            entries[key] = edit
        }
    }
}
