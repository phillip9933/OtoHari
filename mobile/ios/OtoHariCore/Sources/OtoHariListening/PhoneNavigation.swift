#if os(tvOS) || os(iOS)
import SwiftUI
#if os(iOS)
import UIKit
#endif
import OtoHariCore

struct AppGlyph: View {
    let name: String
    @MainActor private static let templates: NSCache<NSString, UIImage> = {
        let images = NSCache<NSString, UIImage>()
        images.countLimit = 80
        return images
    }()

    @MainActor private func image(_ key: String) -> UIImage? {
        if let vector = UIImage(named: key, in: .module, compatibleWith: nil) { return vector }
        // Bypass the catalog entirely for loose PNGs.
        if let cached = Self.templates.object(forKey: key as NSString) { return cached }
        guard let url = Bundle.module.url(forResource: key + "_template", withExtension: "png"),
              let bitmap = UIImage(contentsOfFile: url.path) else { return nil }
        Self.templates.setObject(bitmap, forKey: key as NSString)
        return bitmap
    }

    var body: some View {
        let icon = image("oh_" + name).map { Image(uiImage: $0) } ?? Image(systemName: "questionmark.square")
        icon.renderingMode(.template).resizable().scaledToFit().accessibilityHidden(true)
    }
}

extension DiscoverBlock {
    var shortcutGlyph: String {
        switch self {
        case .week: return "calendar_days"
        case .later: return "bookmark"
        case .past: return "clock_arrow_left"
        case .byEar: return "headphones"
        case .taste: return "heart"
        case .charts: return "chart_no_axes_combined"
        case .year: return "calendar_plus"
        case .requests: return "list_checks"
        case .settings: return "sliders_horizontal"
        case .playlist: return "list_music"
        default: return "compass"
        }
    }
}

extension LibraryBlock {
    var directoryGlyph: String {
        switch self {
        case .albums: return "disc_3"
        case .artists: return "users_round"
        case .tracks: return "eighth_note"
        case .playlists: return "list_music"
        case .genres: return "tags"
        case .favorites: return "heart"
        case .added: return "calendar_plus"
        case .played: return "clock_arrow_left"
        }
    }

}

extension ListeningColors {
    var phoneRaised: Color { raised == surface ? muted.opacity(0.15) : raised }
}

struct DirectoryLink: View {
    @Environment(\.listeningColors) private var colors
    let label: String
    let icon: String
    var category = false
    var subtitle: String? = nil
    var value: String? = nil
    var highlightValue = false
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 12) {
                if category {
                    AppGlyph(name: icon).frame(width: 23, height: 23).foregroundStyle(colors.accent)
                        .frame(width: 42, height: 42)
                        .phoneSurface(colors.phoneRaised, in: RoundedRectangle(cornerRadius: 12), role: .control)
                } else {
                    AppGlyph(name: icon).frame(width: 20, height: 20).foregroundStyle(colors.text)
                }
                VStack(alignment: .leading, spacing: 2) {
                    Text(label).font(category ? .headline : .body.weight(.medium)).foregroundStyle(colors.text)
                    if let subtitle { Text(subtitle).font(.caption).foregroundStyle(colors.muted) }
                }.padding(.vertical, subtitle == nil ? 0 : 8).multilineTextAlignment(.leading)
                Spacer(minLength: 8)
                if let value, !value.isEmpty {
                    Text(value)
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(highlightValue ? colors.accent : colors.muted)
                        .lineLimit(1)
                        .truncationMode(.tail)
                }
                AppGlyph(name: "chevron_right").frame(width: 17, height: 17).foregroundStyle(colors.muted)
            }.padding(.horizontal, 3).frame(minHeight: category ? 66 : 48).contentShape(Rectangle())
        }
        if category { Rectangle().fill(colors.line.opacity(0.38)).frame(height: 1) }
    }
}

struct LibrarySectionLabel: View {
    let title: String
    let block: LibraryBlock
    @Environment(\.listeningColors) private var colors
    var body: some View {
        #if os(tvOS)
        HStack { Text(title); Image(systemName: "chevron.right") }
            .font(.headline).frame(minHeight: 44)
        #else
        HStack(spacing: 10) {
            AppGlyph(name: block.directoryGlyph).frame(width: 21, height: 21).foregroundStyle(colors.accent)
            Text(title).font(.headline).foregroundStyle(colors.text)
            Spacer()
            AppGlyph(name: "chevron_right").frame(width: 20, height: 20).foregroundStyle(colors.muted)
        }.frame(minHeight: 48).contentShape(Rectangle())
        #endif
    }
}

struct PageAction: View {
    @Environment(\.listeningColors) private var colors
    let label: String
    let icon: String
    let action: () -> Void

    var body: some View {
        #if os(tvOS)
        Button(label, action: action)
        #else
        Button(action: action) {
            AppGlyph(name: icon).frame(width: 22, height: 22)
                .foregroundStyle(colors.text)
                .frame(width: 44, height: 44)
                .phoneSurface(colors.phoneRaised, in: Circle(), role: .control)
                .frame(width: 48, height: 48).contentShape(Rectangle())
        }.buttonStyle(.plain).accessibilityLabel(Text(label))
        #endif
    }
}

struct LibraryShortcut: View {
    @Environment(\.listeningColors) private var colors
    let label: String
    let icon: String
    let action: () -> Void

    var body: some View {
        #if os(tvOS)
        Button(label, action: action)
        #else
        Button(action: action) {
            HStack(spacing: 8) {
                AppGlyph(name: icon).frame(width: 19, height: 19).foregroundStyle(colors.accent)
                Text(label).font(.subheadline.weight(.semibold)).foregroundStyle(colors.text)
                    .multilineTextAlignment(.leading)
            }.padding(.horizontal, 10).frame(maxWidth: .infinity, minHeight: 48, alignment: .leading)
                .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
        }.buttonStyle(.plain)
        #endif
    }
}

#if os(iOS)
struct PhonePageTitle: View {
    @Environment(\.listeningColors) private var colors
    @Environment(\.horizontalSizeClass) private var widthClass
    @Environment(\.verticalSizeClass) private var heightClass
    let title: String

    init(_ title: String) { self.title = title }

    var body: some View {
        Text(title)
            .font(heightClass == .compact ? .headline : (widthClass == .regular ? Font.largeTitle : Font.title2).bold())
            .foregroundStyle(colors.heading)
            .lineLimit(2)
            .minimumScaleFactor(0.85)
            .accessibilityAddTraits(.isHeader)
    }
}

struct PhoneHeader: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    let offline: Bool
    var tablet = false
    let settings: () -> Void

    var body: some View {
        HStack(spacing: 8) {
            if !tablet {
                AppGlyph(name: "symbol").frame(width: 54, height: 34).foregroundStyle(colors.accent)
                    .accessibilityElement(children: .ignore).accessibilityLabel("OtoHari")
            }
            PhonePageTitle(language[.home])
            if offline {
                Text(language[.offline]).font(.caption.weight(.medium)).foregroundStyle(colors.accent)
                    .padding(.horizontal, 10).padding(.vertical, 5)
                    .background(colors.accent.opacity(0.12), in: Capsule())
            }
            Spacer(minLength: 8)
            if !tablet {
                PageAction(label: language[.settings], icon: "menu", action: settings)
                    .layoutPriority(1)
            }
        }.frame(maxWidth: .infinity)
    }
}

struct PhoneDock<Controls: View>: ViewModifier {
    @Environment(\.phoneAppearance) private var appearance
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    let controls: Controls
    var inset: CGFloat = 0
    @State private var dockHeight: CGFloat = 0
    @State private var keyboardOpen = false

    private var translucentOverlay: Bool {
        appearance.floating || (!reduceTransparency && appearance.surface != .solid)
    }

    private var reserve: CGFloat {
        guard !keyboardOpen, dockHeight > 0 else { return 0 }
        let gap: CGFloat = appearance.floating ? 8 : 4
        return max(0, dockHeight - inset + gap)
    }

    func body(content: Content) -> some View {
        ZStack(alignment: .bottom) {
            if translucentOverlay {
                // Scroll views pass behind the dock via safeAreaInset while keeping the last row reachable.
                content
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                    .padding(.bottom, !keyboardOpen && dockHeight > 0 ? -inset : 0)
                    .safeAreaInset(edge: .bottom, spacing: 0) {
                        if reserve > 0 {
                            Color.clear.frame(height: reserve)
                        }
                    }
            } else {
                content
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                    .clipped()
                    .padding(.bottom, reserve)
            }
            VStack(spacing: 0) {
                Spacer(minLength: 0)
                VStack(spacing: 0) {
                    controls
                }
                .background(GeometryReader { proxy in
                    Color.clear
                        .onAppear { dockHeight = proxy.size.height }
                        .onChange(of: proxy.size.height) { dockHeight = $0 }
                })
            }
            .ignoresSafeArea(.keyboard, edges: .bottom)
            .padding(.horizontal, appearance.floating ? 0 : -inset)
            .padding(.bottom, -inset)
        }
        .onReceive(NotificationCenter.default.publisher(for: UIResponder.keyboardWillShowNotification)) { _ in
            keyboardOpen = true
        }
        .onReceive(NotificationCenter.default.publisher(for: UIResponder.keyboardWillHideNotification)) { _ in
            keyboardOpen = false
        }
    }
}

struct PhoneNavigation: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    @Environment(\.phoneAppearance) private var appearance
    @Environment(\.dynamicTypeSize) private var textSize
    @Environment(\.displayScale) private var displayScale
    let tab: Destination?
    let offline: Bool
    let downloads: Bool
    let corners: CGFloat
    let requests: () -> Void
    let settings: () -> Void
    let go: (Destination) -> Void
    @State private var offlineNotice = false

    struct Item: Identifiable {
        let id: String
        let label: InterfaceLabel
        let icon: String
        let route: Destination?
    }

    static let options = [
        Item(id: "home", label: .home, icon: "house", route: .home),
        Item(id: "library", label: .library, icon: "library_big", route: .collection),
        Item(id: "search", label: .search, icon: "search", route: .all),
        Item(id: "discover", label: .discover, icon: "compass", route: .discover),
        Item(id: "requests", label: .requests, icon: "list_checks", route: nil),
        Item(id: "playlists", label: .navPlaylists, icon: "list_music", route: .playlists),
        Item(id: "artists", label: .navArtists, icon: "users_round", route: .artists),
        Item(id: "albums", label: .navAlbums, icon: "disc_3", route: .albums),
        Item(id: "tracks", label: .navTracks, icon: "eighth_note", route: .tracks),
        Item(id: "genres", label: .navGenres, icon: "tags", route: .genres),
        Item(id: "offline", label: .navOffline, icon: "download", route: .downloads),
        Item(id: "settings", label: .settings, icon: "menu", route: nil)
    ]

    static func item(_ id: String) -> Item? {
        if id == "queue" { return Item(id: id, label: .queue, icon: "list_music", route: .queue) }
        return options.first { $0.id == id }
    }

    // Settings shortcuts are independent of the visible bar, even when every tab is hidden.
    static func items(offline: Bool) -> [Item] {
        let ids = offline ? ["home", "library", "search", "offline", "queue"] : InterfaceAppearance.defaultTabs
        return ids.compactMap(item)
    }

    static func swipeTabs(for appearance: InterfaceAppearance, offline: Bool, downloads: Bool) -> [Item] {
        appearance.visibleTabs(offlineOnly: offline, downloads: downloads)
            .compactMap(item)
            .filter { !offline || ($0.id != "requests" && $0.id != "discover") }
    }

    static func activeID(for tab: Destination?, visible: [Item]) -> String? {
        guard let tab else { return "requests" }
        if let exact = visible.first(where: { $0.route == tab }) { return exact.id }
        switch tab {
        case .added, .albums, .artists, .genres, .tracks, .playlists, .favorites, .downloads:
            return visible.contains(where: { $0.id == "library" }) ? "library" : nil
        default: return nil
        }
    }

    private func activeID(_ visible: [Item]) -> String? {
        Self.activeID(for: tab, visible: visible)
    }

    var body: some View {
        let tabs = appearance.visibleTabs(offlineOnly: offline, downloads: downloads).compactMap(Self.item)
        if !tabs.isEmpty {
            let active = activeID(tabs)
            let floating = appearance.floating
            // Preserve the content viewport at accessibility sizes. Only wrap
            // when even a row of 44-point icon buttons would be too narrow.
            ViewThatFits(in: .horizontal) {
                if !textSize.isAccessibilitySize {
                    line(tabs[...], active: active, captions: true)
                }
                line(tabs[...], active: active, captions: false)
                let split = (tabs.count + 1) / 2
                VStack(spacing: 2) {
                    line(tabs.prefix(split), active: active, captions: false)
                    if split < tabs.count { line(tabs.dropFirst(split), active: active, captions: false) }
                }
            }.padding(.top, floating ? 6 : 3)
            .padding(.horizontal, floating ? 6 : 4)
            .padding(.bottom, floating ? 6 : 1)
            .phoneSurface(colors.raised, in: RoundedRectangle(cornerRadius: floating ? corners + 10 : 0),
                          role: .dock, extendBelow: !floating)
            .overlay(alignment: .top) {
                if !floating {
                    Rectangle()
                        .fill(colors.line.opacity(0.65))
                        .frame(height: 1 / max(1, displayScale))
                        .allowsHitTesting(false)
                }
            }
            .preserveHorizontalScroll()
            .alert(language[.offline], isPresented: $offlineNotice) {
                Button(language[.close], role: .cancel) {}
            } message: { Text(language[.onlineRequired]) }
            .shadow(color: floating ? .black.opacity(0.16) : .clear, radius: 6, y: 3)
        }
    }

    private func line(_ tabs: ArraySlice<Item>, active: String?, captions: Bool) -> some View {
        let floating = appearance.floating
        let iconSide: CGFloat = captions ? (floating ? 21 : 19) : (floating ? 26 : 24)
        return HStack(spacing: 2) {
            ForEach(tabs) { item in
                let selected = item.id == active
                Button {
                    if offline && (item.id == "requests" || item.id == "discover") { offlineNotice = true }
                    else if let route = item.route { go(route) }
                    else if item.id == "settings" { settings() }
                    else { requests() }
                } label: {
                    VStack(spacing: floating ? 3 : 2) {
                        AppGlyph(name: item.icon).frame(width: iconSide, height: iconSide)
                        if captions {
                            Text(language[item.label]).font(.caption2.weight(selected ? .bold : .semibold))
                                .lineLimit(2).minimumScaleFactor(0.82)
                        }
                    }.padding(.top, floating ? 4 : 3).padding(.bottom, floating ? 8 : 4)
                        .frame(minWidth: 44, maxWidth: .infinity, minHeight: floating ? 50 : 44)
                        .foregroundStyle(selected ? colors.onAction : (appearance.surface == .solid ? colors.muted : colors.text))
                        .background(selected ? colors.action : Color.clear,
                                    in: RoundedRectangle(cornerRadius: floating ? corners + 5 : min(corners * 0.65, 8)))
                        .overlay(alignment: .bottom) {
                            if selected {
                                Capsule().fill(colors.onAction).frame(width: 15, height: 2)
                                    .padding(.bottom, floating ? 3 : 2).accessibilityHidden(true)
                            }
                        }
                        .contentShape(Rectangle())
                }
                .accessibilityLabel(Text(language[item.label]))
                .accessibilityShowsLargeContentViewer { Text(language[item.label]) }
                .accessibilityAddTraits(selected ? .isSelected : [])
            }
        }.buttonStyle(.plain)
    }
}
#endif
#endif
