#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore

struct StudioLabelControls: View {
    @Binding var tile: PlayerTile
    private var textOnly: Bool { tile.field.button && tile.appearance.glyph == "none" }
    private var visible: Bool { tile.appearance.showLabel == true || textOnly }
    private var glyph: String { tile.playIcon ? "play" : tile.appearance.glyph ?? "default" }

    var body: some View {
        Toggle("Show label", isOn: Binding(get: { visible }, set: { enabled in
            tile.appearance.showLabel = enabled
            if !enabled && textOnly { tile.appearance.glyph = nil }
        }))
        if visible {
            TextField(tile.displayTitle, text: Binding(get: { tile.appearance.labelName ?? "" }, set: { name in
                if name.utf16.count <= 64 {
                    tile.appearance.labelName = name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? nil : name
                }
            }))
            .accessibilityLabel("Label")
            if !textOnly {
                AppearanceChoices(title: "Label position", options: ["above", "below"], value: $tile.appearance.labelPosition)
            }
        }
        if tile.field.canChooseIcon {
            let options = TileAppearance.glyphs
            EditorMenu(title: "Icon", value: glyph.editorName, choices: options.map(\.editorName)) { index in
                let name = options[index]
                let play = name == "play" && tile.field.centerKey
                tile.playIcon = play
                tile.appearance.glyph = name == "default" || play ? nil : name
                if name == "none" && tile.field.button { tile.appearance.showLabel = true }
            }
            if tile.field.metadata && glyph != "default" && glyph != "none" {
                StudioIconSize(tile: $tile, size: 18)
            }
        }
        if tile.field == .transport { Toggle("Outline play icon", isOn: $tile.playIcon) }
    }
}

private struct StudioIconSize: View {
    @Binding var tile: PlayerTile
    let size: Int

    var body: some View {
        EditorDoubleSlider(title: tile.field == .rating ? "Star size" : "Icon size", value: Binding(
            get: { Double(tile.iconSize ?? size) }, set: { tile.iconSize = Int($0.rounded()) }
        ), range: 12...64, step: 1, formatted: { "\(Int($0)) pt" },
                           reset: tile.iconSize == nil ? nil : { tile.iconSize = nil })
    }
}

struct StudioButtonControls: View {
    @Binding var tile: PlayerTile
    let grid: PlayerGrid
    private var inherits: Bool { tile.inheritsFinish(grid.playerSkin) }
    private var onDisplay: Bool { TrackDisplay(grid.tiles, skin: grid.playerSkin)?.contains(tile) == true }
    private var canStyle: Bool { !onDisplay && !inherits }

    var body: some View {
        EditorProperties(title: "Icon & label") {
            StudioLabelControls(tile: $tile)
        }
        if onDisplay {
            Text("This button matches the LCD card. Change the card finish in Style to edit it separately.")
                .font(.footnote).foregroundStyle(.secondary)
        } else {
            finish
            if !inherits && tile.keyArt == nil {
                CollapsibleEditorSection(title: "Button style", initiallyExpanded: false,
                                         summary: tile.buttonStyle?.rawValue.editorName ?? "Follow player") {
                    #if os(tvOS)
                    DeckKeyControls(tile: $tile)
                    #else
                    StudioKeyChoices(tile: $tile)
                    #endif
                    AppearanceChoices(title: "Key shape", options: ["vertical", "horizontal"],
                                      value: $tile.appearance.buttonOrientation)
                }
            }
        }
        if canStyle || tile.appearance.glyph != "none" {
            CollapsibleEditorSection(title: "Details", initiallyExpanded: false,
                                     summary: canStyle ? "Sizing & colors" : "Icon sizing") {
                if tile.appearance.glyph != "none" {
                    AppearanceChoices(title: "Icon sizing", options: ["fixed", "fill"], value: $tile.appearance.iconMode)
                    if tile.appearance.iconMode != "fill" {
                        StudioIconSize(tile: $tile, size: tile.field.centerKey ? 28 : 24)
                    }
                }
                if canStyle {
                    if tile.keyArt == nil { KeyColor(title: "Key color", value: $tile.appearance.buttonColor) }
                    if tile.appearance.glyph != "none" {
                        KeyColor(title: "Icon color", value: $tile.appearance.buttonIconColor)
                    }
                }
            }
        }
    }

    @ViewBuilder private var finish: some View {
        if inherits, let skin = grid.playerSkin {
            Text("Using playback finish · " + skin.face(for: tile).rawValue.editorName)
                .font(.footnote).foregroundStyle(.secondary)
            Button("Customize this button") { tile.appearance.customKey = true }.listeningSecondary()
        } else if tile.field.skinLayer == .controls && tile.individualKey && grid.playerSkin != nil {
            Button("Match playback") {
                tile.keyArt = nil
                tile.appearance.customKey = false
                tile.appearance.buttonColor = nil
                tile.appearance.buttonIconColor = nil
            }.listeningSecondary()
        }
        StudioArtChoices(selected: tile.keyArt) { tile.keyArt = $0 }
    }
}

struct StudioCurveControls: View {
    @Binding var tile: PlayerTile
    let grid: PlayerGrid

    private var available: [String?] {
        let positions: [String?] = [nil, "above", "below"]
        return positions.filter { side in
            side == nil || !grid.tiles.contains { $0.id != tile.id && $0.rim == side }
        }
    }

    private var mode: String {
        if tile.rim != nil { return "On artwork" }
        let angle = tile.curveAngle ?? 0
        if abs(angle) < 1 { return "Straight" }
        return angle > 0 ? "Arch" : "Bowl"
    }

    var body: some View {
        EditorMenu(title: "Text curve", value: mode, choices: ["Straight", "Arch", "Bowl"]) { i in
            tile.rim = nil
            tile.curveAngle = i == 0 ? nil : (i == 1 ? 90 : -90)
            tile.curveRadius = nil
            if i != 0 { tile.appearance.textOrientation = nil }
        }
        if grid.item(.artwork) != nil {
            let sides = available
            EditorMenu(title: "Follow artwork edge", value: tile.rim?.capitalized ?? "Off",
                       choices: sides.map { $0?.capitalized ?? "Off" }) { i in
                tile.rim = sides[i]
            }
            if tile.rim != nil {
                Text("Moves with the artwork. Choose Off to return to this text’s grid position.")
                    .font(.footnote).foregroundStyle(.secondary)
                let angle = abs(tile.curveAngle ?? 0)
                EditorDoubleSlider(title: "Arc length", value: Binding(
                    get: { angle < 1 ? 110 : angle }, set: { tile.curveAngle = $0 }
                ), range: 1...180, step: 1, formatted: { "\(Int($0.rounded()))°" })
                EditorDoubleSlider(title: "Distance from center", value: Binding(
                    get: { min(1, tile.curveRadius ?? 1) }, set: { tile.curveRadius = $0 }
                ), range: 0.6...1, step: 0.01, formatted: { "\(Int(($0 * 100).rounded()))%" })
            }
        }
    }
}
#endif
