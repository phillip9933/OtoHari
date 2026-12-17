import Foundation

// Corrupt metadata is different from a locked device or an I/O error. Never
// reset an account just because its protected files are temporarily unreadable.
enum OfflineIndex {
    // fileExists also returns false on access errors. Treat only a confirmed
    // missing entry as a new account before running orphan-file cleanup.
    static func exists(_ url: URL) throws -> Bool {
        do {
            _ = try FileManager.default.attributesOfItem(atPath: url.path)
            return true
        } catch let error as CocoaError where error.code == .fileReadNoSuchFile || error.code == .fileNoSuchFile {
            return false
        }
    }

    static func read<T: Codable>(_ type: T.Type, at file: URL, limit: Int, recovery: T) throws -> T {
        let manager = FileManager.default
        let attributes = try file.resourceValues(forKeys: [.isRegularFileKey, .fileSizeKey])
        guard attributes.isRegularFile == true, let size = attributes.fileSize else {
            throw CocoaError(.fileReadUnknown)
        }
        if size <= limit {
            let bytes = try Data(contentsOf: file)
            do { return try JSONDecoder().decode(type, from: bytes) }
            catch is DecodingError { /* Quarantine only a confirmed decoding failure. */ }
        }
        let folder = file.deletingLastPathComponent()
        let backup = folder.appendingPathComponent(".recovery-" + UUID().uuidString, isDirectory: true)
        try manager.createDirectory(at: backup, withIntermediateDirectories: false, attributes: [.posixPermissions: 0o700])
        // The atomic replacement below leaves this hard link pointing at the original bytes.
        try manager.linkItem(at: file, to: backup.appendingPathComponent(file.lastPathComponent))
        var options: Data.WritingOptions = [.atomic]
        #if os(iOS)
        options.insert(.completeFileProtectionUntilFirstUserAuthentication)
        #endif
        try JSONEncoder().encode(recovery).write(to: file, options: options)
        return recovery
    }
}
