import Foundation

private extension SmartRules {
    // DN's folded q can also match artists and albums. Narrow candidates using
    // one required title token, then still verify the complete title locally.
    var titleCandidate: String? {
        guard !any || count == 1 else { return nil }
        let values = [extras[.titleContains], extras[.titleIs]].compactMap { $0 }
        let tokens = values.flatMap { value in
            DownloadSearch.fold(value).split { !$0.isASCII || (!$0.isLetter && !$0.isNumber) }
                .filter { $0.count >= 3 }.map { String($0) }
        }
        return (tokens + groups.compactMap { $0.titleCandidate }).max { $0.count < $1.count }
    }
}

// Each filtered DN stream is a subsequence of the explicitly sorted library.
// Use stable IDs rather than trying to infer secondary genre tags from a track.
struct SmartMerge {
    private struct Node {
        let any: Bool
        let local: SmartPlan?
        let text: [SmartCondition: String]
        let remote: [Int]
        let excluded: [Int]
        let exact: [Int]
        let groups: [Node]

        func matches(_ flags: [Bool], _ track: Track, _ stat: SmartStat?, _ now: Double) -> Bool {
            if local?.matches(track.year, stat, now) == any { return any }
            for (field, value) in text where field.matchesText(track, value) == any { return any }
            for i in remote where flags[i] == any { return any }
            for i in excluded where flags[i] != any { return any }
            if !exact.isEmpty && exact.allSatisfy({ flags[$0] }) == any { return any }
            for group in groups where group.matches(flags, track, stat, now) == any { return any }
            return !any
        }
    }

    private let root: Node
    private let scope: [Int]
    var flags: [Bool]
    let main: SmartPlan
    let others: [(Int, SmartPlan)]

    init(_ rules: SmartRules) throws {
        var fields = [[String: String]]()
        var mandatory = Set<Int>()
        var history = false
        func index(_ params: [String: String], _ required: Bool) -> Int {
            let i = fields.firstIndex(of: params) ?? fields.count
            if i == fields.count { fields.append(params) }
            if required { mandatory.insert(i) }
            return i
        }
        func compile(_ rule: SmartRules, _ required: Bool) throws -> Node {
            let plans = try rule.plans(split: true)
            let local = plans.first { $0.hasTests }
            if local?.history == true { history = true }
            let remote = plans.filter { !$0.hasTests }.map { index($0.params, required && !rule.any) }
            var excluded = [Int]()
            if let genre = rule.extras[.notGenre] {
                excluded.append(index(["genre": genre.trimmingCharacters(in: .whitespacesAndNewlines)], false))
            }
            if rule.extras[.notFavorite] != nil { excluded.append(index(["favorites": "true"], false)) }
            // The pair is one predicate even in Match any. Neither threshold includes unrated songs.
            var exact = [Int]()
            if let rating = rule.extras[.exactRating].flatMap(Int.init) {
                exact = ["at_least", "at_most"].map { mode in
                    index(["rating": String(rating), "rating_mode": mode], required && !rule.any)
                }
            }
            let groups = try rule.groups.map { try compile($0, required && !rule.any) }
            return Node(any: rule.any, local: local, text: rule.extras.filter { $0.key.trackText },
                        remote: remote, excluded: excluded, exact: exact, groups: groups)
        }
        root = try compile(rules, true)
        scope = (rules.scope?.params ?? [:]).sorted { $0.key < $1.key }.map { index([$0.key: $0.value], true) }
        var included = Array(repeating: false, count: fields.count)
        let sort = rules.filter.sort
        var base = ["sort": sort == .standard ? "title" : sort.rawValue,
                    "order": rules.filter.descending && sort != .standard ? "desc" : "asc"]
        // Push common AND predicates into every request unless another rule needs the same key.
        for i in mandatory {
            let keys = Set(fields[i].keys)
            if fields.filter({ !keys.isDisjoint(with: $0.keys) }).count == 1 {
                base.merge(fields[i]) { _, new in new }
                included[i] = true
            }
        }
        // Never replace a search. Apply the same prefilter to all streams.
        if !fields.contains(where: { $0["q"] != nil }), let hint = rules.titleCandidate {
            base["q"] = hint
        }
        flags = included
        main = SmartPlan(base, needsStats: history)
        others = fields.indices.filter { !included[$0] }.map { i in
            (i, SmartPlan(base.merging(fields[i]) { _, new in new }))
        }
    }

    func matches(_ track: Track, _ stat: SmartStat?, _ now: Double) -> Bool {
        scope.allSatisfy { flags[$0] } && root.matches(flags, track, stat, now)
    }
}
