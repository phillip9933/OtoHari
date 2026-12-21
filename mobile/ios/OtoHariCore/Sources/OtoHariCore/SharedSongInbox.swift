import Foundation

/// The share extension and host exchange one public music address. No account
/// credentials, playlist data, clipboard or network access is needed here.
public enum SharedSongInbox {
    static func address(in text: String) -> String? {
        guard text.utf8.count <= 8192 else { return nil }
        return SongLink.extract(text)
    }

    // Item providers can vend a URL object, a string or UTF-8 bytes. Never
    // dereference a file URL or accept bytes outside the existing text limit.
    static func address(for item: Any?) -> String? {
        if let url = item as? URL { return address(in: url.absoluteString) }
        if let string = item as? String { return address(in: string) }
        if let attributed = item as? NSAttributedString { return address(in: attributed.string) }
        guard let bytes = item as? Data, bytes.count <= 8192,
              let text = String(data: bytes, encoding: .utf8) else { return nil }
        return address(in: text)
    }

    public static func pending() -> String? {
        try? take(from: location())
    }

    // Signing out must not show the previous listener's link to the next
    // listener. Keep pending shares through a cold start and first sign-in.
    public static func discardPending() {
        guard let file = try? location() else { return }
        discard(from: file)
    }

    static func discard(from file: URL) {
        try? FileManager.default.removeItem(at: file)
    }

    static func location() throws -> URL {
        #if os(iOS)
        guard let bundle = Bundle.main.bundleIdentifier else { throw CocoaError(.fileNoSuchFile) }
        let isExtension = Bundle.main.bundleURL.pathExtension == "appex"
        let suffix = ".ShareSong"
        guard !isExtension || bundle.hasSuffix(suffix) else { throw CocoaError(.fileNoSuchFile) }
        let host = isExtension ? String(bundle.dropLast(suffix.count)) : bundle
        guard let dir = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: "group." + host) else {
            throw CocoaError(.fileNoSuchFile)
        }
        return dir.appendingPathComponent("shared-song.txt")
        #else
        throw CocoaError(.fileNoSuchFile)
        #endif
    }
    static func save(_ link: String, to file: URL) throws {
        guard let clean = address(in: link) else { throw CocoaError(.fileWriteInvalidFileName) }
        try Data(clean.utf8).write(to: file, options: [.atomic, .completeFileProtection])
    }
    static func take(from path: URL) throws -> String? {
        let claimed = path.deletingLastPathComponent().appendingPathComponent(UUID().uuidString)
        do { try FileManager.default.moveItem(at: path, to: claimed) }
        catch let error as CocoaError where error.code == .fileNoSuchFile || error.code == .fileReadNoSuchFile { return nil }
        defer { try? FileManager.default.removeItem(at: claimed) }
        let handle = try FileHandle(forReadingFrom: claimed)
        defer { try? handle.close() }
        guard let data = try handle.read(upToCount: 8193), data.count <= 8192,
              let text = String(data: data, encoding: .utf8) else { return nil }
        return address(in: text)
    }
}
