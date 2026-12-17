#if canImport(SwiftUI)
import SwiftUI
import OtoHariCore

/// All controls, including layout codes and pin edits, work on the same local draft.
@MainActor
public struct HomeEditor<Transfer: View>: View {
    @ObservedObject private var model: HomeModel
    private let close: (Bool) -> Void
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

    public init(model: HomeModel, pinsOnly: Bool = false, downloads: @escaping () -> [Track] = { [] },
                transfer: @escaping (String, @escaping (String) -> Void) -> Transfer,
                close: @escaping (Bool) -> Void) {
        self.pinsOnly = pinsOnly
        self.transfer = transfer
        self.downloads = downloads
        self.model = model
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
        .alert("Home heading", isPresented: Binding(get: { rename != nil }, set: { if !$0 { rename = nil } }),
               presenting: rename) { shelf in
            TextField(shelf.title, text: $heading)
            Button("Apply") { draft.rename(shelf, heading) }.disabled(heading.utf16.count > 64)
            Button("Cancel", role: .cancel) {}
        } message: { _ in Text("Leave blank to use the default heading.") }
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
                    message = "No earlier pins, mixes or smart playlists found for this account on this device."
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
                if !Task.isCancelled { message = "Couldn’t read earlier collections. Your Home is unchanged." }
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
        PhoneSectionEditor(title: "Home", active: draft.shelves, groups: ShelfCategory.allCases.map { ($0.rawValue, $0.shelves) },
                           label: { draft.title($0) }, key: { $0.rawValue }, isSection: { _ in true },
                           display: { styles[$0.rawValue] }, style: { styles[$0.rawValue] = $1 },
                           move: { draft.move($0, by: $1) }, toggle: { draft.toggle($0) },
                           rename: { heading = draft.titles[$0] ?? ""; rename = $0 },
                           defaults: restoreDefaults, cancel: { close(false) }, save: save, saveEnabled: !changed,
                           warning: changed ? "Home has changed. Reopen the editor to continue." :
                               (failed ? "Couldn’t save this layout. Try again." : nil),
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
                Button("Cancel") { close(false) }
                Spacer()
                Text("Edit Home").bold()
                Spacer()
                Button("Save layout", action: save)
            }
            if changed { Text("Home has changed. Reopen the editor to continue.") }
            if failed { Text("Couldn’t save this layout. Try again.") }
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 22) {
                    Text("On this device").font(.headline)
                    ArrangementEditor(layout: $draft, styles: $styles, filters: $filters, filtersAvailable: model.filtersAvailable, blocks: model.library.visible,
                                      selected: $selected, model: model, transfer: transfer)
                    if model.dismissedYear > 0 {
                        Button(restoreYear ? "Keep Your Year hidden" : "Restore Your Year banner") { restoreYear.toggle() }
                    }
                    Button("Restore default layout", action: restoreDefaults)
                    choices
                    pins
                    if model.filtersAvailable { FilterPositions(rows: $filters, home: true, titles: draft.shelves.map { draft.title($0) }) }
                    sections
                    Button("Save layout", action: save)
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
        Text("Choose sections").font(.headline)
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 18) {
                ForEach(ShelfCategory.allCases, id: \.rawValue) { group in
                    let count = group.shelves.filter { draft.shelves.contains($0) }.count
                    let label = group.rawValue + " · " + String(count) + "/" + String(group.shelves.count)
                    Button(category == group ? "Close " + group.rawValue : label) {
                        category = category == group ? nil : group
                    }.accessibilityAddTraits(category == group ? .isSelected : [])
                }
            }.padding(.vertical, 14).padding(.horizontal, 12)
        }
        if let category {
            if category == .recommendations {
                Text("Only charts returned by your server appear on Home. Adding one here moves it out of Discover highlights.")
                    .font(.caption).foregroundStyle(.secondary)
            }
            ForEach(category.shelves, id: \.rawValue) { shelf in
                let included = draft.shelves.contains(shelf)
                Button((included ? "Remove " : "Add ") + shelf.title) {
                    draft.toggle(shelf)
                    if selected == shelf.rawValue { selected = nil }
                }
            }
        }
    }

    @ViewBuilder private var pins: some View {
        Text("Pinned").font(.headline)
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
                Text("Arrange pins").font(.title2.bold()).foregroundStyle(.tint)
                Spacer()
                Button("Cancel") { close(false) }.focused($focusedPin, equals: .cancel)
                #else
                Button("Cancel") { close(false) }.buttonStyle(.plain)
                Spacer()
                #endif
                Button("Save", action: save).disabled(changed)
                    #if os(iOS)
                    .buttonStyle(PhoneCommandStyle(primary: true))
                    #endif
            }
            #if os(iOS)
            Text("Arrange pins").font(.title.bold()).foregroundStyle(.tint)
            #endif
            if changed { Text("Home has changed. Reopen the editor to continue.") }
            if failed { Text("Couldn’t save this layout. Try again.") }
            if draft.pins.isEmpty { Text("Save to remove all pins from Home.") }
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
            let subtitle = pin.detail.isEmpty ? pin.label : pin.label + " · " + pin.detail
            let up = draft.pins.first?.id != pin.id
            let down = draft.pins.last?.id != pin.id
            #if os(iOS)
            SectionTools(name: pin.title, canMoveUp: up, canMoveDown: down, expanded: false,
                         move: { draft.move(pin, by: $0) }, customize: nil,
                         remove: { draft.toggle(pin) }, subtitle: subtitle)
            #else
            HStack(spacing: 20) {
                VStack(alignment: .leading) {
                    Text(pin.title).bold().lineLimit(2)
                    Text(subtitle).font(.caption).foregroundStyle(.secondary).lineLimit(2)
                }.frame(maxWidth: .infinity, alignment: .leading)
                if up {
                    Button("Up") {
                        draft.move(pin, by: -1)
                        focusedPin = draft.pins.first?.id == pin.id ? .down(pin.id) : .up(pin.id)
                    }.focused($focusedPin, equals: .up(pin.id))
                }
                if down {
                    Button("Down") {
                        draft.move(pin, by: 1)
                        focusedPin = draft.pins.last?.id == pin.id ? .up(pin.id) : .down(pin.id)
                    }.focused($focusedPin, equals: .down(pin.id))
                }
                Button("Unpin") {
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
            Button("Cancel lookup") { reading = false }
        } else if let found = review {
            Text("New pins · \(found.pins.count)   Saved mixes · \(found.mixes.count)")
            Text("Device smart playlists · \(found.smart.count)")
            if found.skipped > 0 { Text("Unavailable or unsupported items stay in the earlier app.") }
            Text("Already here · \(found.existing)   Skipped · \(found.skipped)")
            let names = found.pins.map(\.title) + found.mixes.map(\.title) + found.smart.map(\.title)
            Text(names.prefix(5).joined(separator: " · "))
            if !names.isEmpty {
                Button("Add to draft") {
                    draft = found.adding(to: draft)
                    review = nil
                    message = "Added to draft. Save layout to keep these changes."
                }
            }
            Button("Dismiss review") { review = nil }
        } else {
            Text("Bring over pins, saved mixes and device smart playlists from the earlier app.")
            Button("Review earlier pins") { message = nil; reading = true }
        }
        if let message { Text(message) }
    }
    #endif

    @ViewBuilder private var sections: some View {
        Text("Home sections").font(.headline)
        ForEach(draft.shelves, id: \.rawValue) { shelf in
            VStack(alignment: .leading, spacing: 16) {
                Divider()
                HStack {
                    Text(draft.title(shelf)).bold()
                    Spacer()
                    Button("Rename") {
                        heading = draft.titles[shelf] ?? ""
                        rename = shelf
                    }
                }
                HStack {
                    if draft.shelves.first != shelf { Button("Up") { draft.move(shelf, by: -1) } }
                    if draft.shelves.last != shelf { Button("Down") { draft.move(shelf, by: 1) } }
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
        Button(selected == id ? "Close display" : display?.label ?? "Display · Standard") {
            selected = selected == id ? nil : id
        }
        if selected == id {
            ShelfOptions(id: id, display: display) { styles[id] = $0 }
        }
    }
}

struct ShelfOptions: View {
    let id: String
    let display: ShelfDisplay?
    let change: (ShelfDisplay?) -> Void
    private var current: ShelfDisplay { display ?? ShelfDisplay(suggested: id) }

    private func edit(_ mutation: (inout ShelfDisplay) -> Void) {
        var value = current
        mutation(&value)
        change(value)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            HStack {
                Button(current.preview ? "Hide preview" : "Show preview") { edit { $0.preview.toggle() } }
                if display != nil { Button("Use standard") { change(nil) } }
            }
            if ShelfDisplay.supportsPeriod(id) {
                Text("Chart period").font(.headline)
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 148))], alignment: .leading, spacing: 12) {
                    ForEach(ChartPeriod.allCases, id: \.self) { period in
                        Button((period == current.period ? "✓ " : "") + period.rawValue) { edit { $0.period = period } }
                            .accessibilityAddTraits(period == current.period ? .isSelected : [])
                    }
                }
            }
            if current.preview {
                HStack {
                    Button(display?.grid == false ? "✓ List" : "List") { edit { $0.grid = false } }
                    Button(display?.grid == true ? "✓ Grid" : "Grid") { edit { $0.grid = true } }
                }
                if let display {
                    count("Columns", display.width) { n in edit { $0.resize(n) } }
                    count("Preview rows", display.rows) { n in edit { $0.setRows(n) } }
                    Text("Row density")
                    ViewThatFits(in: .horizontal) {
                        HStack { densities }.fixedSize()
                        VStack(alignment: .leading) { densities }
                    }
                } else { Text("Choose a layout to customize this section.") }
            }
        }
    }

    private var densities: some View {
        ForEach(ShelfDisplay.Density.allCases, id: \.self) { value in
            Button((value == current.density ? "✓ " : "") + value.rawValue.capitalized) { edit { $0.density = value } }
        }
    }

    private func count(_ label: String, _ value: Int, change: @escaping (Int) -> Void) -> some View {
        HStack {
            Text(label)
            Spacer()
            Button("−") { change(value - 1) }.disabled(value == 1).accessibilityLabel("Decrease " + label)
            Text(String(value)).monospacedDigit().accessibilityLabel(label + " " + String(value))
            Button("+") { change(value + 1) }.disabled(value == 6).accessibilityLabel("Increase " + label)
        }
    }
}
#endif
