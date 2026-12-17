import Foundation

/// The released genre route accepts one name, bounded by UTF-8 bytes.
public func genreGuide(_ input: String) -> DiscoverGuide? {
    let name = input.trimmingCharacters(in: .whitespacesAndNewlines)
    guard (1...200).contains(name.utf8.count), name.rangeOfCharacter(from: .controlCharacters) == nil,
          !name.contains("\\"), !name.split(separator: "/").contains(where: { $0 == "." || $0 == ".." })
    else { return nil }
    return DiscoverGuide(title: name, items: [], block: .genres, genre: Pin(.genre, name, name))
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
        return ExplorePage(items: owned + rows(popular), next: more ? offset + 24 : nil,
                           notice: "", genreLibraryCount: owned.count)
    }
}
