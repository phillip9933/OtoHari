import Foundation

/// The released genre route accepts one name, bounded by UTF-8 bytes.
public func genreGuide(_ input: String) -> DiscoverGuide? {
    guard let name = genreName(input) else { return nil }
    return DiscoverGuide(title: name, items: [], block: .genres, genre: Pin(.genre, name, name))
}

private func genreName(_ input: String) -> String? {
    let name = input.trimmingCharacters(in: .whitespacesAndNewlines)
    guard (1...200).contains(name.utf8.count), name.rangeOfCharacter(from: .controlCharacters) == nil,
          !name.contains("\\"), !name.split(separator: "/").contains(where: { $0 == "." || $0 == ".." })
    else { return nil }
    return name
}

/// Keep DN order on Discover. Only index the full list when the picker opens.
public struct GenreDirectory {
    private static func names(_ rows: [Pick], limit: Int = .max) -> [String] {
        var seen = Set<String>(), result = [String]()
        for row in rows where row.pin.kind == .genre {
            guard let name = genreName(row.pin.key), seen.insert(name.lowercased()).inserted else { continue }
            result.append(name)
            if result.count == limit { break }
        }
        return result
    }

    public static func preview(_ rows: [Pick]) -> [String] { names(rows, limit: 4) }

    private let entries: [(name: String, key: String)]

    public init(_ rows: [Pick]) {
        entries = Self.names(rows).map { ($0, DownloadSearch.fold($0)) }.sorted { $0.1 < $1.1 }
    }

    public func search(_ term: String) -> (names: [String], exact: String?) {
        let text = term.trimmingCharacters(in: .whitespacesAndNewlines)
        let query = DownloadSearch.fold(text)
        var exact: String?
        var first = [String](), other = [String]()
        for (name, key) in entries {
            // Keyboard submission must use the original DN spelling, including accents.
            if key == query, exact == nil || name.caseInsensitiveCompare(text) == .orderedSame { exact = name }
            if query.isEmpty || key.hasPrefix(query) { first.append(name) }
            else if key.contains(query) { other.append(name) }
        }
        return (first + other, exact)
    }
}

// An unlisted style can have recommendations on DN. Keep it outside library results and selection.
public extension BrowseSource {
    func genreSearchGuide(_ picks: [Pick], libraryOnly: Bool, offline: Bool) -> DiscoverGuide? {
        guard destination == .genres, detail == nil, section == nil, !libraryOnly, !offline,
              !SongLink.present(query), let target = genreGuide(query) else { return nil }
        let exact = picks.contains {
            $0.pin.kind == .genre &&
            $0.pin.key.trimmingCharacters(in: .whitespacesAndNewlines).caseInsensitiveCompare(target.title) == .orderedSame
        }
        return exact ? nil : target
    }
}

public extension DroppedNeedle.LibrarySession {
    func genrePage(_ genre: Pin, offset: Int = 0) async throws -> ExplorePage {
        guard genre.kind == .genre, genreGuide(genre.key)?.title == genre.key, (0...(Int.max - 24)).contains(offset)
        else { throw DNError.invalidResponse }
        let response = try await read("home/genre", query: [
            .init(name: "limit", value: "24"), .init(name: "artist_offset", value: String(offset)),
            .init(name: "album_offset", value: String(offset))
        ], component: genre.key)
        guard response.text("genre") == genre.key else { throw DNError.invalidResponse }
        func rows(_ section: Row) -> [ExploreItem] {
            let albums = section.rows("albums").compactMap { ExploreItem($0, section: .popular, note: $0.text("release_date")) }
            let artists = section.rows("artists").compactMap { ExploreItem($0, section: .trending) }
            return albums + artists
        }
        // DN repeats the same library section on every popular page.
        let owned = offset == 0 ? rows(response.row("library")) : []
        let popular = response.row("popular")
        let more = popular["has_more_artists"] as? Bool == true || popular["has_more_albums"] as? Bool == true
        // Reuse the normal artwork pipeline. Never load a URL embedded in the response.
        var covers = [String]()
        for album in response.row("genre_artwork").rows("albums") {
            guard let id = album["album_id"] as? String, let key = CollectionArt.trackTile("album:" + id),
                  !covers.contains(key) else { continue }
            covers.append(key)
            if covers.count == 4 { break }
        }
        return ExplorePage(items: owned + rows(popular), next: more ? offset + 24 : nil,
                           notice: "", genreLibraryCount: owned.count, genreCovers: covers)
    }
}
