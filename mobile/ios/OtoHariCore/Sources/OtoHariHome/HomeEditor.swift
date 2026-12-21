#if canImport(SwiftUI)
import SwiftUI
import OtoHariCore

/// All controls, including layout codes and pin edits, work on the same local draft.
@MainActor
public struct HomeEditor<Transfer: View>: View {
    @ObservedObject private var model: HomeModel
    private let close: (Bool) -> Void
    private let language: AppLanguage
    private let pinsOnly: Bool
    #if !os(iOS)
    private enum PinControl: Hashable {
        case cancel, up(String), down(String), remove(String)
    }
    @FocusState private var focusedPin: PinControl?
    #endif
    private let downloads: () -> [Track]
    private let transfer: (String, @escaping (String) -> Void) -> Transfer
    @State private var draft: HomeLayout
    @State private var initial: HomeLayout
    #if os(iOS)
    @State private var reading = false
    @State private var review: EarlierPins?
    @State private var message: String?
    #endif
    @State private var originalFilters: [FilteredSection]
    @State private var filters: [FilteredSection]
    @State private var styles: [String: ShelfDisplay]
    @State private var originalStyles: [String: ShelfDisplay]
    @State private var originalOwner: String?
    @State private var category: ShelfCategory?
    @State private var selected: String?
    @State private var restoreYear = false
    @State private var heading = ""
    @State private var rename: HomeShelf?
    @State private var failed = false

    public init(model: HomeModel, language: AppLanguage = .en, pinsOnly: Bool = false, downloads: @escaping () -> [Track] = { [] },
                transfer: @escaping (String, @escaping (String) -> Void) -> Transfer,
                close: @escaping (Bool) -> Void) {
        self.pinsOnly = pinsOnly
        self.transfer = transfer
        self.downloads = downloads
        self.model = model
        self.language = language
        self.close = close
        _draft = State(initialValue: model.layout)
        _initial = State(initialValue: model.layout)
        _originalFilters = State(initialValue: model.filters)
        _filters = State(initialValue: model.filters)
        _styles = State(initialValue: model.displays)
        _originalStyles = State(initialValue: model.displays)
        _originalOwner = State(initialValue: model.storageKey)
    }

    public var body: some View {
        Group {
            if pinsOnly { pinEditor }
            else {
                #if os(iOS)
                phoneEditor
                #else
                standardEditor
                #endif
            }
        }
        .alert(language[.homeHeading], isPresented: Binding(get: { rename != nil }, set: { if !$0 { rename = nil } }),
               presenting: rename) { shelf in
            TextField(shelf.label(language), text: $heading)
            Button(language[.homeApply]) { draft.rename(shelf, heading) }.disabled(heading.utf16.count > 64)
            Button(language[.cancel], role: .cancel) {}
        } message: { _ in Text(language[.homeHeadingHint]) }
        #if os(iOS)
        .buttonStyle(.bordered)
        .controlSize(.large)
        .task(id: reading) {
            guard reading, let scope = model.playbackScope else { return }
            defer { if !Task.isCancelled { reading = false } }
            do {
                let raw = try await EarlierPhoneStorage.pins(scope)
                try Task.checkCancellation()
                guard model.playbackScope == scope else { return }
                guard let raw else {
                    message = language[.homeNoPins]
                    return
                }
                let snapshot = draft
                let allowSmart = model.canSaveSmart
                let songs = downloads()
                let result = try await Task.detached {
                    try EarlierPins(raw: raw, draft: snapshot, allowSmart: allowSmart, downloads: songs)
                }.value
                try Task.checkCancellation()
                guard model.playbackScope == scope, snapshot == draft else { return }
                review = result
            } catch {
                if !Task.isCancelled { message = language[.homePinError] }
            }
        }
        .onChange(of: draft) { _ in review = nil }
        #endif
    }

    private func restoreDefaults() {
        draft = HomeLayout(pins: draft.pins, recent: model.initialBoards == nil,
                           shelves: model.initialBoards?.home ?? [], mixes: draft.mixes, smart: draft.smart)
        styles = [:]
        category = nil
        selected = nil
        restoreYear = false
    }

    #if os(iOS)
    private var phoneEditor: some View {
        PhoneSectionEditor(title: language[.boardHome], language: language, active: draft.shelves, groups: ShelfCategory.allCases.map { ($0.rawValue, $0.shelves) },
                           label: { draft.title($0, language) }, key: { $0.rawValue }, isSection: { _ in true },
                           display: { styles[$0.rawValue] }, style: { styles[$0.rawValue] = $1 },
                           move: { draft.move($0, by: $1) }, toggle: { draft.toggle($0) },
                           rename: { heading = draft.titles[$0] ?? ""; rename = $0 },
                           defaults: restoreDefaults, cancel: { close(false) }, save: save, saveEnabled: !changed,
                           warning: changed ? language[.pinDraftChanged] :
                               (failed ? language[.pinSaveError] : nil),
                           aliases: { [$0.label(language), $0.label(.en)] },
                           canStyle: { $0.shortcut == nil }, filters: model.filtersAvailable ? $filters : nil,
                           recent: Binding(get: { draft.recent }, set: { if draft.recent != $0 { draft.toggleRecent() } }),
                           recentStyle: Binding(get: { styles[ShelfDisplay.recent] }, set: { styles[ShelfDisplay.recent] = $0 })) {
            ArrangementEditor(layout: $draft, styles: $styles, filters: $filters, filtersAvailable: model.filtersAvailable,
                              blocks: model.library.visible, selected: $selected, model: model, transfer: transfer)
            if model.dismissedYear > 0 {
                Button(restoreYear ? "Keep Your Year hidden" : "Restore Your Year banner") { restoreYear.toggle() }
            }
            pins
        }
    }
    #else
    private var standardEditor: some View {
        VStack(spacing: 14) {
            HStack {
                Button(language[.cancel]) { close(false) }
                Spacer()
                Text(language[.savedEditHome]).bold()
                Spacer()
                Button(language[.homeSaveLayout], action: save)
            }
            if changed { Text(language[.pinDraftChanged]) }
            if failed { Text(language[.pinSaveError]) }
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 22) {
                    Text("On this device").font(.headline)
                    ArrangementEditor(layout: $draft, styles: $styles, filters: $filters, filtersAvailable: model.filtersAvailable, blocks: model.library.visible,
                                      selected: $selected, model: model, transfer: transfer)
                    if model.dismissedYear > 0 {
                        Button(restoreYear ? "Keep Your Year hidden" : "Restore Your Year banner") { restoreYear.toggle() }
                    }
                    Button(language[.boardRestore], action: restoreDefaults)
                    choices
                    pins
                    if model.filtersAvailable { FilterPositions(rows: $filters, home: true, titles: draft.shelves.map { draft.title($0, language) }, language: language) }
                    sections
                    Button(language[.homeSaveLayout], action: save)
                }.padding(24)
            }
        }.font(.caption)
    }
    #endif

    private var changed: Bool {
        initial != model.layout || originalStyles != model.displays ||
            originalOwner != model.storageKey || !model.canEdit || (pinsOnly && !model.canPin)
    }

    private func save() {
        guard !changed else { return }
        do {
            if filters != originalFilters {
                guard model.filters == originalFilters else { failed = true; return }
                try model.saveFilters(filters)
                originalFilters = filters
            }
            try model.saveDraft(draft, styles: styles, restoreYear: restoreYear)
            close(true)
        } catch { failed = true }
    }

    @ViewBuilder private var choices: some View {
        Text(language[.boardChoose]).font(.headline)
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 18) {
                ForEach(ShelfCategory.allCases, id: \.rawValue) { group in
                    let count = group.shelves.filter { draft.shelves.contains($0) }.count
                    let label = group.label(language) + " · " + String(count) + "/" + String(group.shelves.count)
                    Button(category == group ? language[.boardClose].replacingOccurrences(of: "{title}", with: group.label(language)) : label) {
                        category = category == group ? nil : group
                    }.accessibilityAddTraits(category == group ? .isSelected : [])
                }
            }.padding(.vertical, 14).padding(.horizontal, 12)
        }
        if let category {
            if category == .recommendations {
                Text(language[.boardHomeCharts])
                    .font(.caption).foregroundStyle(.secondary)
            }
            ForEach(category.shelves, id: \.rawValue) { shelf in
                let included = draft.shelves.contains(shelf)
                Button(language[included ? .homeRemoveSection : .homeAddSection]
                    .replacingOccurrences(of: "{title}", with: shelf.label(language))) {
                    draft.toggle(shelf)
                    if selected == shelf.rawValue { selected = nil }
                }
            }
        }
    }

    @ViewBuilder private var pins: some View {
        Text(language[.homePinned]).font(.headline)
        options(ShelfDisplay.pins)
        #if os(iOS)
        if EarlierSignIn.canReadEarlierWebStorage && model.playbackScope != nil && model.canPin && model.canSaveMixes { earlierPins }
        #endif
        pinRows
    }

    private var pinEditor: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                #if !os(iOS)
                Text(language[.pinArrange]).font(.title2.bold()).foregroundStyle(.tint)
                Spacer()
                Button(language[.cancel]) { close(false) }.focused($focusedPin, equals: .cancel)
                #else
                Button(language[.cancel]) { close(false) }.buttonStyle(.plain)
                Spacer()
                #endif
                Button(language[.pinSave], action: save).disabled(changed)
                    #if os(iOS)
                    .buttonStyle(PhoneCommandStyle(primary: true))
                    #endif
            }
            #if os(iOS)
            Text(language[.pinArrange]).font(.title.bold()).foregroundStyle(.tint)
            #endif
            if changed { Text(language[.pinDraftChanged]) }
            if failed { Text(language[.pinSaveError]) }
            if draft.pins.isEmpty { Text(language[.pinRemoveAll]) }
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 12) { pinRows }
                    .padding(.vertical, 14)
            }
        }
        #if !os(iOS)
        .task {
            guard let first = draft.pins.first else { focusedPin = .cancel; return }
            focusedPin = draft.pins.count > 1 ? .down(first.id) : .remove(first.id)
        }
        #endif
    }

    @ViewBuilder private var pinRows: some View {
        ForEach(draft.pins) { pin in
            let subtitle = pin.caption(language, includeKind: true)
            let up = draft.pins.first?.id != pin.id
            let down = draft.pins.last?.id != pin.id
            #if os(iOS)
            SectionTools(name: pin.title, canMoveUp: up, canMoveDown: down, expanded: false,
                         move: { draft.move(pin, by: $0) }, customize: nil,
                         remove: { draft.toggle(pin) }, subtitle: subtitle, language: language)
            #else
            HStack(spacing: 20) {
                VStack(alignment: .leading) {
                    Text(pin.title).bold().lineLimit(2)
                    Text(subtitle).font(.caption).foregroundStyle(.secondary).lineLimit(2)
                }.frame(maxWidth: .infinity, alignment: .leading)
                if up {
                    Button(language[.pinUp]) {
                        draft.move(pin, by: -1)
                        focusedPin = draft.pins.first?.id == pin.id ? .down(pin.id) : .up(pin.id)
                    }.focused($focusedPin, equals: .up(pin.id))
                }
                if down {
                    Button(language[.pinDown]) {
                        draft.move(pin, by: 1)
                        focusedPin = draft.pins.last?.id == pin.id ? .up(pin.id) : .down(pin.id)
                    }.focused($focusedPin, equals: .down(pin.id))
                }
                Button(language[.unpinShort]) {
                    guard let index = draft.pins.firstIndex(where: { $0.id == pin.id }) else { return }
                    draft.toggle(pin)
                    if draft.pins.isEmpty { focusedPin = pinsOnly ? .cancel : nil }
                    else { focusedPin = .remove(draft.pins[min(index, draft.pins.count - 1)].id) }
                }.focused($focusedPin, equals: .remove(pin.id))
            }.padding(.vertical, 8).font(.caption)
            #endif
        }
    }

    #if os(iOS)
    @ViewBuilder private var earlierPins: some View {
        if reading {
            Button(language[.homeCancelLookup]) { reading = false }
        } else if let found = review {
            Text("\(language[.homeNewPins]) · \(found.pins.count)   \(language[.homeMixes]) · \(found.mixes.count)")
            Text("\(language[.homeDeviceLists]) · \(found.smart.count)")
            if found.skipped > 0 { Text(language[.homeSkippedHint]) }
            Text("\(language[.homeExisting]) · \(found.existing)   \(language[.homeSkipped]) · \(found.skipped)")
            let names = found.pins.map(\.title) + found.mixes.map(\.title) + found.smart.map(\.title)
            Text(names.prefix(5).joined(separator: " · "))
            if !names.isEmpty {
                Button(language[.homeAddDraft]) {
                    draft = found.adding(to: draft)
                    review = nil
                    message = language[.homePinAdded]
                }
            }
            let choices = found.playlistPins
            if !choices.isEmpty && names.count > 1 {
                Menu(language[.homeAddOne]) {
                    ForEach(choices) { pin in
                        Button(pin.title) {
                            draft = found.addingPlaylists(to: draft, only: pin)
                            review = nil
                            message = language[.homePinAdded]
                        }
                    }
                }
            }
            Button(language[.homeDismissReview]) { review = nil }
        } else {
            Text(language[.homePinHint])
            Button(language[.homeReviewPins]) { message = nil; reading = true }
        }
        if let message { Text(message) }
    }
    #endif

    @ViewBuilder private var sections: some View {
        Text(language[.boardHomeSections]).font(.headline)
        ForEach(draft.shelves, id: \.rawValue) { shelf in
            VStack(alignment: .leading, spacing: 16) {
                Divider()
                HStack {
                    Text(draft.title(shelf, language)).bold()
                    Spacer()
                    Button(language[.homeRename]) {
                        heading = draft.titles[shelf] ?? ""
                        rename = shelf
                    }
                }
                HStack {
                    if draft.shelves.first != shelf { Button(language[.pinUp]) { draft.move(shelf, by: -1) } }
                    if draft.shelves.last != shelf { Button(language[.pinDown]) { draft.move(shelf, by: 1) } }
                    Button("Remove") { draft.toggle(shelf) }
                }
                if shelf.shortcut == nil { options(shelf.rawValue) }
            }
        }
        Divider()
        Button(draft.recent ? "Hide recently added songs" : "Show recently added songs") { draft.toggleRecent() }
        if draft.recent { options(ShelfDisplay.recent) }
    }

    @ViewBuilder private func options(_ id: String) -> some View {
        let display = styles[id]
        Button(selected == id ? language[.boardCloseDisplay] : ShelfOptions.summary(display, language)) {
            selected = selected == id ? nil : id
        }
        if selected == id {
            ShelfOptions(id: id, display: display, language: language) { styles[id] = $0 }
        }
    }
}

struct ShelfOptions: View {
    let id: String
    let display: ShelfDisplay?
    let language: AppLanguage
    var previewByDefault = true
    let change: (ShelfDisplay?) -> Void
    private var current: ShelfDisplay {
        if let display { return display }
        var value = ShelfDisplay(suggested: id)
        value.preview = previewByDefault
        return value
    }

    private func edit(_ mutation: (inout ShelfDisplay) -> Void) {
        var value = current
        mutation(&value)
        change(value)
    }

    static func summary(_ display: ShelfDisplay?, _ language: AppLanguage) -> String {
        guard let display else { return language[.boardStandard] }
        guard display.preview else { return language[.boardHeading] }
        return language[display.grid ? .boardGrid : .boardList] +
            " · \(display.width) × \(display.rows) · " + display.density.text(language)
    }

    #if os(iOS)
    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Toggle(language[.boardPreview], isOn: Binding(get: { current.preview },
                set: { value in edit { $0.preview = value } }))
            if ShelfDisplay.supportsPeriod(id) {
                choice(.explorePeriod, current.period, ChartPeriod.allCases, { $0.label(language) }) { value in
                    edit { $0.period = value }
                }
            }
            if current.preview {
                choice(.boardDisplay, current.grid, [false, true], { language[$0 ? .boardGrid : .boardList] }) { value in
                    edit { $0.grid = value }
                }
                choice(.boardWidth, current.width, Array(1...6), { String($0) }) { n in edit { $0.resize(n) } }
                choice(.boardRows, current.rows, Array(1...6), { String($0) }) { n in edit { $0.setRows(n) } }
                choice(.boardDensity, current.density, ShelfDisplay.Density.allCases, { $0.text(language) }) { value in
                    edit { $0.density = value }
                }
            }
            if display != nil { Button(language[.boardResetDisplay]) { change(nil) }.frame(minHeight: 44) }
        }.pickerStyle(.menu)
    }

    private func choice<T: Hashable>(_ title: InterfaceLabel, _ selected: T, _ values: [T],
                                     _ text: @escaping (T) -> String, _ update: @escaping (T) -> Void) -> some View {
        LabeledContent(language[title]) {
            Picker(language[title], selection: Binding(get: { selected }, set: update)) {
                ForEach(values, id: \.self) { value in Text(text(value)).tag(value) }
            }.labelsHidden()
        }.frame(minHeight: 44)
    }
    #else
    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            HStack {
                Button(language[current.preview ? .boardHide : .boardPreview]) { edit { $0.preview.toggle() } }
                if display != nil { Button(language[.boardResetDisplay]) { change(nil) } }
            }
            if ShelfDisplay.supportsPeriod(id) {
                Text(language[.explorePeriod]).font(.headline)
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 148))], alignment: .leading, spacing: 12) {
                    ForEach(ChartPeriod.allCases, id: \.self) { period in
                        Button((period == current.period ? "✓ " : "") + period.label(language)) { edit { $0.period = period } }
                            .accessibilityAddTraits(period == current.period ? .isSelected : [])
                    }
                }
            }
            if current.preview {
                HStack {
                    Button((current.grid ? "" : "✓ ") + language[.boardList]) { edit { $0.grid = false } }
                    Button((current.grid ? "✓ " : "") + language[.boardGrid]) { edit { $0.grid = true } }
                }
                count(language[.boardWidth], current.width) { n in edit { $0.resize(n) } }
                count(language[.boardRows], current.rows) { n in edit { $0.setRows(n) } }
                Text(language[.boardDensity])
                ViewThatFits(in: .horizontal) {
                    HStack { densities }.fixedSize()
                    VStack(alignment: .leading) { densities }
                }
            }
        }
    }

    private var densities: some View {
        ForEach(ShelfDisplay.Density.allCases, id: \.self) { value in
            Button((value == current.density ? "✓ " : "") + value.text(language)) { edit { $0.density = value } }
        }
    }

    private func count(_ label: String, _ value: Int, change: @escaping (Int) -> Void) -> some View {
        HStack {
            Text(label)
            Spacer()
            Button("−") { change(value - 1) }.disabled(value == 1).accessibilityLabel(label + " −")
            Text(String(value)).monospacedDigit().accessibilityLabel(label + " " + String(value))
            Button("+") { change(value + 1) }.disabled(value == 6).accessibilityLabel(label + " +")
        }
    }
    #endif
}

private extension ShelfDisplay.Density {
    func text(_ language: AppLanguage) -> String {
        switch self {
        case .compact: return language[.boardDense]
        case .normal: return language[.boardNormal]
        case .spacious: return language[.boardRoomy]
        }
    }
}
#endif
