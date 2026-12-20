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
    @Environment(\.listeningColors) private var colors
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
        let titleText = depth > 0 ? "Rule group · Level " + String(depth) : (favorites ? "Filter favorites" : "Filter tracks")
        let valid = !(advanced && (depth > 0 || rules.count > 0) && !rules.valid)
        return VStack(alignment: .leading, spacing: television ? 16 : 12) {
            #if os(iOS)
            HStack(spacing: 8) {
                PhoneAlbumButton(label: "Cancel", icon: "arrow_left", raised: false, action: cancel)
                Text(titleText).font(.title3.bold()).foregroundStyle(colors.text)
                    .lineLimit(1).accessibilityAddTraits(.isHeader)
                Spacer(minLength: 0)
                Button("Reset") {
                    if advanced { rules = SmartRules() } else { rules.filter = TrackFilter() }
                }.foregroundStyle(colors.accent)
            }
            #else
            HStack {
                Text(titleText).font(.headline).foregroundStyle(.tint)
                Spacer()
                Button("Reset") {
                    if advanced { rules = SmartRules() } else { rules.filter = TrackFilter() }
                }
            }
            #endif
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
            #if os(iOS)
            Divider().background(colors.line)
            if !valid { Text("Check each rule.").font(.caption).foregroundStyle(colors.muted) }
            HStack(spacing: 10) {
                Button("Cancel", action: cancel).frame(maxWidth: .infinity).listeningSecondary()
                Button("Apply") {
                    var committed = rules
                    if !committed.valid { committed.any = false }
                    apply(committed)
                }.frame(maxWidth: .infinity).listeningPrimary().disabled(!valid)
            }
            #else
            HStack {
                Button("Cancel", action: cancel)
                Spacer()
                if !valid {
                    Text("Check each rule.").foregroundStyle(.secondary)
                } else {
                    Button("Apply") {
                        var committed = rules
                        if !committed.valid { committed.any = false }
                        apply(committed)
                    }
                }
            }
            #endif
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
                let selected = selection == value
                #if os(iOS)
                Button { select(value) } label: {
                    Text(label(value))
                        .font(.subheadline.weight(selected ? .semibold : .regular))
                        .foregroundStyle(selected ? colors.onAction : colors.text)
                        .frame(maxWidth: .infinity, minHeight: 40)
                        .padding(.horizontal, 8)
                        .phoneSurface(selected ? colors.action : colors.surface, in: RoundedRectangle(cornerRadius: 10),
                                      role: selected ? .action : .surface)
                        .overlay(RoundedRectangle(cornerRadius: 10).stroke(selected ? colors.action : colors.line))
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(selected ? .isSelected : [])
                #else
                Button { select(value) } label: {
                    Text(label(value)).frame(maxWidth: .infinity, minHeight: 44)
                }
                .overlay(alignment: .bottom) {
                    if selected { Capsule().fill(.tint).frame(height: 3) }
                }
                .accessibilityAddTraits(selected ? .isSelected : [])
                #endif
            }
        }
    }
}

struct RuleFields: View {
    @Environment(\.listeningColors) private var colors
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
                VStack(alignment: .leading, spacing: 6) {
                    Text(field.label).font(.subheadline.weight(.medium))
                    HStack(spacing: 8) {
                        if field != .notFavorite {
                            TextField(field.label, text: Binding(
                                get: { rules.extras[field] ?? "" },
                                set: { rules.extras[field] = $0 }
                            )).listeningInput()
                        } else {
                            Spacer()
                        }
                        #if os(iOS)
                        Button(role: .destructive) { rules.extras[field] = nil } label: {
                            Image(systemName: "trash").frame(width: 44, height: 44)
                        }.accessibilityLabel("Remove")
                        #else
                        Button("Remove") { rules.extras[field] = nil }
                        #endif
                    }
                }
            }
        }
        ForEach(Array(rules.groups.enumerated()), id: \.offset) { index, group in
            HStack(spacing: 8) {
                if group.count == 1, let field = group.extras.keys.first {
                    VStack(alignment: .leading, spacing: 6) {
                        Text(field.label).font(.subheadline.weight(.medium))
                        TextField(field.label, text: Binding(get: {
                            rules.groups.indices.contains(index) ? (rules.groups[index].extras[field] ?? "") : ""
                        }, set: { value in
                            if rules.groups.indices.contains(index) { rules.groups[index].extras[field] = value }
                        })).listeningInput()
                    }
                } else {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Group " + String(index + 1) + (group.any ? " · Match any" : " · Match all"))
                            .font(.subheadline.weight(.semibold))
                        Text(group.ruleSummary).font(.caption).lineLimit(2).foregroundStyle(.secondary)
                    }
                    Spacer()
                }
                #if os(iOS)
                Button { edit(index) } label: {
                    AppGlyph(name: "pencil").frame(width: 18, height: 18).foregroundStyle(colors.text)
                        .frame(width: 40, height: 40)
                }.buttonStyle(.plain).accessibilityLabel("Edit")
                Button(role: .destructive) { rules.groups.remove(at: index) } label: {
                    Image(systemName: "trash").frame(width: 40, height: 40)
                }.accessibilityLabel("Remove")
                #else
                Button("Edit") { edit(index) }
                Button("Remove") { rules.groups.remove(at: index) }
                #endif
            }
        }
        #if os(iOS)
        HStack(spacing: 8) {
            if !fields.isEmpty {
                Button(adding ? "Cancel adding" : "Add rule") { adding.toggle() }.listeningSecondary()
            }
            if !adding && depth < 7 {
                Button("Add group") { edit(rules.groups.count) }.listeningSecondary()
            }
        }
        if adding && !fields.isEmpty {
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 142), spacing: 8)], spacing: 8) {
                ForEach(fields, id: \.self) { field in
                    Button {
                        if rules.extras[field] == nil { rules.extras[field] = field == .notFavorite ? "true" : "" }
                        else { rules.groups.append(SmartRules(extras: [field: ""])) }
                        adding = false
                    } label: {
                        Text(field.label).font(.subheadline).foregroundStyle(colors.text)
                            .frame(maxWidth: .infinity, minHeight: 40).padding(.horizontal, 8)
                            .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 10))
                            .overlay(RoundedRectangle(cornerRadius: 10).stroke(colors.line))
                    }.buttonStyle(.plain)
                }
            }
        }
        #else
        if !fields.isEmpty {
            Button(adding ? "Cancel adding" : "Add rule") { adding.toggle() }
            if adding {
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 460), spacing: 32)], spacing: 30) {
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
        #endif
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
