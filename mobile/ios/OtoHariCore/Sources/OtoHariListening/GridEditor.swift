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
    let tiles: [PlayerTile]
    private let draw: (PlayerTile) -> Content
    private let headings: Bool
    private let applyBoxStyle: Bool

    private let skin: PlayerSkin?
    private let cardImage: Image?
    private let showDeckKeys: Bool
    private let deckWindow: PlayerGrid.DeckWindow?

    init(grid: PlayerGrid, tiles: [PlayerTile]? = nil, headings: Bool = true, applyBoxStyle: Bool = true,
         cardImage: Image? = Image("skin_sample", bundle: .module),
         @ViewBuilder draw: @escaping (PlayerTile) -> Content) {
        self.tiles = tiles ?? grid.displayTiles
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
            ZStack(alignment: .topLeading) {
                card.zIndex(-998)
                ForEach(tiles.sorted { $0.layer < $1.layer }) { tile in
                    tileBody(tile, dy: dy)
                        .modifier(SkinInk(palette: tile.field.skinLayer == .card ? skin?.card.palette : nil))
                        .padding(.leading, card.inset(for: tile))
                        .padding(.horizontal, skin?.card.palette != nil && tile.field.skinLayer == .card && tile.field != .favorite ? min(8, dx * 0.7) : 0)
                        .frame(width: dx * CGFloat(tile.w), height: dy * CGFloat(tile.h))
                        .clipped()
                        .position(x: dx * (CGFloat(tile.x) + CGFloat(tile.w) / 2),
                                  y: dy * (CGFloat(tile.y) + CGFloat(tile.h) / 2))
                        .zIndex(Double(tile.layer))
                }
            }.frame(width: area.size.width, height: area.size.height)
        }.clipped()
            .environment(\.showsDeckKeys, showDeckKeys).environment(\.deckWindow, deckWindow)
            .environment(\.playerSkin, skin)
            .modifier(SkinInk(palette: skin?.surface.palette))
            .background { if let skin { SkinSurface(surface: skin.surface) } }
    }

    @ViewBuilder
    private func tileBody(_ tile: PlayerTile, dy: CGFloat) -> some View {
        let base = Group {
            if headings, let title = tile.heading, !tile.backdrop,
               dy * CGFloat(tile.h) - CGFloat(tile.padding * 2) >= (television ? 104 : 72) {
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
    @State private var selected: String
    @State private var editing: PlayerTile?
    @State private var skinTab: SkinTab = .designs
    @State private var skinLayer: PlayerSkin.Layer = .media
    @State private var skinDraft: PlayerSkinDraft?
    private var backdropDraft: PlayerGrid? { skinDraft?.grid }
    @State private var preview = false
    @State private var add = false
    @State private var category: ItemCategory?
    @State private var returning: PlayerField?
    @State private var reset = false
    @State private var library = false
    #if os(tvOS)
    private enum EditorFocus: Hashable { case library, add, edit, bar, cancel }
    @State private var origin = EditorFocus.library
    @FocusState private var editorFocus: EditorFocus?
    #endif
    #if os(iOS)
    @Environment(\.dynamicTypeSize) private var textSize
    #endif
    @State private var transfer = false
    @GestureState private var drag: PlayerTile? = nil
    @State private var zoom: CGFloat = 1
    @GestureState private var pinch: CGFloat = 1

    private let screenInset: CGFloat

    @MainActor init(prefs: PlaybackPreferences, profile: LayoutTarget, screenInset: CGFloat, close: @escaping () -> Void) {
        self.prefs = prefs
        self.screenInset = screenInset
        _profile = State(initialValue: profile)
        self.close = close
        let draft = prefs.draft(profile)
        _recovered = State(initialValue: draft != nil)
        let grid = draft ?? profile.playerGrid(prefs.grids, bar: prefs.timeline)
        _history = State(initialValue: GridHistory(grid))
        let firstPortrait = profile == .phonePortrait && draft == nil && prefs.grids[profile] == nil
        _selected = State(initialValue: !television && firstPortrait ? PlayerField.toggle.rawValue : grid.tiles[0].id)
    }

    private var grid: PlayerGrid { history.grid }
    private var activeGrid: PlayerGrid { backdropDraft ?? grid }
    private var current: PlayerTile { grid.item(id: selected) ?? grid.tiles[0] }
    private var bar: PlayerTile? { current.field.progress ? current : grid.tiles.first { $0.field.progress } }
    private func placement(for tile: PlayerTile) -> PlayerGrid? {
        add ? grid.adding(tile) : grid.placing(tile)
    }
    private var display: [PlayerTile] {
        guard let editing = drag ?? editing else { return activeGrid.tiles }
        if let placement = placement(for: editing) { return placement.tiles }
        return grid.tiles.filter { $0.id != editing.id } + [editing]
    }

    private func back() {
        if transfer { transfer = false }
        else if preview { preview = false }
        else if editing != nil { editing = nil }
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
        let draft = prefs.draft(next)
        let base = draft ?? next.playerGrid(prefs.grids, bar: prefs.timeline)
        recovered = draft != nil
        history = GridHistory(base)
        selected = base.item(.toggle)?.id ?? base.tiles[0].id
        zoom = 1
        profile = next
    }

    private func openSkin() {
        skinTab = .designs
        skinLayer = current.field.skinLayer
        let keepLayout = profile.source(in: prefs.grids) != nil || grid != profile.playerGrid(prefs.grids, bar: prefs.timeline)
        skinDraft = PlayerSkinDraft(grid, wide: profile.wide, keepLayout: keepLayout)
    }

    private func edit(_ value: PlayerGrid) {
        history.edit(value)
        prefs.keepDraft(profile, history.grid)
        editing = nil
        skinDraft = nil
        add = false
    }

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
                            ViewThatFits(in: .horizontal) {
                                Text("Skin designer").fixedSize()
                                Text("Skin")
                            }.font(.headline)
                            Text(profile.title).font(.caption).foregroundStyle(uiColors.muted).lineLimit(1)
                        }.accessibilityElement(children: .combine)
                    } else {
                        Text(editing?.editorTitle ?? "Add item").font(.headline).foregroundStyle(.tint)
                    }
                    Spacer()
                    if let editing {
                        let next = placement(for: editing)
                        Button(add || grid.accepts(editing) ? "Apply item" : "Swap items") {
                            if let next { selected = editing.id; edit(next) }
                        }
                        .disabled(next == nil)
                        #if os(iOS)
                        .listeningPrimary()
                        #endif
                    } else if let draft = backdropDraft {
                        Button { preview = true } label: {
                            Image(systemName: "eye").frame(minWidth: 44, minHeight: 44)
                        }.accessibilityLabel(Text("Preview"))
                        Button("Use skin") {
                            if draft.item(id: selected) == nil { selected = draft.tiles[0].id }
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
                    if !activeGrid.immersive {
                        PhoneGridFrame(grid: activeGrid, overlay: activeGrid.overlayHeader, header: {
                            HStack {
                                Button(action: back) { GridHeaderIcon(name: "chevron_down") }
                                    .buttonStyle(.plain).accessibilityLabel("Back to editing")
                                Spacer()
                                if activeGrid.needsQueueShortcut { GridHeaderIcon(name: "list_music") }
                            }.foregroundStyle(uiColors.text)
                        }) { previewCanvas(area.size) }
                    } else { previewCanvas(area.size) }
                    #else
                    previewCanvas(area.size)
                    #endif
                } else if windowTarget(area.size).wide {
                    HStack(spacing: television ? 50 : 20) {
                        fitted
                        controls.frame(width: area.size.width * 0.44)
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

    var body: some View {
        Group {
            #if os(iOS)
            GeometryReader { area in
                if !preview && !add && editing == nil && backdropDraft == nil &&
                    area.size.width >= 310 && area.size.height >= 480 && area.size.width < area.size.height &&
                    textSize <= .xxLarge {
                    phoneEditor
                } else { standardEditor }
            }
            .padding(preview && activeGrid.overlayHeader ? -screenInset : 0)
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
            LayoutBrowser(prefs: prefs, profile: profile, current: grid,
                          transfer: { openTransfer = true; library = false }, close: { library = false }) { value in
                edit(value)
                selected = value.tiles[0].id
                zoom = 1
                library = false
            }
        }
        .adaptiveSheet(isPresented: $transfer) {
            LayoutTransfer(grid: grid) { value in
                edit(value)
                selected = value.tiles[0].id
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
            let ratio: CGFloat = CGFloat(profile.ratio)
            let scale = (preview || backdropDraft != nil) ? 1 : min(3, max(1, zoom * pinch))
            let width = min(bounds.size.width, bounds.size.height * ratio) * scale
            let size = CGSize(width: width, height: width / ratio)
            let designWidth: CGFloat = profile.wide ? 720 : 360
            let factor = preview ? 1 : max(0.05, min(1, width / designWidth))
            ScrollView([.horizontal, .vertical]) {
                canvas.frame(width: size.width / factor, height: size.height / factor)
                    .scaleEffect(factor)
                    .frame(width: size.width, height: size.height)
                    .simultaneousGesture(gesture(size), including: editing == nil && !add && !preview && backdropDraft == nil ? .all : .subviews)
                    .frame(minWidth: bounds.size.width, minHeight: bounds.size.height)
            }
            .simultaneousGesture(MagnificationGesture().updating($pinch) { value, state, _ in
                state = value
            }.onEnded { value in if backdropDraft == nil { zoom = min(3, max(1, zoom * value)) } })
        }
        #else
        canvas.aspectRatio(CGFloat(profile.ratio), contentMode: .fit).frame(maxWidth: .infinity, maxHeight: .infinity)
        #endif
    }

    private var exitButton: some View {
        Button("Exit", action: back)
            #if os(iOS)
            .buttonStyle(.plain)
            .foregroundStyle(Color.red)
            .frame(minWidth: 54, minHeight: 44)
            .background(Color.red.opacity(0.10), in: RoundedRectangle(cornerRadius: 12))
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
        return HStack(spacing: 8) {
            EditorMenu(title: "Screen", value: profile.title, choices: targets.map(\.title) + [
                prefs.layoutOverride == nil ? "Always use this layout" : "Use automatic layout", "Reset layout"
            ]) { i in
                if i < targets.count { leave(targets[i]) }
                else if i == targets.count { prefs.setLayoutOverride(prefs.layoutOverride == nil ? profile : nil) }
                else { reset = true }
            }
            EditorMenu(title: "Selected item", value: current.editorTitle, choices: grid.tiles.map(\.editorTitle)) {
                selected = grid.tiles[$0].id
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
                Button { history.undo(); prefs.keepDraft(profile, grid) } label: {
                    Image(systemName: "arrow.uturn.backward").frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }.accessibilityLabel("Undo").disabled(!history.canUndo)
                if history.canRedo {
                    Button { history.redo(); prefs.keepDraft(profile, grid) } label: {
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
            Text("Pinch to zoom · Hold to move · Hold the corner to resize")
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

    private var itemTools: some View {
        HStack(spacing: 8) {
            tool("Add item", "plus") { add = true }
            tool(grid.locked(current.field) ? "Locked" : "Edit item", "pencil", highlighted: true) { editing = current }
                .disabled(grid.locked(current.field)).opacity(grid.locked(current.field) ? 0.55 : 1)
                .accessibilityValue(Text(current.editorTitle + " · \(current.w) × \(current.h)"))
            tool("Skin", "sliders_horizontal", action: openSkin)
        }.buttonStyle(.plain)
    }

    private func tool(_ title: String, _ icon: String? = nil, primary: Bool = false,
                      highlighted: Bool = false,
                      action: @escaping () -> Void) -> some View {
        let tint = highlighted ? uiColors.accent : uiColors.text
        let surface = highlighted ? uiColors.accent.opacity(0.12) : uiColors.raised
        return Button(action: action) {
            HStack(spacing: 4) {
                if let icon { AppGlyph(name: icon).frame(width: 16, height: 16) }
                Text(title).font(.subheadline.bold()).lineLimit(1).minimumScaleFactor(0.7)
            }
            .padding(.horizontal, 7).frame(maxWidth: .infinity, minHeight: 44)
            .foregroundStyle(primary ? uiColors.onAction : tint)
            .phoneSurface(primary ? uiColors.action : surface, in: RoundedRectangle(cornerRadius: 12), role: primary ? .action : .control)
            .contentShape(Rectangle())
        }
    }

    private func dragged(_ move: DragGesture.Value, _ size: CGSize) -> PlayerTile? {
        guard size.width > 0, size.height > 0 else { return nil }
        let dx = size.width / 30, dy = size.height / 40
        let x = move.startLocation.x / dx, y = move.startLocation.y / dy
        guard let tile = grid.tiles.sorted(by: { $0.layer > $1.layer }).first(where: {
            x >= CGFloat($0.x) && x < CGFloat($0.x + $0.w) && y >= CGFloat($0.y) && y < CGFloat($0.y + $0.h)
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
                    selected = tile.id
                    edit(next)
                }
            }
    }
    #endif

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
                            let selected = skinTab == .style && skinLayer == tile.field.skinLayer
                            Rectangle().strokeBorder(selected ? uiColors.accent : Color.clear, lineWidth: 1)
                                .contentShape(Rectangle()).onTapGesture {
                                    skinLayer = tile.field.skinLayer
                                    skinTab = .style
                                }
                        }
                    }
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel(Text(tile.editorTitle))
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
                let highlight = tile.id == (drag?.id ?? editing?.id ?? current.id)
                Button { selected = tile.id } label: {
                    #if os(iOS)
                    PhoneGridSample(tile: tile, artwork: artwork?.artwork)
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                        .modifier(TileBoxStyleModifier(tile: tile))
                        .contentShape(Rectangle())
                        .overlay(RoundedRectangle(cornerRadius: 4)
                            .strokeBorder(invalid ? Color.red : highlight ? colors.accent : colors.line.opacity(0.55),
                                          lineWidth: highlight ? 1.5 : 0.5))
                        .overlay(alignment: .bottomTrailing) {
                            if highlight && !add && editing == nil && backdropDraft == nil {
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
            SkinControls(profile: profile, tab: $skinTab, layer: $skinLayer, workspace: draft)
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
                    let matchTarget = grid.item(.artwork).flatMap { $0.id == value.id ? nil : $0 }
                        ?? grid.item(.timeline).flatMap { $0.id == value.id ? nil : $0 }
                    GridMeasurements(tile: tile, hadTitle: grid.item(id: value.id)?.customTitle != nil,
                                     hasSkin: grid.playerSkin != nil, matchTarget: matchTarget)
                    if !add, let next = grid.removing(id: value.id) {
                        Button("Remove " + value.editorTitle, role: .destructive) { selected = next.tiles[0].id; edit(next) }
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
            if history.canUndo { Button("Undo") { history.undo(); prefs.keepDraft(profile, grid) } }
            if history.canRedo { Button("Redo") { history.redo(); prefs.keepDraft(profile, grid) } }
        }
        #if os(iOS)
        Text("Pinch to zoom. Hold to move or resize from the corner.").font(.caption).foregroundStyle(.secondary)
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
            Button("Skin", action: openSkin)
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
                    Button(tile.editorTitle) { selected = tile.id }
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

    private var finishes: some View {
        EditorProperties(title: "Finish & colors") {
            if let style = tile.artwork.style, ["turntable", "cd", "cassette"].contains(style) {
                AppearanceChoices(title: "Artwork finish", options: ["theme", "graphite", "silver", "walnut", "ivory", "cobalt", "berry"],
                                  value: Binding(get: { tile.artwork.finish }, set: { tile.setArtworkFinish($0) }))
                if let material = tile.extendMaterial {
                    Toggle("Extend " + material.rawValue + " across player",
                           isOn: Binding(get: { tile.finishLinked }, set: { tile.extendFinish($0) }))
                }
            }
            EditorMenu(title: "Background finish", value: (tile.playerFinish ?? .theme).title, choices: PlayerFinish.allCases.map(\.title)) {
                tile.setBackground(PlayerFinish.allCases[$0])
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

private struct AppearanceChoices: View {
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

private struct KeyColor: View {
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

private struct CollapsibleEditorSection<Content: View>: View {
    @Environment(\.listeningColors) private var colors
    let title: String
    @State private var expanded: Bool
    @ViewBuilder let content: () -> Content

    init(title: String, initiallyExpanded: Bool = true, @ViewBuilder content: @escaping () -> Content) {
        self.title = title
        _expanded = State(initialValue: initiallyExpanded)
        self.content = content
    }

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 22 : 12) {
            Button {
                withAnimation(.easeInOut(duration: 0.18)) { expanded.toggle() }
            } label: {
                HStack {
                    Text(title).font(.headline).foregroundStyle(colors.accent)
                    Spacer()
                    Image(systemName: expanded ? "chevron.up" : "chevron.down")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(colors.muted)
                }
                .frame(minHeight: 32)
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
    let hasSkin: Bool
    var matchTarget: PlayerTile? = nil

    var body: some View {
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
        if tile.field.ambient { EditorProperties(title: tile.field.title) { AmbientControls(tile: $tile) } }
        if tile.field == .artwork { GridArtworkControls(tile: $tile) }
        if tile.field.button { buttonAppearance }
        if tile.field.metadata { textAppearance }
        boxAndStyle
        positionAndLayer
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

    private func keyName(_ key: String) -> String { key.replacingOccurrences(of: "-", with: " ").capitalized }

    @ViewBuilder private var buttonAppearance: some View {
        EditorProperties(title: "Appearance") {
            #if os(tvOS)
            DeckKeyControls(tile: $tile)
            #else
            EditorMenu(title: "Button style", value: tile.buttonStyle.map { keyName($0.rawValue) } ?? "Follow player",
                       choices: ["Follow player"] + DeckKeyStyle.allCases.map { keyName($0.rawValue) }) {
                tile.buttonStyle = $0 == 0 ? nil : DeckKeyStyle.allCases[$0 - 1]
            }
            EditorMenu(title: "Key finish", value: tile.buttonFinish.map { keyName($0.rawValue) } ?? "Automatic",
                       choices: ["Automatic"] + DeckKeyFinish.allCases.map { keyName($0.rawValue) }) {
                tile.buttonFinish = $0 == 0 ? nil : DeckKeyFinish.allCases[$0 - 1]
            }
            #endif
            AppearanceChoices(title: "Key shape", options: ["vertical", "horizontal"], value: $tile.appearance.buttonOrientation)
            AppearanceChoices(title: "Icon sizing", options: ["fixed", "fill"], value: $tile.appearance.iconMode)
            if tile.appearance.iconMode != "fill" {
                step("Icon size", Binding(get: { tile.iconSize ?? (tile.field == .toggle ? 30 : 20) },
                                          set: { tile.iconSize = $0 }), 12...64)
            }
            if tile.field == .play || tile.field == .toggle || tile.field == .transport {
                Toggle("Outline play icon", isOn: $tile.playIcon)
            }
        }
        EditorProperties(title: "Colors & label") {
            KeyColor(title: "Key color", value: $tile.appearance.buttonColor)
            KeyColor(title: "Icon color", value: $tile.appearance.buttonIconColor)
            Toggle("Show label", isOn: Binding(get: { tile.appearance.showLabel == true }, set: { tile.appearance.showLabel = $0 }))
            if tile.appearance.showLabel == true {
                TextField(tile.displayTitle, text: Binding(get: { tile.appearance.labelName ?? "" },
                    set: { if $0.utf16.count <= 64 { tile.appearance.labelName = $0.isEmpty ? nil : $0 } }))
                AppearanceChoices(title: "Label position", options: ["above", "below"], value: $tile.appearance.labelPosition)
            }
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
            EditorMenu(title: "Horizontal alignment", value: tile.align.rawValue.capitalized,
                       choices: TileAlign.allCases.map { $0.rawValue.capitalized }) { tile.align = TileAlign.allCases[$0] }
            AppearanceChoices(title: "Vertical alignment", options: ["start", "center", "end"], value: $tile.appearance.vAlign)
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
        CollapsibleEditorSection(title: "Position & Layer", initiallyExpanded: !tile.field.metadata) {
            HStack(spacing: 6) {
                Button { tile.x = max(0, (30 - tile.w) / 2) } label: {
                    Text("Center X").lineLimit(1).minimumScaleFactor(0.75)
                }
                .listeningSecondary()
                Button { tile.y = max(0, (40 - tile.h) / 2) } label: {
                    Text("Center Y").lineLimit(1).minimumScaleFactor(0.75)
                }
                .listeningSecondary()
                Button {
                    if let ref = matchTarget, tile.w != ref.w || tile.x != ref.x {
                        tile.w = ref.w
                        tile.x = min(30 - ref.w, ref.x)
                    } else {
                        tile.x = 0
                        tile.w = 30
                    }
                } label: {
                    Text("Match width").lineLimit(1).minimumScaleFactor(0.75)
                }
                .listeningSecondary()
            }
            Divider()
            step("Width", $tile.w, 1...30)
            step("Height", $tile.h, 1...40)
            Divider()
            step("Column", $tile.x, 0...29, offset: 1)
            step("Row", $tile.y, 0...39, offset: 1)
            step("Padding", $tile.padding, 0...32)
            Divider()
            HStack {
                Text("Layer z-order  \(tile.zIndex ?? 0)").monospacedDigit()
                Spacer()
                Button {
                    tile.setZIndex((tile.zIndex ?? 0) - 1, inSkin: hasSkin)
                } label: {
                    Image(systemName: "arrow.down").frame(minWidth: 40, minHeight: 44)
                }
                .disabled((tile.zIndex ?? 0) <= (hasSkin ? -50 : -20))
                .accessibilityLabel(Text("Send backward"))
                Button {
                    tile.setZIndex((tile.zIndex ?? 0) + 1, inSkin: hasSkin)
                } label: {
                    Image(systemName: "arrow.up").frame(minWidth: 40, minHeight: 44)
                }
                .disabled((tile.zIndex ?? 0) >= (hasSkin ? 50 : 20))
                .accessibilityLabel(Text("Bring forward"))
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
            Button { value.wrappedValue -= 1 } label: { Image(systemName: "minus").frame(minWidth: 40, minHeight: 44) }
                .disabled(value.wrappedValue <= range.lowerBound).accessibilityLabel(Text("Decrease " + name))
            Button { value.wrappedValue += 1 } label: { Image(systemName: "plus").frame(minWidth: 40, minHeight: 44) }
                .disabled(value.wrappedValue >= range.upperBound).accessibilityLabel(Text("Increase " + name))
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
            configuration.label
                .foregroundStyle(focused ? uiColors.canvas : uiColors.text)
                .background(focused ? uiColors.accent : configuration.isPressed ? uiColors.text.opacity(0.25) : Color.clear,
                            in: RoundedRectangle(cornerRadius: 10))
                .contentShape(Rectangle())
        }
    }
}

struct SampleTile: View {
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
        case .elapsed: return "1:24"
        case .duration: return "3:42"
        case .remaining: return "−2:18"
        case .upNext: return tile.displayTitle + (tile.preview ? "\n02   Daylight\n03   After Hours" : "")
        case .queuePanel: return "Play queue\n\n♫   Midnight\n\n02   Daylight\n\n03   After Hours"
        default: return tile.caption(title: "Midnight Lines", artist: "Mira", album: "Night Signals", index: 0, count: 12, position: 84, duration: 222)
        }
    }

    var body: some View {
        Group {
            if tile.field == .fireplace {
                Fireplace(tile: tile, active: false, volume: 0)
            } else if tile.field == .clock {
                PlayerClock(tile: tile, active: false)
            } else if tile.field == .artwork, let skin, skin.media != .original {
                SkinMedia(skin: skin)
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
            } else if (preview || tile.hasCustomTextEffects) && tile.field.metadata {
                StyledDeckCaption(tile: tile, text: caption)
            } else {
                Text(caption).font(preview ? .body : .system(size: television ? 17 : 10)).minimumScaleFactor(0.55)
                    .lineLimit(tile.field == .queuePanel || tile.field == .upNext ? 8 : (tile.maxLines == 0 ? nil : tile.maxLines))
                    .frame(maxWidth: .infinity, alignment: preview && tile.field.metadata ? tile.align.frameAlignment : .center)
            }
        }.padding(CGFloat(tile.padding))
    }
}

extension TileAlign {
    var frameAlignment: Alignment { self == .start ? .leading : self == .end ? .trailing : .center }
}
#endif
