import Foundation

/// Offline data and staged audio must remain readable during lock-screen playback.
enum AudioStorage {
    static var write: Data.WritingOptions {
        #if os(iOS)
        [.atomic, .completeFileProtectionUntilFirstUserAuthentication]
        #else
        .atomic
        #endif
    }

    static func attributes(directory: Bool) -> [FileAttributeKey: Any] {
        var values: [FileAttributeKey: Any] = [.posixPermissions: directory ? 0o700 : 0o600]
        #if os(iOS)
        values[.protectionKey] = FileProtectionType.completeUntilFirstUserAuthentication
        #endif
        return values
    }

    /// Clear stale staging files once at process start, then recreate a purged
    /// empty directory without touching other live transfers.
    struct Staging: Sendable {
        private let folder: URL

        init(_ folder: URL) {
            self.folder = folder
            try? FileManager.default.removeItem(at: folder)
        }

        func ready() throws -> URL {
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true,
                                                    attributes: AudioStorage.attributes(directory: true))
            return folder
        }
    }
}
