#if os(iOS)
import SwiftUI
import UIKit
import OtoHariCore
import OtoHariPlayback

private struct StableChoiceItem<Value: Hashable>: Equatable {
    let value: Value
    let title: String
    let palette: OtoHariCore.Palette?
}

// Native picker menus accept a label image, but discard arbitrary SwiftUI shapes.
@MainActor
func themeSwatch(_ palette: OtoHariCore.Palette) -> UIImage {
    let size = CGSize(width: 24, height: 24)
    let image = UIGraphicsImageRenderer(size: size).image { context in
        let shape = UIBezierPath(roundedRect: CGRect(origin: .zero, size: size), cornerRadius: 6)
        shape.addClip()
        for (index, value) in [palette.canvas, palette.raised, palette.text, palette.action].enumerated() {
            UIColor(ListeningColors.rgb(value)).setFill()
            context.fill(CGRect(x: CGFloat(index % 2) * 12, y: CGFloat(index / 2) * 12, width: 12, height: 12))
        }
        UIColor.secondaryLabel.withAlphaComponent(0.4).setStroke()
        shape.lineWidth = 2
        shape.stroke()
    }
    return image.withRenderingMode(.alwaysOriginal)
}

private struct StableChoiceMenu<Value: Hashable>: View, Equatable {
    let label: String
    let items: [StableChoiceItem<Value>]
    let selected: Value
    let selectedTitle: String
    let radius: CGFloat
    let filled: Bool
    let colors: ListeningColors
    let editorGrid: PlayerGrid?
    let select: (Value) -> Void

    static func == (lhs: Self, rhs: Self) -> Bool {
        lhs.label == rhs.label &&
        lhs.items == rhs.items &&
        lhs.selected == rhs.selected &&
        lhs.selectedTitle == rhs.selectedTitle &&
        lhs.radius == rhs.radius &&
        lhs.filled == rhs.filled &&
        lhs.colors == rhs.colors &&
        lhs.editorGrid == rhs.editorGrid
    }

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: radius)
        let binding = Binding(get: { selected }, set: { next in
            if next != selected { select(next) }
        })
        Menu {
            Picker(label, selection: binding) {
                ForEach(items, id: \.value) { item in
                    if let palette = item.palette {
                        Label { Text(item.title) } icon: {
                            Image(uiImage: themeSwatch(palette)).renderingMode(.original)
                        }.tag(item.value)
                    } else {
                        Text(item.title).tag(item.value)
                    }
                }
            }
        } label: {
            HStack(spacing: 8) {
                if let palette = items.first(where: { $0.value == selected })?.palette {
                    Image(uiImage: themeSwatch(palette)).renderingMode(.original).accessibilityHidden(true)
                }
                Text(selectedTitle).multilineTextAlignment(.leading).fixedSize(horizontal: false, vertical: true)
                Spacer(minLength: 0)
                Image(systemName: "chevron.up.chevron.down").font(.footnote.weight(.semibold))
                    .foregroundStyle(colors.accent).accessibilityHidden(true)
            }.padding(.horizontal, 12).frame(minHeight: 49)
                .foregroundStyle(colors.text).phoneSurface(colors.phoneRaised, in: shape, role: .toolbar, visible: filled)
                .contentShape(Rectangle())
        }.buttonStyle(.plain).accessibilityLabel(Text(label)).accessibilityValue(Text(selectedTitle))
    }
}

/// Shared menu field for phone settings, including VoiceOver's current value.
/// Equatable isolation prevents parent playback ticks from redrawing and flashing an open UIKit menu.
struct PhoneSettingsChoice<Value: Hashable>: View {
    @Environment(\.listeningColors) private var colors
    let label: String
    let options: [Value]
    @Binding var selection: Value
    let name: (Value) -> String
    var radius: CGFloat = 12
    var filled = true
    var palette: ((Value) -> OtoHariCore.Palette)? = nil
    // A value-based editor binding captures the entire draft. Refresh the
    // action after a sibling changes it, while still ignoring playback ticks.
    var editorGrid: PlayerGrid? = nil

    var body: some View {
        StableChoiceMenu(
            label: label,
            items: options.map { StableChoiceItem(value: $0, title: name($0), palette: palette?($0)) },
            selected: selection,
            selectedTitle: name(selection),
            radius: radius,
            filled: filled,
            colors: colors,
            editorGrid: editorGrid,
            select: { selection = $0 }
        ).equatable()
    }
}

struct PhoneLanguageSettings: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    @Binding var code: String

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(language[.language]).font(.largeTitle.bold()).tracking(-1)
                .foregroundStyle(colors.accent).accessibilityAddTraits(.isHeader)
                .padding(.bottom, 5)
            Text(language[.language]).foregroundStyle(colors.text)
            PhoneSettingsChoice(label: language[.language], options: [""] + AppLanguage.allCases.map(\.rawValue),
                                selection: $code, name: { AppLanguage(rawValue: $0)?.title ?? language[.deviceLanguage] })
        }
    }
}

@MainActor
struct PhoneLockScreenSettings: View {
    let player: LibraryPlayer
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    @Environment(\.scenePhase) private var phase
    @ObservedObject private var actions = WidgetActions.shared

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text(language[.lockScreen]).font(.largeTitle.bold()).tracking(-1)
                .foregroundStyle(colors.accent).accessibilityAddTraits(.isHeader)
            Toggle(language[.companionCard], isOn: Binding(
                get: { actions.showsPlaybackCard },
                set: { actions.setPlaybackCard($0, player: player) }
            ))
            .foregroundStyle(colors.text)
            .padding(14)
            .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            Text(language[.companionHelp]).font(.subheadline).foregroundStyle(colors.muted)
            if actions.showsPlaybackCard, phase == .active, actions.sink?.activitiesAllowed == false {
                Text(language[.playbackCardPermission]).font(.subheadline).foregroundStyle(colors.text)
            }
        }
    }
}

@MainActor
struct PhoneMiniSettings: View {
    @ObservedObject var prefs: PlaybackPreferences
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    @Environment(\.dynamicTypeSize) private var size

    private var shape: RoundedRectangle { RoundedRectangle(cornerRadius: CGFloat(prefs.theme.style?.corners ?? 12)) }
    private var divider: some View { Rectangle().fill(colors.line).frame(height: 1) }

    private func edit(_ change: (inout MiniLayout) -> Void) {
        var layout = prefs.mini
        change(&layout)
        prefs.setMini(layout)
    }

    private func toggle(_ label: InterfaceLabel, _ key: WritableKeyPath<MiniLayout, Bool>) -> some View {
        Toggle(language[label], isOn: Binding(get: { prefs.mini[keyPath: key] },
            set: { value in edit { $0[keyPath: key] = value } }))
            .toggleStyle(.switch).tint(colors.action).frame(minHeight: 48).padding(.horizontal, 10)
    }

    private func field<T: Hashable>(_ label: InterfaceLabel, _ options: [T], value: Binding<T>,
                                    name: @escaping (T) -> String) -> some View {
        let flow = size.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading, spacing: 6)) :
            AnyLayout(HStackLayout(spacing: 8))
        return flow {
            Text(language[label]).frame(maxWidth: .infinity, alignment: .leading)
                .fixedSize(horizontal: false, vertical: true)
            PhoneSettingsChoice(label: language[label], options: options, selection: value, name: name, filled: false)
                .frame(maxWidth: .infinity)
        }.padding(.horizontal, 10).padding(.vertical, 4)
    }

    private func buttonField(left: Bool) -> some View {
        let value = Binding(get: { left ? prefs.mini.before : prefs.mini.after }, set: { action in
            edit { $0.place(left: left, button: action) }
        })
        return field(left ? .miniBefore : .miniAfter, MiniButton.allCases, value: value) { action in
            switch action {
            case .none: return language[.miniNone]
            case .next: return language[.nextTrack]
            case .previous: return language[.previousTrack]
            case .queue: return language[.queue]
            }
        }
    }

    private var secondary: some View {
        let value = Binding(get: { prefs.mini.secondary }, set: { text in edit { $0.secondary = text } })
        return field(.miniSecondary, MiniText.allCases, value: value) { text in
            switch text {
            case .artist: return language[.miniArtist]
            case .album: return language[.miniAlbum]
            case .both: return language[.miniBoth]
            case .hidden: return language[.miniHidden]
            }
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text(language[.mini]).font(.largeTitle.bold()).tracking(-1)
                .foregroundStyle(colors.accent).accessibilityAddTraits(.isHeader)
            VStack(spacing: 0) {
                toggle(.miniCover, \.artwork)
                divider
                secondary
                divider
                toggle(.miniProgress, \.progress)
                divider
                buttonField(left: true)
                divider
                buttonField(left: false)
            }.phoneSurface(colors.surface, in: shape)
            Button { prefs.setMini(MiniLayout()) } label: {
                Text(language[.restoreMini]).font(.body.weight(.semibold))
                    .padding(.horizontal, 16).frame(minHeight: 44)
                    .phoneSurface(colors.raised, in: shape, role: .control)
            }.buttonStyle(.plain)
        }.foregroundStyle(colors.text)
    }
}
#endif
