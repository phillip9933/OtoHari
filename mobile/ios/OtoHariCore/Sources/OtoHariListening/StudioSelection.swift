#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore

/// Sections are structural. A selection is a set of unlocked IDs that can span sections.
struct StudioSelection: View {
    let grid: PlayerGrid
    @Binding var selection: Set<String>
    let change: (PlayerGrid) -> Void
    @State private var choosing = false

    private var available: Set<String> { Set(grid.tiles.filter { !grid.locked($0.field) }.map(\.id)) }
    private var items: [PlayerTile] { grid.tiles.filter { selection.contains($0.id) } }
    private var panel: TrackDisplay? { TrackDisplay(grid.tiles, skin: grid.playerSkin) }

    var body: some View {
        if available.isEmpty {
            Text("All items are locked. Unlock a section to edit its items.").foregroundStyle(.secondary)
        } else {
            HStack {
                Button(choosing ? "Done" : "Choose items") { choosing.toggle() }.listeningSecondary()
                Spacer()
                let all = available == selection
                Button(all ? "Clear selection" : "Select all") { selection = all ? [] : available }
                    .frame(minHeight: 44)
            }
            if choosing {
                itemList
            }
        }
        SavedStyleGroups(grid: grid, selection: $selection, available: available, change: change)
        if !choosing && !available.isEmpty {
            if items.isEmpty { suggestedSets }
            else { properties }
        }
    }

    private var itemList: some View {
        EditorProperties(title: "Choose items") {
            ForEach(grid.tiles, id: \.id) { tile in
                let locked = grid.locked(tile.field)
                let checked = selection.contains(tile.id)
                Button {
                    if checked { selection.remove(tile.id) } else { selection.insert(tile.id) }
                } label: {
                    HStack {
                        Text(tile.editorTitle)
                        Spacer()
                        if locked { Image(systemName: "lock") }
                        else { Image(systemName: checked ? "checkmark.circle.fill" : "circle") }
                    }.frame(minHeight: 44).contentShape(Rectangle())
                }
                .disabled(locked).accessibilityAddTraits(checked ? .isSelected : [])
                .accessibilityValue(Text(locked ? "Locked" : ""))
            }
        }
    }

    @ViewBuilder private var suggestedSets: some View {
        Text("Tap items in the preview or choose a set. Save a group to reuse your selection. Locked items stay as they are.")
            .font(.footnote).foregroundStyle(.secondary)
        EditorProperties(title: "Select by type") {
            suggestion("LCD items", grid.tiles.filter(\.canShowPanel))
            suggestion("Text", grid.tiles.filter { $0.field.metadata })
            suggestion("Buttons", grid.tiles.filter { $0.field.button })
            suggestion("Repeat and shuffle", grid.tiles.filter { [.repeatMode, .shuffle, .modes].contains($0.field) })
            suggestion("Transport", grid.transportKeys)
            suggestion("Shortcuts", grid.tiles.filter { $0.field.skinLayer == .shortcuts && $0.field.button })
        }
    }

    @ViewBuilder private func suggestion(_ name: String, _ tiles: [PlayerTile]) -> some View {
        let ids = Set(tiles.map(\.id)).intersection(available)
        if !ids.isEmpty {
            Button { selection = ids } label: {
                HStack {
                    Text(name)
                    Spacer()
                    Text(String(ids.count)).foregroundStyle(.secondary).monospacedDigit()
                }.frame(minHeight: 44).contentShape(Rectangle())
            }
        }
    }

    @ViewBuilder private var properties: some View {
        let captions = items.filter { $0.field.metadata }
        let buttons = items.filter { $0.field.button && panel?.contains($0) != true }
        let movable = items.filter { $0.rim == nil }
        Text(items.map(\.editorTitle).joined(separator: " · ")).font(.footnote).foregroundStyle(.secondary).lineLimit(2)
        if items.contains(where: \.canShowPanel) { displays }
        if !captions.isEmpty { typeControls(captions) }
        if !buttons.isEmpty {
            StudioBatchButtons(grid: grid, buttons: buttons, change: change)
                .id(Set(buttons.map(\.id)))
        }
        if items.contains(where: { $0.field.button && panel?.contains($0) == true }) {
            Text("Buttons on the LCD follow its colors.").font(.footnote).foregroundStyle(.secondary)
        }
        if !movable.isEmpty { StudioMove(grid: grid, items: movable, title: "Move selection", change: change) }
    }

    private var displays: some View {
        let displays = items.filter(\.canShowPanel)
        let whole = grid.selectedCard(selection) != nil
        let panels: Set<LcdPanel?> = Set(displays.map { tile in
            tile.lcd ?? (panel?.contains(tile) == true ? grid.playerSkin?.card.display : nil)
        })
        let colors = LcdPanel.allCases
        let selected = panels.count == 1 ? colors.firstIndex { panels.contains($0) } : nil
        return EditorProperties(title: whole ? "Full track card" : "LCD panels") {
            StudioSwatches(title: "LCD finish", names: colors.map(\.title), selected: selected, choose: {
                change(grid.styleDisplay(ids: selection, tint: colors[$0]))
            }) { index in
                let ink = ListeningColors(colors[index].palette)
                Text("3:42").font(.headline.monospaced()).foregroundStyle(ink.text)
                    .frame(maxWidth: .infinity, minHeight: 42)
                    .background(ink.canvas, in: RoundedRectangle(cornerRadius: 6))
            }
            if whole {
                Text("One finish covers the card and its buttons. Other selected displays use the same color.")
                    .font(.footnote).foregroundStyle(.secondary)
            }
            if panels.contains(where: { $0 != nil }) || (whole && panel != nil) {
                Button(whole ? "Remove LCD finish" : "Clear selected panels") {
                    change(grid.styleDisplay(ids: selection, tint: nil))
                }.listeningSecondary()
            }
        }
    }

    private func typeControls(_ tiles: [PlayerTile]) -> some View {
        let ids = Set(tiles.map(\.id))
        let plain = tiles.filter { $0.rim == nil }
        return EditorProperties(title: "Text") {
            StudioArtChoices(lettering: true, selected: tiles.first?.typeArt, mixed: Set(tiles.map(\.typeArt)).count > 1) { art in
                change(grid.styleItems(ids: ids) { $0.typeArt = art })
            }
            let styles = InfoStyle.allCases
            EditorMenu(title: "Text style", value: tiles.common { ($0.infoStyle ?? .plain).rawValue.capitalized },
                       choices: styles.map { $0.rawValue.capitalized }) { index in
                change(grid.styleItems(ids: ids) { $0.infoStyle = styles[index] })
            }
            let sizes = ["small", "normal", "large"]
            EditorMenu(title: "Text size", value: tiles.common { ($0.appearance.textSize ?? "normal").capitalized },
                       choices: sizes.map { $0.capitalized }) { index in
                change(grid.styleItems(ids: ids) { $0.appearance.textSize = sizes[index] })
            }
            if plain.count != tiles.count {
                Text("Text on the artwork follows its edge. Change its distance in Edit item.")
                    .font(.footnote).foregroundStyle(.secondary)
            }
            if !plain.isEmpty {
                StudioAlignment(tiles: plain) { update in
                    change(grid.styleItems(ids: Set(plain.map(\.id)), change: update))
                }
            }
        }
    }
}

private extension PlayerTile {
    var canShowPanel: Bool { rim == nil && field.supportsLcd && rotary != true }
}

private extension Array where Element == PlayerTile {
    func common(_ label: (PlayerTile) -> String) -> String {
        let names = Set(map(label))
        return names.count == 1 ? names.first ?? "" : "Mixed"
    }
}

struct StudioAlignment: View {
    let tiles: [PlayerTile]
    let change: ((inout PlayerTile) -> Void) -> Void

    var body: some View {
        EditorMenu(title: "Horizontal alignment", value: tiles.common { $0.align.rawValue.capitalized },
                   choices: TileAlign.allCases.map { $0.rawValue.capitalized }) { index in
            change { $0.align = TileAlign.allCases[index] }
        }
        let positions: [String?] = [nil, "start", "center", "end"]
        let names = ["Automatic", "Top", "Center", "Bottom"]
        EditorMenu(title: "Vertical alignment",
                   value: tiles.common { names[positions.firstIndex(of: $0.appearance.vAlign) ?? 0] },
                   choices: names) { index in
            change { $0.appearance.vAlign = positions[index] }
        }
    }
}

private struct StudioBatchButtons: View {
    let grid: PlayerGrid
    let buttons: [PlayerTile]
    let change: (PlayerGrid) -> Void
    @State private var keepCenter = false

    private var targets: [PlayerTile] { keepCenter ? buttons.filter { !$0.field.centerKey } : buttons }
    private var plain: [PlayerTile] { targets.filter { $0.keyArt == nil } }
    private var originals: [PlayerTile] { plain.filter { !$0.inheritsFinish(grid.playerSkin) } }

    private func update(_ items: [PlayerTile], _ apply: (inout PlayerTile) -> Void) {
        change(grid.styleItems(ids: Set(items.map(\.id)), change: apply))
    }

    private func color(_ label: String, tiles: [PlayerTile], path: WritableKeyPath<PlayerTile, String?>) -> some View {
        let values = Set(tiles.map { $0[keyPath: path] })
        return KeyColor(title: values.count > 1 ? label + " · Mixed" : label, value: Binding(
            get: { values.count == 1 ? (values.first ?? nil) : nil },
            set: { color in update(tiles) { $0[keyPath: path] = color } }
        ))
    }

    var body: some View {
        EditorProperties(title: "Buttons") {
            if buttons.contains(where: { $0.field.centerKey }) && buttons.contains(where: { !$0.field.centerKey }) {
                Toggle("Keep play / pause finish", isOn: $keepCenter)
            }
            StudioArtChoices(selected: targets.first?.keyArt, mixed: Set(targets.map(\.keyArt)).count > 1) { art in
                update(targets) { $0.keyArt = art }
            }
            if !plain.isEmpty {
                color("Key color", tiles: plain, path: \.appearance.buttonColor)
            }
            if plain.count < targets.count {
                Text("Choose Layout default to change a finished key’s color or shape.")
                    .font(.footnote).foregroundStyle(.secondary)
            }
            color("Icon color", tiles: targets, path: \.appearance.buttonIconColor)
            if originals.count < plain.count {
                Button("Customize playback buttons") {
                    update(plain) { if $0.inheritsFinish(grid.playerSkin) { $0.appearance.customKey = true } }
                }.listeningSecondary()
            }
            if !originals.isEmpty {
                let styles = DeckKeyStyle.allCases
                EditorMenu(title: "Button style", value: originals.common { $0.buttonStyle?.rawValue.editorName ?? "Follow player" },
                           choices: ["Follow player"] + styles.map { $0.rawValue.editorName }) { index in
                    update(originals) { $0.buttonStyle = index == 0 ? nil : styles[index - 1] }
                }
            }
        }
    }
}
#endif
