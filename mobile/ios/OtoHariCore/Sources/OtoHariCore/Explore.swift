import Foundation
import CoreFoundation

public enum ExploreSection: String, CaseIterable, Sendable {
    case popular = "Popular", trending = "Trending artists", top = "Your top albums"
    case following = "Following", releases = "New releases", concerts = "Concerts"

    public var chart: Bool { self == .popular || self == .trending || self == .top }

    fileprivate var route: String {
        switch self {
        case .popular: return "home/popular/albums"
        case .trending: return "home/trending/artists"
        case .top: return "home/your-top/albums"
        case .following: return "following/artists"
        case .releases: return "following/new-releases/recent"
        case .concerts: return "following/concerts"
        }
    }

    public func label(_ language: AppLanguage) -> String {
        switch self {
        case .popular: return language[.explorePopular]
        case .trending: return language[.exploreTrending]
        case .top: return language[.exploreTop]
        case .following: return language[.exploreFollowing]
        case .releases: return language[.exploreReleases]
        case .concerts: return language[.exploreConcerts]
        }
    }
}

public enum ChartPeriod: String, CaseIterable, Sendable {
    case week = "This week", month = "This month", year = "This year", all = "All time"
    var value: String {
        switch self {
        case .week: return "this_week"
        case .month: return "this_month"
        case .year: return "this_year"
        case .all: return "all_time"
        }
    }

    public func label(_ language: AppLanguage) -> String {
        switch self {
        case .week: return language[.thisWeek]
        case .month: return language[.exploreMonth]
        case .year: return language[.exploreYear]
        case .all: return language[.exploreAll]
        }
    }
}

public struct ExploreItem: Sendable {
    public let title: String
    private let detail: String
    private var listens: Int?
    public var subtitle: String { caption(.en) }

    // Only translate app-generated fields. A credit may literally read “In library”.
    public func caption(_ language: AppLanguage) -> String {
        if local?.kind == .genre { return language[.pinGenre] }
        guard let listens else { return detail }
        var parts = detail.isEmpty ? [] : [detail]
        if listens > 0 {
            parts.append(listens == 1 ? language[.singleListen] :
                language[.listenCount].replacingOccurrences(of: "{count}", with: String(listens)))
        }
        if album?.owned == true || local?.kind == .artist { parts.append(album?.place?.label ?? language[.exploreOwnedBadge]) }
        else if album?.sample.requested == true { parts.append(language[.pickRequested]) }
        return parts.joined(separator: " · ")
    }

    public let artist: CatalogArtist?
    public let album: ArtistEntry?
    public let local: Pin?
    let song: GuideSong?
    public var canLookUp: Bool { song != nil && local == nil }
    public var canPlay: Bool { song != nil && local?.kind == .album }
    public let trackPreview: CatalogItem?
    public internal(set) var matchPercent: Int?
    var hasLibraryAlbum = false
    public let note: String
    public private(set) var recommendation: Recommendation?
    public private(set) var fromJamBase = false
    var songArt: String?
    public var tile: String? {
        if let songArt { return songArt }
        if let local, local.kind == .album { return "album:" + local.key }
        if let artist { return "artist:" + artist.id }
        if let group = album?.group { return "group:" + group }
        return album?.albumID.map { "album:" + $0 } ?? song?.group.map { "group:" + $0 }
    }

    init(title: String, subtitle: String, local: Pin?, trackPreview: CatalogItem? = nil, song: GuideSong? = nil) {
        self.song = song
        self.title = title
        detail = subtitle
        self.local = local
        self.trackPreview = trackPreview
        artist = nil
        album = nil
        note = ""
    }

    var needsCatalog: Bool {
        trackPreview != nil || (artist != nil && local == nil) || (album?.group != nil && album?.albumID == nil)
    }

    init?(loved: LovedArtist) {
        self.init(["name": loved.name, "musicbrainz_id": loved.id], section: .trending)
    }

    init?(_ row: Row, section: ExploreSection, note: String = "", origin: RecommendationOrigin? = nil) {
        song = nil
        self.note = note
        trackPreview = nil
        func field(_ key: String) -> String { row.text(key).trimmingCharacters(in: .whitespacesAndNewlines) }
        func info(_ values: String...) -> String { values.filter { !$0.isEmpty }.joined(separator: " · ") }
        let concerts = section == .concerts
        let id = UUID(uuidString: row.text(section.chart ? "musicbrainz_id" : "artist_mbid"))?.uuidString.lowercased()
        let inLibrary = row["in_library"] as? Bool == true
        let key = row.local("local_album_id") ?? (inLibrary ? row.local("local_id") : nil)
        if !concerts { listens = row["listen_count"] as? Int ?? 0 }
        if concerts || section == .trending || section == .following {
            let name = field(concerts ? "artist_name" : "name")
            guard !name.isEmpty else { return nil }
            let pin = key.map { Pin(.artist, $0, name, radioID: id) }
            artist = id.flatMap { CatalogArtist(id: $0, name: name, detail: "", local: pin) }
            local = pin
            album = nil
            title = concerts && !field("event_name").isEmpty ? field("event_name") : name
            if concerts {
                // Credit the server-selected source even on a truncated Home or TV card.
                let source: String
                switch field("source") {
                case "jambase": source = "JamBase"; fromJamBase = true
                case "ticketmaster": source = "Ticketmaster"
                case "skiddle": source = "Skiddle"
                default: source = ""
                }
                let status = field("status")
                let alert = status == "cancelled" ? "Cancelled" : status == "rescheduled" ? "Rescheduled" : ""
                let city = field("city"), matched = field("matched_city")
                var distance = ""
                if !matched.isEmpty, let km = row["distance_km"] as? NSNumber,
                   CFGetTypeID(km) != CFBooleanGetTypeID(), (0.0...500.0).contains(km.doubleValue) {
                    distance = (km.doubleValue < 1 ? "<1" : String(km.doubleValue)) + " km"
                    if city.caseInsensitiveCompare(matched) != .orderedSame { distance += " from " + matched }
                }
                detail = info(source, alert, name, field("local_date"), field("venue_name"),
                                city.isEmpty && distance.isEmpty ? matched : city, field("region"), field("country_code"), distance)
            } else {
                detail = ""
            }
            return
        }
        let group = section.chart ? id : UUID(uuidString: row.text("release_group_mbid"))?.uuidString.lowercased()
        title = field("title")
        guard !title.isEmpty else { return nil }
        let credit = field("artist_name")
        let owned = inLibrary && (group != nil || key != nil)
        // A library flag or a local ID is enough to suppress catalog previews.
        // Playback still needs the verified ID above.
        hasLibraryAlbum = inLibrary || !field("local_id").isEmpty
        let year = (row["year"] as? Int).flatMap { (1...9999).contains($0) ? String($0) : nil }
        let date = section.chart ? year ?? "" : field("first_release_date")
        let sample = CatalogItem(kind: .album, title: title, artist: credit, context: date,
                                 requested: row["requested"] as? Bool == true, group: group,
                                 requestable: row["in_library"] as? Bool == false && (section == .releases || row["requested"] as? Bool == false),
                                 releaseDate: row.catalogDate)
        detail = info(credit, date)
        album = ArtistEntry(sample: sample, group: group, owned: owned, albumID: key, song: nil, place: row.albumPlace)
        if let origin, let group, !credit.isEmpty {
            let artistID = UUID(uuidString: row.text("artist_id"))?.uuidString.lowercased()
            recommendation = Recommendation(origin: origin, group: group, artistID: artistID, title: title, artist: credit)
        }
        artist = nil
        local = nil
    }
}

public struct ExplorePage: Sendable {
    public let items: [ExploreItem]
    public let next: Int?
    public let notice: String
    public let seenSection: ExploreSection?
    let genreLibraryCount: Int?
    public let genreCovers: [String]
    private var stationHeadings: [Int: InterfaceLabel] = [:]
    public var hasJamBase: Bool { items.contains(where: \.fromJamBase) }
    public func heading(at index: Int, language: AppLanguage = .en) -> String? {
        guard items.indices.contains(index) else { return nil }
        guard let owned = genreLibraryCount else { return stationHeadings[index].map { language[$0] } }
        if index == owned { return language[.explorePopular] }
        return index == 0 ? language[.exploreLibrary] : nil
    }
    // Keep ranked charts and the playable queue in server order. Group only
    // the station preview, retaining song occurrences even with equal titles.
    init(preview guide: DiscoverGuide) {
        guard guide.station != nil else {
            self.init(items: guide.items, next: nil, notice: guide.notice)
            return
        }
        var albums = [ExploreItem](), songs = [ExploreItem](), artists = [ExploreItem]()
        var genres = [ExploreItem](), other = [ExploreItem]()
        var seen = Set<String>()
        for row in guide.items {
            if let album = row.album {
                let key = album.albumID.map { "album:" + $0 } ?? album.group.map { "group:" + $0 }
                guard let key else { other.append(row); continue }
                if seen.insert(key).inserted { albums.append(row) }
            } else if row.local?.kind == .genre {
                genres.append(row)
            } else if let id = row.artist?.id {
                if seen.insert("artist:" + id).inserted { artists.append(row) }
            } else if let local = row.local, local.kind == .artist {
                if seen.insert("local:" + local.key).inserted { artists.append(row) }
            } else if row.song != nil || row.trackPreview != nil || row.local?.kind == .album {
                songs.append(row)
            } else { other.append(row) }
        }
        var ordered = [ExploreItem](), headings = [Int: InterfaceLabel]()
        func section(_ label: InterfaceLabel, _ rows: [ExploreItem]) {
            guard !rows.isEmpty else { return }
            headings[ordered.count] = label
            ordered.append(contentsOf: rows)
        }
        section(.navAlbums, albums)
        section(.navTracks, songs)
        section(.navArtists, artists)
        section(.navGenres, genres)
        section(.stationOther, other)
        self.init(items: ordered, next: nil, notice: guide.notice)
        stationHeadings = headings
    }

    public init(items: [ExploreItem], next: Int?, notice: String, seenSection: ExploreSection? = nil,
                genreLibraryCount: Int? = nil, genreCovers: [String] = []) {
        self.genreCovers = genreCovers
        self.genreLibraryCount = genreLibraryCount
        self.seenSection = seenSection
        self.items = items
        self.next = next
        self.notice = notice
    }
}

public extension DroppedNeedle.LibrarySession {
    func explore(_ section: ExploreSection, period: ChartPeriod = .month, offset: Int = 0, upcoming: Bool = false) async throws -> ExplorePage {
        guard offset >= 0, section.chart || offset == 0 else { throw DNError.invalidResponse }
        var query = [URLQueryItem]()
        if section.chart {
            query = [.init(name: "range", value: period.value), .init(name: "limit", value: "24"), .init(name: "offset", value: String(offset))]
        } else if upcoming {
            guard section == .releases, await supportsDN36() else { throw DNError.denied }
            query = [.init(name: "window", value: "upcoming"), .init(name: "include_owned", value: "true"), .init(name: "limit", value: "100")]
        } else if section == .releases {
            query = [.init(name: "days", value: "90"), .init(name: "include_owned", value: "true"), .init(name: "limit", value: "100")]
        }
        let response = try await read(section.route, query: query)
        guard let rows = response[section == .following ? "artists" : "items"] as? [Row] else { throw DNError.invalidResponse }
        var notice = ""
        if section == .concerts && response["configured"] as? Bool == false {
            notice = "Concert listings aren’t configured on this server."
        } else if upcoming {
            notice = "Artists you follow · Up to 100 upcoming releases"
        } else if section == .releases {
            notice = "Artists you follow · Last 90 days · Up to 100 releases"
        }
        var next: Int?
        if section.chart {
            // Older final pages may omit metadata. A supplied offset and
            // period must identify the page the listener actually requested.
            if let range = response["range_key"], range as? String != period.value { throw DNError.invalidResponse }
            if let start = response["offset"] {
                guard let number = start as? NSNumber, CFGetTypeID(number) != CFBooleanGetTypeID(),
                      start as? Int == offset else { throw DNError.invalidResponse }
            }
            if let more = response["has_more"] {
                guard let flag = more as? NSNumber, CFGetTypeID(flag) == CFBooleanGetTypeID() else {
                    throw DNError.invalidResponse
                }
                if flag.boolValue {
                    guard response["offset"] != nil, let number = response["limit"] as? NSNumber,
                          CFGetTypeID(number) != CFBooleanGetTypeID(),
                          let limit = response["limit"] as? Int, limit > 0, limit <= Int.max - offset else {
                        throw DNError.invalidResponse
                    }
                    next = offset + limit
                }
            }
        }
        let items = rows.compactMap { ExploreItem($0, section: section) }
        let eligible = section == .releases || (section == .concerts && response["configured"] as? Bool != false)
        return ExplorePage(items: items, next: next, notice: notice,
                           seenSection: !upcoming && eligible && items.count == rows.count ? section : nil)
    }
}
