import Foundation
import CoreFoundation

public enum RuleField: String, Codable, CaseIterable, Sendable {
    case rating, favorite, artist, genre, year, plays = "play_count", last = "last_played"

    case albumArtist = "album_artist", added = "date_added", duration, lossless

    public var artistID: Bool { self == .artist || self == .albumArtist }
    public var days: Bool { self == .last || self == .added }
    public var boolean: Bool { self == .favorite || self == .lossless }
    public var extended: Bool { [.added, .duration, .albumArtist, .lossless].contains(self) }
    public var albumField: Bool { [.rating, .favorite, .artist, .genre, .year].contains(self) }

    public var label: String {
        switch self {
        case .albumArtist: return "Album artist"
        case .added: return "Date added"
        case .plays: return "Play count"
        case .last: return "Last played"
        default: return rawValue.capitalized
        }
    }
    public var operators: [String] {
        switch self {
        case .rating: return ["at_least", "at_most", "is", "is_unrated"]
        case .added: return ["in_last", "not_in_last"]
        case .duration: return ["at_least", "at_most", "between"]
        case .favorite, .lossless: return ["yes", "no"]
        case .artist, .albumArtist, .genre: return ["is", "is_not"]
        case .year, .plays: return ["is", "at_least", "at_most", "between"]
        case .last: return ["in_last", "not_in_last", "never"]
        }
    }
    public func rule(_ op: String? = nil) -> AccountRule {
        let op = op ?? operators[0]
        let value: String
        switch self {
        case .rating: value = op == "is_unrated" ? "" : "4"
        case .duration: value = "180"
        case .last, .added: value = op == "never" ? "" : "30"
        case .plays: value = op == "at_least" ? "1" : "0"
        default: value = ""
        }
        return AccountRule(self, op, value)
    }
}

func ruleInteger(_ raw: Any?) -> Int? {
    guard let n = raw as? NSNumber, CFGetTypeID(n) != CFBooleanGetTypeID(),
          !["d", "f"].contains(String(cString: n.objCType)) else { return nil }
    return n as? Int
}

public struct AccountRule: Codable, Equatable, Sendable {
    public let field: RuleField
    public let op: String
    public var value, end: String
    public init(_ field: RuleField, _ op: String, _ value: String = "", _ end: String = "") {
        self.field = field
        self.op = op
        self.value = value
        self.end = end
    }
    public var noValue: Bool { field.boolean || op == "is_unrated" || op == "never" }
    public var valid: Bool {
        guard field.operators.contains(op), op == "between" || end.isEmpty else { return false }
        if noValue { return value.isEmpty }
        let range: ClosedRange<Int>
        switch field {
        case .artist, .albumArtist, .genre:
            return !value.isEmpty && value == value.trimmingCharacters(in: .whitespacesAndNewlines)
                && value.utf8.count <= 120 && value.rangeOfCharacter(from: .controlCharacters) == nil
        case .rating: range = 1...5
        case .year: range = 1800...2100
        case .plays: range = (op == "at_least" ? 1 : 0)...1_000_000
        case .last, .added: range = 1...36500
        case .duration: range = (op == "at_least" ? 1 : 0)...86400
        case .favorite, .lossless: return false
        }
        guard let first = Int(value), range.contains(first) else { return false }
        return op != "between" || (first...range.upperBound).contains(Int(end) ?? -1)
    }

    public func label(names: [String: String] = [:], albums: Bool = false) -> String {
        let amount: String
        switch op {
        case "between": amount = "\(value)–\(end)"
        case "at_least": amount = "\(value)+"
        case "at_most": amount = "up to " + value
        default: amount = value
        }
        let comparison = op == "is_not" ? "is not" : "is"
        switch field {
        case .rating: return op == "is_unrated" ? "Unrated" : "Rating \(amount) ★"
        case .favorite: return op == "yes" ? "Favorite" : "Not a favorite"
        case .lossless: return op == "yes" ? "Lossless" : "Lossy"
        case .duration: return "Duration \(amount) seconds"
        case .added: return (op == "in_last" ? "Added" : "Not added") + " in the last \(value) " + (value == "1" ? "day" : "days")
        case .artist, .albumArtist:
            let name = names[value]?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            return field.label + " \(comparison) " + (name.isEmpty ? value : name)
        case .genre: return "Genre \(comparison) \(value)"
        case .year: return (albums ? "Release year " : "Track year ") + amount
        case .plays: return "Play count " + amount
        case .last:
            if op == "never" { return "Never played" }
            return (op == "in_last" ? "Played" : "Not played") + " in the last \(value) " + (value == "1" ? "day" : "days")
        }
    }

    fileprivate func wire() throws -> Row {
        guard valid else { throw DNError.invalidResponse }
        if field.boolean { return ["field": field.rawValue, "value": op == "yes"] }
        var row: Row = ["field": field.rawValue, "op": op]
        if noValue { return row }
        if op == "between" { row["min"] = Int(value); row["max"] = Int(end) }
        else if field.artistID { row["artist_id"] = value }
        else if field == .genre { row["value"] = value }
        else { row[field.days ? "days" : "value"] = Int(value) }
        return row
    }

    fileprivate init(row: Row) throws {
        guard let name = row["field"] as? String, let field = RuleField(rawValue: name) else { throw DNError.invalidResponse }
        func number(_ key: String) throws -> String {
            guard let n = ruleInteger(row[key]) else { throw DNError.invalidResponse }
            return String(n)
        }
        if field.boolean {
            guard let n = row["value"] as? NSNumber, CFGetTypeID(n) == CFBooleanGetTypeID() else { throw DNError.invalidResponse }
            self.init(field, n.boolValue ? "yes" : "no")
        } else if let op = row["op"] as? String {
            if op == "never" || op == "is_unrated" { self.init(field, op) }
            else if op == "between" { self.init(field, op, try number("min"), try number("max")) }
            else if field.artistID || field == .genre {
                self.init(field, op, row[field.artistID ? "artist_id" : "value"] as? String ?? "")
            } else { self.init(field, op, try number(field.days ? "days" : "value")) }
        } else { throw DNError.invalidResponse }
        guard try wire().count == row.count else { throw DNError.invalidResponse }
    }
}

/// DN returns the whole genre index. Keep names intact for saving and fold only for matching.
public struct RuleGenres: Sendable {
    private struct Entry: Sendable {
        let pin: Pin
        let key: String
        let count: Int
    }
    private let entries: [Entry]
    init(rows: [Row], albums: Bool) {
        var results = rows.compactMap { row -> Entry? in
            let name = row.text("name")
            let count = ruleInteger(row[albums ? "album_count" : "track_count"])
            guard !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, (count ?? 1) > 0 else { return nil }
            let unit = albums ? "album" : "track"
            let detail = count.map { "\($0) \(unit)" + ($0 == 1 ? "" : "s") } ?? ""
            return Entry(pin: Pin(.genre, name, name, detail), key: DownloadSearch.fold(name), count: count ?? 0)
        }
        if albums { results.sort { $0.count == $1.count ? $0.key < $1.key : $0.count > $1.count } }
        entries = results
    }

    public func matching(_ query: String) -> [Pin] {
        let term = DownloadSearch.fold(query.trimmingCharacters(in: .whitespacesAndNewlines))
        return entries.filter { term.isEmpty || $0.key.contains(term) }.map(\.pin)
    }
}

public extension DroppedNeedle.LibrarySession {
    func ruleGenres(albums: Bool) async throws -> RuleGenres {
        let response = try await read("library/genres")
        guard let rows = response["items"] as? [Row] else { throw DNError.invalidResponse }
        return RuleGenres(rows: rows, albums: albums)
    }
}

/// Extra playlist orders. Library previews can shuffle, but personal orders require a saved playlist.
public enum PlaylistOrder: String, Codable, Sendable, CaseIterable {
    case random, plays = "play_count", rating, last = "last_played"
    public var label: String {
        switch self {
        case .plays: return "My play count"
        case .last: return "Last played"
        default: return rawValue.capitalized
        }
    }
}

public struct RuleGroup: Codable, Equatable, Sendable {
    public var rules: [AccountRule]
    public var any: Bool
    public init(rules: [AccountRule], any: Bool) { self.rules = rules; self.any = any }
    fileprivate func wire() throws -> Row {
        ["match": any ? "any" : "all", "rules": try rules.map { try $0.wire() }]
    }
    public func label(names: [String: String]) -> String {
        (any ? "Any of: " : "All of: ") + rules.map { $0.label(names: names) }.joined(separator: ", ")
    }
}

/// Preserve repeated fields and their order independently of the device-only filter representation.
public struct AccountRules: Codable, Equatable, Sendable {
    public var extended: Bool {
        rules.count > 8 || !groups.isEmpty || playlistOrder != nil || rules.contains { $0.field.extended }
    }
    public var usesClock: Bool {
        allRules.contains { $0.field.days && $0.op != "never" }
    }
    public static let sorts: [TrackSort] = [.title, .artist, .album, .added]
    // Optional storage keeps existing Codable queue snapshots readable.
    private var nested: [RuleGroup]?
    public var groups: [RuleGroup] {
        get { nested ?? [] }
        set { nested = newValue.isEmpty ? nil : newValue }
    }
    public var allRules: [AccountRule] { rules + groups.flatMap(\.rules) }
    public var playlistOrder: PlaylistOrder?
    var sortKey: String { playlistOrder?.rawValue ?? sort.rawValue }
    public var rules: [AccountRule]
    public var any: Bool
    public var sort: TrackSort
    public var descending: Bool
    public var limit: Int?
    public init(rules: [AccountRule] = [RuleField.rating.rule()], any: Bool = false, sort: TrackSort = .title,
                descending: Bool = false, limit: Int? = nil, groups: [RuleGroup] = [], playlistOrder: PlaylistOrder? = nil) {
        self.nested = groups.isEmpty ? nil : groups
        self.playlistOrder = playlistOrder
        self.rules = rules
        self.any = any
        self.sort = sort
        self.descending = descending
        self.limit = limit
    }
    public var valid: Bool {
        (1...16).contains(allRules.count) && groups.allSatisfy { !$0.rules.isEmpty } &&
            allRules.allSatisfy(\.valid) && Self.sorts.contains(sort) && (1...10000).contains(limit ?? 1)
    }
    public var matchLabel: String { any ? "Match any" : "Match all" }

    // An empty group is invalid on DN. Remove by position so repeated predicates stay independent.
    public func removing(at index: Int) -> AccountRules? {
        guard rules.indices.contains(index) else { return self }
        guard allRules.count > 1 else { return nil }
        var copy = self
        copy.rules.remove(at: index)
        return copy
    }

    public func removingGroup(at index: Int) -> AccountRules? {
        guard groups.indices.contains(index) else { return self }
        var copy = self
        copy.groups.remove(at: index)
        return copy.allRules.isEmpty ? nil : copy
    }

    var order: String { descending ? "desc" : "asc" }
    func group() throws -> Row {
        guard valid else { throw DNError.invalidResponse }
        var row = try RuleGroup(rules: rules, any: any).wire()
        if !groups.isEmpty { row["groups"] = try groups.map { try $0.wire() } }
        return row
    }
    func browseQuery(_ destination: Destination) throws -> String {
        guard limit == nil, playlistOrder == nil else { throw DNError.invalidResponse }
        switch destination {
        case .artists: guard groups.isEmpty, rules.count <= 8, rules.allSatisfy({ [.favorite, .rating].contains($0.field) }) else { throw DNError.invalidResponse }
        case .albums: guard groups.isEmpty, rules.count <= 8, rules.allSatisfy(\.field.albumField) else { throw DNError.invalidResponse }
        case .tracks: break
        default: throw DNError.invalidResponse
        }
        return try query()
    }
    func query() throws -> String {
        let data = try JSONSerialization.data(withJSONObject: group(), options: [.sortedKeys, .withoutEscapingSlashes])
        guard data.count <= 4096 else { throw DNError.invalidResponse }
        return String(decoding: data, as: UTF8.self)
    }
    init(row: Row) throws {
        func leaves(_ node: Row, root: Bool) throws -> RuleGroup {
            guard node.count == (root && node["groups"] != nil ? 3 : 2),
                  let match = node["match"] as? String, ["any","all"].contains(match),
                  let rows = node["rules"] as? [Row], rows.count <= 16 else { throw DNError.invalidResponse }
            return RuleGroup(rules: try rows.map(AccountRule.init(row:)), any: match == "any")
        }
        guard let group = row["rule_group"] as? Row, let nested = (group["groups"] ?? [Row]()) as? [Row],
              nested.count <= 16, let key = row["sort"] as? String,
              let order = row["order"] as? String, ["asc","desc"].contains(order) else { throw DNError.invalidResponse }
        let root = try leaves(group, root: true)
        let extra = PlaylistOrder(rawValue: key)
        let limit = ruleInteger(row["limit"])
        guard let sort = extra == nil ? TrackSort(rawValue: key) : TrackSort.title,
              limit != nil || row["limit"] == nil || row["limit"] is NSNull else { throw DNError.invalidResponse }
        self.init(rules: root.rules, any: root.any, sort: sort, descending: order == "desc", limit: limit,
                  groups: try nested.map { try leaves($0, root: false) }, playlistOrder: extra)
        guard valid else { throw DNError.invalidResponse }
    }
}

extension AccountRules {
    // Favorites applies outside a Match any group. Never flatten a deeper expression.
    func withFavorites() -> AccountRules? {
        var group = self
        let favorite = RuleField.favorite.rule()
        if any && rules.count + groups.count > 1 {
            guard groups.isEmpty else { return nil }
            group.groups = [RuleGroup(rules: rules, any: true)]
            group.rules = [favorite]
        } else if !rules.contains(favorite) {
            group.rules.append(favorite)
        } else { return self }
        group.any = false
        return group.valid ? group : nil
    }
}

public extension SmartRules {
    var accountRules: AccountRules? { accountRules(extended: false) }

    func accountRules(extended: Bool) -> AccountRules? {
        guard valid, scope?.query.isEmpty != false, filter.oldestFavorites != true,
              let fields = accountFields else { return nil }
        var nested = [RuleGroup]()
        for child in groups {
            guard child.groups.isEmpty, let children = child.accountFields else { return nil }
            nested.append(RuleGroup(rules: children, any: child.any))
        }
        let root = AccountRules(rules: fields, any: any, sort: filter.sort == .standard ? .title : filter.sort,
                                descending: filter.sort != .standard && filter.descending, limit: limit, groups: nested)
        let result = scope?.favorites == true ? root.withFavorites() : root
        guard let result, result.valid, extended || !result.extended else { return nil }
        return result
    }

    private var accountFields: [AccountRule]? {
        var fields = [AccountRule]()
        if filter.favorites { fields.append(RuleField.favorite.rule()) }
        if filter.rating > 0 { fields.append(AccountRule(.rating, filter.atMost ? "at_most" : "at_least", String(filter.rating))) }
        if filter.encoding != .any { fields.append(RuleField.lossless.rule(filter.encoding == .lossless ? "yes" : "no")) }
        for field in SmartCondition.allCases {
            guard let value = extras[field]?.trimmingCharacters(in: .whitespacesAndNewlines) else { continue }
            switch field {
            case .notFavorite: fields.append(RuleField.favorite.rule("no"))
            case .exactRating: fields.append(AccountRule(.rating, "is", value))
            case .genre, .notGenre: fields.append(AccountRule(.genre, field == .genre ? "is" : "is_not", value))
            case .from: fields.append(AccountRule(.year, "at_least", value))
            case .through: fields.append(AccountRule(.year, "at_most", value))
            case .year: fields.append(AccountRule(.year, "is", value))
            case .plays: fields.append(AccountRule(.plays, "is", value))
            case .minPlays: fields.append(AccountRule(.plays, "at_least", value))
            case .maxPlays: fields.append(AccountRule(.plays, "at_most", value))
            case .within: fields.append(AccountRule(.last, "in_last", value))
            case .older: fields.append(AccountRule(.last, "not_in_last", value))
            default: return nil
            }
        }
        return fields
    }
}
