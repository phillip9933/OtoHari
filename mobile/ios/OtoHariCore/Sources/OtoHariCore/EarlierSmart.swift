import Foundation
import CoreFoundation

/// A definition is usable only if every predicate has a native equivalent.
enum EarlierSmart {
    private static func integer(_ value: Any?) -> Int? {
        guard let number = value as? NSNumber, CFGetTypeID(number) != CFBooleanGetTypeID() else { return nil }
        return number as? Int
    }

    static func read(_ row: Row) -> DeviceList? {
        guard row.count == 6, let key = row["id"] as? String, key.hasPrefix("smart-"),
              let id = UUID(uuidString: String(key.dropFirst(6))),
              let title = (row["name"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines),
              (1...64).contains(title.utf16.count), title.rangeOfCharacter(from: .controlCharacters) == nil,
              let sort = TrackSort(rawValue: row.text("sort")), sort != .standard, sort != .plays,
              let order = row["order"] as? String, order == "asc" || order == "desc",
              let limit = integer(row["limit"]), let root = row["rules"] as? Row,
              var rules = group(root, depth: 0) else { return nil }
        rules.filter.sort = sort
        rules.filter.descending = order == "desc"
        rules.limit = limit
        let list = DeviceList(id: id, title: title, rules: rules)
        return list.valid ? list : nil
    }

    private static func group(_ row: Row, depth: Int) -> SmartRules? {
        guard depth <= 7, row.count == 2, let mode = row["match"] as? String, mode == "any" || mode == "all",
              let children = row["rules"] as? [Row], children.count <= 255 else { return nil }
        // The caller applies the validated sort and limit to the root.
        if children.isEmpty { return depth == 0 ? SmartRules(any: mode == "any") : nil }
        var result = SmartRules(any: mode == "any")
        for child in children {
            if child["match"] != nil {
                guard let nested = group(child, depth: depth + 1) else { return nil }
                result.groups.append(nested)
                continue
            }
            guard let leaf = condition(child) else { return nil }
            // A repeated field needs its own editor slot, even in a Match any group.
            if let (field, text) = leaf.extras.first, result.extras[field] == nil,
               field != .formats || result.extras[.without] == nil,
               field != .without || result.extras[.formats] == nil {
                result.extras[field] = text
            } else if leaf.filter.favorites && !result.filter.favorites {
                result.filter.favorites = true
            } else if leaf.filter.rating > 0 && result.filter.rating == 0 {
                result.filter.rating = leaf.filter.rating
                result.filter.atMost = leaf.filter.atMost
            } else {
                result.groups.append(leaf)
            }
        }
        return result.valid ? result : nil
    }

    private static func condition(_ row: Row) -> SmartRules? {
        guard row.count == 3, let field = row["field"] as? String, let op = row["op"] as? String,
              let value = row["value"] else { return nil }
        func extra(_ key: SmartCondition, _ text: String) -> SmartRules {
            SmartRules(extras: [key: text])
        }
        func number(_ exact: SmartCondition, _ min: SmartCondition, _ max: SmartCondition) -> SmartRules? {
            guard let n = integer(value) else { return nil }
            switch op {
            case "is": return extra(exact, String(n))
            case "atLeast": return extra(min, String(n))
            case "atMost": return extra(max, String(n))
            default: return nil
            }
        }
        var filter = TrackFilter()
        switch field {
        case "favorite":
            guard op == "is", let n = value as? NSNumber, CFGetTypeID(n) == CFBooleanGetTypeID() else { return nil }
            filter.favorites = true
            return n.boolValue ? SmartRules(filter: filter) : extra(.notFavorite, "true")
        case "rating":
            guard let n = integer(value), (1...5).contains(n), ["is", "atMost", "atLeast"].contains(op) else { return nil }
            if op == "is" { return extra(.exactRating, String(n)) }
            filter.rating = n
            filter.atMost = op == "atMost"
            return SmartRules(filter: filter)
        case "year": return number(.year, .from, .through)
        case "plays": return number(.plays, .minPlays, .maxPlays)
        case "lastPlayed":
            guard op == "olderThan" || op == "within", let n = integer(value) else { return nil }
            return extra(op == "within" ? .within : .older, String(n))
        case "title", "artist", "album":
            guard let text = value as? String else { return nil }
            let key: SmartCondition
            switch (field, op) {
            case ("title", "contains"): key = .titleContains
            case ("title", "is"): key = .titleIs
            case ("title", "isNot"): key = .titleIsNot
            case ("artist", "contains"): key = .artistContains
            case ("artist", "is"): key = .artistIs
            case ("artist", "isNot"): key = .artistIsNot
            case ("album", "contains"): key = .albumContains
            case ("album", "is"): key = .albumIs
            case ("album", "isNot"): key = .albumIsNot
            default: return nil
            }
            return extra(key, text.trimmingCharacters(in: .whitespacesAndNewlines))
        case "query":
            guard op == "contains", let q = (value as? String)?.trimmingCharacters(in: .whitespacesAndNewlines),
                  q.utf16.count <= 150 else { return nil }
            return extra(.query, q)
        case "genre":
            guard op == "is" || op == "isNot", let text = value as? String else { return nil }
            return extra(op == "is" ? .genre : .notGenre, text.trimmingCharacters(in: .whitespacesAndNewlines))
        case "format":
            guard op == "is" || op == "isNot",
                  let names = (value as? [String]) ?? (value as? String).map({ [$0] }), !names.isEmpty,
                  names.allSatisfy({ !$0.contains(",") && !$0.contains(where: \.isNewline) && SmartCondition.formats.valid($0) })
            else { return nil }
            var seen = Set<String>()
            let formats = names.map { $0.lowercased() }.filter { seen.insert($0).inserted }
            return extra(op == "is" ? .formats : .without, formats.joined(separator: ","))
        default: return nil
        }
    }
}
