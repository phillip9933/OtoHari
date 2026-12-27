#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore

enum SkinTab: String, CaseIterable {
    case designs = "Designs", layers = "Layers", style = "Style"
}

/// Work against the editor's draft. Only Use skin writes a single entry to editing history.
struct SkinControls: View {
    @Environment(\.listeningColors) private var colors
    let profile: LayoutTarget
    @Binding var tab: SkinTab
    @Binding var layer: PlayerSkin.Layer
    @Binding var workspace: PlayerSkinDraft
    private var grid: PlayerGrid {
        get { workspace.grid }
        nonmutating set { workspace.edit(newValue) }
    }
    @State private var centerOnly = false
    @State private var pauseSample = false

    private var design: PlayerSkin { grid.playerSkin ?? PlayerSkin() }
    private let materials: [PlayerFinish] = [.walnut, .silver, .graphite]
    private let metals: [DeckKeyFinish] = [.silver, .gold, .graphite]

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
            tabs
            if tab != .designs { draftBar }
            ScrollView {
                VStack(alignment: .leading, spacing: television ? 24 : 10) {
                    switch tab {
                    case .designs: designs
                    case .layers: layers
                    case .style: inspector
                    }
                }.frame(maxWidth: .infinity, alignment: .leading)
                    .padding(television ? 20 : 4)
            }
            .id(tab == .style ? layer.rawValue : tab.rawValue)
        }
    }

    private var tabs: some View {
        HStack(spacing: 0) {
            ForEach(SkinTab.allCases, id: \.self) { target in
                let active = target == tab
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

    private var draftBar: some View {
        HStack(spacing: 4) {
            Text(workspace.selected?.rawValue ?? "My layout").font(.headline)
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

    @ViewBuilder private var designs: some View {
        HStack {
            Text(workspace.selected?.rawValue ?? "Player skins").font(.headline)
                .frame(maxWidth: .infinity, alignment: .leading)
            Button("My layout") { workspace.selected = nil }
                .accessibilityAddTraits(workspace.selected == nil ? .isSelected : [])
                .frame(minHeight: 44)
        }
        choices(["Use full design", "Keep my layout"], selected: workspace.full ? 0 : 1) { i in
            workspace.full = i == 0
        } sample: { _ in EmptyView() }
        Text(workspace.full ? "Try this design’s artwork, controls and positions."
             : "Change the finish and keys. Keep your artwork, locked layers and positions.")
            .font(.footnote).foregroundStyle(colors.muted).fixedSize(horizontal: false, vertical: true)
        let column = GridItem(.adaptive(minimum: profile.wide ? (television ? 290 : 132) : (television ? 160 : 84)), spacing: television ? 28 : 10)
        LazyVGrid(columns: [column], spacing: television ? 30 : 14) {
            ForEach(PlayerSkin.Preset.allCases, id: \.self) { preset in
                presetButton(preset)
            }
        }
        if grid.playerSkin != nil {
            Button("Remove skin") { grid.playerSkin = nil }.listeningSecondary()
        }
    }

    private func presetButton(_ preset: PlayerSkin.Preset) -> some View {
        let selected = workspace.selected == preset
        return Button {
            workspace.selected = preset
        } label: {
            VStack(spacing: 6) {
                Color.clear.aspectRatio(CGFloat(profile.ratio), contentMode: .fit)
                    .overlay { LayoutSample(grid: workspace.sample(preset), profile: profile) }
                    .clipShape(RoundedRectangle(cornerRadius: 10))
                    .overlay(RoundedRectangle(cornerRadius: 10)
                        .strokeBorder(selected ? colors.accent : colors.line, lineWidth: selected ? 2 : 1))
                    .overlay(alignment: .topTrailing) {
                        if selected {
                            Image(systemName: "checkmark.circle.fill").symbolRenderingMode(.palette)
                                .foregroundStyle(colors.onAction, colors.action).padding(6)
                        }
                    }
                    .accessibilityHidden(true)
                Text(preset.rawValue).font(.subheadline.weight(.semibold))
                    .foregroundStyle(selected ? colors.accent : colors.text)
            }.contentShape(Rectangle())
        }
        .accessibilityLabel(Text(preset.rawValue))
        .accessibilityAddTraits(selected ? .isSelected : [])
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
                    lock(item)
                }.padding(.horizontal, 10).padding(.vertical, 4)
                    .background(colors.surface, in: RoundedRectangle(cornerRadius: 12))
            }
            Text("Lock a layer to protect its style and items while you edit.").font(.footnote)
                .foregroundStyle(colors.muted).padding(.top, 6)
        }
        #if os(iOS)
        .buttonStyle(.plain)
        #endif
    }

    private func layerDetail(_ item: PlayerSkin.Layer) -> String {
        switch item {
        case .background: return design.surface.rawValue.capitalized
        case .media: return design.media.label
        case .card: return design.card == .none ? "No backing" : design.card.rawValue.capitalized
        case .controls: return design.keys == .original ? "As designed" : design.keys.rawValue.capitalized
        case .shortcuts:
            let count = grid.tiles.filter { $0.field.skinLayer == item }.count
            return count == 1 ? "1 item" : "\(count) items"
        }
    }

    @ViewBuilder private func sample(_ item: PlayerSkin.Layer) -> some View {
        switch item {
        case .media: SkinMedia(skin: design)
        case .background: SkinSurface(surface: design.surface).background(colors.canvas)
        case .card:
            SkinCard(card: design.card).overlay(Text("Aa").font(.headline).modifier(SkinInk(palette: design.card.palette)))
        case .controls: keySample(design.center ?? design.keys)
        case .shortcuts: Image(systemName: "square.grid.2x2")
        }
    }

    @ViewBuilder private var inspector: some View {
        HStack {
            EditorMenu(title: "Layer", value: layer.title, choices: PlayerSkin.Layer.allCases.map(\.title)) {
                layer = PlayerSkin.Layer.allCases[$0]
            }
            lock(layer)
        }
        if design.locks.contains(layer) {
            Text("Unlock this layer to make changes.").foregroundStyle(colors.muted)
        } else {
            let items = grid.tiles.filter { $0.field.skinLayer == layer }
            if items.isEmpty && layer != .background {
                Text("Add an item for this layer in the layout editor.").foregroundStyle(colors.muted)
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
                    EditorProperties(title: "Move layer") {
                        HStack {
                            move("left", -1, 0)
                            move("up", 0, -1)
                            move("down", 0, 1)
                            move("right", 1, 0)
                        }
                        Text(items.map(\.editorTitle).joined(separator: " · ")).font(.caption).foregroundStyle(colors.muted)
                    }
                }
            }
        }
    }

    private func move(_ direction: String, _ dx: Int, _ dy: Int) -> some View {
        let proposal = grid.moving(layer, dx: dx, dy: dy)
        return Button { if let proposal { grid = proposal } } label: {
            Image(systemName: "arrow." + direction).frame(maxWidth: .infinity, minHeight: 44)
        }.listeningSecondary().disabled(proposal == nil)
            .accessibilityLabel(Text("Move " + layer.title + " " + direction))
    }

    @ViewBuilder private var artwork: some View {
        EditorProperties(title: "Artwork") {
            let media = PlayerSkin.Media.allCases
            EditorMenu(title: "Display", value: design.media.label, choices: media.map(\.label)) { index in
                update { $0.media = media[index] }
            }
            if design.media != .original {
                EditorDoubleSlider(title: "Cover zoom", value: Binding(
                    get: { Double(design.zoom) }, set: { amount in update { $0.zoom = Int(amount.rounded()) } }
                ), range: 100...200, step: 5, formatted: { "\(Int($0))%" })
                if [.realistic, .tape, .cd].contains(design.media) {
                    Toggle("Spin during playback", isOn: property(\.spin))
                }
            } else if let art = grid.item(.artwork) {
                choices(["Walnut", "Silver", "Graphite"], selected: art.playerFinish.flatMap { materials.firstIndex(of: $0) }) { i in
                    grid = grid.skin(material: materials[i])
                } sample: { i in
                    FinishBackground(finish: materials[i]).frame(height: television ? 54 : 30)
                        .clipShape(RoundedRectangle(cornerRadius: 7))
                }
                if art.artwork.style == "turntable" {
                    Toggle("Picture disc", isOn: Binding(get: { art.artwork.fullRecord }, set: { full in
                        guard var tile = grid.item(.artwork) else { return }
                        tile.artwork.recordCoverage = full ? "full" : "label"
                        if let updated = grid.putting(tile) { grid = updated }
                    }))
                }
            }
        }
    }

    @ViewBuilder private var surfaces: some View {
        EditorProperties(title: "Player finish") {
            let faces = PlayerSkin.Surface.allCases
            ForEach([0, 4], id: \.self) { start in
                let row = Array(faces[start..<(start + 4)])
                choices(row.map { $0.rawValue.capitalized }, selected: row.firstIndex(of: design.surface)) { i in
                    update { $0.surface = row[i] }
                } sample: { i in
                    SkinSurface(surface: row[i]).background(colors.canvas).frame(height: television ? 64 : 44)
                        .clipShape(RoundedRectangle(cornerRadius: 6))
                }
            }
        }
        if design.surface == .theme { GridBackdropControls(grid: Binding(get: { grid }, set: { grid = $0 })) }
    }

    private var card: some View {
        EditorProperties(title: "Track card") {
            let cards = PlayerSkin.Card.allCases
            EditorMenu(title: "Paper or display", value: design.card.rawValue.capitalized,
                       choices: cards.map { $0.rawValue.capitalized }) { index in
                update { $0.card = cards[index] }
            }
            let labels = grid.tiles.filter { [.title, .artist, .album, .trackInfo].contains($0.field) }
            if !labels.isEmpty {
                let current = Set(labels.map { $0.infoStyle?.rawValue.capitalized ?? "Follow player" })
                EditorMenu(title: "Track lettering", value: current.count == 1 ? current.first ?? "" : "Mixed",
                           choices: InfoStyle.allCases.map { $0.rawValue.capitalized }) {
                    grid = grid.skin(text: InfoStyle.allCases[$0])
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

    @ViewBuilder private var keys: some View {
        EditorProperties(title: "Playback buttons") {
            choices(["All buttons", "Play / pause"], selected: centerOnly ? 1 : 0) {
                centerOnly = $0 == 1
            } sample: { _ in EmptyView() }
            let faces = PlayerSkin.Keys.allCases
            ForEach([0, 4], id: \.self) { start in
                let row = Array(faces[start..<(start + 4)])
                let current = centerOnly ? design.center : design.keys
                choices(row.map { $0 == .original ? "Classic" : $0.rawValue.capitalized },
                        selected: current.flatMap { row.firstIndex(of: $0) }) { i in
                    update { value in
                        if centerOnly { value.center = row[i] }
                        else { value.keys = row[i] }
                    }
                } sample: { i in
                    keySample(row[i]).frame(height: television ? 74 : 44)
                }
            }
            if design.center != nil {
                Button("Match play / pause to other buttons") { update { $0.center = nil } }.listeningSecondary()
            }
            if design.keys != .original || (design.center ?? .original) != .original {
                HStack {
                    Button { pauseSample.toggle() } label: {
                        Image(systemName: pauseSample ? "pause.fill" : "play.fill").font(.title3)
                    }.buttonStyle(GridKeyStyle(tile: PlayerTile(.toggle, 0, 0, 8, 6)))
                        .environment(\.playerSkin, design).frame(width: 76, height: 76)
                        .accessibilityLabel("Try button")
                    Text("Try the button here without changing playback.").font(.callout).foregroundStyle(colors.muted)
                }
                EditorDoubleSlider(title: "Button depth", value: Binding(
                    get: { Double(design.depth) }, set: { amount in update { $0.depth = Int(amount.rounded()) } }
                ), range: 0...5, step: 1, formatted: { String(Int($0)) })
                Toggle("Indicator light", isOn: property(\.lamp))
            }
        }
        if design.keys == .original { playbackButtons }
    }

    private var playbackButtons: some View {
        let keys = grid.transportKeys
        let styles = Set(keys.map(\.buttonStyle))
        let style = styles.count == 1 ? keys.first?.buttonStyle : nil
        let finish = Set(keys.map(\.buttonFinish)).count == 1 ? keys.first?.buttonFinish : nil
        let names = DeckKeyStyle.allCases.map { $0.rawValue.replacingOccurrences(of: "-", with: " ").capitalized }
        let current = style.flatMap { DeckKeyStyle.allCases.firstIndex(of: $0) }.map { names[$0] }
        return EditorProperties(title: "Playback buttons") {
            EditorMenu(title: "Shape", value: current ?? (styles.count == 1 ? "Follow player" : "Mixed"), choices: names) {
                grid = grid.skin(shape: DeckKeyStyle.allCases[$0])
            }
            if style != .outline {
                choices(["Silver", "Gold", "Graphite"], selected: finish.flatMap { metals.firstIndex(of: $0) }) { i in
                    grid = grid.skin(keys: metals[i])
                } sample: { i in
                    DeckFaceplate(style: style ?? .round, finish: metals[i]) {
                        Image(systemName: "play.fill").font(.system(size: television ? 26 : 15))
                    }.frame(width: television ? 80 : 44, height: television ? 80 : 44)
                }
            }
            if keys.contains(where: { $0.appearance.buttonColor != nil || $0.appearance.buttonIconColor != nil }) {
                Text("Individual button colors take priority. Change them in Edit item.").foregroundStyle(colors.muted)
            }
        }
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
#endif
