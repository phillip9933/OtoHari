#if os(iOS)
import SwiftUI
import OtoHariCore

// Home is a dependency of Listening. Pass resolved roles down without a cycle.
private struct LayoutPalette: EnvironmentKey {
    let fill, ink, raised, text, muted: Color
    var edge: Color? = nil
    var actionEdge: Color? = nil
    var focus: Color? = nil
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
    func layoutColors(fill: Color, ink: Color, raised: Color, text: Color, muted: Color,
                      edge: Color? = nil, actionEdge: Color? = nil, focus: Color? = nil) -> some View {
        environment(\.layoutPalette, LayoutPalette(fill: fill, ink: ink, raised: raised, text: text, muted: muted,
                                                  edge: edge, actionEdge: actionEdge, focus: focus))
    }
}

public struct PhoneCommandStyle: ButtonStyle {
    @Environment(\.isFocused) private var focused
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
            .overlay {
                if enabled, let border = (focused ? colors.focus : (primary ? colors.actionEdge : colors.edge)) {
                    Capsule().strokeBorder(border, lineWidth: focused ? 2 : 1).allowsHitTesting(false)
                }
            }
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
    let language: AppLanguage
    @Binding var pages: LibraryPages
    @State private var page = LibraryBlock.albums

    var body: some View {
        DisclosureGroup(language[.boardPages]) {
            VStack(spacing: 10) {
                LabeledContent(language[.boardPage]) {
                    Picker(language[.boardPage], selection: $page) {
                        ForEach(LibraryPages.categories, id: \.self) { block in
                            Text(language[block.heading]).tag(block)
                        }
                    }.labelsHidden()
                }
                if page != .genres {
                    LabeledContent(language[.boardDisplay]) {
                        Picker(language[.boardDisplay], selection: Binding(get: { pages[page].grid },
                                                             set: { pages[page].grid = $0 })) {
                            Text(language[.boardList]).tag(false)
                            Text(language[.boardGrid]).tag(true)
                        }.labelsHidden()
                    }
                    if pages[page].grid {
                        LabeledContent(language[.boardColumns]) {
                            Picker(language[.boardColumns], selection: Binding(get: { pages[page].columns },
                                                                    set: { pages[page].resize($0) })) {
                                ForEach(1...6, id: \.self) { Text(String($0)).tag($0) }
                            }.labelsHidden()
                        }
                    }
                }
                Toggle(language[.boardCompact], isOn: Binding(get: { pages[page].density == .compact },
                                                     set: { pages[page].density = $0 ? .compact : .normal }))
            }.pickerStyle(.menu).padding(.top, 10)
        }
    }
}

struct SectionTools: View {
    let name: String
    let canMoveUp, canMoveDown: Bool
    let expanded: Bool
    let move: (Int) -> Void
    let customize: (() -> Void)?
    let remove: () -> Void
    var subtitle: String? = nil
    var language: AppLanguage = .en

    @State private var lastMove: CGFloat = 0
    @GestureState private var dragging = false

    private var grip: some View {
        Image(systemName: "line.3.horizontal")
            .font(.body.weight(.medium))
            .foregroundStyle(.secondary)
            .frame(width: 44, height: 48).contentShape(Rectangle())
            .gesture(DragGesture(minimumDistance: 8, coordinateSpace: .global)
                .updating($dragging) { _, state, _ in state = true }
                .onChanged { drag in
                    let distance = drag.translation.height - lastMove
                    guard abs(distance) >= 48 else { return }
                    if distance > 0 ? canMoveDown : canMoveUp { move(distance > 0 ? 1 : -1) }
                    lastMove = drag.translation.height
                })
            .onChange(of: dragging) { active in if !active { lastMove = 0 } }
            .accessibilityLabel(Text(language[.reorderSection].replacingOccurrences(of: "{title}", with: name)))
            .accessibilityAdjustableAction { direction in
                if direction == .increment, canMoveDown { move(1) }
                if direction == .decrement, canMoveUp { move(-1) }
            }
    }

    private var options: some View {
        Menu {
            if canMoveUp || canMoveDown {
                Button { move(-1) } label: { Label(language[.moveUp], systemImage: "arrow.up") }.disabled(!canMoveUp)
                Button { move(1) } label: { Label(language[.moveDown], systemImage: "arrow.down") }.disabled(!canMoveDown)
                Divider()
            }
            Button(role: .destructive, action: remove) { Label(language[customize == nil ? .unpinShort : .boardRemove], systemImage: "minus.circle") }
        } label: {
            Image(systemName: "ellipsis").frame(width: 44, height: 48).contentShape(Rectangle())
        }
        .accessibilityLabel(Text(language[.more] + " · " + name))
    }

    var body: some View {
        let title = VStack(alignment: .leading, spacing: 2) {
            Text(name).font(.body.weight(.semibold)).fixedSize(horizontal: false, vertical: true)
            if let subtitle { Text(subtitle).font(.caption).foregroundStyle(.secondary) }
        }
        HStack(spacing: 4) {
            if canMoveUp || canMoveDown { grip }
            if let customize {
                Button(action: customize) {
                    HStack(spacing: 8) {
                        title.frame(maxWidth: .infinity, alignment: .leading)
                        Image(systemName: expanded ? "chevron.up" : "chevron.down")
                            .font(.footnote).foregroundStyle(.secondary)
                    }.frame(minHeight: 44).contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(Text(language[expanded ? .boardCloseSettings : .boardSettings]
                    .replacingOccurrences(of: "{title}", with: name)))
                .accessibilityAddTraits(expanded ? .isSelected : [])
            } else {
                title.frame(maxWidth: .infinity, alignment: .leading)
            }
            if customize == nil && !canMoveUp && !canMoveDown {
                Button(action: remove) {
                    Image(systemName: "minus").frame(width: 44, height: 48).contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(Text(language[.unpinNamed].replacingOccurrences(of: "{title}", with: name)))
            } else {
                options
            }
        }
        .padding(.leading, canMoveUp || canMoveDown ? 4 : 12)
        .padding(.trailing, 4).padding(.vertical, 4)
        .background(dragging ? Color.primary.opacity(0.08) : Color.clear)
    }
}

private enum HomePanel: Hashable {
    case filters, add(ShelfCategory)

    func label(_ language: AppLanguage) -> String {
        switch self {
        case .filters: return language[.boardFiltered]
        case .add(let category): return category.label(language)
        }
    }

    var groupKey: String? {
        switch self {
        case .filters: return nil
        case .add(let category): return category.rawValue
        }
    }
}

@MainActor
struct PhoneSectionEditor<Block: Hashable, Extra: View>: View {
    let title: String
    let language: AppLanguage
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
    var aliases: (Block) -> [String] = { _ in [] }
    var canStyle: (Block) -> Bool = { _ in true }
    var previewByDefault = true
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
    private var recentName: String { language[.homeRecentSongs] }
    private var shape: RoundedRectangle { RoundedRectangle(cornerRadius: 14) }

    private func actions(_ saveTitle: InterfaceLabel) -> some View {
        HStack {
            Button(language[.cancel], action: cancel).buttonStyle(.plain).foregroundStyle(.tint).frame(minHeight: 44)
            Spacer(minLength: 12)
            Button(language[saveTitle], action: save).buttonStyle(PhoneCommandStyle(primary: true))
                .controlSize(.large).disabled(!saveEnabled)
        }.font(.body.weight(.semibold)).fixedSize(horizontal: false, vertical: true)
    }

    var body: some View {
        VStack(spacing: 6) {
            ViewThatFits(in: .horizontal) {
                actions(.homeSaveLayout)
                actions(.pinSave)
            }
            if let warning { Text(warning).foregroundStyle(.secondary) }
            ScrollViewReader { proxy in
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 13, pinnedViews: [.sectionHeaders]) {
                        ViewThatFits(in: .horizontal) {
                            Text(title).font(.largeTitle.bold()).fixedSize(horizontal: true, vertical: false)
                            Text(title).font(.title.bold()).fixedSize(horizontal: false, vertical: true)
                        }.foregroundStyle(.tint).accessibilityAddTraits(.isHeader).id("layout-top")
                        Text(language[.boardDevice]).font(.subheadline).foregroundStyle(.secondary)
                        if home {
                            Section {
                                currentHomeSections
                            } header: {
                                HStack {
                                    heading(language[.boardCurrent])
                                    Spacer()
                                    Button(language[.boardTop]) { proxy.scrollTo("layout-top", anchor: .top) }
                                        .font(.subheadline).frame(minHeight: 44)
                                }.background(.regularMaterial)
                            }
                            Section {
                                homeChoices
                            } header: {
                                homeChoicesHeader { proxy.scrollTo("layout-top", anchor: .top) }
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
                    var next = filters.wrappedValue
                    let keys = next.sectionKeys(builtins.map(key), home: home)
                    next.append(item)
                    filters.wrappedValue = next.inBoardOrder(keys + [item.key], home: home)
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
            Picker(language[.boardCategory], selection: Binding(get: { homePanel }, set: choose)) {
                if filters != nil { Text(HomePanel.filters.label(language)).tag(HomePanel.filters) }
                ForEach(ShelfCategory.allCases, id: \.self) { choice in
                    Text(choice.label(language)).tag(HomePanel.add(choice))
                }
            }
        } label: {
            HStack {
                VStack(alignment: .leading, spacing: 3) {
                    Text(language[.boardCategory]).font(.caption).foregroundStyle(.secondary)
                    Text(homePanel.label(language)).foregroundStyle(.primary)
                }
                Spacer()
                Image(systemName: "chevron.down")
            }.padding(.horizontal, 12).frame(minHeight: 56).contentShape(Rectangle())
                .background(Color.primary.opacity(0.07), in: shape)
        }.buttonStyle(.plain).accessibilityLabel(language[.boardCategory]).accessibilityValue(Text(homePanel.label(language)))
    }

    @ViewBuilder private var currentHomeSections: some View {
        if builtins.isEmpty && placed.isEmpty && recent?.wrappedValue != true {
            Text(language[.boardEmpty]).foregroundStyle(.secondary)
        } else {
            current(builtins, sections: true)
        }
    }

    private func homeChoicesHeader(backToTop: @escaping () -> Void) -> some View {
        HStack(spacing: 6) {
            heading(showPins ? language[.boardPins] : language[.boardAdd])
            Spacer(minLength: 0)
            Button(showPins ? language[.boardAdd] : language[.boardPins]) {
                opened = nil
                search = ""
                showPins.toggle()
            }.buttonStyle(PhoneCommandStyle(primary: false)).frame(minHeight: 44)
            Button(action: backToTop) {
                Image(systemName: "chevron.up").frame(width: 44, height: 44)
            }.accessibilityLabel(Text(language[.boardTop]))
        }
        .frame(maxWidth: .infinity)
        .background(.regularMaterial)
    }

    @ViewBuilder private var homeChoices: some View {
        if showPins {
            extra()
            Button(language[.boardRestore]) { defaults(); showPins = false }
        } else {
            homePicker
            if homePanel == .filters { newFilter }
            searchBox
            available
        }
    }

    @ViewBuilder private var newFilter: some View {
        if let filters, compose != nil, filters.wrappedValue.count < 64 {
            Menu(language[.boardNewFilter]) {
                ForEach(SectionKind.allCases, id: \.self) { kind in
                    Button(language[kind == .songs ? .searchSongs : (kind == .albums ? .navAlbums : .navArtists)]) { create(kind) }
                }
            }.buttonStyle(PhoneCommandStyle(primary: false))
        }
    }

    @ViewBuilder private var otherLists: some View {
        if let pages {
            panel { LibraryPageOptions(language: language, pages: pages).padding(13) }
        }
        heading(pages == nil ? language[.boardCurrent] : language[.boardLibrarySections])
        if builtins.isEmpty && placed.isEmpty && recent?.wrappedValue != true {
            Text(language[.boardEmpty]).foregroundStyle(.secondary)
        } else {
            current(builtins, sections: true)
        }
        if !shortcuts.isEmpty {
            heading(language[.boardShortcuts])
            current(shortcuts, sections: false)
        }
        heading(language[.boardAdd])
        newFilter
        searchBox
        available
        Divider()
        extra()
        Button(language[.boardRestore]) { defaults(); opened = nil; search = "" }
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
            TextField(language[.boardFind], text: $search).autocorrectionDisabled().submitLabel(.search)
            if !search.isEmpty {
                Button { search = "" } label: {
                    Image(systemName: "xmark.circle.fill").frame(width: 44, height: 44)
                }.buttonStyle(.plain).accessibilityLabel(Text(language[.clearSearch]))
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
        let defaults = rows.map(key)
        let keys = sections ? filters?.wrappedValue.sectionKeys(defaults, home: home) ?? defaults : defaults
        return panel {
            ForEach(keys, id: \.self) { id in
                if id != keys.first { Divider() }
                if let row = rows.first(where: { key($0) == id }) {
                    sectionTools(label(row), id: id, keys: keys, block: row, sections: sections)
                    if opened == id {
                        VStack(alignment: .leading, spacing: 12) {
                            if let rename { Button(language[.homeRename]) { rename(row) } }
                            if sections && canStyle(row) {
                                ShelfOptions(id: id, display: display(row), language: language, previewByDefault: previewByDefault) { style(row, $0) }
                            }
                        }.padding(12)
                    }
                } else if let row = placed.first(where: { $0.key == id }), let slot = row.slot(home) {
                    sectionTools(row.name, id: id, keys: keys, block: nil, sections: sections)
                    if opened == id {
                        ShelfOptions(id: row.kind == .songs ? "library.tracks" : "library.albums", display: slot.display, language: language) { value in
                            guard let filters, let i = filters.wrappedValue.firstIndex(where: { $0.id == row.id }),
                                  var currentSlot = filters.wrappedValue[i].slot(home) else { return }
                            currentSlot.display = value
                            filters.wrappedValue[i].place(home, currentSlot)
                        }.padding(12)
                    }
                }
            }
            if sections, let recent, recent.wrappedValue {
                if !keys.isEmpty { Divider() }
                SectionTools(name: recentName, canMoveUp: false, canMoveDown: false,
                             expanded: opened == ShelfDisplay.recent, move: { _ in },
                             customize: { open(ShelfDisplay.recent) }, remove: { recent.wrappedValue = false; opened = nil },
                             language: language)
                if opened == ShelfDisplay.recent, let recentStyle {
                    ShelfOptions(id: ShelfDisplay.recent, display: recentStyle.wrappedValue, language: language) {
                        recentStyle.wrappedValue = $0
                    }.padding(12)
                }
            }
        }
    }

    private func open(_ key: String) { opened = opened == key ? nil : key }

    private func sectionTools(_ name: String, id: String, keys: [String], block: Block?, sections: Bool) -> some View {
        SectionTools(name: name, canMoveUp: id != keys.first, canMoveDown: id != keys.last,
                     expanded: opened == id, move: { step in
            guard let index = keys.firstIndex(of: id), keys.indices.contains(index + step) else { return }
            let target = keys[index + step]
            if let block, !sections || builtins.contains(where: { key($0) == target }) {
                move(block, step)
            } else if let filters {
                var order = keys
                order.swapAt(index, index + step)
                filters.wrappedValue = filters.wrappedValue.inBoardOrder(order, home: home)
            }
        }, customize: { open(id) }, remove: {
            if let block { toggle(block) }
            if sections, let filters {
                filters.wrappedValue = filters.wrappedValue.inBoardOrder(keys.filter { $0 != id }, home: home)
            }
            opened = nil
        }, language: language)
    }

    private func appendFilter(_ row: FilteredSection) {
        guard let filters, let i = filters.wrappedValue.firstIndex(where: { $0.id == row.id }),
              filters.wrappedValue[i].slot(home) == nil else { return }
        var next = filters.wrappedValue
        let keys = next.sectionKeys(builtins.map(key), home: home)
        next[i].place(home, SectionSlot())
        filters.wrappedValue = next.inBoardOrder(keys + [row.key], home: home)
    }

    private func matches(_ value: String) -> Bool { query.isEmpty || value.localizedStandardContains(query) }

    @ViewBuilder private var available: some View {
        let missing = (filters?.wrappedValue ?? []).filter {
            (!home || homePanel == .filters) && $0.slot(home) == nil && matches($0.name)
        }
        let recentHidden = homePanel == .add(.library) && recent?.wrappedValue == false && matches(recentName)
        let choices = groups.map { group -> [Block] in
            guard !home || group.0 == homePanel.groupKey else { return [] }
            return group.1.filter { !active.contains($0) && (matches(label($0)) || aliases($0).contains(where: matches)) }
        }
        if !missing.isEmpty {
            if !home { Text(language[.boardFiltered]).font(.subheadline) }
            panel {
                ForEach(missing) { row in
                    if row.id != missing.first?.id { Divider() }
                    add(row.name) { appendFilter(row) }
                }
            }
        }
        if recentHidden { panel { add(recentName) { recent?.wrappedValue = true } } }
        ForEach(groups.indices, id: \.self) { index in
            let name = groups[index].0
            let rows = choices[index]
            if !rows.isEmpty {
                if !home && !name.isEmpty {
                    Text(language[name == "Recommendations" ? .discoverSuggestions : .boardShortcuts])
                        .font(.subheadline).accessibilityAddTraits(.isHeader)
                }
                if name == "Recommendations" {
                    Text(language[home ? .boardHomeCharts : .boardDiscoverCharts])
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
            let empty = homePanel == .filters ? language[.boardMissing] : language[.boardAllHome]
            Text(query.isEmpty ? (home ? empty : language[.boardAllHere]) : language[.boardNoMatch])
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
        }.buttonStyle(.plain).accessibilityLabel(Text(language[.homeAddSection].replacingOccurrences(of: "{title}", with: name)))
    }
}
#endif
