#if canImport(SwiftUI)
import SwiftUI
import OtoHariCore

@MainActor
public struct DiscoverEditor: View {
    @ObservedObject private var model: HomeModel
    @State private var draft: DiscoverLayout
    @State private var initial: DiscoverLayout
    @State private var owner: String?
    @State private var editingTitle: DiscoverBlock?
    @State private var heading = ""
    #if os(iOS)
    @State private var review: EarlierDiscover?
    @State private var undo: DiscoverLayout?
    @State private var message: String?
    @State private var reading = false
    #endif
    private let close: (Bool) -> Void

    public init(model: HomeModel, close: @escaping (Bool) -> Void) {
        self.model = model
        self.close = close
        _draft = State(initialValue: model.discover)
        _initial = State(initialValue: model.discover)
        _owner = State(initialValue: model.storageKey)
    }

    public var body: some View {
        SectionEditor(title: "Discover", all: DiscoverBlock.allCases, active: draft.visible, displays: draft.displays,
                      label: { draft.titles[$0] ?? ($0.preview?.weekly == nil ? $0.title : $0.title + " preview") },
                      key: { $0.displayKey }, isSection: { $0.section },
                      defaults: { draft = model.initialBoards?.discover ?? DiscoverLayout() }, toggle: { draft.toggle($0) },
                      move: { draft.move($0, by: $1) }, style: { draft.style($0, $1) },
                      apply: {
                          guard owner == model.storageKey, initial == model.discover else { throw DNError.denied }
                          model.saveDiscover(draft)
                      }, close: close, chart: { $0.recommendation != nil },
                      rename: { heading = draft.titles[$0] ?? ""; editingTitle = $0 }) {
            #if os(iOS)
            if EarlierSignIn.canReadEarlierWebStorage && model.playbackScope != nil { earlierLayout }
            #else
            EmptyView()
            #endif
        }
        .alert("Discover heading", isPresented: Binding(get: { editingTitle != nil }, set: { if !$0 { editingTitle = nil } }),
               presenting: editingTitle) { block in
            TextField(block.title, text: $heading)
            Button("Apply") { draft.rename(block, heading) }.disabled(heading.utf16.count > 64)
            Button("Cancel", role: .cancel) {}
        } message: { _ in Text("Leave blank to use the default heading.") }
        .onChange(of: model.storageKey) { _ in close(false) }
        #if os(iOS)
        .onChange(of: draft) { _ in review = nil; message = nil; reading = false }
        .onChange(of: model.playbackScope) { _ in review = nil; undo = nil; reading = false }
        .task(id: reading) {
            guard reading, let scope = model.playbackScope else { return }
            let snapshot = draft
            defer { if !Task.isCancelled { reading = false } }
            do {
                let raw = try await EarlierPhoneStorage.discover(scope)
                guard !Task.isCancelled, scope == model.playbackScope, snapshot == draft else { return }
                guard let raw else {
                    message = "No earlier Discover layout found for this account on this device."
                    return
                }
                guard let candidate = EarlierDiscover(raw, current: snapshot) else { throw DNError.invalidResponse }
                review = candidate
            } catch {
                guard !Task.isCancelled, scope == model.playbackScope, snapshot == draft else { return }
                message = "Couldn’t read a usable Discover layout. Your draft is unchanged."
            }
        }
        #endif
    }

    #if os(iOS)
    @ViewBuilder private var earlierLayout: some View {
        if reading { Text("Reading earlier layout…") }
        else if let review {
            Text("Earlier Discover").font(.headline)
            let layout = review.layout
            Text((layout.shortcuts + layout.sections).map { layout.titles[$0] ?? $0.title }.joined(separator: " · "))
            if review.skipped > 0 { Text("Duplicate or unsupported sections skipped: \(review.skipped)") }
            Text("This replaces your draft. Save layout to keep it.")
            HStack {
                Button("Use in draft") { undo = draft; self.review = nil; draft = layout }
                Button("Dismiss") { self.review = nil }
            }
        } else {
            Button("Review earlier Discover") { message = nil; reading = true }
            if let message { Text(message) }
            if let undo { Button("Undo import") { draft = undo; self.undo = nil } }
        }
    }
    #endif
}

@MainActor
public struct LibraryEditor: View {
    @ObservedObject private var model: HomeModel
    @State private var filters: [FilteredSection]
    @State private var draft: LibraryLayout
    #if os(iOS)
    @State private var owner: String?
    @State private var initialLibrary: LibraryLayout
    @State private var initialFilters: [FilteredSection]
    #endif
    private let close: (Bool) -> Void

    public init(model: HomeModel, close: @escaping (Bool) -> Void) {
        self.model = model
        self.close = close
        _filters = State(initialValue: model.filters)
        _draft = State(initialValue: model.library)
        #if os(iOS)
        _owner = State(initialValue: model.storageKey)
        _initialLibrary = State(initialValue: model.library)
        _initialFilters = State(initialValue: model.filters)
        #endif
    }

    public var body: some View {
        SectionEditor(title: "Library", all: LibraryBlock.allCases, active: draft.visible, displays: draft.displays,
                      label: { $0.title }, key: { $0.displayKey }, isSection: { _ in true },
                      defaults: { draft.restoreSections() }, toggle: { draft.toggle($0) },
                      move: { draft.move($0, by: $1) }, style: { draft.style($0, $1) },
                      apply: {
                          #if os(iOS)
                          guard model.canEdit, model.storageKey == owner, model.library == initialLibrary else { throw DNError.denied }
                          if filters != initialFilters {
                              guard model.filters == initialFilters else { throw DNError.denied }
                              try model.saveFilters(filters)
                          }
                          #else
                          try model.saveFilters(filters)
                          #endif
                          model.saveLibrary(draft)
                      }, close: close,
                      filters: model.filtersAvailable ? $filters : nil, pages: $draft.pages) { EmptyView() }
        #if os(iOS)
        .onChange(of: model.storageKey) { _ in close(false) }
        #endif
    }
}

private struct SectionEditor<Block: Hashable, Extra: View>: View {
    let title: String
    let all: [Block]
    let active: [Block]
    let displays: [Block: ShelfDisplay]
    let label: (Block) -> String
    let key: (Block) -> String
    let isSection: (Block) -> Bool
    let defaults: () -> Void
    let toggle: (Block) -> Void
    let move: (Block, Int) -> Void
    let style: (Block, ShelfDisplay?) -> Void
    let apply: () throws -> Void
    let close: (Bool) -> Void
    var chart: (Block) -> Bool = { _ in false }
    var filters: Binding<[FilteredSection]>? = nil
    var rename: ((Block) -> Void)? = nil
    var pages: Binding<LibraryPages>? = nil
    @ViewBuilder let extra: () -> Extra
    @State private var failed = false
    @State private var charts = false
    @State private var selected: Block?

    var body: some View {
        #if os(iOS)
        let groups = [("", all.filter { isSection($0) && !chart($0) }),
                      ("Recommendations", all.filter(chart)),
                      ("Shortcuts", all.filter { !isSection($0) })]
        PhoneSectionEditor(title: title, active: active, groups: groups, label: label, key: key,
                           isSection: isSection, display: { displays[$0] }, style: style, move: move,
                           toggle: toggle, rename: rename, defaults: defaults, cancel: { close(false) },
                           save: save, saveEnabled: !active.isEmpty,
                           warning: failed ? "Couldn’t save. Try again." :
                               (active.isEmpty ? "Add a shortcut or section to save." : nil),
                           filters: filters, pages: pages) { extra() }
            .buttonStyle(.bordered)
        #else
        VStack(spacing: 14) {
            HStack {
                Button("Cancel") { close(false) }
                Spacer()
                Text(title).bold()
                Spacer()
                Button("Save layout", action: save).disabled(active.isEmpty)
            }
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 20) {
                    Text(active.isEmpty ? "Add a shortcut or section to save." : "On this device")
                    Button("Restore default layout") { defaults(); selected = nil }
                    if failed { Text("Couldn’t save. Try again.") }
                    extra()
                    if let filters { FilterPositions(rows: filters, home: false, titles: active.map(label)) }
                    if all.contains(where: { !isSection($0) }) { group(false) }
                    group(true)
                    Button("Save layout", action: save).disabled(active.isEmpty)
                }.padding(20)
            }
        }.font(.caption)
        #endif
    }

    private func save() {
        do { try apply(); close(true) } catch { failed = true }
    }

    @ViewBuilder private func group(_ sections: Bool) -> some View {
        let visible = active.filter { isSection($0) == sections }
        let hidden = all.filter { isSection($0) == sections && !visible.contains($0) }
        Text(sections ? "Sections" : "Shortcuts").font(.headline)
        ForEach(visible, id: \.self) { block in
            VStack(alignment: .leading, spacing: 16) {
                Divider()
                Text(label(block)).bold()
                HStack {
                    if let rename { Button("Rename") { rename(block) } }
                    if block != visible.first { Button("Up") { move(block, -1) } }
                    if block != visible.last { Button("Down") { move(block, 1) } }
                    Button("Remove") { toggle(block); selected = nil }
                }
                if sections {
                    let display = displays[block]
                    Button(selected == block ? "Close display" : display?.label ?? "Display · Standard") {
                        selected = selected == block ? nil : block
                    }
                    if selected == block {
                        ShelfOptions(id: key(block), display: display) { style(block, $0) }
                    }
                }
            }
        }
        ForEach(hidden.filter { !chart($0) }, id: \.self) { block in
            Button("Add " + label(block)) { toggle(block) }
        }
        let choices = hidden.filter(chart)
        if !choices.isEmpty {
            Button(charts ? "Hide recommendation choices" : "Choose individual recommendations") { charts.toggle() }
            if charts {
                Text("Only charts returned by your server appear. A separate chart stays out of the combined recommendations.")
                    .foregroundStyle(.secondary)
                ForEach(choices, id: \.self) { block in
                    Button("Add " + label(block)) { toggle(block) }
                }
            }
        }
    }
}
#endif
