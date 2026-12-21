import Foundation

public enum SmartCondition: String, Codable, CaseIterable, Sendable {
    case query, genre, formats, without, from, through, minPlays, maxPlays, older, within
    case notGenre, notFavorite, exactRating, year, plays
    case titleContains, titleIs, titleIsNot, artistContains, artistIs, artistIsNot, albumContains, albumIs, albumIsNot
    var trackText: Bool {
        switch self {
        case .titleContains, .titleIs, .titleIsNot, .artistContains, .artistIs, .artistIsNot, .albumContains, .albumIs, .albumIsNot: return true
        default: return false
        }
    }

    // The 1.8 Name rule checks the title alone. DN's q also searches artists and albums.
    func matchesText(_ track: Track, _ value: String) -> Bool {
        let raw: String
        switch self {
        case .titleContains, .titleIs, .titleIsNot: raw = track.title
        case .artistContains, .artistIs, .artistIsNot: raw = track.artistName
        case .albumContains, .albumIs, .albumIsNot: raw = track.albumTitle
        default: return false
        }
        guard !raw.isEmpty else { return false }
        let actual = DownloadSearch.fold(raw)
        let needle = DownloadSearch.fold(value.trimmingCharacters(in: .whitespacesAndNewlines))
        switch self {
        case .titleContains, .artistContains, .albumContains: return actual.contains(needle)
        case .titleIs, .artistIs, .albumIs: return actual == needle
        default: return actual != needle
        }
    }

    public var label: String {
        switch self {
        case .titleContains: return "Name contains"
        case .titleIs: return "Name is"
        case .titleIsNot: return "Name is not"
        case .artistContains: return "Artist contains"
        case .artistIs: return "Artist is"
        case .artistIsNot: return "Artist is not"
        case .albumContains: return "Album contains"
        case .albumIs: return "Album is"
        case .albumIsNot: return "Album is not"
        case .notGenre: return "Exclude genre"
        case .notFavorite: return "Exclude favorites"
        case .exactRating: return "Exact rating (1–5)"
        case .year: return "Exact year"
        case .plays: return "Exact play count"
        case .query: return "Search library"
        case .genre: return "Genre"
        case .formats: return "Formats, e.g. flac,mp3"
        case .without: return "Exclude formats"
        case .from: return "From year"
        case .through: return "Through year"
        case .minPlays: return "At least this many plays"
        case .maxPlays: return "At most this many plays"
        case .older: return "Not played in days"
        case .within: return "Played within days"
        }
    }

    var usesPlayHistory: Bool { [.minPlays, .maxPlays, .plays, .older, .within].contains(self) }

    func valid(_ value: String) -> Bool {
        switch self {
        case .titleContains, .titleIs, .titleIsNot, .artistContains, .artistIs, .artistIsNot, .albumContains, .albumIs, .albumIsNot:
            return value.utf16.count <= 200 && !DownloadSearch.fold(value.trimmingCharacters(in: .whitespacesAndNewlines)).isEmpty &&
                value.rangeOfCharacter(from: .controlCharacters) == nil
        case .query: return !value.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        case .genre, .notGenre: return !value.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && value.utf16.count <= 160
        case .notFavorite: return value == "true"
        case .exactRating: return (1...5).contains(Int(value) ?? 0)
        case .formats, .without:
            return value.utf16.count <= 300 && value.components(separatedBy: ",").allSatisfy {
                $0.range(of: #"^[A-Za-z0-9][A-Za-z0-9_.+-]{0,31}$"#, options: .regularExpression) != nil
            }
        case .from, .through, .year: return (1...9999).contains(Int(value) ?? -1)
        case .minPlays, .maxPlays, .plays: return (0...1_000_000).contains(Int(value) ?? -1)
        case .older, .within: return (1...36500).contains(Int(value) ?? -1)
        }
    }
}

/// Restrictions outside the Match any group, retained when saving a device playlist.
public struct SearchScope: Equatable, Codable, Sendable {
    public let favorites: Bool
    public let query: String
    var valid: Bool { (favorites || !query.isEmpty) && (query.isEmpty || SmartCondition.query.valid(query)) }
    var params: [String: String] {
        var result = [String: String]()
        if favorites { result["favorites"] = "true" }
        if !query.isEmpty { result["q"] = query }
        return result
    }
    public var label: String { [favorites ? "Favorites" : "Tracks", query].filter { !$0.isEmpty }.joined(separator: " · ") }
}

public struct SmartRules: Codable, Equatable, Sendable {
    public var scope: SearchScope?
    public var limit: Int?
    // Absent in older saved lists. Keep the legacy representation for flat rules.
    private var children: [SmartRules]?
    public var groups: [SmartRules] {
        get { children ?? [] }
        set { children = newValue.isEmpty ? nil : newValue }
    }
    public var usesPlayHistory: Bool {
        extras.keys.contains { $0.usesPlayHistory } || groups.contains { $0.usesPlayHistory }
    }
    private var extended: Bool { extras.keys.contains(where: \.trackText) || extras[.notGenre] != nil || extras[.notFavorite] != nil || extras[.exactRating] != nil }
    var version: Int {
        if !groups.isEmpty || limit != nil || any && filter.sort != .standard || extended ||
            extras[.year] != nil || extras[.plays] != nil { return 3 }
        return scope == nil ? 1 : 2
    }
    var orderedMerge: Bool {
        extended || !groups.isEmpty || any && count > 0 && filter.sort != .standard ||
            filter.encoding != .any && (extras[.formats] != nil || extras[.without] != nil)
    }
    /// Preserve existing conditions when adjusting a quick filter. Reject an oversized group.
    public func changingTrackFilter(_ change: (inout TrackFilter) -> Void) -> SmartRules? {
        var draft = self
        change(&draft.filter)
        guard (0...5).contains(draft.filter.rating) else { return nil }
        if draft.filter.rating == 0 { draft.filter.atMost = false }
        if draft.count == 0 { draft.any = false }
        return draft.count == 0 || draft.valid ? draft : nil
    }

    public func clearingTrackFilters() -> SmartRules {
        var ordering = TrackFilter()
        ordering.sort = filter.sort
        ordering.descending = filter.descending
        return SmartRules(filter: ordering)
    }

    public var count: Int {
        groups.count + extras.count + [filter.favorites, filter.rating > 0, filter.encoding != .any].filter { $0 }.count
    }
    public var active: Bool { filter.active || !extras.isEmpty || !groups.isEmpty }
    private var union: Bool {
        any && valid && count > 1
    }
    public var advanced: Bool { !extras.isEmpty || union || !groups.isEmpty }
    func within(favorites: Bool, query: String) -> Self {
        var result = self
        result.any = union
        if (union || !groups.isEmpty) && (favorites || !query.isEmpty) {
            result.scope = SearchScope(favorites: favorites, query: query)
        } else {
            if favorites { result.filter.favorites = true }
            if !query.isEmpty { result.extras[.query] = query }
        }
        return result
    }
    public var filter: TrackFilter
    public var any: Bool
    public var extras: [SmartCondition: String]
    public init(filter: TrackFilter = TrackFilter(), any: Bool = false, extras: [SmartCondition: String] = [:],
                groups: [SmartRules] = [], limit: Int? = nil) {
        self.children = groups.isEmpty ? nil : groups
        self.limit = limit
        self.filter = filter
        self.any = any
        self.extras = extras
    }
    public var valid: Bool { size(0) <= 256 }
    private func size(_ depth: Int) -> Int {
        // A 1.8 list with just a sort and limit means the whole library.
        // Never give an empty nested group or an unbounded draft that meaning.
        if count == 0 && (depth != 0 || limit == nil || scope != nil) { return 257 }
        guard depth <= 7, count <= 255, (1...10000).contains(limit ?? 1),
              depth == 0 || (scope == nil && limit == nil && filter.sort == .standard), validFields else { return 257 }
        var result = 1 + count - groups.count
        for group in groups {
            result += group.size(depth + 1)
            if result > 256 { break }
        }
        return result
    }
    private var validFields: Bool {
        if let scope, !scope.valid || (scope.favorites && filter.favorites) || (!scope.query.isEmpty && extras[.query] != nil) { return false }
        return (0...5).contains(filter.rating)
            && extras.allSatisfy { $0.key.valid($0.value) } && (extras[.formats] == nil || extras[.without] == nil)
    }
    public var accountRating: Int? {
        guard valid, version == 1, filter.rating > 0, !filter.atMost, !filter.favorites, filter.encoding == .any,
              filter.sort == .standard, extras.isEmpty else { return nil }
        return filter.rating
    }

    func plans(split: Bool = false) throws -> [SmartPlan] {
        guard valid, split || !orderedMerge else { throw DNError.invalidResponse }
        var parts = [[String: String]]()
        var local = [SmartCondition: Int]()
        if filter.favorites { parts.append(["favorites": "true"]) }
        let params = Dictionary(uniqueKeysWithValues: try filter.parameters(ordered: true).map { ($0.name, $0.value ?? "") })
        if filter.rating > 0 { parts.append(params.filter { $0.key.hasPrefix("rating") }) }
        if filter.encoding != .any { parts.append(params.filter { $0.key == "formats" || $0.key == "format_mode" }) }
        for field in SmartCondition.allCases {
            guard let value = extras[field] else { continue }
            if field.trackText {
                guard split else { throw DNError.invalidResponse }
                continue
            }
            switch field {
            case .query: parts.append(["q": value])
            case .genre: parts.append(["genre": value.trimmingCharacters(in: .whitespacesAndNewlines)])
            // SmartMerge evaluates these against positive membership streams.
            case .notGenre, .notFavorite, .exactRating:
                guard split else { throw DNError.invalidResponse }
            case .formats, .without: parts.append(["formats": value, "format_mode": field == .without ? "without" : "with"])
            default: local[field] = Int(value)
            }
        }
        let required = split ? [:] : (scope?.params ?? [:])
        if (!any || count == 0) && !split {
            var combined = params.merging(required) { _, new in new }
            for part in parts { combined.merge(part) { _, new in new } }
            return [SmartPlan(combined, local)]
        }
        var plans = parts.map { SmartPlan($0.merging(required) { _, new in new }) }
        if !local.isEmpty { plans.append(SmartPlan(required, local, any)) }
        return plans
    }
}

struct SmartStat: Decodable, Sendable { let playCount: Int; let lastPlayed: Double? }

struct SmartPlan {
    let params: [String: String]
    var hasTests: Bool { !tests.isEmpty }
    let history: Bool
    private let tests: [SmartCondition: Int]
    private let any: Bool
    init(_ parameters: [String: String] = [:], _ tests: [SmartCondition: Int] = [:], _ any: Bool = false, needsStats: Bool = false) {
        self.tests = tests
        self.any = any
        history = needsStats || tests.keys.contains { $0.usesPlayHistory }
        var query = parameters
        if history { query["include_play_stats"] = "true" }
        params = query
    }

    func matches(_ year: Int?, _ stat: SmartStat?, _ now: Double) -> Bool {
        let count = stat?.playCount ?? 0
        for (field, value) in tests {
            let match: Bool
            switch field {
            case .year: match = year == value
            case .plays: match = count == value
            case .from: match = year.map { $0 >= value } ?? false
            case .through: match = year.map { $0 <= value } ?? false
            case .minPlays: match = count >= value
            case .maxPlays: match = count <= value
            case .older: match = count == 0 || (stat?.lastPlayed.map { $0 < now - Double(value) * 86400 } ?? false)
            case .within: match = count > 0 && (stat?.lastPlayed.map { $0 >= now - Double(value) * 86400 } ?? false)
            default: return false
            }
            if match == any { return any }
        }
        return !any
    }
}

public struct DeviceList: Identifiable, Codable, Equatable, Sendable {
    private let version: Int
    public let id: UUID
    public let title: String
    public let rules: SmartRules
    public var valid: Bool {
        version == rules.version && rules.valid && !title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && title.utf8.count <= 200
    }
    public init(id: UUID = UUID(), title: String, rules: SmartRules) {
        version = rules.version
        self.id = id
        self.title = title
        self.rules = rules
    }
    public var pin: Pin { Pin(.localSmart, id.uuidString, title, "On this device") }
}
