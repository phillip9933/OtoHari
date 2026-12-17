import Foundation

/// Share section order only. Pins, mixes, library IDs and credentials stay on the source device.
public struct HomeArrangement: Equatable, Sendable {
    public let shelves: [HomeShelf]
    public let recent: Bool

    public init(_ layout: HomeLayout) {
        shelves = layout.shelves
        recent = layout.recent
    }

    public func applying(to layout: HomeLayout, titles: [HomeShelf: String]? = nil) -> HomeLayout {
        HomeLayout(pins: layout.pins, recent: recent, shelves: shelves, mixes: layout.mixes, smart: layout.smart, titles: titles ?? layout.titles)
    }

    // Bit 0 includes recent tracks. Versions 4/5 escape extended slots with digit 30. Versions 6/7 add shortcuts and 8/9 Discover preferences.
    public static let inputLimit = 120
    private static let escape = 30
    private static func version(_ indices: [Int]) -> Int {
        if indices.contains(where: { $0 >= 52 }) { return 8 }
        if indices.contains(where: { $0 >= 48 }) { return 6 }
        if indices.contains(where: { $0 >= escape }) { return 4 }
        return indices.contains(where: { $0 >= 23 }) ? 2 : 0
    }
    // Wire order shared with Android. Append only, independent of enum declaration order.
    static let alphabet = Array("ABCDEFGHJKMNPQRSTUVWXYZ23456789")
    static let slots: [HomeShelf] = [.mixes, .stations, .playlists, .smart, .savedMixes,
        .top, .popular, .trending, .artists, .genres, .favorites, .rated, .shuffle,
        .played, .added, .libraryArtists, .libraryAlbums, .latest, .anniversaries,
        .newReleases, .rediscover, .neverPlayed, .highlights,
        .week, .further, .later, .past, .following, .followedReleases, .concerts,
        .tracks, .listens, .popularMonth, .trendingMonth, .topMonth,
        .exploration, .gaps, .topPicks, .lounge, .because,
        .moreArtists, .genrePicks, .essentials, .unexplored, .worldwide,
        .scrobbles, .weeklyArtists, .weeklyAlbums, .byEar, .taste, .forPlaylist, .requests, .told, .groups, .loved, .nextPick, .kept,
        .fresh, .newFollowed, .deck, .libraryGenres]

    public static let presets: [(String, HomeArrangement)] = [
        ("Quick play", HomeArrangement(HomeLayout(shelves: [.played, .playlists, .favorites, .shuffle]))),
        ("Discovery", HomeArrangement(HomeLayout(recent: false, shelves: [.mixes, .newReleases, .stations, .rediscover, .neverPlayed]))),
        ("My library", HomeArrangement(HomeLayout(shelves: [.added, .smart, .savedMixes, .rated, .artists, .genres])))
    ]

    public var summary: String {
        let labels = shelves.map { $0.title } + (recent ? ["Recently added tracks"] : [])
        return labels.isEmpty ? "Pins only" : labels.joined(separator: " · ")
    }

    // Cycle weights 2...30 so no slot ever has zero weight or the checksum's weight (1).
    static func checkDigit(_ values: [Int]) -> Int {
        let sum = values.enumerated().reduce(0) { $0 + ($1.offset % 29 + 2) * $1.element }
        return (31 - sum % 31) % 31
    }

    public var code: String {
        let indices = shelves.map { Self.slots.firstIndex(of: $0)! }
        var digits = [Self.version(indices) + (recent ? 1 : 0)]
        for index in indices {
            if index >= Self.escape { digits += [Self.escape, index - Self.escape] }
            else { digits.append(index) }
        }
        var result = ""
        for (index, digit) in (digits + [Self.checkDigit(digits)]).enumerated() {
            if index > 0 && index % 4 == 0 { result.append("-") }
            result.append(Self.alphabet[digit])
        }
        return result
    }

    public init?(code raw: String) {
        guard raw.utf8.count <= Self.inputLimit, raw.utf8.allSatisfy({ $0 < 128 }) else { return nil }
        let values = raw.uppercased().filter { $0 != "-" && $0 != " " }.map { Self.alphabet.firstIndex(of: $0) ?? -1 }
        guard raw.utf8.count - values.count <= 32, values.count >= 2, let first = values.first, (0...9).contains(first), !values.contains(-1),
              values.last == Self.checkDigit(Array(values.dropLast())) else { return nil }
        var indices = [Int]()
        var payload = values.dropFirst().dropLast().makeIterator()
        while var digit = payload.next() {
            if digit == Self.escape {
                guard let extra = payload.next() else { return nil }
                digit += extra
            }
            guard Self.slots.indices.contains(digit), !indices.contains(digit) else { return nil }
            indices.append(digit)
        }
        guard Self.version(indices) == (first & 14) else { return nil }
        shelves = indices.map { Self.slots[$0] }
        recent = first % 2 == 1
    }
}
