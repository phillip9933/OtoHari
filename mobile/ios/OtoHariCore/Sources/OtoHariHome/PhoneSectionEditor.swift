#if os(iOS)
import SwiftUI
import OtoHariCore

// Home is a dependency of Listening. Pass resolved roles down without a cycle.
private struct LayoutPalette: EnvironmentKey {
    let fill, ink, raised, text, muted: Color
    static let defaultValue = LayoutPalette(fill: .accentColor, ink: .white,
        raised: .secondary.opacity(0.15), text: .primary, muted: .secondary)
}

private extension EnvironmentValues {
    var layoutPalette: LayoutPalette {
        get { self[LayoutPalette.self] }
        set { self[LayoutPalette.self] = newValue }
    }
}

public extension View {
    func layoutColors(fill: Color, ink: Color, raised: Color, text: Color, muted: Color) -> some View {
        environment(\.layoutPalette, LayoutPalette(fill: fill, ink: ink, raised: raised, text: text, muted: muted))
    }
}

public struct PhoneCommandStyle: ButtonStyle {
    @Environment(\.layoutPalette) private var colors
    @Environment(\.isEnabled) private var enabled
    private let primary: Bool

    public init(primary: Bool) { self.primary = primary }

    public func makeBody(configuration: Configuration) -> some View {
        let destructive = configuration.role == .destructive
        let ink: Color = destructive ? .red : primary ? colors.ink : colors.text
        let fill = primary && !destructive ? colors.fill : colors.raised
        return configuration.label
            .fontWeight(.semibold)
            .padding(.horizontal, 16).padding(.vertical, 8)
            .frame(minWidth: 44, minHeight: 44)
            .foregroundStyle(enabled ? ink : colors.muted)
            .background(enabled ? fill : colors.raised, in: Capsule())
            .contentShape(Capsule())
            .opacity(configuration.isPressed ? 0.8 : 1)
    }
}

// The host supplies its existing filter form. Adding a row only updates the editor draft.
private struct FilterComposer: EnvironmentKey {
    typealias Value = ((FilteredSection, @escaping () -> Void, @escaping (FilteredSection) -> Void) -> AnyView)?
    static let defaultValue: Value = nil
}

private extension EnvironmentValues {
    var composeFilter: FilterComposer.Value {
        get { self[FilterComposer.self] }
        set { self[FilterComposer.self] = newValue }
    }
}

public extension View {
    func layoutFilterComposer<Form: View>(
        @ViewBuilder _ form: @escaping (FilteredSection, @escaping () -> Void, @escaping (FilteredSection) -> Void) -> Form
    ) -> some View {
        environment(\.composeFilter, { row, cancel, use in AnyView(form(row, cancel, use)) })
    }
}

private struct LibraryPageOptions: View {
    @Binding var pages: LibraryPages
    @State private var page = LibraryBlock.albums

    var body: some View {
        DisclosureGroup("Library pages") {
            VStack(spacing: 10) {
                LabeledContent("Library page") {
                    Picker("Library page", selection: $page) {
                        ForEach(LibraryPages.categories, id: \.self) { block in
                            Text(block.title).tag(block)
                        }
                    }.labelsHidden()
                }
                if page != .genres {
                    LabeledContent("Display") {
                        Picker("Display", selection: Binding(get: { pages[page].grid },
                                                             set: { pages[page].grid = $0 })) {
                            Text("List").tag(false)
                            Text("Grid").tag(true)
                        }.labelsHidden()
                    }
                    if pages[page].grid {
                        LabeledContent("Grid columns") {
                            Picker("Grid columns", selection: Binding(get: { pages[page].columns },
                                                                    set: { pages[page].resize($0) })) {
                                ForEach(1...6, id: \.self) { Text(String($0)).tag($0) }
                            }.labelsHidden()
                        }
                    }
                }
                Toggle("Compact rows", isOn: Binding(get: { pages[page].density == .compact },
                                                     set: { pages[page].density = $0 ? .compact : .normal }))
            }.pickerStyle(.menu).padding(.top, 10)
        }
    }
}

struct SectionTools: View {
    @Environment(\.dynamicTypeSize) private var textSize
    let name: String
    let canMoveUp, canMoveDown: Bool
    let expanded: Bool
    let move: (Int) -> Void
    let customize: (() -> Void)?
    let remove: () -> Void
    var subtitle: String? = nil

    private func icon(_ symbol: String, _ label: String, enabled: Bool = true, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: symbol).font(.system(size: 16, weight: .medium))
                .frame(width: 44, height: 48).contentShape(Rectangle())
        }
        .buttonStyle(.plain).disabled(!enabled).opacity(enabled ? 1 : 0.28)
        .accessibilityLabel(Text(label))
    }

    private var tools: some View {
        HStack(spacing: 0) {
            if canMoveUp || canMoveDown {
                icon("arrow.up", "Move \(name) up", enabled: canMoveUp) { move(-1) }
                icon("arrow.down", "Move \(name) down", enabled: canMoveDown) { move(1) }
            }
            if let customize {
                icon("slider.horizontal.3", "Customize " + name, action: customize)
                    .accessibilityAddTraits(expanded ? .isSelected : [])
            }
            icon("minus", (customize == nil ? "Unpin " : "Remove ") + name, action: remove)
        }
    }

    var body: some View {
        let title = VStack(alignment: .leading, spacing: 2) {
            Text(name).font(.body.weight(.semibold)).fixedSize(horizontal: false, vertical: true)
            if let subtitle { Text(subtitle).font(.caption).foregroundStyle(.secondary) }
        }
        ViewThatFits(in: .horizontal) {
            if !textSize.isAccessibilitySize {
                HStack(spacing: 8) {
                    title.frame(minWidth: 108, maxWidth: .infinity, alignment: .leading)
                    tools
                }
            }
            VStack(alignment: .leading, spacing: 2) {
                title.padding(.top, 6)
                tools.frame(maxWidth: .infinity, alignment: .trailing)
            }
        }.padding(.leading, 12).padding(.trailing, 4).padding(.vertical, 4)
    }
}

private enum HomePanel: Hashable {
    case filters, add(ShelfCategory)

    var title: String {
        switch self {
        case .filters: return "Filtered sections"
        case .add(let category): return category.rawValue
        }
    }
}

@MainActor
struct PhoneSectionEditor<Block: Hashable, Extra: View>: View {
    let title: String
    let active: [Block]
    let groups: [(String, [Block])]
    let label, key: (Block) -> String
    let isSection: (Block) -> Bool
    let display: (Block) -> ShelfDisplay?
    let style: (Block, ShelfDisplay?) -> Void
    let move: (Block, Int) -> Void
    let toggle: (Block) -> Void
    let rename: ((Block) -> Void)?
    let defaults, cancel, save: () -> Void
    let saveEnabled: Bool
    let warning: String?
    var canStyle: (Block) -> Bool = { _ in true }
    var filters: Binding<[FilteredSection]>?
    var pages: Binding<LibraryPages>?
    var recent: Binding<Bool>?
    var recentStyle: Binding<ShelfDisplay?>?
    @ViewBuilder let extra: () -> Extra
    @Environment(\.composeFilter) private var compose
    @State private var composing: FilteredSection?
    @State private var homePanel = HomePanel.add(.library)
    @State private var showPins = false
    @State private var opened: String?
    @State private var search = ""
    private var home: Bool { recent != nil }
    private var builtins: [Block] { active.filter(isSection) }
    private var shortcuts: [Block] { active.filter { !isSection($0) } }
    private var query: String { search.trimmingCharacters(in: .whitespacesAndNewlines) }
    private var placed: [FilteredSection] { filters?.wrappedValue.onBoard(home) ?? [] }
    private var recentName: String { "Recently added songs" }
    private var shape: RoundedRectangle { RoundedRectangle(cornerRadius: 14) }

    var body: some View {
        VStack(spacing: 6) {
            HStack {
                Button("Cancel", action: cancel).buttonStyle(.plain).foregroundStyle(.tint).frame(minHeight: 44)
                Spacer()
                Button("Save layout", action: save).buttonStyle(PhoneCommandStyle(primary: true)).controlSize(.large).disabled(!saveEnabled)
            }.font(.body.weight(.semibold))
            if let warning { Text(warning).foregroundStyle(.secondary) }
            ScrollViewReader { proxy in
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 13, pinnedViews: [.sectionHeaders]) {
                        Text(title + " layout").font(.largeTitle.bold()).foregroundStyle(.tint)
                            .accessibilityAddTraits(.isHeader).id("layout-top")
                        Text("Layout on this device").font(.subheadline).foregroundStyle(.secondary)
                        if home {
                            Section {
                                homeList
                            } header: {
                                HStack {
                                    heading("On this screen")
                                    Spacer()
                                    Button("Back to top") { proxy.scrollTo("layout-top", anchor: .top) }
                                        .font(.subheadline).frame(minHeight: 44)
                                }.background(.regularMaterial)
                            }
                        } else {
                            otherLists
                        }
                    }.frame(maxWidth: .infinity, alignment: .leading).padding(.bottom, 40)
                }.scrollDismissesKeyboard(.interactively)
            }
        }
        .font(.body)
        .sheet(item: $composing) { row in
            if let compose, let filters {
                compose(row, { composing = nil }, { item in
                    guard item.valid, item.id == row.id, filters.wrappedValue.count < 64 else { return }
                    filters.wrappedValue.append(item)
                    composing = nil
                    search = ""
                }).padding()
            }
        }
    }

    private func choose(_ next: HomePanel) {
        guard homePanel != next else { return }
        search = ""
        opened = nil
        homePanel = next
    }

    private var homePicker: some View {
        Menu {
            Picker("Category", selection: Binding(get: { homePanel }, set: choose)) {
                if filters != nil { Text(HomePanel.filters.title).tag(HomePanel.filters) }
                ForEach(ShelfCategory.allCases, id: \.self) { choice in
                    Text(choice.rawValue).tag(HomePanel.add(choice))
                }
            }
        } label: {
            HStack {
                VStack(alignment: .leading, spacing: 3) {
                    Text("Category").font(.caption).foregroundStyle(.secondary)
                    Text(homePanel.title).foregroundStyle(.primary)
                }
                Spacer()
                Image(systemName: "chevron.down")
            }.padding(.horizontal, 12).frame(minHeight: 56).contentShape(Rectangle())
                .background(Color.primary.opacity(0.07), in: shape)
        }.buttonStyle(.plain).accessibilityLabel("Category").accessibilityValue(Text(homePanel.title))
    }

    @ViewBuilder private var homeList: some View {
        if builtins.isEmpty && placed.isEmpty && recent?.wrappedValue != true {
            Text("Add a section below to start your layout.").foregroundStyle(.secondary)
        } else {
            current(builtins, sections: true)
        }
        HStack(spacing: 12) {
            heading(showPins ? "Pins & layouts" : "Add sections")
            Spacer(minLength: 0)
            Button(showPins ? "Add sections" : "Pins & layouts") {
                opened = nil
                search = ""
                showPins.toggle()
            }.buttonStyle(PhoneCommandStyle(primary: false)).frame(minHeight: 44)
        }
        if showPins {
            extra()
            Button("Restore default layout") { defaults(); showPins = false }
        } else {
            homePicker
            if homePanel == .filters { newFilter }
            searchBox
            available
        }
    }

    @ViewBuilder private var newFilter: some View {
        if let filters, compose != nil, filters.wrappedValue.count < 64 {
            Menu("New filtered section") {
                ForEach(SectionKind.allCases, id: \.self) { kind in
                    Button(kind.rawValue) { create(kind) }
                }
            }.buttonStyle(PhoneCommandStyle(primary: false))
        }
    }

    @ViewBuilder private var otherLists: some View {
        if let pages {
            panel { LibraryPageOptions(pages: pages).padding(13) }
        }
        heading(pages == nil ? "On this screen" : "Library sections")
        if builtins.isEmpty && placed.isEmpty && recent?.wrappedValue != true {
            Text("Add a section below to start your layout.").foregroundStyle(.secondary)
        } else {
            current(builtins, sections: true)
        }
        if !shortcuts.isEmpty {
            heading("Shortcuts")
            current(shortcuts, sections: false)
        }
        heading("Add sections")
        newFilter
        searchBox
        available
        Divider()
        extra()
        Button("Restore default layout") { defaults(); opened = nil; search = "" }
    }

    private func create(_ kind: SectionKind) {
        var value = FilteredSection()
        value.kind = kind
        var slot = SectionSlot()
        slot.after = builtins.count
        value.place(!home, nil)
        value.place(home, slot)
        composing = value
    }

    private func heading(_ value: String) -> some View {
        Text(value).font(.headline).foregroundStyle(.tint).accessibilityAddTraits(.isHeader)
    }

    private var searchBox: some View {
        HStack {
            Image(systemName: "magnifyingglass").foregroundStyle(.secondary)
            TextField("Find a section", text: $search).autocorrectionDisabled().submitLabel(.search)
            if !search.isEmpty {
                Button { search = "" } label: {
                    Image(systemName: "xmark.circle.fill").frame(width: 44, height: 44)
                }.buttonStyle(.plain).accessibilityLabel("Clear section search")
            }
        }.padding(.horizontal, 12).frame(minHeight: 48)
            .background(Color.primary.opacity(0.045), in: shape).overlay(shape.strokeBorder(Color.secondary.opacity(0.5)))
    }

    private func panel<Rows: View>(@ViewBuilder _ rows: () -> Rows) -> some View {
        VStack(alignment: .leading, spacing: 0) { rows() }
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(Color.primary.opacity(0.045), in: shape)
            .clipShape(shape)
    }

    private func current(_ rows: [Block], sections: Bool) -> some View {
        panel {
            ForEach(rows, id: \.self) { row in
                if row != rows.first { Divider() }
                if sections { filteredRows(after: rows.firstIndex(of: row) ?? 0) }
                SectionTools(name: label(row), canMoveUp: row != rows.first, canMoveDown: row != rows.last,
                             expanded: opened == key(row), move: { move(row, $0) },
                             customize: { open(key(row)) }, remove: { toggle(row); opened = nil })
                if opened == key(row) {
                    VStack(alignment: .leading, spacing: 12) {
                        if let rename { Button("Rename") { rename(row) } }
                        if sections && canStyle(row) {
                            ShelfOptions(id: key(row), display: display(row)) { style(row, $0) }
                        }
                    }.padding(12)
                }
            }
            if sections {
                filteredRows(after: rows.count)
                if let recent, recent.wrappedValue {
                    if !rows.isEmpty { Divider() }
                    SectionTools(name: recentName, canMoveUp: false, canMoveDown: false,
                                 expanded: opened == ShelfDisplay.recent, move: { _ in },
                                 customize: { open(ShelfDisplay.recent) }, remove: { recent.wrappedValue = false; opened = nil })
                    if opened == ShelfDisplay.recent, let recentStyle {
                        ShelfOptions(id: ShelfDisplay.recent, display: recentStyle.wrappedValue) {
                            recentStyle.wrappedValue = $0
                        }.padding(12)
                    }
                }
            }
        }
    }

    private func open(_ key: String) { opened = opened == key ? nil : key }

    @ViewBuilder private func filteredRows(after position: Int) -> some View {
        ForEach(placed.filter { min($0.slot(home)?.after ?? 0, builtins.count) == position }) { row in
            if let slot = row.slot(home) {
                if position == builtins.count, position > 0 { Divider() }
                SectionTools(name: row.name, canMoveUp: position > 0, canMoveDown: position < builtins.count,
                             expanded: opened == row.key, move: { step in
                    var moved = slot
                    moved.after = position + step
                    place(row, moved)
                }, customize: { open(row.key) }, remove: { place(row, nil); opened = nil })
                if opened == row.key {
                    ShelfOptions(id: row.kind == .songs ? "library.tracks" : "library.albums", display: slot.display) { value in
                        var updated = slot
                        updated.display = value
                        place(row, updated)
                    }.padding(12)
                }
                if position < builtins.count { Divider() }
            }
        }
    }

    private func place(_ row: FilteredSection, _ slot: SectionSlot?) {
        guard let filters, let i = filters.wrappedValue.firstIndex(where: { $0.id == row.id }) else { return }
        filters.wrappedValue[i].place(home, slot)
    }

    private func matches(_ value: String) -> Bool { query.isEmpty || value.localizedCaseInsensitiveContains(query) }

    @ViewBuilder private var available: some View {
        let missing = (filters?.wrappedValue ?? []).filter {
            (!home || homePanel == .filters) && $0.slot(home) == nil && matches($0.name)
        }
        let recentHidden = homePanel == .add(.library) && recent?.wrappedValue == false && matches(recentName)
        let choices = groups.map { group -> [Block] in
            guard !home || group.0 == homePanel.title else { return [] }
            return group.1.filter { !active.contains($0) && matches(label($0)) }
        }
        if !missing.isEmpty {
            if !home { Text("Filtered sections").font(.subheadline) }
            panel {
                ForEach(missing) { row in
                    if row.id != missing.first?.id { Divider() }
                    add(row.name) {
                        var slot = SectionSlot()
                        slot.after = builtins.count
                        place(row, slot)
                    }
                }
            }
        }
        if recentHidden { panel { add(recentName) { recent?.wrappedValue = true } } }
        ForEach(groups.indices, id: \.self) { index in
            let name = groups[index].0
            let rows = choices[index]
            if !rows.isEmpty {
                if !home && !name.isEmpty { Text(name).font(.subheadline).accessibilityAddTraits(.isHeader) }
                if name == "Recommendations" {
                    Text(home ? "Only charts from your server appear. Adding one moves it out of Discover highlights." :
                         "Only charts from your server appear. Adding one moves it out of combined recommendations.")
                        .font(.caption).foregroundStyle(.secondary)
                }
                panel {
                    ForEach(rows, id: \.self) { row in
                        if row != rows.first { Divider() }
                        add(label(row)) { toggle(row) }
                    }
                }
            }
        }
        if missing.isEmpty && !recentHidden && choices.allSatisfy({ $0.isEmpty }) {
            let empty = homePanel == .filters ? "No other filtered sections." : "All sections in this category are on Home."
            Text(query.isEmpty ? (home ? empty : "All available sections are on this screen.") : "No matching sections.")
                .foregroundStyle(.secondary)
        }
    }

    private func add(_ name: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack {
                Text(name).font(.body.weight(.medium)).multilineTextAlignment(.leading)
                Spacer()
                Image(systemName: "plus").frame(width: 44)
            }.padding(.leading, 12).frame(minHeight: 50).contentShape(Rectangle())
        }.buttonStyle(.plain).accessibilityLabel(Text("Add " + name))
    }
}
#endif
