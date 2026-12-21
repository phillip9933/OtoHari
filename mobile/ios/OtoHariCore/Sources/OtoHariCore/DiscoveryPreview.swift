import Foundation

/// Keep catalog entries separate from library IDs, even for releases the listener owns.
public struct DiscoveryCard: Sendable {
    public let title, subtitle: String
    public let tile: String?
    public let weekly: WeeklyAlbum?
    public let guide: DiscoverGuide?
    public internal(set) var preference: String? = nil

    // Keep the same release selected after a refresh or a new library arrival.
    fileprivate var focusID: String? {
        if let weekly {
            let id = weekly.group.map { "group:" + $0 } ?? weekly.local.map { "album:" + $0.key }
            return id.map { weekly.heading + ":" + $0 }
        }
        if let preference { return preference }
        guard let items = guide?.items, items.count == 1, let item = items.first else { return nil }
        // A chart song can link to an album shared by several cards.
        // Use the recording itself, never the cover or the parent album.
        if let recording = item.song?.recording { return "recording:" + recording }
        if let group = item.album?.group { return "group:" + group }
        if let album = item.album?.albumID { return "album:" + album }
        if let artist = item.artist { return "artist:" + artist.id }
        if let local = item.local, local.kind == .artist || local.kind == .genre { return local.id }
        return nil
    }

    public func returnKey(_ index: Int) -> String {
        "card:" + String(index) + ":" + (focusID ?? "")
    }

    public var recommendationDetail: String {
        if let reason = weekly?.reason, !reason.isEmpty { return reason }
        guard let item = guide?.items.first else { return "" }
        let percent = item.matchPercent.map { String($0) + "% match" } ?? ""
        return [percent, item.note].filter { !$0.isEmpty }.joined(separator: " · ")
    }

    /// Only unowned, individually identified recommendations can offer a sample.
    public var sampleItem: CatalogItem? {
        if let weekly { return weekly.sampleItem }
        guard let items = guide?.items, items.count == 1, let item = items.first, item.local == nil else { return nil }
        if let track = item.trackPreview { return track }
        guard let album = item.album, !item.hasLibraryAlbum, album.albumID == nil, !album.owned,
              !album.sample.artist.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
        return album.sample
    }
}

public extension Array where Element == DiscoveryCard {
    func returnIndex(_ key: String, capacity: Int) -> Int? {
        let parts = key.split(separator: ":", maxSplits: 2, omittingEmptySubsequences: false)
        guard parts.count >= 2, parts[0] == "card", let before = Int(parts[1]), before >= 0,
              !isEmpty, capacity > 0 else { return nil }
        let visible = Swift.min(count, capacity)
        let fallback = Swift.min(before, visible - 1)
        guard parts.count == 3, !parts[2].isEmpty else { return fallback }
        let id = String(parts[2])
        if self[fallback].focusID == id { return fallback }
        return prefix(visible).firstIndex { $0.focusID == id } ?? fallback
    }
}

public struct DiscoveryPreview: Sendable {
    public let cards: [DiscoveryCard]
    public let note: String
    private let weekAnswered: Int?
    public let weeklyRefresh: WeeklyRefresh?

    init(cards: [DiscoveryCard], note: String, weekAnswered: Int? = nil, weeklyRefresh: WeeklyRefresh? = nil) {
        self.weeklyRefresh = weeklyRefresh
        self.cards = cards
        self.note = note
        self.weekAnswered = weekAnswered
    }

    // The display may show only the first few cards. Count the complete set.
    public func summary(_ language: AppLanguage) -> String {
        weekSummary(language, answered: weekAnswered, total: cards.count, note: note)
    }
}

public extension DiscoverGuide {
    /// A tile opens its own details. View all retains the original chart, reasons and order.
    func preview(capacity: Int) -> DiscoveryPreview {
        let cards = items.prefix(capacity).map {
            DiscoveryCard(title: $0.title, subtitle: $0.subtitle, tile: $0.tile, weekly: nil,
                          guide: DiscoverGuide(title: title, items: [$0], block: block))
        }
        return DiscoveryPreview(cards: cards, note: notice)
    }
}

/// The server chooses the first unanswered album. Never infer it from the set order.
func nextDiscoverPick(_ home: Row, access: LibraryAccess? = nil) -> DiscoveryPreview {
    let preview = home.row("discover_preview")
    let row = preview.row("next")
    guard let album = WeeklyAlbum(row, tab: .week, access: access) else {
        let date = weeklyDate(preview["next_set_at"])
        return DiscoveryPreview(cards: [], note: date.isEmpty ? "No new pick right now." : "Next set " + date)
    }
    let tile = album.local.map { "album:" + $0.key } ?? album.group.map { "group:" + $0 }
    let subtitle = [album.artist, album.membership].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: " · ")
    let card = DiscoveryCard(title: album.title, subtitle: subtitle, tile: tile, weekly: album, guide: nil)
    return DiscoveryPreview(cards: [card], note: row.text("reason"))
}

extension DroppedNeedle.LibrarySession {
    func discoveryPreview(_ shelf: HomeShelf, period: ChartPeriod = .month) async throws -> DiscoveryPreview {
        if shelf == .told {
            let page = try await discoverChoices()
            let cards = page.items.map {
                DiscoveryCard(title: $0.title, subtitle: $0.subtitle.isEmpty ? $0.section : $0.subtitle,
                              tile: $0.tile, weekly: nil, guide: nil, preference: $0.key)
            }
            return DiscoveryPreview(cards: cards, note: page.note)
        }
        if shelf == .groups {
            let taste = try await discoverTaste()
            let cards = taste.groups.map { group -> DiscoveryCard in
                let anchor = group.anchor ?? group.artists.first?.id
                return DiscoveryCard(title: group.name, subtitle: group.shareLabel,
                                     tile: anchor.map { "artist:" + $0 }, weekly: nil, guide: nil, preference: anchor)
            }
            return DiscoveryPreview(cards: cards, note: taste.updating ? "Your recommendations are updating." : "")
        }
        if let tab = shelf.weekly {
            let page = try await weekly(tab)
            return page.shelfPreview(tab)
        }
        guard let section = shelf.explore else { throw DNError.invalidResponse }
        let page = try await explore(section, period: period)
        let cards = page.items.map {
            DiscoveryCard(title: $0.title, subtitle: $0.subtitle, tile: $0.tile, weekly: nil,
                          guide: DiscoverGuide(title: shelf.titleFor(period), items: [$0]))
        }
        return DiscoveryPreview(cards: cards, note: page.notice)
    }
}

extension WeeklyPage {
    func shelfPreview(_ tab: WeeklyTab) -> DiscoveryPreview {
        let cards = albums.map { album -> DiscoveryCard in
            let detail = [album.artist, album.status, album.heading].filter { !$0.isEmpty }.joined(separator: " · ")
            let tile = album.local.map { "album:" + $0.key } ?? album.group.map { "group:" + $0 }
            return DiscoveryCard(title: album.title, subtitle: detail, tile: tile, weekly: album, guide: nil)
        }
        return DiscoveryPreview(cards: cards, note: note, weekAnswered: tab == .week ? answered([]) : nil,
                                weeklyRefresh: updating ? WeeklyRefresh() : nil)
    }
}
