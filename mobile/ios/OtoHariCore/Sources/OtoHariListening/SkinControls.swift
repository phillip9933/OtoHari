#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore

enum SkinTab: String, CaseIterable {
    case layers = "Sections", style = "Style", stack = "Stack sections", selection = "Selection"
    case remix = "Remix", buttons = "Buttons"

    var parent: SkinTab { self == .style || self == .stack ? .layers : self }
    static var tabs: [SkinTab] {
        #if os(iOS)
        return [.layers, .selection, .remix]
        #else
        return [.layers, .selection]
        #endif
    }
}

/// Choosing a template happens in Layout library. This sheet only changes the current draft.
struct SkinControls: View {
    @Environment(\.listeningColors) private var colors
    let profile: LayoutTarget
    let coverOpening: CGSize
    @Binding var tab: SkinTab
    @Binding var layer: PlayerSkin.Layer
    @Binding var workspace: PlayerSkinDraft
    @Binding var picks: Set<String>
    @Binding var band: Set<String>

    private var available: Set<String> { Set(grid.tiles.filter { !grid.locked($0.field) }.map(\.id)) }
    private var selection: Binding<Set<String>> {
        Binding(get: { picks.intersection(available) }, set: { picks = $0.intersection(available) })
    }
    private var grid: PlayerGrid {
        get { workspace.grid }
        nonmutating set { workspace.edit(newValue) }
    }
    @State private var centerOnly = false
    @State private var pauseSample = false

    private var design: PlayerSkin { grid.playerSkin ?? PlayerSkin() }

    private func update(_ change: (inout PlayerSkin) -> Void) {
        var value = design
        change(&value)
        grid.playerSkin = value
    }

    private func property<T>(_ path: WritableKeyPath<PlayerSkin, T>) -> Binding<T> {
        Binding(get: { design[keyPath: path] }, set: { value in update { $0[keyPath: path] = value } })
    }

    var body: some View {
        VStack(spacing: television ? 18 : 4) {
            if tab != .buttons { tabs }
            draftBar
            ScrollView {
                VStack(alignment: .leading, spacing: television ? 24 : 10) {
                    switch tab {
                    case .layers: layers
                    case .style: inspector
                    case .selection:
                        StudioSelection(grid: grid, selection: selection) { grid = $0 }
                    case .stack:
                        StudioStack(grid: grid, band: $band) { grid = $0 }
                    #if os(iOS)
                    case .remix:
                        LayoutRemix(grid: grid, change: { grid = $0 })
                    case .buttons:
                        PlayerButtonEditor(grid: grid, change: { grid = $0 })
                    #else
                    case .remix, .buttons: layers
                    #endif
                    }
                }.frame(maxWidth: .infinity, alignment: .leading)
                    .padding(television ? 20 : 4)
            }
            .id(tab == .style ? layer.rawValue : tab.rawValue)
        }
    }

    private var tabs: some View {
        HStack(spacing: 0) {
            ForEach(SkinTab.tabs, id: \.self) { target in
                let active = target == tab.parent
                Button { tab = target } label: {
                    Text(target.rawValue)
                        .font(.subheadline.weight(.semibold)).foregroundStyle(active ? colors.accent : colors.muted)
                        .frame(maxWidth: .infinity, minHeight: 44)
                        .contentShape(Rectangle())
                        .overlay(alignment: .bottom) {
                            if active { Capsule().fill(colors.accent).frame(width: 36, height: 3) }
                        }
                }
                .accessibilityAddTraits(active ? .isSelected : [])
                #if os(iOS)
                .buttonStyle(.plain)
                #endif
            }
        }
    }

    private var currentTitle: String {
        switch tab {
        case .layers: return "My layout"
        case .style: return layer.title
        case .selection: return String(selection.wrappedValue.count) + " selected"
        case .remix: return "Remix controls"
        case .buttons: return profile.title
        case .stack: return tab.rawValue
        }
    }

    private var draftBar: some View {
        HStack(spacing: 4) {
            if tab != tab.parent {
                Button { tab = tab.parent } label: {
                    Image(systemName: "chevron.left").frame(minWidth: 44, minHeight: 44)
                }.accessibilityLabel("All sections")
            }
            Text(currentTitle).font(.headline)
                .frame(maxWidth: .infinity, alignment: .leading).lineLimit(1)
            Button { workspace.undo() } label: {
                Image(systemName: "arrow.uturn.backward").frame(minWidth: 44, minHeight: 44)
            }.disabled(!workspace.canUndo).accessibilityLabel("Undo")
            Button { workspace.redo() } label: {
                Image(systemName: "arrow.uturn.forward").frame(minWidth: 44, minHeight: 44)
            }.disabled(!workspace.canRedo).accessibilityLabel("Redo")
        }
        .padding(.horizontal, 4)
        #if os(iOS)
        .buttonStyle(.plain)
        #endif
    }


    private func lock(_ item: PlayerSkin.Layer) -> some View {
        let locked = design.locks.contains(item)
        return Button {
            update { value in
                if locked { value.locks.remove(item) }
                else { value.locks.insert(item) }
            }
        } label: {
            Image(systemName: locked ? "lock.fill" : "lock.open")
                .foregroundStyle(locked ? colors.accent : colors.muted)
                .frame(minWidth: 44, minHeight: 44).contentShape(Rectangle())
        }
        .accessibilityLabel(Text((locked ? "Unlock " : "Lock ") + item.title))
    }

    private var layers: some View {
        VStack(spacing: 4) {
            let rows = grid.stackRows()
            if rows.count > 1 {
                Button {
                    if !rows.contains(band) { band = rows[0] }
                    tab = .stack
                } label: {
                    HStack {
                        Label("Stack sections", systemImage: "arrow.up.arrow.down")
                        Spacer()
                        Image(systemName: "chevron.right")
                    }.frame(minHeight: 44).padding(.horizontal, 10).contentShape(Rectangle())
                }
            }
            ForEach(PlayerSkin.Layer.allCases, id: \.self) { item in
                HStack {
                    Button {
                        layer = item
                        tab = .style
                    } label: {
                        HStack {
                            sample(item).frame(width: 50, height: 44).clipShape(RoundedRectangle(cornerRadius: 6))
                            VStack(alignment: .leading, spacing: 2) {
                                Text(item.title).font(.body.weight(.medium))
                                Text(layerDetail(item)).font(.caption).foregroundStyle(colors.muted)
                                    .lineLimit(1)
                            }
                            Spacer()
                            Image(systemName: "chevron.right").foregroundStyle(colors.muted)
                        }.frame(minHeight: 48).contentShape(Rectangle())
                    }.accessibilityLabel(Text(item.title))
                        .accessibilityValue(Text(layerDetail(item)))
                    lock(item)
                }.padding(.horizontal, 10).padding(.vertical, 4)
                    .background(colors.surface, in: RoundedRectangle(cornerRadius: 12))
            }
            Text("Choose a section to style it. Lock a section to protect its items.").font(.footnote)
                .foregroundStyle(colors.muted).padding(.top, 6)
            if grid.playerSkin != nil {
                Button("Clear finishes") { grid.playerSkin = nil }.listeningSecondary()
                    .disabled(!design.locks.isEmpty)
                    .accessibilityHint("Return to the original finishes without moving any items.")
                if !design.locks.isEmpty {
                    Text("Unlock all sections to clear finishes.").font(.caption).foregroundStyle(colors.muted)
                }
            }
        }
        #if os(iOS)
        .buttonStyle(.plain)
        #endif
    }

    private func layerDetail(_ item: PlayerSkin.Layer) -> String {
        switch item {
        case .background: return artworkSurface?.title ?? design.surface.rawValue.capitalized
        case .media: return design.media.label
        case .card: return design.card == .none ? "No backing" : design.card.title
        case .controls: return design.keys == .original ? "As designed" : design.keys.rawValue.capitalized
        case .shortcuts:
            let count = grid.tiles.filter { $0.field.skinLayer == item }.count
            return count == 1 ? "1 item" : "\(count) items"
        }
    }

    @ViewBuilder private func sample(_ item: PlayerSkin.Layer) -> some View {
        switch item {
        case .media: SkinMedia(skin: design, artwork: grid.item(.artwork)?.artwork)
        case .background:
            if let surface = artworkSurface { FinishBackground(finish: surface) }
            else { SkinSurface(surface: design.surface).background(colors.canvas) }
        case .card:
            SkinCard(card: design.card).overlay(Text("Aa").font(.headline).modifier(SkinInk(palette: design.card.palette)))
        case .controls: keySample(design.center ?? design.keys)
        case .shortcuts: Image(systemName: "square.grid.2x2")
        }
    }

    @ViewBuilder private var inspector: some View {
        HStack {
            EditorMenu(title: "Section", value: layer.title, choices: PlayerSkin.Layer.allCases.map(\.title)) {
                layer = PlayerSkin.Layer.allCases[$0]
            }
            lock(layer)
        }
        if design.locks.contains(layer) {
            Text("Unlock this section to make changes.").foregroundStyle(colors.muted)
        } else {
            let items = grid.tiles.filter { $0.field.skinLayer == layer }
            if items.isEmpty && layer != .background {
                Text("Choose Add item in the editor to fill this section.").foregroundStyle(colors.muted)
            } else {
                switch layer {
                case .media: artwork
                case .card: card
                case .controls: keys
                case .background: surfaces
                case .shortcuts:
                    Text("Select a shortcut in the layout editor and choose Edit item to change its icon or label.")
                        .foregroundStyle(colors.muted)
                }
                if layer != .background {
                    let movable = items.filter { $0.rim == nil }
                    if !movable.isEmpty {
                        StudioMove(grid: grid, items: movable, title: "Move section") { grid = $0 }
                    }
                }
            }
        }
    }

    private func mediaSample(_ media: PlayerSkin.Media) -> some View {
        var sample = design
        sample.media = media
        return SkinMedia(skin: sample, artwork: grid.item(.artwork)?.artwork)
            .frame(width: television ? 72 : 46, height: television ? 72 : 46)
            .clipShape(RoundedRectangle(cornerRadius: 7))
    }

    @ViewBuilder private var artwork: some View {
        EditorProperties(title: "Artwork") {
            let media = PlayerSkin.Media.allCases.filter { $0 != .desktop || design.media == .desktop }
            StudioSwatches(title: "Display", names: media.map(\.label), selected: media.firstIndex(of: design.media),
                           choose: { index in update { $0.media = media[index] } }) { index in
                mediaSample(media[index])
            }
            if design.media != .original {
                if design.media.canPositionCover {
                    CoverWindowEditor(design: design, opening: coverOpening) { x, y in
                        update { $0.cropX = x; $0.cropY = y }
                    }
                }
                EditorDoubleSlider(title: "Cover zoom", value: Binding(
                    get: { Double(design.zoom) }, set: { amount in update { $0.zoom = Int(amount.rounded()) } }
                ), range: 100...200, step: 5, formatted: { "\(Int($0))%" }, reset: {
                    update { $0.cropX = nil; $0.cropY = nil; $0.zoom = 100 }
                })
                if [.realistic, .tape, .cd].contains(design.media) {
                    Toggle("Spin during playback", isOn: property(\.spin))
                }
            } else {
                Text("Uses the artwork settings in Edit item.").font(.footnote).foregroundStyle(colors.muted)
            }
            if let art = grid.item(.artwork),
               design.media == .realistic || (design.media == .original && art.artwork.style == "turntable") {
                if design.media == .realistic {
                    Toggle("Follow song position", isOn: Binding(
                        get: { grid.studio.followArm }, set: { grid.studio.followArm = $0 }
                    ))
                }
                Toggle("Picture disc", isOn: Binding(get: { art.artwork.fullRecord }, set: { full in
                    guard var tile = grid.item(.artwork) else { return }
                    tile.artwork.recordCoverage = full ? "full" : "label"
                    if let updated = grid.putting(tile) { grid = updated }
                }))
            }
        }
    }

    private var artworkSurface: PlayerFinish? {
        guard design.surface == .theme, let finish = grid.item(.artwork)?.playerFinish, finish != .theme else { return nil }
        return finish
    }

    @ViewBuilder private var surfaces: some View {
        EditorProperties(title: "Player finish") {
            let faces = PlayerSkin.Surface.allCases
            if let finish = artworkSurface {
                Text("Using " + finish.title + " from the artwork. Choose Theme to reset it.")
                    .font(.footnote).foregroundStyle(colors.muted)
            }
            StudioSwatches(title: "Background", names: faces.map { $0.rawValue.capitalized },
                           selected: artworkSurface != nil ? nil : faces.firstIndex(of: design.surface),
                           choose: { grid = grid.selectSurface(faces[$0]) }) { index in
                SkinSurface(surface: faces[index]).background(colors.canvas)
                    .clipShape(RoundedRectangle(cornerRadius: 6))
            }
        }
        if design.surface == .theme { GridBackdropControls(grid: Binding(get: { grid }, set: { grid = $0 })) }
    }

    private var card: some View {
        EditorProperties(title: "Track card") {
            let cards = PlayerSkin.Card.allCases
            StudioSwatches(title: "Card style", names: cards.map(\.title),
                           selected: cards.firstIndex(of: design.card),
                           choose: { index in update { $0.card = cards[index] } }) { index in
                let value = cards[index]
                SkinCard(card: value)
                    .overlay(Text(value.display == nil ? "Aa" : "3:42")
                        .font(.headline).modifier(SkinInk(palette: value.palette)))
            }
            if design.card.display != nil {
                Text("One LCD covers the whole card, including buttons. Individual display colors take priority.")
                    .font(.caption).foregroundStyle(colors.muted)
            }
            let card = grid.tiles.filter { $0.field.skinLayer == .card && $0.rim == nil }
            if card.contains(where: { $0.lcd != nil && !grid.locked($0.field) }) {
                Button("Clear individual LCD colors") { grid = grid.withLcd(nil, ids: Set(card.map(\.id))) }
                    .listeningSecondary()
            }
            let labels = card.filter { $0.field.metadata }
            if !labels.isEmpty && design.card.display == nil {
                let current = Set(labels.map { $0.infoStyle?.rawValue.capitalized ?? "Follow player" })
                EditorMenu(title: "Track lettering", value: current.count == 1 ? current.first ?? "" : "Mixed",
                           choices: InfoStyle.allCases.map { $0.rawValue.capitalized }) {
                    let style = InfoStyle.allCases[$0]
                    grid = grid.styleItems(ids: Set(labels.map(\.id))) { $0.infoStyle = style }
                }
            }
        }
    }

    @ViewBuilder private func keySample(_ face: PlayerSkin.Keys) -> some View {
        if face == .original { Image(systemName: "play.fill") }
        else {
            SkinButton(skin: PlayerSkin(.theme, .original, .none, face), tile: PlayerTile(.toggle, 0, 0, 8, 6)) {
                Image(systemName: "play.fill")
            }
        }
    }

    private var keys: some View {
        EditorProperties(title: "Playback buttons") {
            choices(["Playback keys", "Play / pause"], selected: centerOnly ? 1 : 0) {
                centerOnly = $0 == 1
            } sample: { _ in EmptyView() }
            let relevant = grid.transportKeys.filter { !centerOnly || $0.field.centerKey || $0.field == .transport }
            if relevant.contains(where: \.individualKey) {
                Text("Individual finishes take priority. Choose Match playback in Edit item to include a button.")
                    .font(.footnote).foregroundStyle(colors.muted)
            }
            if relevant.contains(where: { !$0.individualKey }) {
                let faces = PlayerSkin.Keys.allCases
                let current = centerOnly ? design.center : design.keys
                StudioSwatches(title: "Finish", names: faces.map { $0 == .original ? "Classic" : $0.rawValue.capitalized },
                               selected: current.flatMap { faces.firstIndex(of: $0) }, choose: { index in
                    update { value in
                        if centerOnly { value.center = faces[index] }
                        else { value.keys = faces[index] }
                    }
                }) { index in keySample(faces[index]) }
                if centerOnly && design.center != nil {
                    Button("Match play / pause to other buttons") { update { $0.center = nil } }.listeningSecondary()
                }
                if design.keys != .original || (design.center ?? .original) != .original { feedback }
            }
        }
    }

    @ViewBuilder private var feedback: some View {
        let face = design.center ?? design.keys
        if face != .original {
            HStack {
                Button { pauseSample.toggle() } label: {
                    Image(systemName: pauseSample ? "pause.fill" : "play.fill").font(.title3)
                }.buttonStyle(GridKeyStyle(tile: PlayerTile(.toggle, 0, 0, 8, 6)))
                    .environment(\.playerSkin, design).frame(width: 76, height: 76)
                    .accessibilityLabel("Try button")
                Text("Try the button here without changing playback.").font(.callout).foregroundStyle(colors.muted)
            }
        }
        EditorDoubleSlider(title: "Button depth", value: Binding(
            get: { Double(design.depth) }, set: { amount in update { $0.depth = Int(amount.rounded()) } }
        ), range: 0...5, step: 1, formatted: { String(Int($0)) })
        if face != .flat && face != .glass { Toggle("Indicator light", isOn: property(\.lamp)) }
    }

    private func choices<Sample: View>(_ labels: [String], selected: Int?, choose: @escaping (Int) -> Void,
                                       @ViewBuilder sample: @escaping (Int) -> Sample) -> some View {
        HStack(spacing: television ? 20 : 6) {
            ForEach(labels.indices, id: \.self) { i in
                let active = selected == i
                Button { choose(i) } label: {
                    VStack(spacing: 5) {
                        sample(i).accessibilityHidden(true)
                        Text(labels[i]).font(.subheadline.bold()).minimumScaleFactor(0.75)
                    }
                    .padding(6).frame(maxWidth: .infinity, minHeight: 44)
                    .foregroundStyle(active ? colors.accent : colors.text)
                    .background(active ? colors.accent.opacity(0.10) : colors.raised,
                                in: RoundedRectangle(cornerRadius: 12))
                    .overlay(RoundedRectangle(cornerRadius: 12)
                        .strokeBorder(active ? colors.accent : Color.clear, lineWidth: 1.5))
                    .contentShape(Rectangle())
                }
                .accessibilityAddTraits(active ? .isSelected : [])
                #if os(iOS)
                .buttonStyle(.plain)
                #endif
            }
        }
    }
}

/// The light part of the mask shows the source area selected for the artwork.
private struct CoverWindowEditor: View {
    let design: PlayerSkin
    let opening: CGSize
    let place: (Int?, Int?) -> Void
    #if os(iOS)
    @GestureState private var movement: CGSize = .zero
    #endif

    private func radius(for frame: CGRect) -> CGFloat {
        switch design.media {
        case .sleeve: return 0
        case .meters: return opening.width > 0 ? 6 * frame.width / opening.width : 0
        case .tape: return frame.width * 0.024 / 0.746
        default: return frame.width / 2
        }
    }

    @ViewBuilder private func source(_ value: PlayerSkin, side: CGFloat) -> some View {
        let frame = value.coverWindow(in: opening).applying(CGAffineTransform(scaleX: side, y: side))
        let shape = RoundedRectangle(cornerRadius: radius(for: frame), style: .circular)
        FinishImage("skin_sample").scaledToFill()
            .frame(width: side, height: side).clipped()
            .overlay {
                Color.black.opacity(0.6)
                    .overlay {
                        shape.fill(Color.black).frame(width: frame.width, height: frame.height)
                            .position(x: frame.midX, y: frame.midY).blendMode(.destinationOut)
                    }
                    .compositingGroup()
                shape.strokeBorder(.white, lineWidth: 1.5).shadow(radius: 2)
                    .frame(width: frame.width, height: frame.height)
                    .position(x: frame.midX, y: frame.midY)
            }
            .contentShape(Rectangle()).accessibilityHidden(true)
    }

    var body: some View {
        let size: CGFloat = television ? 240 : 160
        let window = design.coverWindow(in: opening)
        #if os(iOS)
        if window.width < 1 || window.height < 1 {
            source(design.movingCover(by: movement, side: size, in: opening), side: size)
                .gesture(DragGesture(minimumDistance: 2).updating($movement) { drag, state, _ in
                    state = drag.translation
                }.onEnded { drag in
                    let value = design.movingCover(by: drag.translation, side: size, in: opening)
                    if value != design { place(value.cropX, value.cropY) }
                })
                .frame(maxWidth: .infinity)
            Text("Drag the bright area to choose which part of each cover to show.").font(.caption)
        } else {
            source(design, side: size).frame(maxWidth: .infinity)
            Text("At 100% the cover fills the frame. Zoom in to move it.").font(.caption)
        }
        #else
        source(design, side: size).frame(maxWidth: .infinity)
        #endif
        if window.width < 1 {
            EditorDoubleSlider(title: "Horizontal position", value: Binding(
                get: { Double(design.focusX) }, set: { place(Int($0.rounded()), design.cropY) }
            ), range: 0...100, step: 1, formatted: { "\(Int($0))%" })
        }
        if window.height < 1 {
            EditorDoubleSlider(title: "Vertical position", value: Binding(
                get: { Double(design.focusY) }, set: { place(design.cropX, Int($0.rounded())) }
            ), range: 0...100, step: 1, formatted: { "\(Int($0))%" })
        }
    }
}
#endif
