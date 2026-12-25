import Foundation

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
