#if os(iOS)
import SwiftUI
import UIKit
import OtoHariCore
import OtoHariPlayback

@MainActor
struct PhoneNavigationSettings: View {
    @ObservedObject var prefs: PlaybackPreferences
    let downloads: Bool
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    @Environment(\.dynamicTypeSize) private var typeSize

    private var appearance: InterfaceAppearance { prefs.interfaceAppearance }
    private var shape: RoundedRectangle { RoundedRectangle(cornerRadius: CGFloat(prefs.theme.style?.corners ?? 12)) }

    // A temporary loss of downloads must not remove a saved tab or hide the ability to unpin it.
    private var rows: [PhoneNavigation.Item] {
        let pinned = appearance.tabs.compactMap(PhoneNavigation.item)
        return pinned + PhoneNavigation.options.filter { option in
            !appearance.tabs.contains(option.id) && (option.id != "offline" || downloads)
        }
    }

    private func change(_ edit: (inout InterfaceAppearance) -> Void) {
        var next = appearance
        edit(&next)
        if next != appearance || prefs.needsInterfaceImport { prefs.setInterface(next) }
    }

    private func startTitle(_ screen: StartScreen) -> String {
        switch screen {
        case .automatic: return language[.automatic]
        case .home: return language[.home]
        case .library: return language[.library]
        case .player: return language[.nowPlaying]
        case .discover: return language[.discover]
        }
    }

    private var start: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(language[.start])
            PhoneSettingsChoice(label: language[.start], options: StartScreen.allCases,
                                selection: Binding(get: { prefs.startScreen }, set: prefs.setStartScreen),
                                name: startTitle, radius: CGFloat(prefs.theme.style?.corners ?? 12))
            if prefs.startScreen == .automatic {
                Text(language[.automaticOpening]).foregroundStyle(colors.muted)
            } else if prefs.startScreen == .player {
                Text(language[.playerOpening]).foregroundStyle(colors.muted)
            }
        }
    }

    private func position(_ floating: Bool) -> some View {
        let selected = appearance.floating == floating
        return Button { change { $0.floating = floating } } label: {
            Text(floating ? language[.floating] : language[.docked])
                .font(.subheadline.weight(.semibold))
                .frame(maxWidth: .infinity, minHeight: 44)
                .foregroundStyle(selected ? colors.onAction : colors.text)
                .phoneSurface(colors.action, in: Capsule(style: .continuous), role: .action, visible: selected)
                .contentShape(Rectangle())
        }.buttonStyle(.plain).accessibilityAddTraits(selected ? .isSelected : [])
    }

    private func arrow(_ item: PhoneNavigation.Item, _ index: Int, step: Int) -> some View {
        let enabled = appearance.tabs.indices.contains(index + step)
        let label = step < 0 ? language[.moveUp] : language[.moveDown]
        return Button {
            change { $0.moveTab(item.id, step: step) }
        } label: {
            Image(systemName: step < 0 ? "arrow.up" : "arrow.down")
                .font(.body).foregroundStyle(colors.text)
                .frame(width: 44, height: 44).contentShape(Rectangle())
        }.buttonStyle(.plain).disabled(!enabled).opacity(enabled ? 1 : 0.4)
            .accessibilityLabel(Text(label + " · " + language[item.label]))
    }

    private func row(_ item: PhoneNavigation.Item) -> some View {
        let index = appearance.tabs.firstIndex(of: item.id)
        let full = appearance.tabs.count >= InterfaceAppearance.maxTabs
        let stack = typeSize.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .trailing, spacing: 0)) :
            AnyLayout(HStackLayout(spacing: 2))
        return stack {
            Toggle(isOn: Binding(get: { appearance.tabs.contains(item.id) }, set: { enabled in
                change { $0.pinTab(item.id, enabled: enabled) }
            })) {
                HStack(spacing: 8) {
                    PhoneChromeIcon(name: item.icon, side: 19)
                    Text(language[item.label]).fixedSize(horizontal: false, vertical: true)
                }
            }.toggleStyle(.switch).tint(colors.action).frame(minHeight: 46)
                .disabled(index == nil && full)
            if let index {
                HStack(spacing: 0) {
                    arrow(item, index, step: -1)
                    arrow(item, index, step: 1)
                }
            }
        }.padding(.horizontal, 8)
    }

    var body: some View {
        let ordered = rows
        VStack(alignment: .leading, spacing: 12) {
            Text(language[.navigationStart]).font(.largeTitle.bold()).tracking(-1)
                .foregroundStyle(colors.accent).accessibilityAddTraits(.isHeader)
            start
            Text(language[.navigationBar]).font(.headline).foregroundStyle(colors.accent)
                .accessibilityAddTraits(.isHeader).padding(.top, 12)
            if typeSize.isAccessibilitySize {
                VStack(spacing: 4) {
                    position(false)
                    position(true)
                }
            } else {
                Picker(language[.navigationBar], selection: Binding(
                    get: { appearance.floating },
                    set: { value in change { $0.floating = value } }
                )) {
                    Text(language[.docked]).tag(false)
                    Text(language[.floating]).tag(true)
                }
                .pickerStyle(.segmented)
                .frame(minHeight: 44)
            }
            #if compiler(>=6.0)
            if #available(iOS 18.0, *), appearance.floating, UIDevice.current.userInterfaceIdiom == .phone {
                Toggle(language[.minimizeOnScroll], isOn: Binding(
                    get: { appearance.minimizeOnScroll },
                    set: { value in change { $0.minimizeOnScroll = value } }
                )).tint(colors.action).frame(minHeight: 44)
                    .accessibilityIdentifier("phone-minimize-dock")
            }
            #endif
            Text(language[.navigationHint]).foregroundStyle(colors.muted)
            VStack(spacing: 0) {
                ForEach(ordered) { item in
                    if item.id != ordered.first?.id { Rectangle().fill(colors.line).frame(height: 1) }
                    row(item)
                }
            }.phoneSurface(colors.surface, in: shape)
            Button {
                change { $0.resetNavigation(floating: true) }
                prefs.setStartScreen(.automatic)
            } label: {
                Text(language[.restoreNavigation]).font(.body.weight(.semibold))
                    .padding(.horizontal, 16).frame(minHeight: 44)
                    .phoneSurface(colors.raised, in: shape, role: .control)
            }.buttonStyle(.plain)
        }.foregroundStyle(colors.text)
    }
}
#endif
