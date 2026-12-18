import Foundation

package enum JournalError: Error { case signingOut, unavailable }

/// One device-only Keychain value. Pending sessions are available only for revocation.
package struct SessionJournal {
    private static let maxItems = 16
    private static let lifetime: TimeInterval = 30 * 24 * 60 * 60
    private struct Pending: Codable {
        let id: UUID
        let queued: Date
        let session: Data
    }
    private struct Envelope: Codable {
        let version: Int
        let active: Data?
        let pending: [Pending]
    }
    package struct Logout {
        package let id: UUID
        fileprivate let queued: Date
        fileprivate let session: DroppedNeedle.LibrarySession
        package var page: URL? { session.sessionsPage }
        package func revoke() async throws { try await session.revoke() }
    }

    package private(set) var active: DroppedNeedle.LibrarySession?
    package private(set) var pending: [Logout] = []

    package init(_ data: Data?, clientID: String) throws {
        guard let data else { return }
        guard data.count <= 1_048_576,
              let root = try JSONSerialization.jsonObject(with: data) as? [String: Any] else { throw JournalError.unavailable }
        if root["version"] == nil {
            active = try DroppedNeedle.restore(data, clientID: clientID)
            return
        }
        let value = try JSONDecoder().decode(Envelope.self, from: data)
        guard value.version == 2, !value.pending.isEmpty,
              value.pending.count <= Self.maxItems - (value.active == nil ? 0 : 1),
              Set(value.pending.map(\.id)).count == value.pending.count else { throw JournalError.unavailable }
        active = try value.active.map { try DroppedNeedle.restore($0, clientID: clientID) }
        pending = try value.pending.map {
            let session = try DroppedNeedle.restore($0.session, clientID: clientID)
            guard active?.sameLogin(as: session) != true else { throw JournalError.unavailable }
            return Logout(id: $0.id, queued: $0.queued, session: session)
        }
    }

    package mutating func pair(_ session: DroppedNeedle.LibrarySession, remember: Bool) throws {
        guard !pending.contains(where: { $0.session.sameLogin(as: session) }) else { throw JournalError.signingOut }
        guard active == nil else { throw JournalError.unavailable }
        if remember {
            guard pending.count < Self.maxItems else { throw JournalError.unavailable }
            active = session
        }
    }

    package func verifyActive(_ expected: DroppedNeedle.LibrarySession) throws {
        guard let active, active.sameLogin(as: expected), active.device == expected.device
        else { throw JournalError.unavailable }
    }

    package mutating func signOut(_ expected: DroppedNeedle.LibrarySession, now: Date) throws {
        guard let saved = active, saved.sameLogin(as: expected) else { throw JournalError.unavailable }
        pending.insert(Logout(id: UUID(), queued: now, session: saved), at: 0)
        active = nil
    }

    @discardableResult
    package mutating func complete(_ id: UUID) -> Bool {
        guard let index = pending.firstIndex(where: { $0.id == id }) else { return false }
        pending.remove(at: index)
        return true
    }

    package mutating func prune(_ now: Date) -> Bool {
        let before = pending.count
        pending.removeAll { now.timeIntervalSince($0.queued) >= Self.lifetime }
        return before != pending.count
    }

    package func encoded() throws -> Data? {
        func record(_ session: DroppedNeedle.LibrarySession) throws -> Data {
            var result = Data()
            try session.saveToVault { result = $0 }
            return result
        }
        let login = try active.map(record)
        if pending.isEmpty { return login }
        let items = try pending.map { Pending(id: $0.id, queued: $0.queued, session: try record($0.session)) }
        let data = try JSONEncoder().encode(Envelope(version: 2, active: login, pending: items))
        guard data.count <= 1_048_576 else { throw JournalError.unavailable }
        return data
    }
}
