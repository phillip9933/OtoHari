import Foundation

/// Store IDs per shelf and share the file index across sections.
public struct FilteredDownloads: Sendable {
    public let name: String
    let ids: [String]
    let files: [String: Track]
    public let note: InterfaceLabel?
    public internal(set) var grouped: LibraryContents?
    public var count: Int { ids.count }
    public func songs() -> [Track] { ids.compactMap { files[$0] } }
    public func preview(_ limit: Int) -> [Pick] {
        if let grouped { return Array(grouped.picks.prefix(limit)) }
        return ids.prefix(limit).compactMap { files[$0].map { Pick($0.pin, name) } }
    }
}

extension FilteredSection {
    // Sort parent rows once. A track can appear under multiple credits, but
    // the flattened queue plays it only once and keeps album sequence.
    func localParents(_ parents: [Pick], files: [String: Track]) -> FilteredDownloads {
        let text = DownloadSearch.fold(query.trimmingCharacters(in: .whitespacesAndNewlines))
        var rows = [(pick: Pick, value: Double)]()
        for pick in parents {
            if !text.isEmpty && !DownloadSearch.fold(pick.pin.title).contains(text)
                && !DownloadSearch.fold(pick.pin.detail).contains(text) { continue }
            let value: Double
            switch order {
            case .year: value = Double(pick.tracks.lazy.compactMap(\.year).first ?? 0)
            case .added: value = pick.tracks.compactMap(\.dateAdded).max() ?? 0
            case .albums: value = Double(Set(pick.tracks.map { $0.albumId.isEmpty ? $0.albumTitle : $0.albumId }).count)
            case .artist, .name: value = 0
            }
            rows.append((pick, value))
        }
        rows.sort { a, b in
            if a.value != b.value { return a.value < b.value }
            let left = a.pick.pin, right = b.pick.pin
            if order == .artist {
                let byArtist = left.detail.localizedCaseInsensitiveCompare(right.detail)
                if byArtist != .orderedSame { return byArtist == .orderedAscending }
            }
            let byName = left.title.localizedCaseInsensitiveCompare(right.title)
            return byName == .orderedSame ? left.id < right.id : byName == .orderedAscending
        }
        if rules.filter.descending { rows.reverse() }
        var seen = Set<String>()
        var ids = [String]()
        for row in rows {
            for track in row.pick.tracks where seen.insert(track.id).inserted { ids.append(track.id) }
        }
        let note: InterfaceLabel? = ids.isEmpty ? .savedNoMatches : nil
        return FilteredDownloads(name: name, ids: ids, files: files, note: note,
                                 grouped: LibraryContents(picks: rows.map(\.pick), note: note))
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

    func matches(_ track: Track, favorite: Int?, rating: Int?, device: Bool) -> Bool? {
        let filter = rules.filter
        let any = rules.any
        var missing = false
        if filter.favorites {
            if device && favorite == nil { missing = true }
            else if (favorite == 1) == any { return any }
        }
        if filter.rating > 0 {
            if let rating {
                let match = filter.atMost ? (1...filter.rating).contains(rating) : rating >= filter.rating
                if match == any { return any }
            } else { missing = true }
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
            case .notFavorite: match = device ? favorite.map { $0 == 0 } : favorite == 0
            case .exactRating: match = rating.map { $0 == Int(value) }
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
            let match = child.matches(track, favorite: favorite, rating: rating, device: device)
            if match == any { return any }
            if match == nil { missing = true }
        }
        return missing ? nil : (!any || rules.count == 0)
    }
}

extension FilteredSection {
    func savedIDs(_ tracks: [Track], ledger: FeedbackLedger, unknown: (String) -> Bool) -> [String] {
        rules.savedIDs(tracks, ledger: ledger, query: query, favoritesOnly: favoritesOnly, unknown: unknown)
    }
}

extension SmartRules {
    func savedIDs(_ tracks: [Track], ledger: FeedbackLedger, query: String, favoritesOnly: Bool,
                  device: Bool = false, excluded: Set<String> = [], unknown: (String) -> Bool) -> [String] {
        let test = SavedRule(self)
        let text = query.trimmingCharacters(in: .whitespacesAndNewlines)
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
            guard !excluded.contains(track.id), track.containsText(text) else { return false }
            let favorite = ledger[track.id, .favorite]?.value
            let rating = ledger[track.id, .rating]?.value
            let missingScope = favoritesOnly && device && favorite == nil
            guard !favoritesOnly || favorite == 1 || missingScope else { return false }
            // Only an exact cached match may fill an unknown field. Even then,
            // an explicit local mismatch in either the scope or rules wins.
            let result = test.matches(track, favorite: favorite, rating: device ? rating : (rating ?? 0), device: device)
            if result == false { return false }
            return missingScope || result == nil ? unknown(track.id) : true
        }
        let reverse = filter.descending && filter.sort != .standard
        return matches.sorted { reverse ? before($1, $0) : before($0, $1) }.map(\.id)
    }
}
