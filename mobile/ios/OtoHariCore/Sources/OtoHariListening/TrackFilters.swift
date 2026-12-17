#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore

#if os(iOS)
struct PhoneTrackFilters: View {
    @Environment(\.listeningColors) private var colors
    let rules: SmartRules
    let favoritesPage: Bool
    let apply: (SmartRules) -> Void
    let edit: () -> Void
    var saveSmart: (() -> Void)?
    var addTracks: (() -> Void)?

    private var rating: some View {
        HStack(spacing: 0) {
            ForEach(1...5, id: \.self) { stars in
                let chosen = rules.filter.rating == stars
                let next = rules.changingTrackFilter { $0.rating = chosen ? 0 : stars }
                Button {
                    if let next { apply(next) }
                } label: {
                    AppGlyph(name: stars <= rules.filter.rating ? "star_filled" : "star")
                        .frame(width: 19, height: 19).foregroundStyle(colors.accent)
                        .frame(width: 44, height: 44).contentShape(Rectangle())
                }
                .accessibilityLabel(Text(stars == 1 ? "1 star" : "\(stars) stars"))
                .accessibilityAddTraits(chosen ? .isSelected : [])
                .disabled(next == nil)
            }
        }.buttonStyle(.plain)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            if !favoritesPage || rules.count > 0 {
                HStack {
                    if !favoritesPage {
                        Toggle("Favorites only", isOn: Binding(get: { rules.filter.favorites }, set: { enabled in
                            if let next = rules.changingTrackFilter({ $0.favorites = enabled }) { apply(next) }
                        }))
                        .disabled(rules.changingTrackFilter { $0.favorites.toggle() } == nil)
                    } else { Spacer() }
                    if rules.count > 0 {
                        Button("Clear filters") { apply(rules.clearingTrackFilters()) }
                            .buttonStyle(.plain).foregroundStyle(colors.accent).frame(minHeight: 44)
                    }
                }.frame(minHeight: 44)
            }
            ViewThatFits(in: .horizontal) {
                HStack { Text("Rating").fixedSize(); Spacer(); rating }
                VStack(alignment: .leading) { Text("Rating"); rating }
            }
            if rules.filter.rating > 0 {
                Picker("Rating threshold", selection: Binding(get: { rules.filter.atMost }, set: { atMost in
                    if let next = rules.changingTrackFilter({ $0.atMost = atMost }) { apply(next) }
                })) {
                    Text("At least").tag(false)
                    Text("At most").tag(true)
                }.pickerStyle(.segmented)
            }
            PhoneInlineRules(rules: rules, apply: apply, edit: edit, saveSmart: saveSmart, addTracks: addTracks)
        }.padding(.horizontal, 10).padding(.vertical, 4).phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 12))
            .overlay(RoundedRectangle(cornerRadius: 12).stroke(colors.muted.opacity(0.4)))
    }
}
#endif

struct TrackFilters: View {
    @State var rules: SmartRules
    let favorites: Bool
    let advanced: Bool
    var depth = 0
    @State private var editing: Int?
    let cancel: () -> Void
    let apply: (SmartRules) -> Void

    var body: some View {
        if let editing {
            RuleGroupEditor(parent: $rules, index: editing, depth: depth) { self.editing = nil }
        } else { editor }
    }

    private var editor: some View {
        VStack(alignment: .leading, spacing: 16) {
            HStack {
                Text(depth > 0 ? "Rule group · Level " + String(depth) : (favorites ? "Filter favorites" : "Filter tracks")).font(.headline).foregroundStyle(.tint)
                Spacer()
                Button("Reset") {
                    if advanced { rules = SmartRules() } else { rules.filter = TrackFilter() }
                }
            }
            ScrollView {
                VStack(alignment: .leading, spacing: television ? 32 : 16) {
                    if !favorites { Toggle("Only favorites", isOn: $rules.filter.favorites) }
                    Text("Your rating").font(.headline)
                    choices(Array(0...5), rules.filter.rating, label: { $0 == 0 ? "Any" : String($0) + " ★" }) { rules.filter.rating = $0 }
                    if rules.filter.rating > 0 {
                        choices([false, true], rules.filter.atMost, label: { $0 ? "At most" : "At least" }) { rules.filter.atMost = $0 }
                    }
                    Text("Original audio").font(.headline)
                    choices(TrackEncoding.allCases, rules.filter.encoding, label: { $0.rawValue }) { rules.filter.encoding = $0 }
                    if advanced { conditions }
                    if depth == 0 { sorting }
                }.padding(television ? 28 : 4)
            }
            HStack {
                Button("Cancel", action: cancel)
                Spacer()
                if advanced && (depth > 0 || rules.count > 0) && !rules.valid {
                    Text("Check each rule.").foregroundStyle(.secondary)
                } else {
                    Button("Apply") {
                        var committed = rules
                        if !committed.valid { committed.any = false }
                        apply(committed)
                    }
                }
            }
        }.font(television ? .caption : .body)
        #if os(tvOS)
        .onExitCommand(perform: cancel)
        #endif
    }

    @ViewBuilder private var conditions: some View {
        Text("Smart rules").font(.headline)
        choices([false, true], rules.any, label: { $0 ? "Match any" : "Match all" }) { rules.any = $0 }
        if depth == 0 && rules.any { Text("Search and the Favorites list still limit the results.").foregroundStyle(.secondary) }
        RuleFields(rules: $rules, allowQuery: depth > 0, depth: depth) { editing = $0 }
    }

    @ViewBuilder private var sorting: some View {
        Text("Sort by").font(.headline)
        let options = TrackSort.allCases.filter { $0 != .plays || rules.filter.sort == .plays }
        choices(options, rules.filter.sort, label: { $0.label }) { sort in
            rules.filter.sort = sort
            rules.filter.descending = sort == .added || sort == .plays
        }
        if rules.filter.sort != .standard {
            choices([false, true], rules.filter.descending, label: { $0 ? "Descending" : "Ascending" }) { rules.filter.descending = $0 }
        }
    }

    private func choices<T: Hashable>(_ options: [T], _ selection: T, label: @escaping (T) -> String,
                                      select: @escaping (T) -> Void) -> some View {
        LazyVGrid(columns: [GridItem(.adaptive(minimum: television ? 245 : 94), spacing: television ? 32 : 8)],
                  spacing: television ? 28 : 8) {
            ForEach(options, id: \.self) { value in
                Button { select(value) } label: {
                    Text(label(value)).frame(maxWidth: .infinity, minHeight: 44)
                }
                .overlay(alignment: .bottom) {
                    if selection == value { Capsule().fill(.tint).frame(height: 3) }
                }
                .accessibilityAddTraits(selection == value ? .isSelected : [])
            }
        }
    }
}

struct RuleFields: View {
    @Binding var rules: SmartRules
    let allowQuery: Bool
    let depth: Int
    let edit: (Int) -> Void
    @State private var adding = false

    private var fields: [SmartCondition] {
        SmartCondition.allCases.filter { field in
            (field != .query || allowQuery && (rules.scope?.query ?? "").isEmpty) &&
            (field != .notFavorite || rules.extras[field] == nil) && (depth < 7 || rules.extras[field] == nil) && !(field == .formats && rules.extras[.without] != nil) &&
                !(field == .without && rules.extras[.formats] != nil)
        }
    }

    var body: some View {
        ForEach(SmartCondition.allCases, id: \.self) { field in
            if rules.extras[field] != nil {
                VStack(alignment: .leading) {
                    Text(field.label)
                    HStack {
                        if field != .notFavorite {
                            TextField(field.label, text: Binding(
                                get: { rules.extras[field] ?? "" },
                                set: { rules.extras[field] = $0 }
                            )).listeningInput()
                        }
                        Button("Remove") { rules.extras[field] = nil }
                    }
                }
            }
        }
        ForEach(Array(rules.groups.enumerated()), id: \.offset) { index, group in
            HStack {
                if group.count == 1, let field = group.extras.keys.first {
                    VStack(alignment: .leading) {
                        Text(field.label)
                        TextField(field.label, text: Binding(get: {
                            rules.groups.indices.contains(index) ? (rules.groups[index].extras[field] ?? "") : ""
                        }, set: { value in
                            if rules.groups.indices.contains(index) { rules.groups[index].extras[field] = value }
                        })).listeningInput()
                    }
                } else {
                    VStack(alignment: .leading) {
                        Text("Group " + String(index + 1) + (group.any ? " · Match any" : " · Match all"))
                        Text(group.ruleSummary).lineLimit(2).foregroundStyle(.secondary)
                    }
                    Spacer()
                }
                Button("Edit") { edit(index) }
                Button("Remove") { rules.groups.remove(at: index) }
            }
        }
        if !fields.isEmpty {
            Button(adding ? "Cancel adding" : "Add rule") { adding.toggle() }
            if adding {
                LazyVGrid(columns: [GridItem(.adaptive(minimum: television ? 460 : 142), spacing: television ? 32 : 8)],
                          spacing: television ? 30 : 12) {
                    ForEach(fields, id: \.self) { field in
                        Button(field.label) {
                            if rules.extras[field] == nil { rules.extras[field] = field == .notFavorite ? "true" : "" }
                            else { rules.groups.append(SmartRules(extras: [field: ""])) }
                            adding = false
                        }
                    }
                }
            }
        }
        if !adding && depth < 7 { Button("Add group") { edit(rules.groups.count) } }
    }
}

extension SmartRules {
    var ruleSummary: String {
        var labels = [String]()
        if filter.favorites { labels.append("Favorites") }
        if filter.rating > 0 { labels.append((filter.atMost ? "≤" : "≥") + String(filter.rating) + " ★") }
        if filter.encoding != .any { labels.append(filter.encoding.rawValue) }
        for key in SmartCondition.allCases {
            if let value = extras[key] { labels.append(key == .notFavorite ? key.label : key.label.components(separatedBy: ",")[0] + " " + value) }
        }
        for child in groups { labels.append("(" + child.ruleSummary + ")") }
        return labels.joined(separator: any ? " or " : " and ")
    }
}

struct RuleGroupEditor: View {
    @Binding var parent: SmartRules
    let index: Int
    let depth: Int
    let close: () -> Void

    var body: some View {
        let initial = parent.groups.indices.contains(index) ? parent.groups[index] : SmartRules()
        TrackFilters(rules: initial, favorites: false, advanced: true, depth: depth + 1, cancel: close) { value in
            if index == parent.groups.count { parent.groups.append(value) }
            else { parent.groups[index] = value }
            close()
        }
    }
}
#endif
