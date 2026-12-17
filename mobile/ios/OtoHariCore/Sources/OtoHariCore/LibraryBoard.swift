import Foundation

public enum LibraryBlock: String, CaseIterable, Sendable {
    case albums, artists, tracks, playlists, genres, favorites
    case added = "recently-added", played = "recently-played"
    public var title: String {
        switch self {
        case .added: return "Recently added"
        case .played: return "Recently played"
        default: return rawValue.capitalized
        }
    }
    public var displayKey: String { "library." + rawValue }
    public var destination: Destination? {
        switch self {
        case .played: return nil
        case .added: return .added
        default: return Destination(rawValue: rawValue)
        }
    }
    static let defaults = allCases.filter { $0 != .genres && $0 != .favorites }
}

public struct LibraryLayout: Equatable, Sendable {
    private var keys: [String]
    public private(set) var displays = [LibraryBlock: ShelfDisplay]()
    public var pages = LibraryPages()
    public var usesDefaultSections: Bool { keys == LibraryBlock.defaults.map(\.rawValue) && displays.isEmpty }

    public mutating func restoreSections() {
        keys = LibraryBlock.defaults.map(\.rawValue)
        displays = [:]
    }
    public var visible: [LibraryBlock] { keys.compactMap(LibraryBlock.init(rawValue:)) }
    public var order: String { keys.joined(separator: ",") }

    public init(order: String? = nil, style: (LibraryBlock) -> String? = { _ in nil }) {
        var seen = Set<String>()
        let ids = (order ?? "").components(separatedBy: ",").filter { key in
            (1...64).contains(key.utf8.count) && key.utf8.allSatisfy {
                (97...122).contains($0) || (48...57).contains($0) || $0 == 45 || $0 == 95
            } && seen.insert(key).inserted
        }
        keys = ids.count <= 128 && ids.contains(where: { LibraryBlock(rawValue: $0) != nil })
            ? ids : LibraryBlock.defaults.map(\.rawValue)
        for block in LibraryBlock.allCases {
            if let raw = style(block) { displays[block] = ShelfDisplay(raw) }
        }
    }

    public func display(_ block: LibraryBlock, tv: Bool) -> ShelfDisplay {
        if let saved = displays[block] { return saved }
        var value = ShelfDisplay(suggested: block.displayKey)
        if tv { value.grid = true; value.resize(5); value.setRows(1) }
        return value
    }

    public mutating func toggle(_ block: LibraryBlock) {
        if visible.contains(block) { keys.removeAll { $0 == block.rawValue } }
        else { keys.append(block.rawValue) }
    }

    public mutating func move(_ block: LibraryBlock, by: Int) {
        let choices = visible
        guard by == -1 || by == 1, let index = choices.firstIndex(of: block), choices.indices.contains(index + by),
              let first = keys.firstIndex(of: block.rawValue),
              let second = keys.firstIndex(of: choices[index + by].rawValue) else { return }
        keys.swapAt(first, second)
    }

    public mutating func style(_ block: LibraryBlock, _ display: ShelfDisplay?) { displays[block] = display }
}

public struct RecentListen: Sendable, Equatable {
    public let title, detail: String
    public let albumID, recording: String?
    public internal(set) var group: String? = nil
    public internal(set) var playedAt: Date? = nil
    var sourceTrack: String? = nil
    var trackArtist: String? = nil
    var trackAlbum: String? = nil
    public var canShowActions: Bool { !isAlbum && canResolve }
    var canResolve: Bool { isAlbum || recording != nil || (trackArtist != nil && trackAlbum != nil) }

    func matches(_ song: Track) -> Bool {
        if let recording { return song.seed?.recording == recording }
        return song.title.trimmingCharacters(in: .whitespacesAndNewlines) == title &&
            song.artistName.trimmingCharacters(in: .whitespacesAndNewlines) == trackArtist &&
            song.albumTitle.trimmingCharacters(in: .whitespacesAndNewlines) == trackAlbum &&
            (albumID == nil || albumID == song.albumId) && (group == nil || group == song.seed?.album)
    }

    public var isAlbum: Bool { sourceTrack != nil }
    public var tile: String? { group.map { "group:" + $0 } }
    public var albumKey: String { albumID.map { "album:" + $0 } ?? tile ?? "recording:" + (recording ?? "") }
}

public struct ListenMatch: Sendable {
    public var track: Track?
    public var message = ""
}

public struct LibraryContents: Sendable {
    public var picks = [Pick]()
    public var songs = [Track]()
    public var next: QueueContinuation?
    public var listens = [RecentListen]()
    public var note = ""
    public var count: Int { picks.count + listens.count }
}

public extension DroppedNeedle.LibrarySession {
    func librarySection(_ block: LibraryBlock) async throws -> LibraryContents {
        if let destination = block.destination {
            let source = BrowseSource(destination)
            let page = try await source.load(self, layout: HomeLayout())
            let picks = page.tracks.isEmpty ? page.picks : page.tracks.map { Pick($0.pin, block.title) }
            return LibraryContents(picks: picks, songs: page.tracks, next: source.continuation(page.next))
        }
        return recentHistory(try await read("home"))
    }

    // Use only a UUID from DN's known cover route. Never fetch a URL from history.
    private func historyGroup(_ row: Row) -> String? {
        if let id = UUID(uuidString: row.text("release_group_mbid")) { return id.uuidString.lowercased() }
        let path = row.text("cover_url"), prefix = "/api/v3/covers/release-group/"
        guard path.hasPrefix(prefix), path.utf8.count <= 84 else { return nil }
        let parts = path.dropFirst(prefix.count).split(separator: "?", maxSplits: 1, omittingEmptySubsequences: false)
        if parts.count == 2 {
            let size = parts[1].dropFirst(5)
            guard parts[1].hasPrefix("size="), (1...4).contains(size.count),
                  size.allSatisfy({ $0.isASCII && $0.isNumber }) else { return nil }
        }
        return UUID(uuidString: String(parts[0]))?.uuidString.lowercased()
    }

    internal func recentHistory(_ doc: Row, albums: Bool = false) -> LibraryContents {
        guard let section = doc.rows("sections").first(where: { $0.text("key") == "recently_played" }) else {
            return LibraryContents(note: "No recent plays to show.")
        }
        let content = section.row("content"), shelf = content.row("shelf")
        guard content.text("shape") == "shelf", shelf.text("source") == "local", shelf.text("type") == "tracks" else {
            return LibraryContents(note: "Listening history is unavailable on this server.")
        }
        var seen = Set<String>()
        // Parse the server offset once. Format the instant in the current locale at display time.
        let clock = DateFormatter()
        clock.locale = Locale(identifier: "en_US_POSIX")
        clock.dateFormat = "yyyy-MM-dd'T'HH:mm:ssXXX"
        clock.isLenient = false
        let listens = shelf.rows("items").compactMap { row -> RecentListen? in
            let title = row.text("title").trimmingCharacters(in: .whitespacesAndNewlines)
            guard row.text("kind") == "track" else { return nil }
            let artist = row.text("artist_name").trimmingCharacters(in: .whitespacesAndNewlines)
            let album = row.text("album_name").trimmingCharacters(in: .whitespacesAndNewlines)
            let local = row.local("local_album_id"), group = historyGroup(row)
            let recording = UUID(uuidString: row.text("musicbrainz_id"))?.uuidString.lowercased()
            if albums {
                guard !album.isEmpty, local != nil || group != nil || (recording != nil && !title.isEmpty) else { return nil }
                let entry = RecentListen(title: album, detail: artist, albumID: local, recording: recording,
                                         group: group, sourceTrack: title)
                return seen.insert(entry.albumKey).inserted ? entry : nil
            }
            guard !title.isEmpty else { return nil }
            let raw = row.text("listened_at")
            let playedAt = raw.range(of: #"^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:[.][0-9]{1,9})?(Z|[+-][0-9]{2}:[0-9]{2})$"#, options: .regularExpression).flatMap { _ in
                clock.date(from: String(raw.prefix(19)) + String(raw.suffix(raw.hasSuffix("Z") ? 1 : 6)))
            }
            let detail = [artist, album].filter { !$0.isEmpty }.joined(separator: " · ")
            // DN may omit the recording ID for an untagged local file. Use structured
            // tags only when there is no conflicting or malformed identifier.
            func absent(_ key: String) -> Bool { row[key] == nil || row[key] is NSNull }
            if absent("musicbrainz_id"), !artist.isEmpty, !album.isEmpty,
               absent("local_album_id") || local != nil, absent("release_group_mbid") || group != nil {
                return RecentListen(title: title, detail: detail, albumID: local, recording: nil, group: group,
                                    playedAt: playedAt, trackArtist: artist, trackAlbum: album)
            }
            return RecentListen(title: title, detail: detail, albumID: local, recording: recording, group: group, playedAt: playedAt)
        }
        return LibraryContents(listens: listens)
    }

    /// A history album opens its library page. Never play the original listen as a fallback.
    func listenAlbum(_ listen: RecentListen) async throws -> Pin? {
        guard let title = listen.sourceTrack else { return nil }
        if listen.albumID != nil || listen.group != nil {
            let sample = CatalogItem(kind: .album, title: listen.title, artist: listen.detail,
                                     context: "", requested: false, group: listen.group)
            return try await libraryAlbum(ArtistEntry(sample: sample, group: listen.group,
                                                      owned: true, albumID: listen.albumID, song: nil))
        }
        let event = RecentListen(title: title, detail: listen.detail, albumID: nil, recording: listen.recording)
        guard let track = try await findListen(event).track,
              track.albumTitle.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() == listen.title.lowercased()
        else { return nil }
        return TrackLink.album.target(track)
    }

    /// Even a single match on page one must be checked against later pages.
    func findListen(_ listen: RecentListen) async throws -> ListenMatch {
        if listen.isAlbum { return ListenMatch(message: "Choose an individual song to play.") }
        guard listen.canResolve else { return ListenMatch(message: "Local copy unknown.") }
        var match: Track?, cursor: String?
        var seen = Set<String>()
        for _ in 0..<5 {
            try Task.checkCancellation()
            let page = try await tracks(favorites: false, cursor: cursor, term: listen.title, limit: 100)
            for song in page.items where listen.matches(song) {
                if let match, match.id != song.id { return ListenMatch(message: "Multiple local copies. Choose one in Search.") }
                match = song
            }
            guard let more = page.next else {
                if let match { return ListenMatch(track: match) }
                return ListenMatch(message: "No local copy available.")
            }
            guard seen.insert(more).inserted, !page.items.isEmpty else { break }
            cursor = more
        }
        return ListenMatch(message: "Couldn’t verify the local copy.")
    }
}
