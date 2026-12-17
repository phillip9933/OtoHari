import Foundation
import OtoHariCore

/// One serial writer also orders a final sign-out deletion after any pending saves.
final class QueueCache: Sendable {
    private static let io = DispatchQueue(label: "app.otohari.queue", qos: .utility)
    private let url: URL
    private let legacy: URL?
    private let writes = CheckpointWrites()

    convenience init?(owner: String) {
        let caches = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first
        #if os(iOS)
        let support = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
        self.init(owner: owner, directory: support?.appendingPathComponent("OtoHariQueueRecovery", isDirectory: true),
                  legacyDirectory: caches)
        #else
        // tvOS supports purgeable local storage only.
        self.init(owner: owner, directory: caches)
        #endif
    }

    init?(owner: String, directory: URL?, legacyDirectory: URL? = nil) {
        guard let directory, let digest = owner.split(separator: ".").last,
              digest.count == 64, digest.allSatisfy({ $0.isHexDigit }) else { return nil }
        let name = "queue-" + digest
        url = directory.appendingPathComponent(name)
        let old = legacyDirectory?.appendingPathComponent(name)
        legacy = old?.standardizedFileURL == url.standardizedFileURL ? nil : old
    }

    private func removeFile(_ file: URL?) {
        guard let file, (try? file.resourceValues(forKeys: [.isRegularFileKey]).isRegularFile) == true else { return }
        try? FileManager.default.removeItem(at: file)
    }

    private func persist(_ data: Data) throws {
        var folder = url.deletingLastPathComponent()
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true,
                                                attributes: [.posixPermissions: 0o700])
        var options: Data.WritingOptions = [.atomic]
        #if os(iOS)
        var metadata = URLResourceValues()
        metadata.isExcludedFromBackup = true
        try folder.setResourceValues(metadata)
        options.insert(.completeFileProtectionUntilFirstUserAuthentication)
        #endif
        try data.write(to: url, options: options)
        removeFile(legacy)
    }

    private func read() throws -> QueueRecovery? {
        // Only a missing checkpoint permits migration. Never replay an older queue
        // over a locked, damaged or newer-format checkpoint.
        let current = try OfflineIndex.exists(url)
        guard let source = current ? url : legacy else { return nil }
        let info = try source.resourceValues(forKeys: [.fileSizeKey, .isRegularFileKey])
        guard info.isRegularFile == true, let size = info.fileSize, size <= QueueRecovery.maxBytes else { return nil }
        let data = try Data(contentsOf: source, options: .mappedIfSafe)
        guard let recovery = QueueRecovery.decode(data) else { return nil }
        if current { removeFile(legacy) }
        else { try? persist(data) }
        return recovery
    }

    func load() async -> QueueRecovery? {
        writes.barrier()
        return await withCheckedContinuation { continuation in
            Self.io.async { continuation.resume(returning: try? self.read()) }
        }
    }

    private func clear() {
        removeFile(legacy)
        removeFile(url)
    }

    func save(_ state: QueueSnapshot?, previous: QueueSnapshot? = nil) {
        guard let state else {
            writes.barrier()
            Self.io.async { self.clear() }
            return
        }
        guard let latest = writes.offer(QueueRecovery(current: state, previous: previous)) else { return }
        Self.io.async {
            guard let data = latest().encoded() else { self.clear(); return }
            try? self.persist(data)
        }
    }
}
