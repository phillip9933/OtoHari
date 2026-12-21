#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore
import OtoHariHome

struct FilterManager: View {
    @ObservedObject var model: HomeModel
    let initial: FilteredSection?
    let close: () -> Void
    @Environment(\.listeningColors) private var colors
    @State private var draft: FilteredSection?
    @State private var removal: FilteredSection?
    @State private var failed = false

    var body: some View {
        VStack(spacing: television ? 30 : 12) {
            if failed { Text("Couldn’t save the sections on this device.") }
            if let item = draft ?? initial {
                FilterForm(model: model, row: item, cancel: back) { changed in
                    var list = model.filters
                    if let index = list.firstIndex(where: { $0.id == changed.id }) { list[index] = changed }
                    else { list.append(changed) }
                    do { try model.saveFilters(list); back() } catch { failed = true }
                }
            } else {
                manager
            }
        }
        .font(television ? .caption : .body)
        .modalDialog("Delete section?", isPresented: Binding(get: { removal != nil },
            set: { if !$0 { removal = nil } }), presenting: removal) { item in
            Button("Delete", role: .destructive) {
                do { try model.saveFilters(model.filters.filter { $0.id != item.id }) } catch { failed = true }
            }
            Button("Cancel", role: .cancel) {}
        } message: { item in
            Text("Remove “\(item.name)” from Home and Library on this device? Your music stays in DN.")
        }
    }

    private var manager: some View {
        VStack(alignment: .leading, spacing: television ? 16 : 12) {
            #if os(iOS)
            HStack(spacing: 10) {
                PhoneAlbumButton(label: "Back", icon: "arrow_left", raised: false, action: close)
                Text("Saved filters").font(.title3.weight(.semibold)).foregroundStyle(colors.text)
                Spacer()
            }
            #else
            HStack {
                Button("Back", action: close)
                Text("Saved filters").font(.headline)
            }
            #endif
            if !model.filtersAvailable {
                Text("These sections couldn’t be read. Your saved data is unchanged.")
            } else {
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: television ? 32 : 14) {
                        Text("Save a search or filter as a section on Home or Library. It updates as your music changes.")
                            .font(television ? .body : .subheadline)
                            .foregroundStyle(.secondary)
                        if model.filters.count < 64 {
                            #if os(iOS)
                            VStack(alignment: .leading, spacing: 10) {
                                Text("New section").font(.headline).foregroundStyle(colors.accent)
                                HStack(spacing: 8) {
                                    ForEach(SectionKind.allCases, id: \.self) { kind in
                                        Button(kind.rawValue) {
                                            var value = FilteredSection()
                                            value.kind = kind
                                            draft = value
                                        }.listeningSecondary()
                                    }
                                }
                            }
                            .padding(14)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
                            .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line))
                            #else
                            Text("New section").font(.headline)
                            HStack {
                                ForEach(SectionKind.allCases, id: \.self) { kind in
                                    Button(kind.rawValue) {
                                        var value = FilteredSection()
                                        value.kind = kind
                                        draft = value
                                    }
                                }
                            }
                            #endif
                        } else { Text("64 sections saved. Delete one to add another.") }
                        ForEach(model.filters) { item in
                            let places = [item.home == nil ? nil : "Home", item.library == nil ? nil : "Library"].compactMap { $0 }
                            #if os(iOS)
                            VStack(alignment: .leading, spacing: 10) {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(item.name).font(.headline).foregroundStyle(colors.text)
                                    Text(item.kind.rawValue + " · " + (places.isEmpty ? "Hidden" : places.joined(separator: " and ")))
                                        .font(.caption).foregroundStyle(colors.muted)
                                }
                                HStack(spacing: 10) {
                                    Button("Edit") { draft = item }.listeningSecondary()
                                    Button("Delete", role: .destructive) { removal = item }
                                        .font(.subheadline.weight(.semibold))
                                        .frame(minHeight: 40)
                                }
                            }
                            .padding(14)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
                            .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line))
                            #else
                            Text(item.name).font(.headline)
                            Text(item.kind.rawValue + " · " + (places.isEmpty ? "Hidden" : places.joined(separator: " and ")))
                                .foregroundStyle(.secondary)
                            HStack {
                                Button("Edit") { draft = item }
                                Button("Delete") { removal = item }
                            }
                            #endif
                        }
                    }.padding(television ? 28 : 4)
                }
            }
        }
        #if os(tvOS)
        .onExitCommand(perform: close)
        #endif
    }

    private func back() {
        failed = false
        if initial != nil { close() } else { draft = nil }
    }
}

#if os(iOS)
extension View {
    func withLayoutFilterForm(_ model: HomeModel) -> some View {
        layoutFilterComposer { row, cancel, add in
            FilterForm(model: model, row: row, cancel: cancel, save: add, layoutDraft: true)
        }
    }
}
#endif

private struct FilterForm: View {
    @Environment(\.appLanguage) private var language
    let model: HomeModel
    @State var row: FilteredSection
    let cancel: () -> Void
    let save: (FilteredSection) -> Void
    var layoutDraft = false
    @Environment(\.listeningColors) private var colors
    @State private var editing = false

    var body: some View {
        if editing {
            TrackFilters(rules: row.rules, favorites: row.favoritesOnly, advanced: true, cancel: { editing = false }) {
                row.rules = $0
                editing = false
            }
        } else {
            VStack(spacing: television ? 16 : 12) {
                #if os(iOS)
                HStack(spacing: 10) {
                    PhoneAlbumButton(label: "Cancel", icon: "arrow_left", raised: false, action: cancel)
                    Text(row.kind.rawValue).font(.title3.weight(.semibold)).foregroundStyle(colors.text).lineLimit(1)
                    Spacer()
                    Button(layoutDraft ? "Add to draft" : "Save section") { save(row) }
                        .listeningPrimary()
                        .disabled(!row.valid)
                }
                #else
                HStack {
                    Button("Cancel", action: cancel)
                    Spacer()
                    Text(row.kind.rawValue).foregroundStyle(.tint)
                    Spacer()
                    Button(layoutDraft ? "Add to draft" : "Save section") { save(row) }.disabled(!row.valid)
                }
                #endif
                ScrollView {
                    VStack(alignment: .leading, spacing: television ? 32 : 14) {
                        #if os(iOS)
                        VStack(alignment: .leading, spacing: 10) {
                            TextField("Section name", text: $row.name).listeningInput()
                            TextField("Search text (optional)", text: $row.query).listeningInput()
                        }
                        .padding(14)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
                        .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line))
                        #else
                        TextField("Section name", text: $row.name)
                        TextField("Search text (optional)", text: $row.query)
                        #endif
                        if row.kind == .songs { songs }
                        else { CollectionFilters(row: $row) }
                        if layoutDraft {
                            Text("Save the layout to keep this section.").font(.caption).foregroundStyle(.secondary)
                        } else {
                            #if os(iOS)
                            VStack(alignment: .leading, spacing: 10) {
                                Text("Show on this device").font(.headline).foregroundStyle(colors.accent)
                                FilterPosition(section: $row, home: true, titles: model.layout.shelves.map { model.layout.title($0, language) }, label: language[.home], language: language)
                                FilterPosition(section: $row, home: false, titles: model.library.visible.map { model.library.label($0, language) }, label: language[.library], language: language)
                            }
                            .padding(14)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
                            .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line))
                            #else
                            Text("Show on this device").font(.headline)
                            FilterPosition(section: $row, home: true, titles: model.layout.shelves.map { model.layout.title($0, language) }, label: language[.home], language: language)
                            FilterPosition(section: $row, home: false, titles: model.library.visible.map { model.library.label($0, language) }, label: language[.library], language: language)
                            #endif
                        }
                        if !row.valid {
                            Text(row.name.isEmpty ? "Enter a section name." : "Check your filters. Use up to 100 characters for the name and 150 for search.")
                                .font(.caption).foregroundStyle(.secondary)
                        }
                    }.padding(television ? 28 : 4)
                }
            }
            #if os(tvOS)
            .onExitCommand(perform: cancel)
            #endif
        }
    }

    @ViewBuilder private var songs: some View {
        #if os(iOS)
        VStack(alignment: .leading, spacing: 10) {
            if row.favoritesOnly {
                Button("Within Favorites · Remove restriction") { row.favoritesOnly = false }
                    .listeningSecondary()
            }
            Button("Filter and sort") { editing = true }.listeningSecondary()
            if row.rules.count > 0 { Text(row.rules.ruleSummary).font(.caption).foregroundStyle(colors.muted) }
            let filter = row.rules.filter
            if filter.sort != .standard {
                Text(filter.sort.label + (filter.descending ? " ↓" : " ↑"))
                    .font(.caption.weight(.medium)).foregroundStyle(colors.accent)
            }
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
        .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line))
        #else
        if row.favoritesOnly { Button("Within Favorites · Remove restriction") { row.favoritesOnly = false } }
        Button("Filter and sort") { editing = true }
        if row.rules.count > 0 { Text(row.rules.ruleSummary).foregroundStyle(.secondary) }
        let filter = row.rules.filter
        if filter.sort != .standard { Text(filter.sort.label + (filter.descending ? " ↓" : " ↑")) }
        #endif
    }
}

private struct CollectionFilters: View {
    @Environment(\.appLanguage) private var language
    @Binding var row: FilteredSection
    @Environment(\.listeningColors) private var colors
    private var formats: String { row.rules.extras.values.first ?? "" }
    private var excluding: Bool { row.rules.extras[.without] != nil }

    private func changeFormats(_ value: String, excluding: Bool) {
        let fields = value.components(separatedBy: ",").map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
        let key: SmartCondition = excluding ? .without : .formats
        let list = fields.joined(separator: ",")
        row.rules.extras = list.isEmpty ? [:] : [key: list]
    }

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 32 : 14) {
            #if os(iOS)
            VStack(alignment: .leading, spacing: 12) {
                if row.kind == .artists {
                    choices(ArtistScope.allCases, row.scope, label: { $0.label(language) }) { row.scope = $0 }
                }
                Toggle("Only favorites", isOn: $row.rules.filter.favorites)
                    .toggleStyle(DraftCheckStyle())
                Text("Your rating").font(.headline).foregroundStyle(colors.accent)
                choices(Array(0...5), row.rules.filter.rating, label: { $0 == 0 ? "Any" : String($0) + " ★" }) {
                    row.rules.filter.rating = $0
                }
                if row.rules.filter.rating > 0 {
                    Toggle(row.rules.filter.atMost ? "At most" : "At least", isOn: $row.rules.filter.atMost)
                        .toggleStyle(DraftCheckStyle())
                }
                if row.kind == .albums {
                    TextField("Formats (optional), e.g. flac,mp3", text: Binding(get: { formats },
                        set: { changeFormats($0, excluding: excluding) }))
                        .listeningInput()
                    if !formats.isEmpty {
                        Toggle("Exclude these formats", isOn: Binding(get: { excluding },
                            set: { changeFormats(formats, excluding: $0) }))
                            .toggleStyle(DraftCheckStyle())
                    }
                }
            }
            .padding(14)
            .frame(maxWidth: .infinity, alignment: .leading)
            .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
            .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line))

            VStack(alignment: .leading, spacing: 12) {
                Text("Sort by").font(.headline).foregroundStyle(colors.accent)
                choices(SectionOrder.allCases.filter { $0.supports(row.kind) }, row.order, label: { $0.label }) { order in
                    row.order = order
                    row.rules.filter.descending = order != .name && order != .artist
                }
                Toggle("Descending", isOn: $row.rules.filter.descending)
                    .toggleStyle(DraftCheckStyle())
            }
            .padding(14)
            .frame(maxWidth: .infinity, alignment: .leading)
            .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
            .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line))
            #else
            if row.kind == .artists {
                choices(ArtistScope.allCases, row.scope, label: { $0.label(language) }) { row.scope = $0 }
            }
            Toggle("Only favorites", isOn: $row.rules.filter.favorites)
            Text("Your rating").font(.headline)
            choices(Array(0...5), row.rules.filter.rating, label: { $0 == 0 ? "Any" : String($0) + " ★" }) {
                row.rules.filter.rating = $0
            }
            if row.rules.filter.rating > 0 {
                Toggle(row.rules.filter.atMost ? "At most" : "At least", isOn: $row.rules.filter.atMost)
            }
            if row.kind == .albums {
                TextField("Formats (optional), e.g. flac,mp3", text: Binding(get: { formats },
                    set: { changeFormats($0, excluding: excluding) }))
                if !formats.isEmpty {
                    Toggle("Exclude these formats", isOn: Binding(get: { excluding },
                        set: { changeFormats(formats, excluding: $0) }))
                }
            }
            Text("Sort by").font(.headline)
            choices(SectionOrder.allCases.filter { $0.supports(row.kind) }, row.order, label: { $0.label }) { order in
                row.order = order
                row.rules.filter.descending = order != .name && order != .artist
            }
            Toggle("Descending", isOn: $row.rules.filter.descending)
            #endif
        }
    }

    private func choices<T: Hashable>(_ options: [T], _ selection: T, label: @escaping (T) -> String,
                                      select: @escaping (T) -> Void) -> some View {
        LazyVGrid(columns: [GridItem(.adaptive(minimum: television ? 340 : 112), spacing: television ? 32 : 8)],
                  spacing: television ? 28 : 8) {
            ForEach(options, id: \.self) { value in
                #if os(iOS)
                let active = selection == value
                Button { select(value) } label: {
                    Text((active ? "✓ " : "") + label(value))
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(active ? colors.onAccent : colors.text)
                        .lineLimit(1)
                        .padding(.horizontal, 10)
                        .frame(maxWidth: .infinity, minHeight: 42)
                        .phoneSurface(active ? colors.accent : colors.raised,
                                      in: RoundedRectangle(cornerRadius: 10))
                        .overlay(RoundedRectangle(cornerRadius: 10).stroke(active ? Color.clear : colors.line))
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(active ? .isSelected : [])
                #else
                Button { select(value) } label: {
                    Text((selection == value ? "✓ " : "") + label(value)).frame(maxWidth: .infinity, minHeight: 44)
                }
                .accessibilityAddTraits(selection == value ? .isSelected : [])
                #endif
            }
        }
    }
}
#endif
