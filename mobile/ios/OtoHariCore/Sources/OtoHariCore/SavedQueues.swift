import Foundation
#if canImport(CryptoKit)
import CryptoKit
#endif

public struct QueueName: Codable, Identifiable, Sendable, Equatable {
    public let id: UUID
    public let name: String
    public let count: Int
}

/// The summary and the snapshot share one atomic file. Listing reads only its header.
public actor SavedQueues {
    private let directory: URL

    public init?(owner: String, root: URL? = nil) {
        #if os(tvOS)
        let location = FileManager.SearchPathDirectory.cachesDirectory
        #else
        let location = FileManager.SearchPathDirectory.applicationSupportDirectory
        #endif
        guard let base = root ?? FileManager.default.urls(for: location, in: .userDomainMask).first,
              let key = owner.split(separator: ".").last, key.count == 64,
              key.allSatisfy({ $0.isHexDigit }) else { return nil }
        directory = base.appendingPathComponent("saved-queues-" + key, isDirectory: true)
    }

    private func path(_ id: UUID) -> URL { directory.appendingPathComponent(id.uuidString + ".ohq") }

    private func clean(_ name: String) throws -> String {
        let value = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard (1...100).contains(value.utf16.count), value.rangeOfCharacter(from: .controlCharacters) == nil
        else { throw DNError.invalidResponse }
        return value
    }

    #if canImport(CryptoKit)
    public nonisolated var hasEarlierQueue: Bool {
        FileManager.default.fileExists(atPath: directory.deletingLastPathComponent().appendingPathComponent("DNPlayback").path)
    }

    public func earlierQueues(_ session: DroppedNeedle.LibrarySession) async throws -> [EarlierQueue] {
        try await earlierQueues(session, digest: Self.digest)
    }

    public func earlierNames(_ session: DroppedNeedle.LibrarySession, reader: EarlierNamedReader) async throws -> [QueueName] {
        try await earlierNames(session, reader: reader, digest: Self.digest)
    }

    public func reviewNamed(_ item: QueueName, session: DroppedNeedle.LibrarySession,
                            reader: EarlierNamedReader) async throws -> EarlierNamedQueue {
        try await reviewNamed(item, session: session, reader: reader, digest: Self.digest)
    }

    public func importNamed(_ review: EarlierNamedQueue, session: DroppedNeedle.LibrarySession,
                            reader: EarlierNamedReader) async throws -> QueueName {
        try await importNamed(review, session: session, reader: reader, digest: Self.digest)
    }

    private static func digest(_ data: Data) -> String {
        SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
    }

    public func recheckEarlier(_ reviewed: EarlierQueue, session: DroppedNeedle.LibrarySession) async throws -> QueueSnapshot {
        try await recheckEarlier(reviewed, session: session, digest: Self.digest)
    }

    public func importEarlier(_ reviewed: EarlierQueue, session: DroppedNeedle.LibrarySession) async throws -> QueueName {
        try await importEarlier(reviewed, session: session, digest: Self.digest)
    }
    #endif

    private func verifiedOwner(_ session: DroppedNeedle.LibrarySession, digest: (Data) -> String) async throws -> (home: Data, playback: Data) {
        let owners = try await session.earlierQueueOwners()
        guard directory.lastPathComponent == "saved-queues-" + digest(owners.home) else { throw DNError.denied }
        try Task.checkCancellation()
        return owners
    }

    func earlierNames(_ session: DroppedNeedle.LibrarySession, reader: EarlierNamedReader,
                      digest: (Data) -> String) async throws -> [QueueName] {
        let owner = try await verifiedOwner(session, digest: digest)
        let text = try await reader(owner.home, "")
        try Task.checkCancellation()
        guard !session.offlineOnly else { throw DNError.denied }
        return try EarlierNamedQueue.names(text).filter { !FileManager.default.fileExists(atPath: path($0.id).path) }
    }

    func reviewNamed(_ item: QueueName, session: DroppedNeedle.LibrarySession, reader: EarlierNamedReader,
                     digest: (Data) -> String) async throws -> EarlierNamedQueue {
        let owner = try await verifiedOwner(session, digest: digest)
        let text = try await reader(owner.home, item.id.uuidString.lowercased())
        try Task.checkCancellation()
        guard !session.offlineOnly else { throw DNError.denied }
        return try EarlierNamedQueue.decode(text, expected: item)
    }

    func importNamed(_ review: EarlierNamedQueue, session: DroppedNeedle.LibrarySession, reader: EarlierNamedReader,
                     digest: (Data) -> String) async throws -> QueueName {
        let fresh = try await reviewNamed(review.item, session: session, reader: reader, digest: digest)
        try Task.checkCancellation()
        guard fresh == review, !session.offlineOnly, !FileManager.default.fileExists(atPath: path(fresh.item.id).path)
        else { throw DNError.invalidResponse }
        return try write(fresh.item.id, fresh.item.name, fresh.snapshot, createOnly: true)
    }

    func earlierQueues(_ session: DroppedNeedle.LibrarySession, digest: (Data) -> String) async throws -> [EarlierQueue] {
        let owners = try await verifiedOwner(session, digest: digest)
        return try EarlierQueue.read(root: directory.deletingLastPathComponent(), scope: digest(owners.playback))
    }

    func recheckEarlier(_ reviewed: EarlierQueue, session: DroppedNeedle.LibrarySession,
                        digest: (Data) -> String) async throws -> QueueSnapshot {
        let records = try await earlierQueues(session, digest: digest)
        try Task.checkCancellation()
        guard !session.offlineOnly, let fresh = records.first(where: { $0 == reviewed }) else { throw AccountQueueError.changed }
        return fresh.snapshot
    }

    func importEarlier(_ reviewed: EarlierQueue, session: DroppedNeedle.LibrarySession,
                       digest: (Data) -> String) async throws -> QueueName {
        let state = try await recheckEarlier(reviewed, session: session, digest: digest)
        try Task.checkCancellation()
        return try save(reviewed.name, queue: state)
    }

    public func list(currentID: UUID? = nil) throws -> [QueueName] {
        guard FileManager.default.fileExists(atPath: directory.path) else { return [] }
        let files = try FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil)
        return files.compactMap { url -> QueueName? in
            guard url.pathExtension == "ohq", let id = UUID(uuidString: url.deletingPathExtension().lastPathComponent) else { return nil }
            return try? info(id)
        }.sorted {
            if ($0.id == currentID) != ($1.id == currentID) { return $0.id == currentID }
            return ($0.name.lowercased(), $0.id.uuidString) < ($1.name.lowercased(), $1.id.uuidString)
        }
    }

    public func info(_ id: UUID) throws -> QueueName {
        let file = try FileHandle(forReadingFrom: path(id))
        defer { try? file.close() }
        guard let data = try file.read(upToCount: 1024) else { throw DNError.invalidResponse }
        return try header(data, id).0
    }

    private func header(_ data: Data, _ id: UUID) throws -> (QueueName, Int) {
        guard let end = data.prefix(1024).firstIndex(of: 10) else { throw DNError.invalidResponse }
        let item = try JSONDecoder().decode(QueueName.self, from: data.prefix(end))
        guard item.id == id, try clean(item.name) == item.name, (1...QueueSnapshot.restoreLimit).contains(item.count)
        else { throw DNError.invalidResponse }
        return (item, end + 1)
    }

    public func load(_ id: UUID) throws -> QueueSnapshot {
        let url = path(id)
        guard let size = try url.resourceValues(forKeys: [.fileSizeKey]).fileSize, size <= QueueSnapshot.maxBytes + 1024
        else { throw DNError.invalidResponse }
        let bytes = try Data(contentsOf: url)
        let (item, start) = try header(bytes, id)
        guard let queue = QueueSnapshot.decode(Data(bytes.dropFirst(start)), named: true), queue.tracks.count == item.count
        else { throw DNError.invalidResponse }
        return queue
    }

    public func save(_ name: String, queue: QueueSnapshot) throws -> QueueName {
        try write(UUID(), name, queue)
    }

    public func rename(_ id: UUID, name: String) throws -> QueueName {
        try write(id, name, load(id))
    }

    public func remove(_ id: UUID) throws { try FileManager.default.removeItem(at: path(id)) }

    private func write(_ id: UUID, _ name: String, _ queue: QueueSnapshot, createOnly: Bool = false) throws -> QueueName {
        let item = QueueName(id: id, name: try clean(name), count: queue.tracks.count)
        guard let data = queue.encoded(named: true) else { throw DNError.invalidResponse }
        var bytes = try JSONEncoder().encode(item)
        bytes.append(10)
        bytes.append(data)
        var folder = directory
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        #if os(iOS)
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try folder.setResourceValues(values)
        #endif
        if createOnly {
            let temporary = folder.appendingPathComponent(UUID().uuidString + ".tmp")
            try bytes.write(to: temporary, options: .withoutOverwriting)
            defer { try? FileManager.default.removeItem(at: temporary) }
            try FileManager.default.linkItem(at: temporary, to: path(id))
        } else {
            try bytes.write(to: path(id), options: .atomic)
        }
        return item
    }
}
