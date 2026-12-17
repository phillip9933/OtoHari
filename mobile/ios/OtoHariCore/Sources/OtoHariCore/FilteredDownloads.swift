import Foundation

/// Store IDs per shelf and share the file index across sections.
public struct FilteredDownloads: Sendable {
    public let name: String
    let ids: [String]
    let files: [String: Track]
    public let note: String
    public internal(set) var grouped: LibraryContents?
    public var count: Int { ids.count }
    public func songs() -> [Track] { ids.compactMap { files[$0] } }
    public func preview(_ limit: Int) -> [Pick] {
        if let grouped { return Array(grouped.picks.prefix(limit)) }
        return ids.prefix(limit).compactMap { files[$0].map { Pick($0.pin, name) } }
    }
}

private extension Track {
    func containsText(_ text: String) -> Bool {
        text.isEmpty || title.localizedCaseInsensitiveContains(text) || artistName.localizedCaseInsensitiveContains(text) ||
            albumTitle.localizedCaseInsensitiveContains(text) || albumArtistName?.localizedCaseInsensitiveContains(text) == true
    }
}

extension SmartRules {
    var canEvaluateSaved: Bool {
        filter.sort != .plays &&
            extras.keys.allSatisfy { $0.trackText || [.genre, .notGenre, .notFavorite, .query, .exactRating, .year, .from, .through, .formats, .without].contains($0) } &&
            groups.allSatisfy(\.canEvaluateSaved)
    }
}

private let lossless = Set(losslessFormats.split(separator: ",").map(String.init))

// Unknown source tags are different from a negative match. Resolve a group
// immediately on any true (OR) or any false (AND), even with missing siblings.
private struct SavedRule {
    let rules: SmartRules
    let children: [SavedRule]
    let formats: Set<String>

    init(_ rules: SmartRules) {
        self.rules = rules
        children = rules.groups.map(SavedRule.init)
        let list = rules.extras[.formats] ?? rules.extras[.without] ?? ""
        formats = Set(list.lowercased().split(separator: ",").map(String.init))
    }

    func matches(_ track: Track, favorite: Int?, rating: Int) -> Bool? {
        let filter = rules.filter
        let any = rules.any
        var missing = false
        if filter.favorites && (favorite == 1) == any { return any }
        if filter.rating > 0 {
            let match = filter.atMost ? (1...filter.rating).contains(rating) : rating >= filter.rating
            if match == any { return any }
        }
        if filter.encoding != .any {
            if let format = track.format {
                let match = lossless.contains(format) == (filter.encoding == .lossless)
                if match == any { return any }
            } else { missing = true }
        }
        for (field, raw) in rules.extras {
            let value = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            let match: Bool?
            switch field {
            case .query: match = track.containsText(value)
            case .genre: match = track.seed?.genre?.caseInsensitiveCompare(value) == .orderedSame
            case .notGenre: match = track.seed?.genre != nil && track.seed?.genre?.caseInsensitiveCompare(value) != .orderedSame
            case .notFavorite: match = favorite == 0
            case .exactRating: match = rating == Int(value)
            case .year: match = track.year.map { $0 == Int(value) }
            case .from: match = track.year.map { $0 >= (Int(value) ?? 10000) }
            case .through: match = track.year.map { $0 <= (Int(value) ?? 0) }
            case .formats: match = track.format.map(formats.contains)
            case .without: match = track.format.map { !formats.contains($0) }
            default: match = field.matchesText(track, value)
            }
            if match == any { return any }
            if match == nil { missing = true }
        }
        for child in children {
            let match = child.matches(track, favorite: favorite, rating: rating)
            if match == any { return any }
            if match == nil { missing = true }
        }
        return missing ? nil : (!any || rules.count == 0)
    }
}

extension FilteredSection {
    func savedIDs(_ tracks: [Track], ledger: FeedbackLedger, unknown: (String) -> Bool) -> [String] {
        let test = SavedRule(rules)
        let text = query.trimmingCharacters(in: .whitespacesAndNewlines)
        let filter = rules.filter
        func before(_ a: Track, _ b: Track) -> Bool {
            switch filter.sort {
            case .added:
                if (a.dateAdded ?? 0) != (b.dateAdded ?? 0) { return (a.dateAdded ?? 0) < (b.dateAdded ?? 0) }
            case .artist:
                let comparison = a.artistName.localizedCaseInsensitiveCompare(b.artistName)
                if comparison != .orderedSame { return comparison == .orderedAscending }
            case .album:
                let comparison = a.albumTitle.localizedCaseInsensitiveCompare(b.albumTitle)
                if comparison != .orderedSame { return comparison == .orderedAscending }
                if (a.discNumber ?? 1) != (b.discNumber ?? 1) { return (a.discNumber ?? 1) < (b.discNumber ?? 1) }
                if a.trackNumber != b.trackNumber { return (a.trackNumber ?? Int.max) < (b.trackNumber ?? Int.max) }
            default: break
            }
            let comparison = a.title.localizedCaseInsensitiveCompare(b.title)
            return comparison == .orderedSame ? a.id < b.id : comparison == .orderedAscending
        }
        let matches = tracks.filter { track in
            let favorite = ledger[track.id, .favorite]?.value
            return (!favoritesOnly || favorite == 1) && track.containsText(text) &&
                (test.matches(track, favorite: favorite, rating: ledger[track.id, .rating]?.value ?? 0) ?? unknown(track.id))
        }
        let reverse = filter.descending && filter.sort != .standard
        return matches.sorted { reverse ? before($1, $0) : before($0, $1) }.map(\.id)
    }
}
