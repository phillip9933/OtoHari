import Foundation

/// A local draft. Only importPlaylist sends its text to the signed-in DN server.
public struct PlaylistImportFile: Sendable {
    public enum Failure: Error { case unsupported, tooLarge, invalidText, invalidName }
    static let limit = 2 * 1024 * 1024
    public let filename: String
    public let suggestedName: String
    fileprivate let format: String
    fileprivate let content: String

    public static func validName(_ name: String) -> Bool {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        return !trimmed.isEmpty && trimmed.utf8.count <= 200 && trimmed.rangeOfCharacter(from: .controlCharacters) == nil
    }

    public static func read(_ url: URL) async throws -> Self {
        let ext = url.pathExtension.lowercased()
        guard url.isFileURL, ["m3u", "m3u8", "csv"].contains(ext) else { throw Failure.unsupported }
        let content = try await readText(url, limit: limit)
        let name = url.deletingPathExtension().lastPathComponent.trimmingCharacters(in: .whitespacesAndNewlines)
        return Self(filename: url.lastPathComponent, suggestedName: name.isEmpty ? "Imported playlist" : name,
                    format: ext == "csv" ? "csv" : "m3u8", content: content)
    }

    static func readText(_ url: URL, limit: Int) async throws -> String {
        #if os(iOS)
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        #endif
        // The picker can return the same URL after a file was edited or replaced.
        // Refresh the file type and size together before applying the read limits.
        var source = url
        source.removeAllCachedResourceValues()
        let info = try source.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey, .fileSizeKey])
        guard info.isRegularFile == true, info.isSymbolicLink != true else { throw Failure.unsupported }
        guard (info.fileSize ?? 0) <= limit else { throw Failure.tooLarge }
        let handle = try FileHandle(forReadingFrom: url)
        defer { try? handle.close() }
        var bytes = Data()
        // A provider may return short reads or stale size metadata. Probe one byte beyond the limit.
        while true {
            try Task.checkCancellation()
            let remaining = limit - bytes.count
            guard let part = try handle.read(upToCount: min(65536, remaining + 1)), !part.isEmpty else { break }
            guard part.count <= remaining else { throw Failure.tooLarge }
            bytes.append(part)
        }
        if bytes.starts(with: [0xef, 0xbb, 0xbf]) { bytes.removeFirst(3) }
        guard !bytes.contains(0), let content = String(data: bytes, encoding: .utf8),
              content.contains(where: { !$0.isWhitespace }) else { throw Failure.invalidText }
        return content
    }
}

public struct PlaylistImportReport: Decodable, Sendable {
    public struct Unmatched: Decodable, Sendable {
        public let title, artist, reason: String
    }
    public let playlistId, name: String
    public let matched, overLimit: Int
    public let kept: Int?
    public let unmatched: [Unmatched]
}

public extension DroppedNeedle.LibrarySession {
    func importPlaylist(_ file: PlaylistImportFile, name: String, libraryOnly: Bool) async throws -> PlaylistImportReport {
        guard PlaylistImportFile.validName(name) else { throw PlaylistImportFile.Failure.invalidName }
        var body: Row = ["name": name.trimmingCharacters(in: .whitespacesAndNewlines),
                         "content": file.content, "format": file.format]
        if libraryOnly { body["library_only"] = true }
        let report = try await playlistRequest("POST", ["import"], body).decode(PlaylistImportReport.self)
        let kept = report.kept ?? 0
        guard validID(report.playlistId), !report.name.isEmpty, report.overLimit >= 0,
              (0...10_000).contains(report.matched), (0...10_000).contains(kept),
              report.matched + kept + report.unmatched.count <= 10_000 else { throw DNError.invalidResponse }
        return report
    }
}
