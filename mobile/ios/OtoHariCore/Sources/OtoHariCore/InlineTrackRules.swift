import Foundation

/// Each row is a leaf in one group. Quick filters and the search box remain outside that group.
public struct InlineTrackRules {
    public enum Field: String, CaseIterable {
        case name = "Song title", format = "Audio format", artist = "Artist", album = "Album"
        case genre = "Genre", year = "Release year"
        case plays = "Play count", last = "Last played", rating = "Rating"

        public var conditions: [SmartCondition] {
            switch self {
            case .name: return [.titleContains, .titleIs, .titleIsNot]
            case .format: return [.formats, .without]
            case .artist: return [.artistContains, .artistIs, .artistIsNot]
            case .album: return [.albumContains, .albumIs, .albumIsNot]
            case .genre: return [.genre, .notGenre]
            case .year: return [.year, .from, .through]
            case .plays: return [.plays, .minPlays, .maxPlays]
            case .last: return [.within, .older]
            case .rating: return [.exactRating]
            }
        }
    }

    public struct Row: Identifiable {
        public let id = UUID()
        public var condition = SmartCondition.titleContains
        public var value = ""
        public init() {}
        public var field: Field {
            get { Field.allCases.first { $0.conditions.contains(condition) } ?? .name }
            set {
                if field != newValue, let first = newValue.conditions.first {
                    condition = first
                    value = ""
                }
            }
        }
        public static func label(_ condition: SmartCondition) -> String {
            switch condition {
            case .titleContains, .albumContains, .artistContains: return "contains"
            case .titleIsNot, .albumIsNot, .artistIsNot, .without, .notGenre: return "is not"
            case .from, .minPlays: return "at least"
            case .through, .maxPlays: return "at most"
            case .within: return "in last (days)"
            case .older: return "not in last (days)"
            default: return "is"
            }
        }
    }

    public var rows = [Row]()
    public var any = false

    /// Leave advanced groups untouched when they cannot be represented by these controls.
    public init?(_ rules: SmartRules) {
        guard !rules.any, rules.extras.isEmpty, rules.scope == nil, rules.limit == nil else { return nil }
        guard let group = rules.groups.first else { return }
        guard rules.groups.count == 1, group.filter == TrackFilter(), group.extras.isEmpty, group.valid else { return nil }
        any = group.any
        for leaf in group.groups {
            guard leaf.count == 1, let (condition, value) = leaf.extras.first,
                  Field.allCases.contains(where: { $0.conditions.contains(condition) }) else { return nil }
            var row = Row()
            row.condition = condition
            row.value = value
            rows.append(row)
        }
    }

    public func applying(to rules: SmartRules) -> SmartRules? {
        guard InlineTrackRules(rules) != nil else { return nil }
        var draft = rules
        let leaves = rows.map { SmartRules(extras: [$0.condition: $0.value.trimmingCharacters(in: .whitespacesAndNewlines)]) }
        draft.groups = leaves.isEmpty ? [] : [SmartRules(any: any, groups: leaves)]
        return draft.count == 0 || draft.valid ? draft : nil
    }
}
