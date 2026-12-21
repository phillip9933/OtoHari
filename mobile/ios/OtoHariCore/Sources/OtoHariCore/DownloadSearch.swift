import Foundation

/// One immutable index per completed download inventory. Search never consults the server.
public struct DownloadSearch: Sendable, Identifiable {
    public static let categories: [LibraryBlock] = [.tracks, .artists, .albums, .genres, .playlists]
    public let id = UUID()
    private let rows: [LibraryBlock: [(pick: Pick, text: String)]]

    static func fold(_ value: String) -> String {
        let scalars = value.decomposedStringWithCompatibilityMapping.unicodeScalars.filter {
            switch $0.properties.generalCategory {
            case .nonspacingMark, .spacingMark, .enclosingMark: return false
            default: return true
            }
        }
        return String(String.UnicodeScalarView(scalars)).lowercased()
    }

    private static func text(_ track: Track) -> String {
        fold([track.title, track.artistName, track.albumArtistName, track.albumTitle, track.seed?.genre, track.year.map(String.init)]
            .compactMap { $0 }.joined(separator: "\0"))
    }

    public static func songDetail(_ track: Track) -> String {
        [track.artistName, track.year.map(String.init), track.format?.uppercased()]
            .compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: " · ")
    }

    public static func subtitle(_ pick: Pick) -> String {
        if let track = pick.pin.directTrack { return songDetail(track) }
        var fields = [pick.pin.detail]
        if pick.pin.kind == .album {
            let years = pick.tracks.compactMap(\.year)
            if let start = years.min(), let end = years.max() {
                fields.append(start == end ? String(start) : "\(start)–\(end)")
            }
        }
        fields.append("\(pick.tracks.count) saved")
        return fields.filter { !$0.isEmpty }.joined(separator: " · ")
    }

    // Play all and multi-select use inventory order, independent of search ranking.
    public static func savedSongs(_ tracks: [Track], query: String) async throws -> [Track] {
        guard !query.isEmpty else { return tracks }
        let match = matchesSong(query)
        var songs = [Track]()
        for (index, track) in tracks.enumerated() {
            if index % 64 == 0 { try Task.checkCancellation() }
            if match(track) { songs.append(track) }
        }
        return songs
    }

    public static func matchesSong(_ query: String) -> (Track) -> Bool {
        let words = Set(fold(query).split(whereSeparator: \.isWhitespace).map(String.init))
        return { track in
            if words.isEmpty { return true }
            let value = text(track)
            return words.allSatisfy { value.contains($0) }
        }
    }

    public init(_ files: DownloadedLibrary, lists: [DeviceList] = [], matches: [UUID: [String]] = [:]) async throws {
        var entries = [LibraryBlock: [(Pick, String)]]()
        for block in Self.categories {
            try Task.checkCancellation()
            let page = block == .playlists ? files.playlists(lists, matches: matches) : files.contents(block)
            for (i, pick) in page.picks.enumerated() {
                if i % 64 == 0 { try Task.checkCancellation() }
                let pin = pick.pin
                let text: String
                switch block {
                case .tracks:
                    guard let track = files.byID[pin.key] else { continue }
                    text = Self.text(track)
                case .albums:
                    let years = Set(pick.tracks.compactMap(\.year)).map(String.init).joined(separator: "\0")
                    text = Self.fold(pin.title + "\0" + pin.detail + "\0" + years)
                default: text = Self.fold(pin.title)
                }
                entries[block, default: []].append((pick, text))
            }
        }
        rows = entries
    }

    public func results(_ query: String, scope: LibraryBlock? = nil) async throws -> [LibraryBlock: LibraryContents] {
        let words = Set(Self.fold(query).split(whereSeparator: \.isWhitespace).map(String.init))
        var found = [LibraryBlock: LibraryContents]()
        for (block, entries) in rows where scope == nil || block == scope {
            var hits = [Pick]()
            for (i, entry) in entries.enumerated() {
                if i % 64 == 0 { try Task.checkCancellation() }
                if words.allSatisfy({ entry.text.contains($0) }) { hits.append(entry.pick) }
            }
            if !hits.isEmpty {
                found[block] = LibraryContents(picks: hits, songs: block == .tracks ? hits.compactMap(\.pin.directTrack) : [])
            }
        }
        return found
    }
}

