import Foundation

/// Give cold launch time to restore its listener, but never redirect a user
/// finishing a long edit to a stale shortcut, even after a device sleep.
package struct PlaylistShortcut: Equatable {
    private let token: UUID
    private let expires: ContinuousClock.Instant

    package init(_ token: UUID, now: ContinuousClock.Instant = .now) {
        self.token = token
        expires = now.advanced(by: .seconds(30))
    }

    package func resolve(in links: PlaylistLinks, now: ContinuousClock.Instant = .now) -> Pin? {
        now < expires ? links.resolve(token) : nil
    }
}

/// Only opaque handles go into system quick actions. Resolve after the listener is known.
public struct PlaylistLinks {
    public struct Entry: Codable, Equatable {
        public let token: UUID
        public let pin: Pin
    }
    private struct Archive: Codable {
        let owner: String
        let entries: [Entry]
    }
    private let owner: String
    public private(set) var entries = [Entry]()

    public init(owner: String, data: Data?) {
        self.owner = owner
        guard !owner.isEmpty, let data, data.count <= 32_768,
              let archive = try? JSONDecoder().decode(Archive.self, from: data), archive.owner == owner else { return }
        for entry in archive.entries.prefix(4) {
            guard let pin = Self.clean(entry.pin),
                  !entries.contains(where: { $0.token == entry.token || $0.pin.id == pin.id }) else { continue }
            entries.append(Entry(token: entry.token, pin: pin))
        }
    }

    private static func clean(_ pin: Pin) -> Pin? {
        let name = pin.title.trimmingCharacters(in: .whitespacesAndNewlines)
        guard [.playlist, .smart, .localSmart].contains(pin.kind),
              validID(pin.key), pin.key.utf16.count <= 320,
              !pin.key.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              pin.key.rangeOfCharacter(from: .controlCharacters) == nil,
              !name.isEmpty, name.utf16.count <= 512, name.rangeOfCharacter(from: .controlCharacters) == nil else { return nil }
        return Pin(pin.kind, pin.key, name)
    }

    public func resolve(_ token: UUID) -> Pin? { entries.first { $0.token == token }?.pin }
    public func contains(_ pin: Pin) -> Bool { entries.contains { $0.pin.id == pin.id } }
    public func encode() throws -> Data { try JSONEncoder().encode(Archive(owner: owner, entries: entries)) }

    public mutating func update(_ pin: Pin, remove: Bool) {
        guard !owner.isEmpty else { return }
        let previous = entries.first { $0.pin.id == pin.id }
        entries.removeAll { $0.pin.id == pin.id }
        guard !remove, let clean = Self.clean(pin) else { return }
        entries.insert(Entry(token: previous?.token ?? UUID(), pin: clean), at: 0)
        entries = Array(entries.prefix(4))
    }
}
