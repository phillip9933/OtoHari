import Foundation
import CoreFoundation

/// AlbumView has a version, TrackView often does not. Share only within a signed-in library.
final class AlbumCoverVersions {
    private let versions = NSCache<NSString, NSNumber>()

    init() { versions.countLimit = 4096 }

    subscript(_ id: String) -> Int64? { versions.object(forKey: id as NSString)?.int64Value }

    func observe(_ path: String, _ response: Row) {
        guard path == "library/albums" || path.hasPrefix("library/albums/") ||
            (path.hasPrefix("library/artists/") && (path.hasSuffix("/albums") || path.hasSuffix("/appearances")))
        else { return }
        record(response)
        for row in response.rows("items").prefix(4096) { record(row) }
    }

    private func record(_ row: Row) {
        guard let raw = row["cover_version"], let id = row.local("id"), id.utf16.count <= 256 else { return }
        if raw is NSNull { versions.removeObject(forKey: id as NSString) }
        else if let number = raw as? NSNumber, CFGetTypeID(number) != CFBooleanGetTypeID(),
                Int64(number.stringValue) != nil {
            versions.setObject(number, forKey: id as NSString)
        }
    }
}
