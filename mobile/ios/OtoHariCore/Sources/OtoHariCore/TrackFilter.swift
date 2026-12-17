import Foundation

public enum TrackSort: String, Codable, CaseIterable, Sendable {
    case standard = "", title, artist, album, added = "date_added", plays = "server_plays"
    public var label: String {
        switch self {
        case .standard: return "Default"
        case .added: return "Date added"
        case .plays: return "Server plays"
        default: return rawValue.capitalized
        }
    }
}

let losslessFormats = "flac,alac,wav,ape,wv"

public enum TrackEncoding: String, Codable, CaseIterable, Sendable {
    case any = "Any", lossless = "Lossless", lossy = "Lossy"
}

/// Capture a value with the playback cursor. Later edits in the library must not change its pages.
public struct TrackFilter: Codable, Equatable, Sendable {
    public var favorites = false
    public var rating = 0
    public var atMost = false
    public var encoding = TrackEncoding.any
    public var sort = TrackSort.standard
    public var descending = false
    var oldestFavorites: Bool?

    public init() {}
    public var active: Bool { favorites || rating > 0 || encoding != .any || sort != .standard || oldestFavorites == true }

    func parameters(ordered: Bool) throws -> [URLQueryItem] {
        guard (0...5).contains(rating) else { throw DNError.invalidResponse }
        var result = [URLQueryItem]()
        if rating > 0 {
            result.append(.init(name: "rating", value: String(rating)))
            result.append(.init(name: "rating_mode", value: atMost ? "at_most" : "at_least"))
        }
        // DN 3.4 silently ignores the newer lossless flag.
        if encoding != .any {
            result.append(.init(name: "formats", value: losslessFormats))
            result.append(.init(name: "format_mode", value: encoding == .lossless ? "with" : "without"))
        }
        // DN's favorites list uses the date favorited only when the sort key is omitted.
        if ordered && sort == .standard && oldestFavorites == true {
            result.append(.init(name: "order", value: "asc"))
        }
        if ordered && sort != .standard {
            result.append(.init(name: "sort", value: sort.rawValue))
            result.append(.init(name: "order", value: descending ? "desc" : "asc"))
        }
        return result
    }
}
