import Foundation

/// Only these display fields travel to the companion. Never encode a Pin.
struct CompanionBrowse {
    enum Kind: String, Codable { case album, playlist, smart }
    struct Item: Codable, Equatable {
        let title: String
        let kind: Kind
    }
    private struct Snapshot: Codable {
        let ticket: UUID
        let items: [Item]
    }
    fileprivate struct Command: Codable {
        let ticket: UUID
        let index: Int
    }
    private let snapshot: Snapshot
    var items: [Item] { snapshot.items }

    // Reject obvious non-display strings before truncation, including signed links.
    fileprivate static func title(_ raw: String) -> String? {
        guard raw.utf8.count <= 512, raw.rangeOfCharacter(from: .controlCharacters) == nil,
              raw.range(of: #"(?i)(://|www\.|@|(?:token|password|api[ _-]?key)\s*[:=]|bearer\s|[a-z0-9_-]{32,})"#,
                        options: .regularExpression) == nil,
              raw.range(of: #"(?i)(^|\s)(?:[a-z0-9_-]+\.)+[a-z]{2,}(?:[/?:#]|\s|$)|(?:[0-9]{1,3}\.){3}[0-9]{1,3}"#,
                        options: .regularExpression) == nil else { return nil }
        var result = ""
        for char in raw.trimmingCharacters(in: .whitespacesAndNewlines) {
            if result.utf8.count + char.utf8.count > 80 { break }
            result.append(char)
        }
        result = result.trimmingCharacters(in: .whitespaces)
        return result.isEmpty ? nil : result
    }

    fileprivate static func encode(ticket: UUID, items: [Item]) throws -> Data {
        try JSONEncoder().encode(Snapshot(ticket: ticket, items: items))
    }

    init?(_ bytes: Data) {
        guard bytes.count <= 4096, let value = try? JSONDecoder().decode(Snapshot.self, from: bytes),
              value.items.count <= 12,
              value.items.allSatisfy({ Self.title($0.title) == $0.title }) else { return nil }
        snapshot = value
    }

    func command(at index: Int) -> Data? {
        guard items.indices.contains(index) else { return nil }
        return try? JSONEncoder().encode(Command(ticket: snapshot.ticket, index: index))
    }

    func contains(_ command: Data) -> Bool {
        guard let value = Self.decodeCommand(command) else { return false }
        return value.ticket == snapshot.ticket && items.indices.contains(value.index)
    }

    fileprivate static func decodeCommand(_ bytes: Data) -> Command? {
        // Accept either key order, but reject duplicate keys, floating point and extra fields.
        guard bytes.count <= 128, let text = String(data: bytes, encoding: .utf8) else { return nil }
        let ticket = #""ticket"\s*:\s*"[a-fA-F0-9-]{36}""#
        let index = #""index"\s*:\s*(?:[0-9]|1[01])"#
        let pattern = #"^\s*\{\s*(?:"# + ticket + #"\s*,\s*"# + index + "|" + index + #"\s*,\s*"# + ticket + #")\s*\}\s*$"#
        guard text.range(of: pattern, options: .regularExpression) != nil else { return nil }
        return try? JSONDecoder().decode(Command.self, from: bytes)
    }
}

#if !os(watchOS)
/// One instance per phone bridge. Start a fresh login even for the same account.
@MainActor
final class PhoneBrowse<Selection> {
    struct Candidate {
        let identity: String
        let kind: CompanionBrowse.Kind
        let title: String
        let selection: Selection
    }
    private var login: UUID?
    private var live: (ticket: UUID, deadline: ContinuousClock.Instant, rows: [Selection])?
    private var pending: UUID?

    func startLogin() -> UUID {
        logout()
        let fresh = UUID()
        login = fresh
        return fresh
    }

    func logout() {
        login = nil
        live = nil
        pending = nil
    }

    func publish(login expected: UUID, pins: [Candidate], recent: [Candidate],
                 now: ContinuousClock.Instant = .now) throws -> Data? {
        guard login == expected else { return nil }
        live = nil
        pending = nil
        var seen = Set<String>()
        var items = [CompanionBrowse.Item]()
        var rows = [Selection]()
        for row in pins.prefix(64) + recent.prefix(64) {
            guard !row.identity.isEmpty, let title = CompanionBrowse.title(row.title),
                  seen.insert(row.identity).inserted else { continue }
            items.append(.init(title: title, kind: row.kind))
            rows.append(row.selection)
            if rows.count == 12 { break }
        }
        let ticket = UUID()
        let data = try CompanionBrowse.encode(ticket: ticket, items: items)
        guard data.count <= 4096 else { return nil }
        live = (ticket, now.advanced(by: .seconds(120)), rows)
        return data
    }

    /// Never play inside load. A new login or snapshot can arrive while it awaits.
    func choose<Music>(_ command: Data, login expected: UUID,
                       now: () -> ContinuousClock.Instant = { .now },
                       load: @MainActor (Selection) async throws -> Music,
                       play: @MainActor (Music) -> Void) async throws -> Bool {
        guard login == expected, let current = live, now() < current.deadline,
              let choice = CompanionBrowse.decodeCommand(command),
              choice.ticket == current.ticket, current.rows.indices.contains(choice.index) else { return false }
        live = nil
        pending = current.ticket
        defer { if pending == current.ticket { pending = nil } }
        try Task.checkCancellation()
        let music = try await load(current.rows[choice.index])
        try Task.checkCancellation()
        guard login == expected, pending == current.ticket, now() < current.deadline else { return false }
        play(music)
        return true
    }
}
#endif
