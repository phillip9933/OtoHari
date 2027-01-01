#if os(tvOS) || os(iOS)
import SwiftUI
#if os(iOS)
import UIKit
#endif
import OtoHariCore
import OtoHariPlayback

// SwiftUI may read a child binding again while removing its controls. Binding($optional)
// force-unwraps during that update, even if the parent already dismissed the editor.
extension Binding {
    func whilePresented<Item>(matching sameItem: @escaping (Item, Item) -> Bool = { _, _ in true })
        -> Binding<Item>? where Value == Item? {
        guard let snapshot = wrappedValue else { return nil }
        return Binding<Item>(
            get: {
                guard let current = self.wrappedValue, sameItem(current, snapshot) else { return snapshot }
                return current
            },
            set: { next in
                guard let current = self.wrappedValue, sameItem(current, snapshot) else { return }
                self.wrappedValue = next
            })
    }
}

func windowTarget(_ size: CGSize) -> LayoutTarget {
    LayoutTarget.automatic(width: Double(size.width), height: Double(size.height), television: television)
}

private struct DeckWindowKey: EnvironmentKey {
    static let defaultValue: PlayerGrid.DeckWindow? = nil
}
private extension EnvironmentValues {
    var deckWindow: PlayerGrid.DeckWindow? {
        get { self[DeckWindowKey.self] }
        set { self[DeckWindowKey.self] = newValue }
    }
}

struct DeckPlacement<Content: View>: View {
    @Environment(\.deckWindow) private var window
    @ViewBuilder let content: () -> Content

    var body: some View {
        if let window {
            GeometryReader { proxy in
                let dx = proxy.size.width / 30, dy = proxy.size.height / 40
                // Center only the visible housing after cropping and rotation.
                let w: CGFloat = window.vertical && window.cropped ? 0.82 : 1
                let h: CGFloat = !window.vertical && window.cropped ? 0.82 : 1
                let side = min(proxy.size.width, proxy.size.height,
                               dx * CGFloat(window.right - window.left) / w,
                               dy * CGFloat(window.bottom - window.top) / h)
                let x = (dx * CGFloat(window.left + window.right) + side * (1 - w)) / 2
                let y = (dy * CGFloat(window.top + window.bottom) + side * (1 - h)) / 2
                content().frame(width: side, height: side).position(x: x, y: y)
            }
        } else { content() }
    }
}

struct PlayerCanvas<Content: View>: View {
    @Environment(\.landscapeDeck) private var landscapeDeck
    private let grid: PlayerGrid
    private let rimTiles: [PlayerTile]
    private let classicWalnut: PlayerTile?
    let tiles: [PlayerTile]
    private let draw: (PlayerTile) -> Content
    private let headings: Bool
    private let applyBoxStyle: Bool

    private let skin: PlayerSkin?
    private let cardImage: Image?
    private let showDeckKeys: Bool
    private let deckWindow: PlayerGrid.DeckWindow?

    init(grid: PlayerGrid, tiles: [PlayerTile]? = nil, headings: Bool = true, applyBoxStyle: Bool = true,
         cardImage: Image? = compactFinish("skin_sample"),
         @ViewBuilder draw: @escaping (PlayerTile) -> Content) {
        self.grid = grid
        self.classicWalnut = grid.item(.artwork).flatMap { $0.artwork.classicWalnut ? $0 : nil }
        let visible = tiles ?? grid.displayTiles
        let hasArt = visible.contains { $0.field == .artwork }
        self.rimTiles = hasArt ? visible.filter { $0.rim != nil } : []
        self.tiles = hasArt ? visible.filter { $0.rim == nil } : visible
        self.skin = grid.playerSkin
        self.cardImage = cardImage
        self.showDeckKeys = grid.needsToggle
        self.deckWindow = grid.deckWindow
        self.headings = headings
        self.applyBoxStyle = applyBoxStyle
        self.draw = draw
    }

    var body: some View {
        GeometryReader { area in
            let dx = area.size.width / 30, dy = area.size.height / 40
            let card = SkinCardPlacement(tiles: tiles, skin: skin, dx: dx, dy: dy, image: cardImage)
            let display = TrackDisplay(tiles, skin: skin)
            ZStack(alignment: .topLeading) {
                card.zIndex(-998)
                if let display { LcdGlass(tiles: [display.backing]).zIndex(-998) }
                if tiles.contains(where: { $0.lcd != nil }) {
                    LcdGlass(tiles: tiles.filter { tile in
                        guard let display, display.contains(tile) else { return true }
                        return tile.lcd != display.backing.lcd
                    }).zIndex(-997)
                }
                ForEach(tiles.sorted { $0.layer < $1.layer }) { tile in
                    let inside = display?.contains(tile) == true
                    let onCard = inside || tile.field.skinLayer == .card
                    let face = display?.face(tile) ?? tile.lcdFace
                    tileBody(face, dy: dy)
                        .environment(\.playerSkin, inside && tile.field.button ? nil : skin)
                        .modifier(SkinInk(palette: tile.lcd?.palette ?? (onCard ? skin?.card.palette : nil)))
                        .padding(.leading, card.inset(for: tile))
                        .padding(.horizontal, face.lcd != nil ? min(6, dx) : (skin?.card.palette != nil && onCard && tile.field != .favorite ? min(8, dx * 0.7) : 0))
                        .frame(width: dx * CGFloat(tile.w), height: dy * CGFloat(tile.h))
                        .clipped()
                        .position(x: dx * (CGFloat(tile.x) + CGFloat(tile.w) / 2),
                                  y: dy * (CGFloat(tile.y) + CGFloat(tile.h) / 2))
                        .zIndex(Double(tile.layer))
                }
                ForEach(rimTiles) { tile in
                    if let frame = grid.rimFrame(tile, width: area.size.width, height: area.size.height,
                                                 framing: landscapeDeck ? .fullDeck : .closeUp), frame.size > 0 {
                        let arc = RimHitShape(above: frame.above)
                        draw(tile).frame(width: frame.size, height: frame.size)
                            .clipShape(arc).contentShape(arc)
                            .position(x: frame.cx, y: frame.cy).zIndex(60)
                    }
                }
            }.frame(width: area.size.width, height: area.size.height)
        }.clipped()
            .environment(\.showsDeckKeys, showDeckKeys).environment(\.deckWindow, deckWindow)
            .environment(\.playerSkin, skin)
            .environment(\.studioFollowArm, grid.studio.followArm)
            .environment(\.classicWalnut, classicWalnut)
            .modifier(SkinInk(palette: skin?.surface.palette))
            .background { if let skin, !landscapeDeck { SkinSurface(surface: skin.surface) } }
    }

    @ViewBuilder
    private func tileBody(_ tile: PlayerTile, dy: CGFloat) -> some View {
        let base = Group {
            if headings, let title = tile.heading, !tile.backdrop,
               dy * CGFloat(tile.h) - tile.contentPadding * 2 >= (television ? 104 : 72) {
                VStack(spacing: 0) {
                    Text(title).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                        .frame(maxHeight: television ? 30 : 22)
                    draw(tile).frame(maxWidth: .infinity, maxHeight: .infinity)
                }
            } else { draw(tile) }
        }
        if applyBoxStyle {
            base.modifier(TileBoxStyleModifier(tile: tile))
        } else {
            base
        }
    }
}

struct GridEditor: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var uiColors
    @ObservedObject var prefs: PlaybackPreferences
    @State private var profile: LayoutTarget
    @State private var destination: LayoutTarget?
    @State private var openTransfer = false
    @State private var discard = false
    let close: () -> Void
    @State private var recovered: Bool
    @State private var history: GridHistory
    @State private var editing: PlayerTile?
    @State private var skinTab: SkinTab = .layers
    @State private var skinLayer: PlayerSkin.Layer = .media
    @State private var skinDraft: PlayerSkinDraft?
    @State private var picks: Set<String> = []
    @State private var band: Set<String> = []
    @State private var assigned: PlayerField?
    @State private var originalMedia = false
    @State private var originalSurface = false
    @State private var coverOpening: CGSize = .zero
    private var backdropDraft: PlayerGrid? { skinDraft?.grid }
    @State private var preview = false
    @State private var add = false
    @State private var category: ItemCategory?
    @State private var returning: PlayerField?
    @State private var reset = false
    @State private var library = false
    @State private var browsingFirst: Bool
    #if os(tvOS)
    private enum EditorFocus: Hashable { case library, add, edit, bar, cancel }
    @State private var origin = EditorFocus.library
    @FocusState private var editorFocus: EditorFocus?
    #endif
    #if os(iOS)
    @Environment(\.dynamicTypeSize) private var textSize
    @State private var sample = PlayerCaptionSample.standard
    #endif
    @State private var transfer = false
    @GestureState private var drag: PlayerTile? = nil
    @State private var zoom: CGFloat = 1
    @GestureState private var pinch: CGFloat = 1

    private let screenInset: CGFloat

    @MainActor init(prefs: PlaybackPreferences, profile: LayoutTarget, screenInset: CGFloat,
                    startInLibrary: Bool = false, close: @escaping () -> Void) {
        _browsingFirst = State(initialValue: startInLibrary && !television)
        self.prefs = prefs
        self.screenInset = screenInset
        _profile = State(initialValue: profile)
        self.close = close
        let baseline = profile.playerGrid(prefs.grids, bar: prefs.timeline)
        let draft = prefs.draft(profile)?.draft(ifChangedFrom: baseline)
        _recovered = State(initialValue: draft != nil)
        let grid = draft ?? baseline
        var initial = GridHistory(grid)
        if !television && profile == .phonePortrait && draft == nil && prefs.grids[profile] == nil {
            initial.select(PlayerField.toggle.rawValue)
        }
        _history = State(initialValue: initial)
    }

    private var grid: PlayerGrid { history.grid }
    // Stage media overrides alongside the tile so Cancel leaves the layout untouched.
    private var activeGrid: PlayerGrid {
        if let backdropDraft { return backdropDraft }
        guard editing?.field == .artwork else { return grid }
        var value = grid
        if originalMedia { value.playerSkin?.media = .original }
        if originalSurface { value.playerSkin?.surface = .theme }
        return value
    }
    private var current: PlayerTile { grid.item(id: history.selectedID) ?? grid.tiles[0] }
    private var bar: PlayerTile? { current.field.progress ? current : grid.tiles.first { $0.field.progress } }
    private func placement(for tile: PlayerTile) -> PlayerGrid? {
        let placed = add ? activeGrid.adding(tile) : activeGrid.placing(tile)
        if let assigned, assigned != tile.field {
            return placed?.changingShortcut(from: tile.field, to: assigned)
        }
        return placed
    }
    private var display: [PlayerTile] {
        guard let editing = drag ?? editing else { return activeGrid.tiles }
        if let placement = placement(for: editing) { return placement.tiles }
        return grid.tiles.filter { $0.id != editing.id } + [editing]
    }

    private func back() {
        if transfer { transfer = false }
        else if preview { preview = false }
        else if editing != nil { cancelItem() }
        else if backdropDraft != nil { skinDraft = nil }
        else if add { add = false }
        else { leave() }
    }

    private func leave(_ next: LayoutTarget? = nil) {
        guard next != profile else { return }
        destination = next
        if grid != profile.playerGrid(prefs.grids, bar: prefs.timeline) { discard = true }
        else { finish(save: false) }
    }

    private func applyLayout() {
        prefs.saveGrid(profile, grid)
        close()
    }

    private func finish(save: Bool) {
        if save { prefs.saveGrid(profile, grid) } else { prefs.keepDraft(profile, nil) }
        guard let next = destination else { close(); return }
        destination = nil
        #if os(tvOS)
        prefs.setLayoutOverride(next == .tv ? nil : next)
        #endif
        let baseline = next.playerGrid(prefs.grids, bar: prefs.timeline)
        let draft = prefs.draft(next)?.draft(ifChangedFrom: baseline)
        let base = draft ?? baseline
        recovered = draft != nil
        history = GridHistory(base)
        history.select(PlayerField.toggle.rawValue)
        zoom = 1
        profile = next
    }

    private func cancelItem() {
        editing = nil
        assigned = nil
        originalMedia = false
        originalSurface = false
    }

    private func openSkin(_ tab: SkinTab = .layers) {
        skinTab = tab
        picks = []
        band = []
        skinLayer = current.field.skinLayer
        let keepLayout = profile.source(in: prefs.grids) != nil || grid != profile.playerGrid(prefs.grids, bar: prefs.timeline)
        skinDraft = PlayerSkinDraft(grid, wide: profile.wide, keepLayout: keepLayout)
    }

    private func persistDraft() {
        let baseline = profile.playerGrid(prefs.grids, bar: prefs.timeline)
        prefs.keepDraft(profile, grid.draft(ifChangedFrom: baseline))
    }

    private func edit(_ value: PlayerGrid, selecting id: String? = nil) {
        history.edit(value)
        if let id { history.select(id) }
        persistDraft()
        cancelItem()
        skinDraft = nil
        add = false
    }

    #if os(iOS)
    @ViewBuilder private var sampleMenu: some View {
        if activeGrid.tiles.contains(where: { $0.field.metadata || $0.field == .queuePanel || $0.field == .upNext }) {
            Menu {
                ForEach(PlayerCaptionSample.allCases, id: \.self) { item in
                    Button { sample = item } label: {
                        if item == sample { Label(item.label, systemImage: "checkmark") }
                        else { Text(item.label) }
                    }
                    .accessibilityLabel(Text(item.label))
                    .accessibilityAddTraits(item == sample ? .isSelected : [])
                }
            } label: {
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 6) {
                        Text(sample == .standard ? "Sample text" : sample.label).font(.subheadline.weight(.medium))
                        AppGlyph(name: "chevron_down").frame(width: 14, height: 14)
                    }.fixedSize()
                    Image(systemName: "text.quote").font(.body)
                }
                .frame(minWidth: 44, minHeight: 44)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Sample text")
            .accessibilityValue(Text(sample.label))
            .accessibilityIdentifier("player-sample-text")
        }
    }

    private func previewHeader(compact: Bool = false) -> some View {
        HStack {
            Button(action: back) { GridHeaderIcon(name: "chevron_down") }
                .buttonStyle(.plain).accessibilityLabel("Back to editing")
            if !compact { Spacer(minLength: 4) }
            sampleMenu.frame(width: compact ? 44 : nil)
            if activeGrid.needsQueueShortcut { GridHeaderIcon(name: "list_music").accessibilityHidden(true) }
        }.foregroundStyle(uiColors.text)
    }
    #endif

    @ViewBuilder private func previewCanvas(_ size: CGSize) -> some View {
        if windowTarget(size) == profile { canvas }
        else { fitted }
    }

    private var standardEditor: some View {
        VStack(spacing: television ? 28 : 10) {
            if preview {
                if television || activeGrid.immersive {
                    HStack {
                        EditorBack(title: "Back to editing", action: back)
                        Spacer()
                        #if os(iOS)
                        sampleMenu
                        #endif
                    }
                }
            } else if editing != nil || add || backdropDraft != nil {
                HStack {
                    Button("Cancel", action: back)
                        #if os(iOS)
                        .buttonStyle(.plain).frame(minHeight: 44)
                        #else
                        .focused($editorFocus, equals: .cancel)
                        .id(editing?.id ?? (backdropDraft != nil ? "backdrop" : nil))
                        .onAppear { if editing != nil || backdropDraft != nil { editorFocus = .cancel } }
                        #endif
                    if backdropDraft != nil {
                        VStack(alignment: .leading, spacing: 1) {
                            Text(skinTab == .buttons ? "Buttons" : "Layout style").font(.headline).lineLimit(1).minimumScaleFactor(0.75)
                            Text(profile.title).font(.caption).foregroundStyle(uiColors.muted).lineLimit(1)
                        }.accessibilityElement(children: .combine)
                    } else {
                        Text(editing?.editorTitle ?? "Add item").font(.headline).foregroundStyle(.tint)
                    }
                    Spacer()
                    if let editing {
                        let next = placement(for: editing)
                        Button(add || grid.accepts(editing) ? "Apply item" : "Swap items") {
                            if let next { edit(next, selecting: assigned?.rawValue ?? editing.id) }
                        }
                        .disabled(next == nil)
                        #if os(iOS)
                        .listeningPrimary()
                        #endif
                    } else if let draft = backdropDraft {
                        Button { preview = true } label: {
                            Image(systemName: "eye").frame(minWidth: 44, minHeight: 44)
                        }.accessibilityLabel(Text("Preview"))
                        Button("Use changes") {
                            zoom = 1
                            edit(draft)
                        }
                        #if os(iOS)
                        .listeningPrimary()
                        #endif
                    }
                }
            } else {
                #if os(iOS)
                ViewThatFits(in: .horizontal) {
                    HStack {
                        exitButton
                        editorPickers.frame(minWidth: 320)
                        applyButton
                    }
                    VStack(spacing: 8) {
                        editorPickers
                        HStack {
                            exitButton
                            Spacer()
                            applyButton
                        }
                    }
                }
                #else
                HStack {
                    exitButton
                    Text(profile.title).foregroundStyle(.tint)
                    Spacer(minLength: 0)
                    Button("Apply layout") { applyLayout() }
                }
                #endif
            }
            GeometryReader { area in
                if preview {
                    #if os(iOS)
                    if activeGrid.immersive {
                        previewCanvas(area.size)
                    } else if windowTarget(area.size) == profile {
                        let mode = activeGrid.phoneHeader(profile)
                        PhoneGridFrame(grid: activeGrid, mode: mode,
                                       header: { previewHeader(compact: mode == .corner) }) { canvas }
                    } else {
                        // A preview of another screen is a scale drawing. Keep its
                        // controls in view and the real way back outside the drawing.
                        VStack(spacing: 6) {
                            previewHeader()
                            fitted
                        }
                        .padding(activeGrid.phoneHeader(profile) != .separate ? screenInset : 0)
                    }
                    #else
                    previewCanvas(area.size)
                    #endif
                } else if windowTarget(area.size).wide && (television || area.size.width >= 340) {
                    HStack(spacing: television ? 50 : 20) {
                        fitted
                        // Keep a two-row tool strip available when five actions cannot fit.
                        controls.frame(width: max(television ? 0 : 208, area.size.width * 0.44))
                    }
                } else {
                    VStack(spacing: 12) {
                        fitted.frame(height: area.size.height * (editing == nil && !add && backdropDraft == nil ? 0.52 : 0.44))
                        controls
                    }
                }
            }
        }
    }

    private var libraryContent: some View {
        LayoutBrowser(prefs: prefs, profile: profile, current: grid, transfer: {
            if browsingFirst { browsingFirst = false; transfer = true }
            else { openTransfer = true; library = false }
        }, close: {
            if browsingFirst { close() } else { library = false }
        }, first: browsingFirst, recovered: grid != profile.playerGrid(prefs.grids, bar: prefs.timeline),
           use: { value in prefs.saveGrid(profile, value); close() }) { value in
            if grid != value { edit(value, selecting: value.tiles[0].id) }
            zoom = 1
            library = false
            browsingFirst = false
        }
    }

    var body: some View {
        Group {
            #if os(iOS)
            GeometryReader { area in
                if browsingFirst { libraryContent }
                else if !preview && !add && editing == nil && backdropDraft == nil &&
                    area.size.width >= 310 && area.size.height >= 480 && area.size.width < area.size.height &&
                    textSize <= .xxLarge {
                    phoneEditor
                } else { standardEditor }
            }
            .padding(preview && activeGrid.phoneHeader(profile) != .separate ? -screenInset : 0)
            .environment(\.previewTrack, sample)
            #else
            standardEditor
            #endif
        }
        .onChange(of: add) { active in
            if !active { category = nil; returning = nil }
        }
        .adaptiveSheet(isPresented: $library, onDismiss: {
            if openTransfer { openTransfer = false; transfer = true }
        }) {
            libraryContent
        }
        .adaptiveSheet(isPresented: $transfer) {
            LayoutTransfer(grid: grid) { value in
                edit(value, selecting: value.tiles[0].id)
                transfer = false
                preview = true
            }
        }
        .modalDialog("Save changes to " + profile.title + "?", isPresented: $discard) {
            Button("Save changes") { finish(save: true) }
            Button("Discard changes", role: .destructive) { finish(save: false) }
            Button("Cancel", role: .cancel) { destination = nil }
        } message: {
            Text(destination.map { "Save before switching to " + $0.title + "?" } ?? "Save before exiting the editor?")
        }
        .modalDialog("Remove this layout and its draft? " + (profile.fallback.map {
            "If saved, " + $0.title + " will be used instead."
        } ?? "The built-in player will return."), isPresented: $reset) {
            Button("Reset layout", role: .destructive) { prefs.saveGrid(profile, nil); close() }
            Button("Cancel", role: .cancel) {}
        }
        #if os(tvOS)
        .onExitCommand(perform: back)
        #endif
    }

    private var fitted: some View {
        #if os(iOS)
        GeometryReader { bounds in
            let fit = EditorCanvasFit(profile, in: bounds.size,
                                      zoom: preview || backdropDraft != nil ? 1 : zoom * pinch)
            let sampleCanvas = canvas
                .frame(width: fit.drawing.width, height: fit.drawing.height)
                .scaleEffect(fit.scale)
                .frame(width: fit.frame.width, height: fit.frame.height)
            if preview {
                sampleCanvas.dynamicTypeSize(.large)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
            } else {
                ScrollView([.horizontal, .vertical]) {
                    sampleCanvas
                        .simultaneousGesture(gesture(fit.frame), including: editing == nil && !add && backdropDraft == nil ? .all : .subviews)
                        .frame(minWidth: bounds.size.width, minHeight: bounds.size.height)
                }
                .simultaneousGesture(MagnificationGesture().updating($pinch) { value, state, _ in
                    state = value
                }.onEnded { value in if backdropDraft == nil { zoom = min(3, max(1, zoom * value)) } })
            }
        }
        #else
        canvas.aspectRatio(CGFloat(profile.ratio), contentMode: .fit).frame(maxWidth: .infinity, maxHeight: .infinity)
        #endif
    }

    private var exitButton: some View {
        #if os(iOS)
        Button(action: back) {
            Text("Exit").frame(minWidth: 54, minHeight: 44).contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .foregroundStyle(uiColors.text)
        .phoneSurface(uiColors.raised, in: RoundedRectangle(cornerRadius: 12), role: .control)
        #else
        Button("Exit", action: back)
        #endif
    }

    #if os(iOS)
    private var applyButton: some View {
        Button("Apply layout", action: applyLayout)
            .listeningPrimary()
            .fixedSize(horizontal: true, vertical: false)
    }

    private var editorPickers: some View {
        let targets = LayoutTarget.allCases
        let items = grid.tiles
        return HStack(spacing: 8) {
            EditorMenu(title: "Screen", value: profile.title, choices: targets.map(\.title) + [
                prefs.layoutOverride == nil ? "Always use this layout" : "Use automatic layout", "Reset layout"
            ]) { i in
                if i < targets.count { leave(targets[i]) }
                else if i == targets.count { prefs.setLayoutOverride(prefs.layoutOverride == nil ? profile : nil) }
                else { reset = true }
            }
            EditorMenu(title: "Selected item", value: current.editorTitle, choices: items.map(\.editorTitle)) {
                history.select(items[$0].id)
            }
        }
    }

    private var phoneEditor: some View {
        VStack(spacing: 8) {
            HStack(spacing: 6) {
                VStack(alignment: .leading, spacing: 1) {
                    Text("Now Playing layout").font(.headline).foregroundStyle(uiColors.accent)
                        .accessibilityAddTraits(.isHeader)
                    if recovered && !history.canUndo { Text("Recovered draft").font(.caption).foregroundStyle(uiColors.muted) }
                }
                Spacer(minLength: 0)
                Button { history.undo(); persistDraft() } label: {
                    Image(systemName: "arrow.uturn.backward").frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }.accessibilityLabel("Undo").disabled(!history.canUndo)
                if history.canRedo {
                    Button { history.redo(); persistDraft() } label: {
                        Image(systemName: "arrow.uturn.forward").frame(width: 44, height: 44)
                    }.accessibilityLabel("Redo")
                }
                Button { preview = true } label: {
                    Image(systemName: "eye").frame(width: 44, height: 44)
                }.accessibilityLabel("Preview")
            }
            editorPickers
            fitted.id(profile)
            itemTools
            Text(gestureHint)
                .font(.caption).foregroundStyle(uiColors.muted).minimumScaleFactor(0.8).lineLimit(2)
            HStack(spacing: 6) {
                exitButton
                tool("Layout library") { library = true }
                tool("Apply layout", "check", primary: true) { applyLayout() }
                    .accessibilityIdentifier("Save layout")
            }
        }
        .buttonStyle(.plain)
        .foregroundStyle(uiColors.text)
    }

    private var gestureHint: String {
        if grid.locked(current.field) { return "Unlock " + current.field.skinLayer.title + " in Style to edit this item." }
        if current.rim != nil { return "Moves with the artwork. Choose Edit item to change the curve." }
        return "Pinch to zoom · Hold to move · Hold the corner to resize"
    }

    private var itemTools: some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 8) {
                editTools
                styleTools
                deleteTool
            }.frame(minWidth: 252)
            VStack(spacing: 8) {
                HStack(spacing: 8) { editTools; deleteTool }
                HStack(spacing: 8) { styleTools }
            }
        }.buttonStyle(.plain)
    }

    @ViewBuilder private var editTools: some View {
        tool("Add item", "plus") { add = true }
        tool(grid.locked(current.field) ? "Locked" : "Edit item", "pencil", highlighted: true) { editing = current }
            .disabled(grid.locked(current.field)).opacity(grid.locked(current.field) ? 0.55 : 1)
            .accessibilityValue(Text(current.editorTitle + " · \(current.w) × \(current.h)"))
    }

    @ViewBuilder private var styleTools: some View {
        tool("Style", "sliders_horizontal") { openSkin() }
        tool("Buttons", "layout_grid") { openSkin(.buttons) }
    }

    private var deleteTool: some View {
        Button(role: .destructive) {
            if let next = grid.removing(id: current.id) { edit(next) }
        } label: {
            Image(systemName: "trash").frame(width: 44, height: 44).contentShape(Rectangle())
        }
        .keyboardShortcut(.delete, modifiers: [])
        .accessibilityLabel(Text("Remove " + current.editorTitle))
        .disabled(grid.removing(id: current.id) == nil || library || transfer || discard || drag != nil)
    }

    private func tool(_ title: String, _ icon: String? = nil, primary: Bool = false,
                      highlighted: Bool = false,
                      action: @escaping () -> Void) -> some View {
        let tint = highlighted ? uiColors.accent : uiColors.text
        let surface = highlighted ? uiColors.accent.opacity(0.12) : uiColors.raised
        return Button(action: action) {
            Group {
                if let icon {
                    ViewThatFits(in: .horizontal) {
                        HStack(spacing: 4) {
                            AppGlyph(name: icon).frame(width: 16, height: 16)
                            Text(title)
                        }.fixedSize()
                        Text(title).fixedSize()
                        if primary { Text(title).lineLimit(2).minimumScaleFactor(0.8) }
                        else { AppGlyph(name: icon).frame(width: 20, height: 20) }
                    }
                } else {
                    Text(title).lineLimit(2).minimumScaleFactor(0.8)
                }
            }
            .font(.subheadline.bold())
            .multilineTextAlignment(.center)
            .padding(.horizontal, 7).frame(minWidth: 44, maxWidth: .infinity, minHeight: 44)
            .foregroundStyle(primary ? uiColors.onAction : tint)
            .phoneSurface(primary ? uiColors.action : surface, in: RoundedRectangle(cornerRadius: 12), role: primary ? .action : .control)
            .contentShape(Rectangle())
        }.accessibilityLabel(Text(title))
    }

    private func dragged(_ move: DragGesture.Value, _ size: CGSize) -> PlayerTile? {
        guard size.width > 0, size.height > 0 else { return nil }
        let dx = size.width / 30, dy = size.height / 40
        let x = move.startLocation.x / dx, y = move.startLocation.y / dy
        let onRim = grid.tiles.contains { tile in
            tile.rim != nil && grid.rimFrame(tile, width: size.width, height: size.height)?
                .contains(x: move.startLocation.x, y: move.startLocation.y) == true
        }
        guard !onRim, let tile = grid.tiles.sorted(by: {
            ($0.layer, $0.zIndex ?? 0) > ($1.layer, $1.zIndex ?? 0)
        }).first(where: {
            $0.rim == nil && x >= CGFloat($0.x) && x < CGFloat($0.x + $0.w) && y >= CGFloat($0.y) && y < CGFloat($0.y + $0.h)
        }), !grid.locked(tile.field) else { return nil }
        let resize = current.id == tile.id && x >= CGFloat(tile.x) + CGFloat(tile.w) * 0.70
            && y >= CGFloat(tile.y) + CGFloat(tile.h) * 0.65
        return tile.dragged(dx: Int((move.translation.width / dx).rounded()),
                            dy: Int((move.translation.height / dy).rounded()), resize: resize)
    }

    private func gesture(_ size: CGSize) -> some Gesture {
        LongPressGesture(minimumDuration: 0.32).sequenced(before: DragGesture(minimumDistance: 0))
            .updating($drag) { value, state, _ in
                if case .second(true, let move?) = value { state = dragged(move, size) }
            }.onEnded { value in
                if case .second(true, let move?) = value, let tile = dragged(move, size),
                   let next = grid.placing(tile) {
                    history.select(tile.id)
                    edit(next)
                }
            }
    }
    #endif

    private func studioHighlight(_ tile: PlayerTile) -> Bool {
        switch skinTab {
        case .style: return skinLayer == tile.field.skinLayer
        case .selection: return picks.contains(tile.id) && !activeGrid.locked(tile.field)
        case .stack: return band.contains(tile.id)
        case .buttons: return activeGrid.shortcuts.contains { $0.id == tile.id }
        default: return false
        }
    }

    private func selectStudioItem(_ tile: PlayerTile) {
        switch skinTab {
        case .selection:
            guard !activeGrid.locked(tile.field) else { return }
            if picks.contains(tile.id) { picks.remove(tile.id) } else { picks.insert(tile.id) }
        case .stack:
            band = activeGrid.stackRows().first { $0.contains(tile.id) } ?? []
        case .remix, .buttons: break
        default:
            skinLayer = tile.field.skinLayer
            skinTab = .style
        }
    }

    private var canvas: some View {
        let artwork = display.first(where: { $0.field == .artwork })
        let finish = artwork?.playerFinish ?? .theme
        let palette = finish == .frosted ? PlayerFinish.graphite.palette : finish.palette
        let baseColors = palette.map(ListeningColors.init) ?? uiColors
        let treatment = activeGrid.backgroundTreatment ?? .theme
        let hasCustomBackdrop = treatment != .theme || activeGrid.backdropDim != nil || activeGrid.backdropBlur != nil
        let colors = (treatment == .oledBlack && !baseColors.dark)
            ? ListeningColors(ThemePreset.dark.resolve(dark: true))
            : baseColors
        let cleanPreview = preview || backdropDraft != nil
        return PlayerCanvas(grid: activeGrid, tiles: cleanPreview ? nil : display, headings: cleanPreview, applyBoxStyle: cleanPreview) { tile in
            if cleanPreview {
                #if os(iOS)
                PhoneGridSample(tile: tile, artwork: artwork?.artwork)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .overlay {
                        if !preview && backdropDraft != nil {
                            let selected = studioHighlight(tile)
                            if let rim = tile.rim {
                                let hit = RimHitShape(above: rim == "above")
                                hit.stroke(selected ? uiColors.accent : Color.clear, lineWidth: 1)
                                    .contentShape(hit).onTapGesture { selectStudioItem(tile) }
                            } else {
                                Rectangle().strokeBorder(selected ? uiColors.accent : Color.clear, lineWidth: 1)
                                    .contentShape(Rectangle()).onTapGesture { selectStudioItem(tile) }
                            }
                        }
                    }
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel(Text(tile.editorTitle))
                    .accessibilityValue(Text(tile.field.metadata ? sample.caption(tile) : ""))
                    .accessibilityIdentifier("preview-" + tile.id)
                #else
                if let skin = activeGrid.playerSkin, skin.face(for: tile) != .original {
                    SkinButton(skin: skin, tile: tile) { SampleTile(tile: tile, preview: true) }
                } else if let style = tile.keyStyle(artwork?.artwork) {
                    DeckFaceplate(style: style, finish: tile.buttonFinish, tile: tile) {
                        SampleTile(tile: tile, preview: true)
                    }
                } else { SampleTile(tile: tile, preview: true) }
                #endif
            } else {
                let invalid = (drag ?? editing) == tile && placement(for: tile) == nil
                let highlight = tile.id == (drag?.id ?? assigned?.rawValue ?? editing?.id ?? current.id)
                Button { history.select(tile.id) } label: {
                    #if os(iOS)
                    PhoneGridSample(tile: tile, artwork: artwork?.artwork)
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                        .modifier(TileBoxStyleModifier(tile: tile))
                        .contentShape(Rectangle())
                        .overlay {
                            let stroke = invalid ? Color.red : highlight ? colors.accent : colors.line.opacity(0.55)
                            if let rim = tile.rim {
                                RimHitShape(above: rim == "above").stroke(stroke, lineWidth: highlight ? 1.5 : 0.5)
                            } else {
                                RoundedRectangle(cornerRadius: 4).strokeBorder(stroke, lineWidth: highlight ? 1.5 : 0.5)
                            }
                        }
                        .overlay(alignment: .bottomTrailing) {
                            if highlight && tile.rim == nil && !add && editing == nil && backdropDraft == nil {
                                Image(systemName: grid.locked(tile.field) ? "lock.fill" : "arrow.up.right.and.arrow.down.left")
                                    .font(.system(size: 9, weight: .bold))
                                    .foregroundStyle(colors.onAccent).frame(width: 16, height: 16)
                                    .background(invalid ? Color.red : colors.accent)
                                    .accessibilityHidden(true)
                            }
                        }
                    #else
                    SampleTile(tile: tile, preview: false)
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                        .background(colors.surface)
                        .modifier(TileBoxStyleModifier(tile: tile))
                        .overlay(RoundedRectangle(cornerRadius: 6)
                            .strokeBorder(invalid ? Color.red : highlight ? colors.accent : .gray, lineWidth: highlight ? 2 : 1))
                        .overlay(alignment: .bottomTrailing) {
                            if !television && highlight && !add && editing == nil && backdropDraft == nil {
                                Rectangle().fill(invalid ? Color.red : colors.accent).frame(width: 11, height: 11)
                            }
                        }
                    #endif
                }
                .buttonStyle(GridKeyStyle()).disabled(add || editing != nil || backdropDraft != nil)
                .accessibilityLabel(Text(tile.editorTitle))
                #if os(iOS)
                .accessibilityAddTraits(highlight ? .isSelected : [])
                #endif
            }
        }
        .onPreferenceChange(CoverOpening.self) { coverOpening = $0 }
        .overlay(Rectangle().strokeBorder(colors.muted.opacity(0.65)).allowsHitTesting(false))
        .overlay {
            if let drag, !grid.accepts(drag) {
                let swap = grid.placing(drag) != nil
                Text(swap ? "Swap" : "Occupied").font(.callout.bold())
                    .foregroundStyle(Color.black).padding(.vertical, 5).padding(.horizontal, 12)
                    .background(swap ? Color.green : Color.orange, in: Capsule())
                    .allowsHitTesting(false)
            }
        }
        .environment(\.listeningColors, colors)
        .foregroundStyle(colors.text, colors.muted)
        .tint(colors.accent)
        .background {
            if hasCustomBackdrop {
                GridBackdropLayer(
                    treatment: treatment,
                    dim: activeGrid.backdropDim,
                    blur: activeGrid.backdropBlur,
                    artworkImage: GridBackdropLayer.sampleCover,
                    finish: finish
                )
            } else if finish == .frosted {
                LinearGradient(colors: [0x393058, 0x101527, 0x204343].map(ListeningColors.rgb),
                               startPoint: .topLeading, endPoint: .bottomTrailing)
            } else { FinishBackground(finish: finish) }
            #if os(iOS)
            if !cleanPreview { PhoneGridGuides().environment(\.listeningColors, colors) }
            #endif
        }
    }

    @ViewBuilder private var controls: some View {
        if let draft = $skinDraft.whilePresented() {
            SkinControls(profile: profile, coverOpening: coverOpening, tab: $skinTab, layer: $skinLayer,
                         workspace: draft, picks: $picks, band: $band)
        } else {
            itemControls
        }
    }

    private var itemControls: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: television ? 26 : 14) {
                if let tile = $editing.whilePresented(matching: { $0.id == $1.id }) {
                    let value = tile.wrappedValue
                    if placement(for: value) == nil {
                        Text(add ? "No room here. Move or resize this item, or cancel and make space first."
                            : "Check for overlap, group size or items outside the grid.").foregroundStyle(.red)
                    } else if add && !grid.accepts(value) {
                        Text("Applying this item will shorten the queue panel.").foregroundStyle(.tint)
                    }
                    if !add && PlayerGrid.shortcutFields.contains(value.field) && !grid.locked(value.field) {
                        buttonAction(value.field)
                    }
                    GridMeasurements(tile: tile, hadTitle: grid.item(id: value.id)?.customTitle != nil,
                                     grid: activeGrid, originalMedia: $originalMedia, originalSurface: $originalSurface)
                    if !add, let next = grid.removing(id: value.id) {
                        Button(role: .destructive) { edit(next) } label: {
                            Label("Remove " + value.editorTitle, systemImage: "trash").frame(minHeight: 44)
                        }
                    }
                } else if add {
                    EditorAddItems(grid: grid, selected: $category, returning: returning) { field in
                        returning = field
                        editing = grid.suggestedItem(field) ?? grid.newTile(field)
                    }
                } else { mainControls }
            }.frame(maxWidth: .infinity, alignment: .leading).padding(television ? 20 : 4)
        }.id(editing?.id ?? (add ? "add" : "main"))
    }

    @ViewBuilder private func buttonAction(_ field: PlayerField) -> some View {
        let options = PlayerGrid.shortcutFields.filter { grid.changingShortcut(from: field, to: $0) != nil }
        let action = assigned ?? field
        EditorMenu(title: "Button action", value: action.title, choices: options.map(\.title)) { index in
            assigned = options[index] == field ? nil : options[index]
        }
        if field != action && grid.item(action) != nil {
            Text("This swaps \(action.title) and \(field.title). Each button keeps its position and finish.")
                .font(.footnote).foregroundStyle(uiColors.muted)
        }
    }

    @ViewBuilder private var mainControls: some View {
        Button("Layout library") {
            #if os(tvOS)
            origin = .library
            #endif
            library = true
        }
            #if os(tvOS)
            .focused($editorFocus, equals: .library)
            .onAppear { editorFocus = origin }
            #endif
        if recovered && !history.canUndo { Text("Recovered draft").foregroundStyle(.tint) }
        HStack {
            Button("Preview") { preview = true }
            if history.canUndo { Button("Undo") { history.undo(); persistDraft() } }
            if history.canRedo { Button("Redo") { history.redo(); persistDraft() } }
        }
        #if os(iOS)
        Text(gestureHint).font(.caption).foregroundStyle(.secondary)
        #endif
        Text("\(current.editorTitle)  ·  \(current.w) × \(current.h)").foregroundStyle(.tint)
        #if os(iOS)
        itemTools
        #else
        HStack {
            Button("Edit item") { origin = .edit; editing = current }
                .focused($editorFocus, equals: .edit)
                .disabled(grid.locked(current.field))
            Button("Add item") { origin = .add; add = true }
                .focused($editorFocus, equals: .add)
            Button("Style") { openSkin() }
        }
        #endif
        #if os(tvOS)
        if let next = grid.removing(id: current.id) { Button("Remove") { edit(next) } }
        if let bar, !grid.locked(bar.field) {
            Button(language[.timeline]) { origin = .bar; editing = bar }
                .focused($editorFocus, equals: .bar)
        }
        Text("Select item").font(.headline)
        ScrollView(.horizontal) {
            HStack {
                ForEach(grid.tiles) { tile in
                    Button(tile.editorTitle) { history.select(tile.id) }
                        .accessibilityAddTraits(current == tile ? .isSelected : [])
                }
            }.padding(television ? 18 : 4)
        }
        EditorMenu(title: "Layout on this device", value: profile == .tv ? "Automatic" : profile.title,
                   choices: LayoutTarget.allCases.map { $0 == .tv ? "Automatic" : $0.title }) { index in
            leave(LayoutTarget.allCases[index])
        }
        Button("Reset layout") { reset = true }
        #endif
    }
}

private struct GridArtworkControls: View {
    @Binding var tile: PlayerTile
    let skin: PlayerSkin?
    @Binding var originalSurface: Bool

    var body: some View {
        EditorProperties(title: "Artwork") {
            let styles = ["cover", "turntable", "cassette", "cd"]
            let labels = ["Cover", "Turntable", "Cassette", "CD"]
            EditorMenu(title: "Style", value: labels[styles.firstIndex(of: tile.artwork.style ?? "cover") ?? 0], choices: labels) {
                tile.artwork.style = styles[$0]
            }
            design
            Toggle("Allow controls over artwork", isOn: Binding(get: { tile.artwork.behind == true }, set: { tile.artwork.behind = $0 }))
            Text("In Visuals, choose Use layout or cover to see this design during playback.")
                .font(.caption).foregroundStyle(.secondary)
        }
        if tile.artwork.style == "cd" || tile.artwork.style == "turntable" { movement }
        finishes
    }

    @ViewBuilder private var design: some View {
        let art = tile.artwork
        if art.style == "cassette" {
            let types = ["original", "portable", "deck"]
            let names = ["Original", "Portable", "Silver deck"]
            EditorMenu(title: "Cassette player", value: names[types.firstIndex(of: art.cassette ?? "original") ?? 0], choices: names) {
                tile.artwork.cassette = types[$0]
            }
            EditorMenu(title: "Orientation", value: art.vertical ? "Vertical" : "Horizontal", choices: ["Horizontal", "Vertical"]) {
                tile.artwork.orientation = $0 == 0 ? "horizontal" : "vertical"
            }
        }
        if art.style == "cd" {
            EditorMenu(title: "CD player", value: art.cd == "portable" ? "Portable" : "Clear lid", choices: ["Clear lid", "Portable"]) {
                tile.artwork.cd = $0 == 0 ? "clear" : "portable"
            }
        }
        if art.hasTransport {
            EditorMenu(title: "Media label", value: art.trackLabel ? "Track details" : "Album artwork",
                       choices: ["Album artwork", "Track details"]) {
                tile.artwork.mediaLabel = $0 == 0 ? "artwork" : "track"
            }
        }
        if art.style == "turntable" {
            EditorMenu(title: "Record artwork", value: art.fullRecord ? "Full record" : "Center label",
                       choices: ["Center label", "Full record"]) {
                tile.artwork.recordCoverage = $0 == 0 ? "label" : "full"
            }
            let designs = ["classic", "listening-room", "halo"]
            let names = ["Classic", "Listening Room", "Halo"]
            EditorMenu(title: "Turntable", value: names[designs.firstIndex(of: art.deckDesign ?? "classic") ?? 0], choices: names) {
                tile.artwork.deckDesign = designs[$0]
            }
            EditorMenu(title: "Tonearm", value: names[designs.firstIndex(of: art.armDesign ?? "classic") ?? 0], choices: Array(names.prefix(2))) {
                tile.artwork.armDesign = designs[$0]
            }
        }
    }

    private var movement: some View {
        EditorProperties(title: "Motion") {
            let art = tile.artwork
            let spinning = art.spin == true || (art.style == "turntable" && art.rpm != nil)
            EditorMenu(title: "Rotation", value: art.spin == false ? "Stationary" : spinning ? "Spin" : "Device default",
                       choices: ["Device default", "Spin", "Stationary"]) { index in
                tile.artwork.spin = index == 0 ? nil : index == 1
                if index == 0 && art.style == "turntable" { tile.artwork.rpm = nil }
            }
            if art.style == "turntable", art.spin != false {
                let speeds = Array(RecordSpeed.choices.dropFirst())
                EditorMenu(title: "Speed", value: art.speed?.title ?? "Device speed",
                           choices: ["Device speed"] + speeds.map(\.title)) { index in
                    tile.artwork.rpm = index == 0 ? nil : speeds[index - 1].rpm
                    tile.artwork.spin = true
                }
            }
        }
    }

    private var canExtend: Bool {
        (skin?.surface ?? .theme) == .theme && skin?.locks.contains(.background) != true
    }

    private var finishes: some View {
        EditorProperties(title: "Finish & colors") {
            if let style = tile.artwork.style, ["turntable", "cd", "cassette"].contains(style) {
                AppearanceChoices(title: "Artwork finish", options: ["theme", "graphite", "silver", "walnut", "ivory", "cobalt", "berry"],
                                  value: Binding(get: { tile.artwork.finish }, set: { tile.setArtworkFinish($0) }))
                if let material = tile.extendMaterial, canExtend {
                    Toggle("Extend " + material.rawValue + " across player",
                           isOn: Binding(get: { tile.finishLinked }, set: { tile.extendFinish($0) }))
                }
            }
            if canExtend {
                EditorMenu(title: "Background finish", value: (tile.playerFinish ?? .theme).title,
                           choices: PlayerFinish.allCases.map(\.title)) {
                    tile.setBackground(PlayerFinish.allCases[$0])
                }
            } else if skin?.locks.contains(.background) == true {
                Text("Unlock Background in Style to change the player finish.").font(.footnote)
            } else {
                Button("Use artwork background") { originalSurface = true }.listeningSecondary()
            }
            if tile.artwork.hasTransport {
                KeyColor(title: "Player housing", value: $tile.artwork.deckColor)
                if tile.artwork.style == "cassette" {
                    KeyColor(title: "Cassette shell", value: $tile.artwork.tapeColor)
                }
            }
        }
    }
}

struct AppearanceChoices: View {
    let title: String
    let options: [String]
    var names: [String: String] = [:]
    @Binding var value: String?

    private func label(_ key: String) -> String { names[key.lowercased()] ?? key.capitalized }

    var body: some View {
        EditorMenu(title: title, value: value.map(label) ?? "Automatic", choices: ["Automatic"] + options.map(label)) {
            value = $0 == 0 ? nil : options[$0 - 1]
        }
    }
}

private let keyColors = ["#eeeeea", "#bec8cc", "#505c62", "#8f5936", "#cba85f", "#171a1b", "#247976", "#c76722", "#a32d25", "#335b70", "#fff2d9", "#191b20"]
private let keyColorNames = ["#eeeeea": "Pearl", "#bec8cc": "Silver", "#505c62": "Slate", "#8f5936": "Bronze", "#cba85f": "Gold", "#171a1b": "Onyx", "#247976": "Teal", "#c76722": "Orange", "#a32d25": "Red", "#335b70": "Blue", "#fff2d9": "Cream", "#191b20": "Black"]

struct KeyColor: View {
    let title: String
    @Binding var value: String?
    @Environment(\.appLanguage) private var language
    @State private var input = ""
    @State private var editing = false

    private var hex: String? {
        let trimmed = input.trimmingCharacters(in: .whitespacesAndNewlines)
        let digits = trimmed.hasPrefix("#") ? String(trimmed.dropFirst()) : trimmed
        guard digits.utf8.count == 6, digits.allSatisfy({ $0.isASCII && $0.isHexDigit }) else { return nil }
        return "#" + digits.lowercased()
    }

    @ViewBuilder private func sample(_ color: String?) -> some View {
        if let color, let rgb = Int(color.dropFirst(), radix: 16) {
            Circle().fill(ListeningColors.rgb(rgb)).frame(width: 24, height: 24)
                .overlay(Circle().stroke(Color.secondary, lineWidth: 1)).accessibilityHidden(true)
        }
    }

    var body: some View {
        let automatic = language[.automatic]
        let selection = value.map { keyColorNames[$0.lowercased()] ?? $0 } ?? automatic
        HStack {
            EditorMenu(title: title, value: selection, choices: [automatic, "Hex color…"] + keyColors.map { keyColorNames[$0] ?? $0 }) { index in
                if index == 1 {
                    input = value ?? "#"
                    editing = true
                } else {
                    editing = false
                    value = index == 0 ? nil : keyColors[index - 2]
                }
            }
            sample(value)
        }
        if editing {
            HStack {
                TextField("#RRGGBB", text: $input).accessibilityLabel("Hex color")
                    .autocorrectionDisabled()
                sample(hex)
            }
            HStack {
                Button(language[.cancel]) { editing = false }
                Button("Use color") {
                    if let hex { value = hex; editing = false }
                }.listeningPrimary().disabled(hex == nil)
            }
        }
    }
}

struct CollapsibleEditorSection<Content: View>: View {
    @Environment(\.listeningColors) private var colors
    let title: String
    let summary: String?
    @State private var expanded: Bool
    @ViewBuilder let content: () -> Content

    init(title: String, initiallyExpanded: Bool = true, summary: String? = nil, @ViewBuilder content: @escaping () -> Content) {
        self.title = title
        self.summary = summary
        _expanded = State(initialValue: initiallyExpanded)
        self.content = content
    }

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 22 : 12) {
            Button {
                withAnimation(.easeInOut(duration: 0.18)) { expanded.toggle() }
            } label: {
                HStack {
                    VStack(alignment: .leading, spacing: 3) {
                        Text(title).font(.headline).foregroundStyle(colors.accent)
                        if !expanded, let summary {
                            Text(summary).font(.caption).monospacedDigit().foregroundStyle(colors.muted)
                        }
                    }
                    Spacer()
                    Image(systemName: expanded ? "chevron.up" : "chevron.down")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(colors.muted)
                }
                .frame(minHeight: 44)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityAddTraits(.isHeader)
            .accessibilityValue(Text(expanded ? "Expanded" : "Collapsed"))
            if expanded {
                content()
            }
        }
        .padding(television ? 22 : 14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(colors.surface, in: RoundedRectangle(cornerRadius: 16))
        .overlay(RoundedRectangle(cornerRadius: 16).strokeBorder(colors.line.opacity(0.42)).allowsHitTesting(false))
    }
}

struct EditorDoubleSlider: View {
    @Environment(\.listeningColors) private var colors
    let title: String
    @Binding var value: Double
    let range: ClosedRange<Double>
    let step: Double
    let formatted: (Double) -> String
    var reset: (() -> Void)? = nil

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Text(title)
                Spacer()
                Text(formatted(value)).monospacedDigit().foregroundStyle(colors.muted)
                if let reset {
                    Button("Reset", action: reset)
                        .font(.caption)
                        .foregroundStyle(colors.accent)
                }
            }
            #if os(iOS)
            Slider(value: $value, in: range, step: step)
                .tint(colors.action)
                .accessibilityLabel(Text(title))
                .accessibilityValue(Text(formatted(value)))
            #else
            HStack {
                Button {
                    value = max(range.lowerBound, value - step)
                } label: {
                    Image(systemName: "minus").frame(minWidth: 44, minHeight: 44)
                }
                .disabled(value <= range.lowerBound + step * 0.01)
                .accessibilityLabel(Text("Decrease " + title))
                Spacer()
                Button {
                    value = min(range.upperBound, value + step)
                } label: {
                    Image(systemName: "plus").frame(minWidth: 44, minHeight: 44)
                }
                .disabled(value >= range.upperBound - step * 0.01)
                .accessibilityLabel(Text("Increase " + title))
            }
            #endif
        }
    }
}

struct GridBackdropControls: View {
    @Binding var grid: PlayerGrid

    var body: some View {
        EditorProperties(title: "Background treatment") {
            let treatments = GridBackgroundTreatment.allCases
            let current = grid.backgroundTreatment ?? .theme
            EditorMenu(title: "Style", value: current.title, choices: treatments.map(\.title)) { index in
                let chosen = treatments[index]
                grid.backgroundTreatment = chosen == .theme ? nil : chosen
            }
            EditorDoubleSlider(
                title: "Backdrop dim",
                value: Binding(
                    get: { grid.backdropDim ?? (current == .albumBlur ? 0.35 : current == .albumGradient ? 0.25 : current == .mesh ? 0.20 : 0) },
                    set: { grid.backdropDim = $0 }
                ),
                range: 0...1,
                step: 0.05,
                formatted: { "\(Int(($0 * 100).rounded()))%" },
                reset: grid.backdropDim != nil ? { grid.backdropDim = nil } : nil
            )
            EditorDoubleSlider(
                title: "Backdrop blur",
                value: Binding(
                    get: { grid.backdropBlur ?? (current == .albumBlur ? 0.55 : current == .albumGradient ? 0.35 : current == .mesh ? 0.30 : 0) },
                    set: { grid.backdropBlur = $0 }
                ),
                range: 0...1,
                step: 0.05,
                formatted: { "\(Int(($0 * 100).rounded()))%" },
                reset: grid.backdropBlur != nil ? { grid.backdropBlur = nil } : nil
            )
            if grid.backgroundTreatment != nil || grid.backdropDim != nil || grid.backdropBlur != nil {
                Button("Reset backdrop") {
                    grid.backgroundTreatment = nil
                    grid.backdropDim = nil
                    grid.backdropBlur = nil
                }
                .listeningSecondary()
            }
        }
    }
}

private struct GridMeasurements: View {
    @Binding var tile: PlayerTile
    let hadTitle: Bool
    let grid: PlayerGrid
    @Binding var originalMedia: Bool
    @Binding var originalSurface: Bool
    private var hasSkin: Bool { grid.playerSkin != nil || grid.usesStudio }

    var body: some View {
        if tile.rim == nil { positionAndLayer }
        if tile.field.button {
            StudioButtonControls(tile: $tile, grid: grid)
        } else if tile.field.metadata {
            StudioArtChoices(lettering: true, selected: tile.typeArt) { tile.typeArt = $0 }
        }
        if tile.field.canFollowRim { StudioCurveControls(tile: $tile, grid: grid) }
        if tile.rim == nil { gridProperties }
        else { AppearanceChoices(title: "Text size", options: ["small", "normal", "large"], value: $tile.appearance.textSize) }
    }

    @ViewBuilder private var gridProperties: some View {
        if tile.field.adjustable { dial; controlColors }
        #if os(iOS)
        if tile.field.button || tile.rotary == true || tile.artwork.hasTransport {
            EditorProperties(title: "Touch") {
                AppearanceChoices(title: "Haptic feedback", options: ["off", "soft", "firm"], value: $tile.appearance.buttonHaptics)
            }
        }
        #endif
        if hadTitle || tile.field == .upNext || tile.field == .text { content }
        if tile.field == .lyrics {
            EditorProperties(title: "Lyrics") {
                EditorMenu(title: "Display", value: tile.lyricsMode == .sheet ? "Full screen" : "In artwork",
                           choices: ["In artwork", "Full screen"]) { tile.lyricsMode = $0 == 0 ? .artwork : .sheet }
                Text("If there isn’t room over the artwork, lyrics open full screen.").font(.caption).foregroundStyle(.secondary)
            }
        }
        if tile.field.supportsLcd && tile.rotary != true {
            EditorMenu(title: "LCD panel", value: tile.lcd?.title ?? "None", choices: LcdPanel.choices) {
                tile.appearance.lcdPanel = $0 == 0 ? nil : LcdPanel.allCases[$0 - 1]
            }
            if TrackDisplay(grid.tiles, skin: grid.playerSkin)?.contains(tile) == true {
                Text("The LCD card sets the display style. Change the card in Style to use separate panels.")
                    .font(.caption).foregroundStyle(.secondary)
            } else if tile.lcd != nil {
                Text("Touching items of the same color share one display. Choose None to restore the original style.")
                    .font(.caption).foregroundStyle(.secondary)
            }
        }
        if tile.field.ambient { EditorProperties(title: tile.field.title) { AmbientControls(tile: $tile) } }
        if tile.field == .artwork { artworkControls }
        if !tile.field.button && tile.field.canLabel {
            CollapsibleEditorSection(title: "Icon & label", initiallyExpanded: false,
                                     summary: tile.buttonLabel ?? "Label") {
                StudioLabelControls(tile: $tile)
            }
        }
        if tile.field.metadata { textAppearance }
        boxAndStyle
        visibilitySection
    }

    private var controlColors: some View {
        EditorProperties(title: "Control colors") {
            let modes = ["Hardware finish", "Follow theme", "Custom"]
            let keys: [String?] = [nil, "theme", "custom"]
            EditorMenu(title: "Colors", value: modes[keys.firstIndex(of: tile.appearance.controlColorMode) ?? 0], choices: modes) {
                tile.appearance.controlColorMode = keys[$0]
            }
            if tile.appearance.controlColorMode == "custom" {
                let dial = tile.rotary == true
                KeyColor(title: dial ? "Knob face" : "Slider rail", value: $tile.appearance.controlFaceColor)
                KeyColor(title: dial ? "Knob indicator" : "Slider indicator", value: $tile.appearance.controlIndicatorColor)
            }
        }
    }

    private var dial: some View {
        EditorProperties(title: tile.field.progress ? "Playback bar" : "Volume") {
            let styles = tile.field.progress ? SeekStyle.allCases.map(\.title) : ["Slider"]
            let value = tile.rotary == true ? "Rotary knob" : tile.field.progress ? tile.timeline.style.title : "Slider"
            EditorMenu(title: tile.field.progress ? "Seek style" : "Volume style", value: value, choices: styles + ["Rotary knob"]) {
                if $0 == styles.count { tile.rotary = true }
                else if tile.field.progress { tile.setSeekStyle(SeekStyle.allCases[$0]) }
                else { tile.rotary = false; tile.knobOnly = false }
            }
            if tile.rotary == true {
                if tile.field == .volume { Toggle("Knob only", isOn: $tile.knobOnly) }
                Toggle("Listening room", isOn: Binding(get: { tile.knobStyle == "listening-room" },
                                                       set: { tile.knobStyle = $0 ? "listening-room" : nil }))
                AppearanceChoices(title: "Knob sizing", options: ["fixed", "fill"], value: $tile.appearance.iconMode)
                if tile.appearance.iconMode != "fill" {
                    step("Diameter", Binding(get: { tile.diameter }, set: { tile.knobSize = $0 }), 12...512)
                }
                if tile.field.progress { TimeSettings(options: $tile.timeline) }
            } else if tile.field.progress {
                TimelineDetails(options: $tile.timeline, tile: tile)
                if tile.showsFader {
                    let levels = [0, 25, 50, 75, 100]
                    EditorMenu(title: "Fader background", value: "\(tile.appearance.faderOpacity ?? 100)%",
                               choices: levels.map { "\($0)%" }) { tile.appearance.faderOpacity = levels[$0] }
                }
            }
        }
    }

    private var content: some View {
        EditorProperties(title: "Content") {
            if hadTitle || tile.field == .upNext {
                TextField("Section title", text: Binding(get: { tile.sectionTitle },
                    set: { if $0.utf16.count <= 64 { tile.sectionTitle = $0 } }))
            }
            if tile.field == .upNext { Toggle("Show upcoming tracks", isOn: $tile.preview) }
            if tile.field == .text {
                CaptionEditor(tile: $tile).id(tile.id)
            }
        }
    }

    @ViewBuilder private var artworkControls: some View {
        if let skin = grid.playerSkin, skin.media != .original {
            EditorProperties(title: "Artwork") {
                Text("Using " + skin.media.label + " from this layout.").font(.footnote).foregroundStyle(.secondary)
                if skin.media == .realistic {
                    EditorMenu(title: "Record artwork", value: tile.artwork.fullRecord ? "Full record" : "Center label",
                               choices: ["Center label", "Full record"]) {
                        tile.artwork.recordCoverage = $0 == 0 ? "label" : "full"
                    }
                }
                Button("Use original artwork settings") { originalMedia = true }.listeningSecondary()
            }
        } else {
            GridArtworkControls(tile: $tile, skin: grid.playerSkin, originalSurface: $originalSurface)
        }
    }

    private var textAppearance: some View {
        CollapsibleEditorSection(title: "Typography & Curve", initiallyExpanded: true) {
            EditorMenu(title: "Text style", value: (tile.infoStyle ?? .plain).rawValue.capitalized,
                       choices: InfoStyle.allCases.map { $0.rawValue.capitalized }) { tile.infoStyle = InfoStyle.allCases[$0] }
            AppearanceChoices(title: "Text size", options: ["small", "normal", "large"], value: $tile.appearance.textSize)
            let weights = TileFontWeight.allCases
            EditorMenu(title: "Font weight", value: tile.fontWeight?.title ?? "Automatic",
                       choices: ["Automatic"] + weights.map(\.title)) { index in
                tile.fontWeight = index == 0 ? nil : weights[index - 1]
            }
            let limits = ["Unlimited"] + (1...8).map { String($0) }
            EditorMenu(title: "Maximum lines", value: limits[tile.maxLines], choices: limits) { tile.maxLines = $0 }
            if tile.maxLines > 1 {
                Toggle("Reserve all lines", isOn: Binding(get: { tile.appearance.reserveLines == true },
                       set: { tile.appearance.reserveLines = $0 }))
            }
            if abs(tile.curveAngle ?? 0) < 0.5 {
                Toggle("Vertical text", isOn: Binding(
                    get: { tile.appearance.textOrientation == "vertical" },
                    set: {
                        tile.appearance.textOrientation = $0 ? "vertical" : "horizontal"
                        if $0 { tile.curveAngle = nil; tile.curveRadius = nil }
                    }
                ))
            }
            Divider()
            EditorDoubleSlider(
                title: "Letter spacing",
                value: Binding(get: { tile.letterSpacing ?? 0 }, set: { tile.letterSpacing = $0 }),
                range: -1...6,
                step: 0.5,
                formatted: { String(format: "%.1f pt", $0) },
                reset: tile.letterSpacing != nil ? { tile.letterSpacing = nil } : nil
            )
            Toggle("Text shadow", isOn: Binding(
                get: { tile.textShadow == true },
                set: { tile.textShadow = $0 ? true : nil }
            ))
            Toggle("Text outline", isOn: Binding(
                get: { tile.textOutline == true },
                set: { tile.textOutline = $0 ? true : nil }
            ))
            if abs(tile.curveAngle ?? 0) < 0.5 {
                Toggle("Scroll marquee", isOn: Binding(
                    get: { tile.marquee == true },
                    set: { tile.marquee = $0 ? true : nil }
                ))
            }
            Divider()
            EditorDoubleSlider(
                title: "Curve angle",
                value: Binding(get: { tile.curveAngle ?? 0 }, set: { tile.curveAngle = $0 == 0 ? nil : $0 }),
                range: -180...180,
                step: 5,
                formatted: {
                    let deg = Int($0.rounded())
                    if deg == 0 { return "Straight" }
                    return deg > 0 ? "+\(deg)° arch" : "\(deg)° bowl"
                },
                reset: (tile.curveAngle ?? 0) != 0 ? { tile.curveAngle = nil; tile.curveRadius = nil } : nil
            )
            if abs(tile.curveAngle ?? 0) >= 0.5 {
                EditorDoubleSlider(
                    title: "Curve radius",
                    value: Binding(get: { tile.curveRadius ?? 1.0 }, set: { tile.curveRadius = $0 }),
                    range: 0.6...2.5,
                    step: 0.05,
                    formatted: { String(format: "%.2fx", $0) },
                    reset: tile.curveRadius != nil ? { tile.curveRadius = nil } : nil
                )
            }
        }
    }

    private var boxAndStyle: some View {
        CollapsibleEditorSection(title: "Box & Style", initiallyExpanded: false) {
            EditorDoubleSlider(
                title: "Corner radius",
                value: Binding(get: { tile.cornerRadius ?? 0 }, set: { tile.cornerRadius = $0 == 0 ? nil : $0 }),
                range: 0...48,
                step: 1,
                formatted: { "\(Int($0.rounded())) pt" },
                reset: tile.cornerRadius != nil ? { tile.cornerRadius = nil } : nil
            )
            KeyColor(title: "Background tint", value: $tile.backgroundTint)
            EditorDoubleSlider(
                title: "Background opacity",
                value: Binding(get: { tile.backgroundOpacity ?? (tile.backgroundTint != nil ? 0.35 : 0) }, set: { tile.backgroundOpacity = $0 }),
                range: 0...1,
                step: 0.05,
                formatted: { "\(Int(($0 * 100).rounded()))%" },
                reset: tile.backgroundOpacity != nil ? { tile.backgroundOpacity = nil } : nil
            )
            EditorDoubleSlider(
                title: "Border width",
                value: Binding(get: { tile.borderWidth ?? 0 }, set: { tile.borderWidth = $0 == 0 ? nil : $0 }),
                range: 0...8,
                step: 0.5,
                formatted: { String(format: "%.1f pt", $0) },
                reset: tile.borderWidth != nil ? { tile.borderWidth = nil } : nil
            )
        }
    }

    private var positionAndLayer: some View {
        CollapsibleEditorSection(title: "Arrange", initiallyExpanded: false,
                                 summary: "\(tile.w) × \(tile.h) · Column \(tile.x + 1) · Row \(tile.y + 1)") {
            let options = grid.itemAlignments(tile)
            if !options.isEmpty {
                EditorMenu(title: "Align on canvas", value: "Column \(tile.x + 1) · Row \(tile.y + 1)",
                           choices: options.map { $0.0 }) { tile = options[$0].1 }
            }
            step("Width", $tile.w, 1...(30 - tile.x))
            step("Height", $tile.h, 1...(40 - tile.y))
            Divider()
            step("Column", $tile.x, 0...(30 - tile.w), offset: 1)
            step("Row", $tile.y, 0...(40 - tile.h), offset: 1)
            EditorDoubleSlider(title: "Content width", value: Binding(
                get: { Double(tile.appearance.contentWidth ?? 100) },
                set: { tile.appearance.contentWidth = $0 >= 100 ? nil : Int($0.rounded()) }
            ), range: 20...100, step: 1, formatted: { "\(Int($0.rounded()))%" },
                               reset: tile.appearance.contentWidth == nil ? nil : { tile.appearance.contentWidth = nil })
            EditorDoubleSlider(title: "Padding", value: Binding(
                get: { Double(tile.contentPadding) }, set: { tile = tile.withPadding(($0 * 2).rounded() / 2) }
            ), range: 0...32, step: 0.5, formatted: { String(format: "%.1f pt", $0) },
                               reset: tile.contentPadding == 0 ? nil : { tile = tile.withPadding(0) })
            StudioAlignment(tiles: [tile]) { update in
                var value = tile
                update(&value)
                tile = value
            }
            Divider()
            HStack {
                Text("Stacking order  \(tile.zIndex ?? 0)").monospacedDigit()
                Spacer()
                if tile.zIndex != nil {
                    Button("Reset") { tile.zIndex = nil }.frame(minHeight: 44)
                }
            }
            HStack {
                Button {
                    tile.setZIndex((tile.zIndex ?? 0) - 1, inSkin: hasSkin)
                } label: {
                    Image(systemName: "arrow.down").frame(minWidth: 44, minHeight: 44)
                }
                .disabled((tile.zIndex ?? 0) <= (hasSkin ? -50 : -20))
                .accessibilityLabel(Text("Send backward"))
                .accessibilityValue(Text("Stacking order \(tile.zIndex ?? 0)"))
                Button {
                    tile.setZIndex((tile.zIndex ?? 0) + 1, inSkin: hasSkin)
                } label: {
                    Image(systemName: "arrow.up").frame(minWidth: 44, minHeight: 44)
                }
                .disabled((tile.zIndex ?? 0) >= (hasSkin ? 50 : 20))
                .accessibilityLabel(Text("Bring forward"))
                .accessibilityValue(Text("Stacking order \(tile.zIndex ?? 0)"))
            }
        }
    }

    private var visibilitySection: some View {
        CollapsibleEditorSection(title: "Visibility", initiallyExpanded: false) {
            let options = TileVisibility.allCases
            let current = tile.visibility ?? .always
            EditorMenu(title: "Show item", value: current.title, choices: options.map(\.title)) { index in
                let chosen = options[index]
                tile.visibility = chosen == .always ? nil : chosen
            }
            if current != .always {
                Text("Hidden items remain visible in the editor so you can adjust or remove them.")
                    .font(.caption).foregroundStyle(.secondary)
            }
        }
    }

    private func step(_ name: String, _ value: Binding<Int>, _ range: ClosedRange<Int>, offset: Int = 0) -> some View {
        HStack {
            Text("\(name)  \(value.wrappedValue + offset)").monospacedDigit()
            Spacer()
            Button { value.wrappedValue -= 1 } label: { Image(systemName: "minus").frame(minWidth: 44, minHeight: 44) }
                .disabled(value.wrappedValue <= range.lowerBound).accessibilityLabel(Text("Decrease " + name))
                .accessibilityValue(Text("\(value.wrappedValue + offset)"))
            Button { value.wrappedValue += 1 } label: { Image(systemName: "plus").frame(minWidth: 44, minHeight: 44) }
                .disabled(value.wrappedValue >= range.upperBound).accessibilityLabel(Text("Increase " + name))
                .accessibilityValue(Text("\(value.wrappedValue + offset)"))
        }
    }
}

@MainActor
func playerPulse(_ tile: PlayerTile?, style: DeckKeyStyle? = nil) {
    #if os(iOS)
    guard let tile else { return }
    let feedback = tile.appearance.buttonHaptics ??
        (tile.field.adjustable || (style != nil && style != .outline) ? "soft" : "off")
    guard feedback == "soft" || feedback == "firm" else { return }
    UIImpactFeedbackGenerator(style: feedback == "firm" ? .rigid : .soft).impactOccurred()
    #endif
}

struct GridKeyStyle: ButtonStyle {
    @Environment(\.playerSkin) private var skin
    @Environment(\.listeningColors) private var uiColors
    @Environment(\.isFocused) private var focused
    @Environment(\.isEnabled) private var enabled
    var style: DeckKeyStyle? = nil
    var finish: DeckKeyFinish? = nil
    var tile: PlayerTile? = nil
    var active = false

    func makeBody(configuration: Configuration) -> some View {
        face(configuration)
            .onChange(of: configuration.isPressed) { down in
                if down && enabled && tile?.field.button == true { playerPulse(tile, style: style) }
            }
    }

    @ViewBuilder private func plain(_ configuration: Configuration) -> some View {
        if let tile, tile.field.button, tile.buttonLabel != nil || tile.chosenGlyph != nil ||
            tile.appearance.contentWidth != nil || tile.appearance.vAlign != nil {
            GeometryReader { area in
                KeyLegend(tile: tile, height: area.size.height) { configuration.label }
                    .frame(width: area.size.width, height: area.size.height)
            }
        } else { configuration.label }
    }

    @ViewBuilder private func face(_ configuration: Configuration) -> some View {
        if let tile, let skin, skin.face(for: tile) != .original {
            SkinButton(skin: skin, tile: tile, pressed: configuration.isPressed, focused: focused) {
                configuration.label
            }.opacity(enabled ? 1 : 0.48)
        } else if let style {
            DeckFaceplate(style: style, finish: finish, tile: tile, pressed: configuration.isPressed, focused: focused, active: active) {
                configuration.label
            }.opacity(enabled ? 1 : 0.48)
        } else {
            plain(configuration)
                .foregroundStyle(focused ? uiColors.canvas : uiColors.text)
                .background(focused ? uiColors.accent : configuration.isPressed ? uiColors.text.opacity(0.25) : Color.clear,
                            in: RoundedRectangle(cornerRadius: 10))
                .contentShape(Rectangle())
        }
    }
}

struct SampleTile: View {
    @Environment(\.previewTrack) private var sample
    @Environment(\.playerSkin) private var skin
    let tile: PlayerTile
    let preview: Bool

    private var caption: String {
        if !preview { return tile.displayTitle }
        switch tile.field {
        case .toggle, .play: return tile.playIcon ? "▷" : "▶"
        case .pause: return "Ⅱ"
        case .next: return "▶▶"
        case .previous: return "◀◀"
        default: return sample.caption(tile)
        }
    }

    var body: some View {
        Group {
            if tile.field == .fireplace {
                Fireplace(tile: tile, active: false, volume: 0)
            } else if tile.field == .clock {
                PlayerClock(tile: tile, active: false)
            } else if tile.field == .vu {
                StereoVu()
            } else if tile.field == .artwork, let skin, skin.media != .original {
                SkinMedia(skin: skin, artwork: tile.artwork)
            } else if tile.field == .artwork {
                DeckPlacement { ArtworkSample(tile: tile) }
            } else if tile.rotary == true && preview {
                DialFace(tile: tile, fraction: 0.38, caption: tile.field == .volume ? "38%" : tile.timeline.stamp(position: 84, length: 222))
            } else if tile.field == .volume && preview {
                Rail(style: .standard, progress: 0.38, buffered: 0, peaks: [], animate: false, tile: tile)
            } else if tile.field.progress && preview {
                PlaybackBarPreview(options: tile.timeline, tile: tile)
                    .background {
                        if tile.showsFader {
                            RoundedRectangle(cornerRadius: 6).fill(ListeningColors.rgb(0x1b2328))
                                .opacity(Double(tile.appearance.faderOpacity ?? 100) / 100)
                        }
                    }
            } else if preview && tile.field == .levels {
                Image(systemName: "waveform").resizable().scaledToFit()
                    .frame(maxWidth: tile.appearance.iconMode == "fill" ? nil : CGFloat(tile.iconSize ?? 24))
            } else if (preview || tile.hasCustomTextEffects || tile.typeArt != nil || tile.rim != nil) && tile.field.metadata {
                StyledDeckCaption(tile: tile, text: caption)
            } else {
                Text(caption).font(preview ? .body : .system(size: television ? 17 : 10)).minimumScaleFactor(0.55)
                    .lineLimit(tile.field == .queuePanel || tile.field == .upNext ? 8 : (tile.maxLines == 0 ? nil : tile.maxLines))
                    .frame(maxWidth: .infinity, alignment: preview && tile.field.metadata ? tile.align.frameAlignment : .center)
            }
        }.modifier(TileContentFrame(tile: tile))
    }
}

extension TileAlign {
    var frameAlignment: Alignment { self == .start ? .leading : self == .end ? .trailing : .center }
}
#endif
