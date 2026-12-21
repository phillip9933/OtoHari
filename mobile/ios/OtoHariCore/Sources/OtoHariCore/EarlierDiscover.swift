import Foundation
import CoreFoundation

/// Read just the projected Discover rows. Match the shipping 3.2 registry before deduplicating.
public struct EarlierDiscover: Sendable {
    public let layout: DiscoverLayout
    public let skipped: Int

    private static let modernIDs = [
        "discover_queue": "weekly_set",
        "top_picks": "weekly_set",
        "listeners_like_you": "weekly_set",
        "artists_you_might_like": "weekly_set",
        "because_you_listen_to": "taste",
        "popular_in_your_genres": "popular_albums",
        "fresh_releases": "new_from_your_artists",
        "new_from_followed": "new_from_your_artists",
        "missing_essentials": "gaps_in_your_artists",
        "rediscover": "from_your_shelves",
        "unexplored_genres": "genre_list",
        "globally_trending": "trending_artists"
    ]
    private static let aliases = [
        "weekly_set": "preview_week",
        "past_weeks": "preview_past",
        "later": "preview_later",
        "your-year": "year",
        "popular_albums": "popular_month",
        "trending_artists": "trending_month",
        "your_top_albums": "top_month",
        "rediscover": "from_your_shelves"
    ]
    private static let retired = ["lastfm_recent_scrobbles", "lastfm_weekly_artist_chart", "lastfm_weekly_album_chart"]

    static func migratedKey(_ key: String) -> String? {
        retired.contains(key) ? nil : (modernIDs[key] ?? key)
    }

    public init?(_ raw: String, current: DiscoverLayout) {
        guard let (modern, inherited, rows) = earlierSections(raw) else { return nil }
        var seen = Set<DiscoverBlock>()
        var blocks = [DiscoverBlock]()
        var draft = current
        var omitted = 0
        for row in rows {
            guard let id = row["id"] as? String else { return nil }
            let original = String(id.dropFirst("discover-".count))
            guard id.hasPrefix("discover-"), let key = modern ? Self.migratedKey(original) : original,
                  let block = DiscoverBlock(rawValue: Self.aliases[key] ?? key), seen.insert(block).inserted else {
                omitted += 1
                continue
            }
            if row["hidden"] as? Bool == true || inherited.contains("discover-" + key) { continue }
            blocks.append(block)
            draft.rename(block, row["title"] as? String)
            draft.style(block, SavedHome.display(row, "discover-" + key))
        }
        guard draft.replaceVisible(blocks) else { return nil }
        layout = draft
        skipped = omitted
    }
}

// Both projections have the same limits. Neither imports or evaluates filter definitions.
private func earlierSections(_ raw: String) -> (Bool, Set<String>, [Row])? {
    func boolean(_ value: Any?) -> Bool? {
        guard let number = value as? NSNumber, CFGetTypeID(number) == CFBooleanGetTypeID() else { return nil }
        return number.boolValue
    }
    guard raw.utf8.count <= SavedHome.limit, !raw.utf8.contains(0),
          raw.utf8.filter({ $0 == 123 || $0 == 91 }).count <= 512,
          let root = try? JSONSerialization.jsonObject(with: Data(raw.utf8)) as? Row,
          let modern = boolean(root["modern"]), let hidden = root["hidden"] as? [String], hidden.count <= 192,
          let rows = root["sections"] as? [Row], (1...192).contains(rows.count) else { return nil }
    for row in rows {
        for key in ["hidden", "preview"] where row[key] != nil && boolean(row[key]) == nil { return nil }
    }
    return (modern, Set(hidden), rows)
}

public struct EarlierLibrary: Sendable {
    public let layout: LibraryLayout
    public let skipped: Int

    public init?(_ raw: String, current: LibraryLayout) {
        guard let (_, inherited, rows) = earlierSections(raw) else { return nil }
        var seen = Set<LibraryBlock>()
        var blocks = [LibraryBlock]()
        var draft = current
        var omitted = 0
        for row in rows {
            guard let id = row["id"] as? String else { return nil }
            guard id.hasPrefix("library-"), let block = LibraryBlock(rawValue: String(id.dropFirst("library-".count))),
                  seen.insert(block).inserted else { omitted += 1; continue }
            if row["hidden"] as? Bool == true || inherited.contains(id) { continue }
            blocks.append(block)
            draft.rename(block, row["title"] as? String)
            draft.style(block, SavedHome.display(row, id))
        }
        guard draft.replaceVisible(blocks) else { return nil }
        layout = draft
        skipped = omitted
    }
}
