#if os(iOS)
import SwiftUI
import OtoHariCore

extension AdaptiveLayoutMetrics {
    init(horizontalSizeClass: UserInterfaceSizeClass?, size: CGSize, television: Bool = false) {
        self.init(
            regularWidth: horizontalSizeClass == .regular,
            width: Double(size.width),
            height: Double(size.height),
            television: television
        )
    }
}

/// Persistent tablet sidebar / icon rail that collapses between 220pt and 72pt.
struct TabletNavigationRail: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    @Environment(\.phoneAppearance) private var appearance
    @Environment(\.displayScale) private var displayScale

    let tab: Destination?
    let offline: Bool
    let downloads: Bool
    let corners: CGFloat
    @Binding var collapsed: Bool
    let requests: () -> Void
    let settings: () -> Void
    let go: (Destination) -> Void

    @State private var offlineNotice = false

    private var railWidth: CGFloat {
        CGFloat(collapsed ? AdaptiveLayoutMetrics.compactRailWidth : AdaptiveLayoutMetrics.expandedSidebarWidth)
    }

    private var pillRadius: CGFloat {
        min(corners * 0.75, 12)
    }

    var body: some View {
        let tabs = appearance.visibleTabs(offlineOnly: offline, downloads: downloads)
            .compactMap(PhoneNavigation.item)
            .filter { $0.id != "settings" }
        let active = PhoneNavigation.activeID(for: tab, visible: tabs)

        VStack(alignment: collapsed ? .center : .leading, spacing: 8) {
            brandHeader
            ScrollView(.vertical, showsIndicators: false) {
                VStack(alignment: collapsed ? .center : .leading, spacing: 4) {
                    ForEach(tabs) { item in
                        destinationButton(item, selected: item.id == active)
                    }
                }
            }
            Spacer(minLength: 0)
            Rectangle()
                .fill(colors.line.opacity(0.45))
                .frame(height: 1 / max(1, displayScale))
                .padding(.vertical, 4)
            collapseToggleButton
            settingsButton
        }
        .padding(.horizontal, collapsed ? 12 : 14)
        .padding(.vertical, 14)
        .frame(width: railWidth)
        .frame(maxHeight: .infinity, alignment: .top)
        .phoneSurface(colors.raised, in: Rectangle(), role: .dock, extendBelow: true)
        .overlay(alignment: .trailing) {
            Rectangle()
                .fill(colors.line.opacity(0.65))
                .frame(width: 1 / max(1, displayScale))
                .ignoresSafeArea(.container, edges: [.top, .bottom])
                .allowsHitTesting(false)
        }
        .alert(language[.offline], isPresented: $offlineNotice) {
            Button(language[.close], role: .cancel) {}
        } message: {
            Text(language[.onlineRequired])
        }
    }

    private var brandHeader: some View {
        HStack(spacing: 10) {
            AppGlyph(name: "symbol")
                .frame(width: collapsed ? 40 : 46, height: collapsed ? 26 : 30)
                .foregroundStyle(colors.accent)
                .accessibilityElement(children: .ignore)
                .accessibilityLabel("OtoHari")
            if !collapsed {
                Spacer(minLength: 0)
            }
        }
        .frame(maxWidth: .infinity, minHeight: 44, alignment: collapsed ? .center : .leading)
        .padding(.horizontal, collapsed ? 0 : 8)
    }

    private func destinationButton(_ item: PhoneNavigation.Item, selected: Bool) -> some View {
        Button {
            if offline && (item.id == "requests" || item.id == "discover") {
                offlineNotice = true
            } else if let route = item.route {
                go(route)
            } else if item.id == "settings" {
                settings()
            } else {
                requests()
            }
        } label: {
            railItemLabel(
                title: language[item.label],
                icon: item.icon,
                selected: selected,
                tint: selected ? colors.onAction : (appearance.surface == .solid ? colors.muted : colors.text)
            )
            .background(
                selected ? colors.action : Color.clear,
                in: RoundedRectangle(cornerRadius: pillRadius)
            )
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text(language[item.label]))
        .accessibilityAddTraits(selected ? .isSelected : [])
    }

    private var collapseToggleButton: some View {
        Button {
            withAnimation(.easeInOut(duration: 0.2)) {
                collapsed.toggle()
            }
        } label: {
            railItemLabel(
                title: collapsed ? "Expand sidebar" : "Collapse sidebar",
                icon: collapsed ? "chevron_right" : "chevron_left",
                selected: false,
                tint: colors.muted
            )
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text(collapsed ? "Expand sidebar" : "Collapse sidebar"))
    }

    private var settingsButton: some View {
        Button(action: settings) {
            railItemLabel(
                title: language[.settings],
                icon: "menu",
                selected: false,
                tint: colors.text
            )
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text(language[.settings]))
    }

    @ViewBuilder
    private func railItemLabel(title: String, icon: String, selected: Bool, tint: Color) -> some View {
        if collapsed {
            AppGlyph(name: icon)
                .frame(width: 22, height: 22)
                .frame(width: 48, height: 46)
                .foregroundStyle(tint)
        } else {
            HStack(spacing: 12) {
                AppGlyph(name: icon)
                    .frame(width: 21, height: 21)
                Text(title)
                    .font(.subheadline.weight(selected ? .bold : .semibold))
                    .lineLimit(1)
                    .minimumScaleFactor(0.82)
                Spacer(minLength: 0)
            }
            .padding(.horizontal, 12)
            .frame(maxWidth: .infinity, minHeight: 46, alignment: .leading)
            .foregroundStyle(tint)
        }
    }
}

/// Wide-landscape (>= 1024pt) split right-hand Now Playing / Queue panel.
struct TabletSplitPlayerPanel<PlayerContent: View, QueueContent: View>: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    @Environment(\.displayScale) private var displayScale

    let panelWidth: CGFloat
    @ViewBuilder let playerContent: (CGSize) -> PlayerContent
    @ViewBuilder let queueContent: () -> QueueContent

    @State private var mode: Mode = .playing

    private enum Mode: String, CaseIterable {
        case playing, queue
    }

    var body: some View {
        HStack(spacing: 0) {
            Rectangle()
                .fill(colors.line.opacity(0.45))
                .frame(width: 1 / max(1, displayScale))
                .allowsHitTesting(false)
            VStack(spacing: 12) {
                Picker("", selection: $mode) {
                    Text(language[.nowPlaying]).tag(Mode.playing)
                    Text(language[.queue]).tag(Mode.queue)
                }
                .pickerStyle(.segmented)
                .labelsHidden()
                .padding(.horizontal, 12)
                .padding(.top, 4)

                Group {
                    switch mode {
                    case .playing:
                        GeometryReader { panel in
                            playerContent(panel.size)
                        }
                    case .queue:
                        queueContent()
                            .padding(.horizontal, 8)
                    }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
            .padding(.leading, 8)
            .frame(width: panelWidth)
        }
        .frame(maxHeight: .infinity)
    }
}
#endif
