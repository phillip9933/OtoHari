import Foundation
import CoreFoundation

public enum RuleField: String, Codable, CaseIterable, Sendable {
    case rating, favorite, artist, genre, year, plays = "play_count", last = "last_played"

    public var label: String {
        switch self {
        case .plays: return "Play count"
        case .last: return "Last played"
        default: return rawValue.capitalized
        }
    }
    public var operators: [String] {
        switch self {
        case .rating: return ["at_least", "at_most", "is", "is_unrated"]
        case .favorite: return ["yes", "no"]
        case .artist, .genre: return ["is", "is_not"]
        case .year, .plays: return ["is", "at_least", "at_most", "between"]
        case .last: return ["in_last", "not_in_last", "never"]
        }
    }
    public func rule(_ op: String? = nil) -> AccountRule {
        let op = op ?? operators[0]
        let value: String
        switch self {
        case .rating: value = op == "is_unrated" ? "" : "4"
        case .last: value = op == "never" ? "" : "30"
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
    public var noValue: Bool { field == .favorite || op == "is_unrated" || op == "never" }
    public var valid: Bool {
        guard field.operators.contains(op), op == "between" || end.isEmpty else { return false }
        if noValue { return value.isEmpty }
        let range: ClosedRange<Int>
        switch field {
        case .artist, .genre:
            return !value.isEmpty && value == value.trimmingCharacters(in: .whitespacesAndNewlines)
                && value.utf8.count <= 120 && value.rangeOfCharacter(from: .controlCharacters) == nil
        case .rating: range = 1...5
        case .year: range = 1800...2100
        case .plays: range = (op == "at_least" ? 1 : 0)...1_000_000
        case .last: range = 1...36500
        case .favorite: return false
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
        case .artist:
            let name = names[value]?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            return "Artist \(comparison) " + (name.isEmpty ? value : name)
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
        if field == .favorite { return ["field": field.rawValue, "value": op == "yes"] }
        var row: Row = ["field": field.rawValue, "op": op]
        if noValue { return row }
        if op == "between" { row["min"] = Int(value); row["max"] = Int(end) }
        else if field == .artist { row["artist_id"] = value }
        else if field == .genre { row["value"] = value }
        else { row[field == .last ? "days" : "value"] = Int(value) }
        return row
    }

    fileprivate init(row: Row) throws {
        guard let name = row["field"] as? String, let field = RuleField(rawValue: name) else { throw DNError.invalidResponse }
        func number(_ key: String) throws -> String {
            guard let n = ruleInteger(row[key]) else { throw DNError.invalidResponse }
            return String(n)
        }
        if field == .favorite {
            guard let n = row["value"] as? NSNumber, CFGetTypeID(n) == CFBooleanGetTypeID() else { throw DNError.invalidResponse }
            self.init(field, n.boolValue ? "yes" : "no")
        } else if let op = row["op"] as? String {
            if op == "never" || op == "is_unrated" { self.init(field, op) }
            else if op == "between" { self.init(field, op, try number("min"), try number("max")) }
            else if field == .artist || field == .genre {
                self.init(field, op, row[field == .artist ? "artist_id" : "value"] as? String ?? "")
            } else { self.init(field, op, try number(field == .last ? "days" : "value")) }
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

/// Preserve repeated fields and their order independently of the device-only filter representation.
public struct AccountRules: Codable, Equatable, Sendable {
    public var usesClock: Bool {
        rules.contains { $0.field == .last && ($0.op == "in_last" || $0.op == "not_in_last") }
    }
    public static let sorts: [TrackSort] = [.title, .artist, .album, .added]
    public var rules: [AccountRule]
    public var any: Bool
    public var sort: TrackSort
    public var descending: Bool
    public var limit: Int?
    public init(rules: [AccountRule] = [RuleField.rating.rule()], any: Bool = false, sort: TrackSort = .title,
                descending: Bool = false, limit: Int? = nil) {
        self.rules = rules
        self.any = any
        self.sort = sort
        self.descending = descending
        self.limit = limit
    }
    public var valid: Bool {
        (1...8).contains(rules.count) && rules.allSatisfy(\.valid) && Self.sorts.contains(sort) && (1...10000).contains(limit ?? 1)
    }
    public var matchLabel: String { any ? "Match any" : "Match all" }

    // An empty group is invalid on DN. Remove by position so repeated predicates stay independent.
    public func removing(at index: Int) -> AccountRules? {
        guard rules.indices.contains(index) else { return self }
        guard rules.count > 1 else { return nil }
        var copy = self
        copy.rules.remove(at: index)
        return copy
    }

    var order: String { descending ? "desc" : "asc" }
    func group() throws -> Row {
        guard valid else { throw DNError.invalidResponse }
        return ["match": any ? "any" : "all", "rules": try rules.map { try $0.wire() }]
    }
    func browseQuery(_ destination: Destination) throws -> String {
        guard limit == nil else { throw DNError.invalidResponse }
        switch destination {
        case .artists: guard rules.allSatisfy({ [.favorite, .rating].contains($0.field) }) else { throw DNError.invalidResponse }
        case .albums: guard !rules.contains(where: { [.plays, .last].contains($0.field) }) else { throw DNError.invalidResponse }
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
        guard let group = row["rule_group"] as? Row, group.count == 2, let match = group["match"] as? String,
              ["any","all"].contains(match), let rows = group["rules"] as? [Row], (1...8).contains(rows.count),
              let key = row["sort"] as? String, let sort = TrackSort(rawValue: key),
              let order = row["order"] as? String, ["asc","desc"].contains(order) else { throw DNError.invalidResponse }
        let limit = ruleInteger(row["limit"])
        guard limit != nil || row["limit"] == nil || row["limit"] is NSNull else { throw DNError.invalidResponse }
        self.init(rules: try rows.map(AccountRule.init(row:)), any: match == "any", sort: sort, descending: order == "desc", limit: limit)
        guard valid else { throw DNError.invalidResponse }
    }
}

public extension SmartRules {
    var accountRules: AccountRules? {
        guard valid, scope == nil, groups.isEmpty, filter.encoding == .any else { return nil }
        var fields = [AccountRule]()
        if filter.favorites { fields.append(RuleField.favorite.rule()) }
        if filter.rating > 0 { fields.append(AccountRule(.rating, filter.atMost ? "at_most" : "at_least", String(filter.rating))) }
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
        let result = AccountRules(rules: fields, any: any, sort: filter.sort == .standard ? .title : filter.sort,
                                  descending: filter.sort != .standard && filter.descending, limit: limit)
        return result.valid ? result : nil
    }
}
