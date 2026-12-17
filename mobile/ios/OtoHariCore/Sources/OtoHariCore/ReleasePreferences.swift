import Foundation
import CoreFoundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// A draft belongs to the session and admin who loaded it. Unknown server keys stay on the wire.
public struct ReleasePreferences: Equatable, Sendable {
    fileprivate let scope: UUID
    fileprivate let owner: String
    public let editions: Bool
    public var primaryTypes = [String](), secondaryTypes = [String]()
    public var statusOrder = [String](), formatOrder = [String](), countries = [String](), avoidTypes = [String]()
    public var date = "", version = ""
    public var manageUnconfirmed: Bool?

    public static let primaryOptions = ["album", "ep", "single", "broadcast", "other"]
    public static let secondaryOptions = ["studio", "compilation", "soundtrack", "spokenword", "interview",
                                          "audio drama", "live", "remix", "dj-mix", "mixtape/street", "demo"]
    public static let avoidOptions = ["live", "compilation", "remix", "soundtrack", "demo", "dj-mix"]
    public static let statusOptions = ["official", "promotion", "bootleg", "pseudo-release", "withdrawn", "cancelled"]
    public static let formatOptions = ["digital media", "cd", "vinyl", "cassette", "sacd", "blu-ray", "dvd", "minidisc", "dat", "reel-to-reel"]
    public static let countryOptions = ("XW XE XU AD AE AF AG AI AL AM AO AQ AR AS AT AU AW AX AZ BA BB BD BE BF BG BH BI BJ BL BM BN " +
            "BO BQ BR BS BT BV BW BY BZ CA CC CD CF CG CH CI CK CL CM CN CO CR CU CV CW CX CY CZ DE DJ DK " +
            "DM DO DZ EC EE EG EH ER ES ET FI FJ FK FM FO FR GA GB GD GE GF GG GH GI GL GM GN GP GQ GR GS " +
            "GT GU GW GY HK HM HN HR HT HU ID IE IL IM IN IO IQ IR IS IT JE JM JO JP KE KG KH KI KM KN KP " +
            "KR KW KY KZ LA LB LC LI LK LR LS LT LU LV LY MA MC MD ME MF MG MH MK ML MM MN MO MP MQ MR MS " +
            "MT MU MV MW MX MY MZ NA NC NE NF NG NI NL NO NP NR NU NZ OM PA PE PF PG PH PK PL PM PN PR PS " +
            "PT PW PY QA RE RO RS RU RW SA SB SC SD SE SG SH SI SJ SK SL SM SN SO SR SS ST SV SX SY SZ TC " +
            "TD TF TG TH TJ TK TL TM TN TO TR TT TV TW TZ UA UG UM US UY UZ VA VC VE VG VI VN VU WF WS YE " +
            "YT ZA ZM ZW").components(separatedBy: " ")
    public static let dateOptions = ["earliest", "latest", "any"]
    public static let versionOptions = ["standard", "deluxe", "any"]

    fileprivate init(_ row: Row, scope: UUID, owner: String, editions: Bool) throws {
        self.scope = scope
        self.owner = owner
        self.editions = editions
        func text(_ key: String) throws -> String {
            guard let value = row[key] as? String, !value.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            else { throw DNError.invalidResponse }
            return value
        }
        func list(_ key: String) throws -> [String] {
            guard let values = row[key] as? [String],
                  values.allSatisfy({ !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty })
            else { throw DNError.invalidResponse }
            return values
        }
        if !editions {
            primaryTypes = try list("primary_types")
            secondaryTypes = try list("secondary_types")
            return
        }
        statusOrder = try list("status_order")
        formatOrder = try list("format_order")
        countries = try list("countries")
        avoidTypes = try list("avoid_types")
        date = try text("date")
        version = try text("version")
        if let raw = row["manage_unconfirmed"] {
            guard let flag = raw as? NSNumber, CFGetTypeID(flag) == CFBooleanGetTypeID() else { throw DNError.invalidResponse }
            manageUnconfirmed = flag.boolValue
        }
    }

    fileprivate func merging(_ draft: Self, into latest: Self) throws -> Self {
        // Merge set toggles as deltas. Independent web edits and the server's order take precedence.
        func types(_ field: KeyPath<Self, [String]>, _ allowed: [String]) throws -> [String] {
            let old = Set(self[keyPath: field]), chosen = draft[keyPath: field], desired = Set(chosen)
            let current = latest[keyPath: field]
            if old == desired { return current }
            guard desired.count == chosen.count, desired.isSubset(of: old.union(allowed)) else { throw DNError.invalidResponse }
            let removed = old.subtracting(desired), known = old.union(current)
            return current.filter { !removed.contains($0) } + chosen.filter { !known.contains($0) }
        }
        func priority<T: Equatable>(_ field: KeyPath<Self, T>, _ valid: (T) -> Bool) throws -> T {
            let before = self[keyPath: field], proposed = draft[keyPath: field], current = latest[keyPath: field]
            if proposed == before || proposed == current { return current }
            guard current == before else { throw AnswerChanged() }
            guard valid(proposed) else { throw DNError.invalidResponse }
            return proposed
        }
        func validOrder(_ list: [String]) -> Bool {
            list.count <= 32 && Set(list).count == list.count && list.allSatisfy {
                !$0.isEmpty && $0 == $0.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() &&
                $0.utf8.count <= 64 && $0.rangeOfCharacter(from: .controlCharacters) == nil
            }
        }
        var next = latest
        if !editions {
            next.primaryTypes = try types(\.primaryTypes, Self.primaryOptions)
            next.secondaryTypes = try types(\.secondaryTypes, Self.secondaryOptions)
            return next
        }
        next.avoidTypes = try types(\.avoidTypes, Self.avoidOptions)
        guard next.avoidTypes == latest.avoidTypes || validOrder(next.avoidTypes) else { throw DNError.invalidResponse }
        next.statusOrder = try priority(\.statusOrder, validOrder)
        next.formatOrder = try priority(\.formatOrder, validOrder)
        next.countries = try priority(\.countries) { codes in
            Set(codes).count == codes.count && codes.allSatisfy { $0.utf8.count == 2 && $0.utf8.allSatisfy { (65...90).contains($0) } }
        }
        next.date = try priority(\.date) { Self.dateOptions.contains($0) }
        next.version = try priority(\.version) { Self.versionOptions.contains($0) }
        next.manageUnconfirmed = try priority(\.manageUnconfirmed) { manageUnconfirmed != nil && $0 != nil }
        return next
    }

    fileprivate func body(_ latest: Row) throws -> Data {
        // Both endpoints replace the entire document. Retain every unrecognized field from the fresh GET.
        var row = latest
        if editions {
            row["status_order"] = statusOrder
            row["format_order"] = formatOrder
            row["countries"] = countries
            row["avoid_types"] = avoidTypes
            row["date"] = date
            row["version"] = version
            if let manageUnconfirmed { row["manage_unconfirmed"] = manageUnconfirmed }
        } else {
            row["primary_types"] = primaryTypes
            row["secondary_types"] = secondaryTypes
        }
        return try JSONSerialization.data(withJSONObject: row)
    }
}

private func releasePath(_ editions: Bool) -> String {
    editions ? "settings/edition-preferences" : "settings/preferences"
}

public extension DroppedNeedle.LibrarySession {
    private func releaseRow(_ editions: Bool) async throws -> Row? {
        var call = request(releasePath(editions))
        call.cachePolicy = .reloadIgnoringLocalCacheData
        try policy.check()
        let reply = try await client.fetch(call, 1_048_576)
        try policy.check()
        if [404, 405, 501].contains(reply.status) { return nil }
        guard reply.status == 200, let row = try JSONSerialization.jsonObject(with: reply.data) as? Row
        else { throw DNError.invalidResponse }
        return row
    }

    func releasePreferences(editions: Bool) async throws -> ReleasePreferences? {
        let owner = try await requireServerAdmin()
        guard let row = try await releaseRow(editions) else { return nil }
        return try ReleasePreferences(row, scope: sessionScope, owner: owner, editions: editions)
    }

    func saveReleasePreferences(_ original: ReleasePreferences, draft: ReleasePreferences) async throws -> ReleasePreferences {
        guard original.scope == sessionScope, draft.scope == sessionScope, original.owner == draft.owner,
              original.editions == draft.editions, try await requireServerAdmin() == original.owner,
              let row = try await releaseRow(original.editions) else { throw AnswerChanged() }
        let latest = try ReleasePreferences(row, scope: sessionScope, owner: original.owner, editions: original.editions)
        let next = try original.merging(draft, into: latest)
        if next == latest { return latest }
        var call = request(releasePath(next.editions))
        call.httpMethod = "PUT"
        call.setValue("application/json", forHTTPHeaderField: "Content-Type")
        call.httpBody = try next.body(row)
        guard try await requireServerAdmin() == original.owner else { throw AnswerChanged() }
        try Task.checkCancellation()
        try policy.check()
        let reply = try await client.fetch(call, 1_048_576)
        if [409, 412].contains(reply.status) { throw AnswerChanged() }
        guard reply.status == 200, let result = try JSONSerialization.jsonObject(with: reply.data) as? Row
        else { throw DNError.invalidResponse }
        let saved = try ReleasePreferences(result, scope: sessionScope, owner: original.owner, editions: next.editions)
        guard saved == next else { throw AnswerChanged() }
        return saved
    }
}
