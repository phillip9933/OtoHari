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
    private let language: AppLanguage
    private let close: (Bool) -> Void

    public init(model: HomeModel, language: AppLanguage = .en, close: @escaping (Bool) -> Void) {
        self.language = language
        self.model = model
        self.close = close
        _draft = State(initialValue: model.discover)
        _initial = State(initialValue: model.discover)
        _owner = State(initialValue: model.storageKey)
    }

    public var body: some View {
        SectionEditor(title: language[.boardDiscover], language: language, all: DiscoverBlock.allCases, active: draft.visible, displays: draft.displays,
                      label: { draft.label($0, language, editor: true) },
                      key: { $0.displayKey }, isSection: { $0.section },
                      defaults: { draft = model.initialBoards?.discover ?? DiscoverLayout() }, toggle: { draft.toggle($0) },
                      move: { draft.move($0, by: $1) }, style: { draft.style($0, $1) },
                      apply: {
                          guard owner == model.storageKey, initial == model.discover else { throw DNError.denied }
                          model.saveDiscover(draft)
                      }, close: close, chart: { $0.recommendation != nil },
                      rename: { heading = draft.titles[$0] ?? ""; editingTitle = $0 }) {
            #if os(iOS)
            EarlierBoardReview(model: model, draft: $draft, language: language, library: false,
                decode: { raw, current in
                    guard let result = EarlierDiscover(raw, current: current) else { return nil }
                    return (result.layout, result.skipped)
                }, rows: { layout in
                    (layout.shortcuts + layout.sections).map {
                        (layout.label($0, language), $0.section ? ShelfOptions.summary(layout.displays[$0], language) : nil)
                    }
                }).id(model.playbackScope)
            #else
            EmptyView()
            #endif
        }
        .alert(language[.boardHeadingTitle], isPresented: Binding(get: { editingTitle != nil }, set: { if !$0 { editingTitle = nil } }),
               presenting: editingTitle) { block in
            TextField(block.label(language), text: $heading)
            Button(language[.homeApply]) { draft.rename(block, heading) }.disabled(heading.utf16.count > 64)
            Button(language[.cancel], role: .cancel) {}
        } message: { _ in Text(language[.homeHeadingHint]) }
        .onChange(of: model.storageKey) { _ in close(false) }
    }
}

#if os(iOS)
@MainActor
private struct EarlierBoardReview<Board: Equatable>: View {
    @ObservedObject var model: HomeModel
    @Binding var draft: Board
    let language: AppLanguage
    let library: Bool
    let decode: (String, Board) -> (Board, Int)?
    let rows: (Board) -> [(String, String?)]
    @State private var review: (Board, Int)?
    @State private var undo: (before: Board, applied: Board)?
    @State private var message: InterfaceLabel?
    @State private var reading = false

    var body: some View {
        if EarlierSignIn.canReadEarlierWebStorage, model.playbackScope != nil {
            VStack(alignment: .leading, spacing: 10) {
                if reading { Text(language[.boardReading]) }
                else if let review {
                    ForEach(Array(rows(review.0).enumerated()), id: \.offset) { entry in
                        VStack(alignment: .leading, spacing: 2) {
                            Text(entry.element.0).font(.headline)
                            if let display = entry.element.1 { Text(display).font(.subheadline) }
                        }
                    }
                    if review.1 > 0 { Text(language[.boardSkipped] + " · " + String(review.1)) }
                    if library { Text(language[.boardKeepFilters]) }
                    Text(language[.boardDraftHint])
                    Button(language[.boardUse]) {
                        undo = (draft, review.0)
                        self.review = nil
                        draft = review.0
                    }.buttonStyle(PhoneCommandStyle(primary: true))
                    Button(language[.homeDismissReview]) { self.review = nil }.buttonStyle(.plain)
                } else {
                    Button(language[library ? .boardReviewLibrary : .boardReviewDiscover]) {
                        message = nil
                        reading = true
                    }.buttonStyle(PhoneCommandStyle(primary: false))
                    if let message { Text(language[message]) }
                    if let undo, undo.applied == draft {
                        Button(language[.boardUndo]) { draft = undo.before; self.undo = nil }
                    }
                }
            }
            .onChange(of: draft) { _ in review = nil; message = nil; reading = false }
            .task(id: reading) { await readLayout() }
        }
    }

    private func readLayout() async {
        guard reading, let scope = model.playbackScope else { return }
        let snapshot = draft
        defer { if !Task.isCancelled { reading = false } }
        do {
            let raw: String?
            if library { raw = try await EarlierPhoneStorage.library(scope) }
            else { raw = try await EarlierPhoneStorage.discover(scope) }
            guard !Task.isCancelled, scope == model.playbackScope, snapshot == draft else { return }
            guard let raw else { message = .boardNotFound; return }
            guard let candidate = decode(raw, snapshot) else { throw DNError.invalidResponse }
            review = candidate
        } catch {
            guard !Task.isCancelled, scope == model.playbackScope, snapshot == draft else { return }
            message = .boardUnreadable
        }
    }
}
#endif

@MainActor
public struct LibraryEditor: View {
    @ObservedObject private var model: HomeModel
    @State private var filters: [FilteredSection]
    @State private var draft: LibraryLayout
    @State private var editingTitle: LibraryBlock?
    @State private var heading = ""
    #if os(iOS)
    @State private var owner: String?
    @State private var initialLibrary: LibraryLayout
    @State private var initialFilters: [FilteredSection]
    #endif
    private let close: (Bool) -> Void

    private let language: AppLanguage

    public init(model: HomeModel, language: AppLanguage = .en, close: @escaping (Bool) -> Void) {
        self.language = language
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
        SectionEditor(title: language[.boardLibrary], language: language, all: LibraryBlock.allCases, active: draft.visible, displays: draft.displays,
                      label: { draft.label($0, language) }, key: { $0.displayKey }, isSection: { _ in true },
                      defaults: {
                          #if os(iOS)
                          draft.restoreSections(phone: true)
                          #else
                          draft.restoreSections()
                          #endif
                      }, toggle: { draft.toggle($0) },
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
                      previewByDefault: !draft.linksByDefault, filters: model.filtersAvailable ? $filters : nil,
                      rename: { heading = draft.titles[$0] ?? ""; editingTitle = $0 }, pages: $draft.pages) {
            #if os(iOS)
            EarlierBoardReview(model: model, draft: $draft, language: language, library: true,
                decode: { raw, current in
                    guard let result = EarlierLibrary(raw, current: current) else { return nil }
                    return (result.layout, result.skipped)
                }, rows: { layout in
                    layout.visible.map { (layout.label($0, language), ShelfOptions.summary(layout.displays[$0], language)) }
                }).id(model.playbackScope)
            #else
            EmptyView()
            #endif
        }
        .alert(language[.boardHeadingTitle], isPresented: Binding(get: { editingTitle != nil }, set: { if !$0 { editingTitle = nil } }),
               presenting: editingTitle) { block in
            TextField(language[block.heading], text: $heading)
            Button(language[.homeApply]) { draft.rename(block, heading) }.disabled(heading.utf16.count > 64)
            Button(language[.cancel], role: .cancel) {}
        } message: { _ in Text(language[.homeHeadingHint]) }
        #if os(iOS)
        .onChange(of: model.storageKey) { _ in close(false) }
        #endif
    }
}

private struct SectionEditor<Block: Hashable, Extra: View>: View {
    let title: String
    let language: AppLanguage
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
    var previewByDefault = true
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
        PhoneSectionEditor(title: title, language: language, active: active, groups: groups, label: label, key: key,
                           isSection: isSection, display: { displays[$0] }, style: style, move: move,
                           toggle: toggle, rename: rename, defaults: defaults, cancel: { close(false) },
                           save: save, saveEnabled: !active.isEmpty,
                           warning: failed ? language[.pinSaveError] :
                               (active.isEmpty ? language[.boardNeedsItem] : nil),
                           previewByDefault: previewByDefault, filters: filters, pages: pages) { extra() }
            .buttonStyle(.bordered)
        #else
        VStack(spacing: 14) {
            HStack {
                Button(language[.cancel]) { close(false) }
                Spacer()
                Text(language[pages == nil ? .discover : .library]).bold()
                Spacer()
                Button(language[.homeSaveLayout], action: save).disabled(active.isEmpty)
            }
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 20) {
                    Text(active.isEmpty ? language[.boardNeedsItem] : language[.boardDevice])
                    Button(language[.boardRestore]) { defaults(); selected = nil }
                    if failed { Text(language[.pinSaveError]) }
                    extra()
                    if let filters { FilterPositions(rows: filters, home: false, titles: active.map(label), language: language) }
                    if all.contains(where: { !isSection($0) }) { group(false) }
                    group(true)
                    Button(language[.homeSaveLayout], action: save).disabled(active.isEmpty)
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
        Text(language[sections ? .boardSections : .boardShortcuts]).font(.headline)
        ForEach(visible, id: \.self) { block in
            VStack(alignment: .leading, spacing: 16) {
                Divider()
                Text(label(block)).bold()
                HStack {
                    if let rename { Button(language[.homeRename]) { rename(block) } }
                    if block != visible.first { Button(language[.pinUp]) { move(block, -1) } }
                    if block != visible.last { Button(language[.pinDown]) { move(block, 1) } }
                    Button(language[.boardRemove]) { toggle(block); selected = nil }
                }
                if sections {
                    let display = displays[block]
                    Button(selected == block ? language[.boardCloseDisplay] : ShelfOptions.summary(display, language)) {
                        selected = selected == block ? nil : block
                    }
                    if selected == block {
                        ShelfOptions(id: key(block), display: display, language: language) { style(block, $0) }
                    }
                }
            }
        }
        ForEach(hidden.filter { !chart($0) }, id: \.self) { block in
            Button(language[.homeAddSection].replacingOccurrences(of: "{title}", with: label(block))) { toggle(block) }
        }
        let choices = hidden.filter(chart)
        if !choices.isEmpty {
            Button(charts ? "Hide recommendation choices" : "Choose individual recommendations") { charts.toggle() }
            if charts {
                Text(language[.boardDiscoverCharts])
                    .foregroundStyle(.secondary)
                ForEach(choices, id: \.self) { block in
                    Button(language[.homeAddSection].replacingOccurrences(of: "{title}", with: label(block))) { toggle(block) }
                }
            }
        }
    }
}
#endif
