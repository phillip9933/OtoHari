import OtoHariCore

// Store only the keys chosen by the designer. Recompute availability whenever a
// layout changes, so a missing or locked component cannot be edited indirectly.
enum RemixOption: String, CaseIterable {
    case surface, card, keys, record, arm

    var title: String {
        switch self {
        case .surface: return "Background"
        case .card: return "Track card"
        case .keys: return "Playback buttons"
        case .record: return "Record artwork"
        case .arm: return "Tonearm motion"
        }
    }

    func locked(in grid: PlayerGrid) -> Bool {
        let locks = grid.playerSkin?.locks ?? []
        switch self {
        case .surface: return locks.contains(.background)
        case .keys: return locks.contains(.controls)
        case .arm, .record: return locks.contains(.media)
        case .card:
            if locks.contains(.card) { return true }
            guard let bounds = TrackCardBounds(grid.tiles) else { return false }
            return grid.tiles.contains { bounds.contains($0) && grid.locked($0.field) }
        }
    }

    func available(in grid: PlayerGrid) -> Bool {
        switch self {
        case .surface: return true
        case .card: return TrackCardBounds(grid.tiles) != nil
        case .keys:
            return grid.transportKeys.contains { !$0.individualKey && (!$0.field.centerKey || grid.playerSkin?.center == nil) }
        case .record, .arm:
            guard let art = grid.item(.artwork) else { return false }
            let media = grid.playerSkin?.media ?? .original
            return media == .realistic || (self == .record && media == .original && art.artwork.style == "turntable")
        }
    }
}

extension PlayerGrid {
    var exposedOptions: [String] {
        studio.remix ?? (playerSkin == nil ? [] : RemixOption.allCases.filter { $0.available(in: self) }.map(\.rawValue))
    }

    var listenerOptions: [RemixOption] {
        let exposed = exposedOptions
        return RemixOption.allCases.filter { exposed.contains($0.rawValue) && $0.available(in: self) && !$0.locked(in: self) }
    }

    func exposing(_ option: RemixOption, enabled: Bool) -> Self {
        guard option.available(in: self), !option.locked(in: self) else { return self }
        var next = self
        let names = Set(exposedOptions)
        next.studio.remix = LayoutStudio.remixOptions.filter { $0 == option.rawValue ? enabled : names.contains($0) }
        return next
    }
}

#if os(iOS)
import SwiftUI

struct LayoutRemix: View {
    @Environment(\.listeningColors) private var colors
    let grid: PlayerGrid
    let change: (PlayerGrid) -> Void
    @State private var designer = true

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Picker("Remix", selection: $designer) {
                Text("Designer").tag(true)
                Text("Listener").tag(false)
            }.pickerStyle(.segmented)
            if designer {
                Text("Choose what listeners can change from the layout library. Locked sections keep their settings.")
                    .foregroundStyle(colors.muted).font(.footnote)
                ForEach(RemixOption.allCases.filter { $0.available(in: grid) }, id: \.self) { option in
                    let locked = option.locked(in: grid)
                    Toggle(isOn: Binding(get: { !locked && grid.exposedOptions.contains(option.rawValue) },
                                         set: { change(grid.exposing(option, enabled: $0)) })) {
                        Text(option.title + (locked ? " · Locked" : ""))
                    }.disabled(locked).frame(minHeight: 44)
                }
                if grid.studio.remix != nil {
                    Button("Restore automatic choices") {
                        var next = grid
                        next.studio.remix = nil
                        change(next)
                    }.listeningSecondary()
                }
            } else {
                LayoutListenerControls(grid: grid, change: change)
            }
        }
    }
}

struct LayoutListenerControls: View {
    @Environment(\.listeningColors) private var colors
    let grid: PlayerGrid
    let change: (PlayerGrid) -> Void
    private var skin: PlayerSkin { grid.playerSkin ?? PlayerSkin() }

    private func value<T>(_ path: WritableKeyPath<PlayerSkin, T>) -> Binding<T> {
        Binding(get: { skin[keyPath: path] }, set: { selected in
            var next = grid
            var style = skin
            style[keyPath: path] = selected
            if style != skin { next.playerSkin = style; change(next) }
        })
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            if grid.listenerOptions.isEmpty {
                Text("Choose which controls to show in Designer.").font(.footnote).foregroundStyle(colors.muted)
            }
            ForEach(grid.listenerOptions, id: \.self) { option in
                if option != .arm { Text(option.title).font(.subheadline.weight(.medium)) }
                control(option)
            }
        }
    }

    @ViewBuilder private func control(_ option: RemixOption) -> some View {
        switch option {
        case .surface:
            PhoneSettingsChoice(label: option.title, options: PlayerSkin.Surface.allCases,
                                selection: Binding(get: { skin.surface }, set: { change(grid.selectSurface($0)) }),
                                name: { $0.rawValue.capitalized }, editorGrid: grid)
        case .keys:
            PhoneSettingsChoice(label: option.title, options: PlayerSkin.Keys.allCases, selection: value(\.keys),
                                name: { $0 == .original ? "As designed" : $0.rawValue.capitalized }, editorGrid: grid)
            if grid.transportKeys.contains(where: { $0.individualKey || ($0.field.centerKey && skin.center != nil) }) {
                Text("Buttons with individual finishes keep their look.").font(.footnote).foregroundStyle(colors.muted)
            }
        case .card:
            PhoneSettingsChoice(label: option.title, options: PlayerSkin.Card.allCases, selection: value(\.card),
                                name: { $0.title }, editorGrid: grid)
        case .record:
            if let art = grid.item(.artwork) {
                Picker(option.title, selection: Binding(get: { art.artwork.fullRecord }, set: { full in
                    var tile = art
                    tile.artwork.recordCoverage = full ? "full" : "label"
                    if let next = grid.putting(tile) { change(next) }
                })) {
                    Text("Full record").tag(true)
                    Text("Label only").tag(false)
                }.pickerStyle(.segmented)
            }
        case .arm:
            Toggle("Tonearm follows the song", isOn: Binding(get: { grid.studio.followArm }, set: { follows in
                var next = grid
                next.studio.followArm = follows
                change(next)
            })).frame(minHeight: 44)
        }
    }
}

struct PlayerButtonEditor: View {
    @Environment(\.listeningColors) private var colors
    let grid: PlayerGrid
    let change: (PlayerGrid) -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(grid.shortcuts.isEmpty ? "Use Add item to place a shortcut first." :
                "Choose an action for each shortcut. Buttons already on the player swap places.")
                .foregroundStyle(colors.muted).font(.footnote)
            ForEach(Array(grid.shortcuts.enumerated()), id: \.element.id) { index, tile in
                let field = tile.field
                let label = "Button " + String(index + 1)
                HStack {
                    Text(label).foregroundStyle(colors.muted)
                    Spacer()
                    if grid.locked(field) {
                        Text(field.title + " · Locked").foregroundStyle(colors.muted)
                    } else {
                        PhoneSettingsChoice(label: label, options: PlayerGrid.shortcutFields.filter {
                            grid.changingShortcut(from: field, to: $0) != nil
                        }, selection: Binding(get: { field }, set: { action in
                            if let next = grid.changingShortcut(from: field, to: action) { change(next) }
                        }), name: { $0.title }, editorGrid: grid)
                    }
                }.frame(minHeight: 44)
            }
        }
    }
}
#endif
