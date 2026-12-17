#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariHome
import OtoHariPlayback

/// Restore a control even when the song changes while the full player is open.
enum PlayerOrigin: Hashable { case header, mini, expand, lyrics }

/// Secondary controls alongside the library or queue. Keep focus on the same
/// action when a toggle changes its label, including during a track change.
struct SplitPlayerActions: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    @ObservedObject var player: LibraryPlayer
    @ObservedObject var model: HomeModel
    let track: Track
    @Binding var playerOrigin: PlayerOrigin?
    let expand, lyrics, rate, more: () -> Void

    private enum Action: Hashable { case expand, lyrics, rate, shuffle, repeatMode, pin, more }
    @FocusState private var focused: Action?

    private var pinned: Bool {
        guard let album = track.albumPin else { return false }
        return model.layout.contains(album)
    }

    private func label(_ key: Action) -> String {
        switch key {
        case .expand: return language[.expandPlayer]
        case .lyrics: return language[.lyrics]
        case .rate: return language[.rateFavorite]
        case .shuffle: return language[player.upcomingOrder.shuffled ? .restoreOrder : .shuffleUpcoming]
        case .repeatMode: return [language[.repeatOff], language[.repeatOne], language[.repeatAll]][player.repeatMode]
        case .pin: return language[pinned ? .unpinAlbum : .pinAlbum]
        case .more: return language[.more]
        }
    }

    private func action(_ key: Action, _ symbol: String, active: Bool = false,
                        enabled: Bool = true, perform: @escaping () -> Void) -> some View {
        let selected = focused == key
        let diameter: CGFloat = television ? 78 : 44
        return Button(action: perform) {
            Image(systemName: symbol).font(.system(size: television ? 33 : 20, weight: .medium))
                .foregroundStyle(selected ? colors.onAction : active ? colors.accent : colors.text)
                .frame(width: diameter, height: diameter)
                .background(selected ? colors.action : colors.surface, in: Circle())
                .contentShape(Circle())
        }
        .buttonStyle(.plain)
        .focused($focused, equals: key)
        .opacity(enabled ? 1 : 0.4)
        .disabled(!enabled)
        .accessibilityIdentifier("split-player-\(key)")
        .accessibilityLabel(Text(label(key)))
        .accessibilityAddTraits(active ? .isSelected : [])
    }

    var body: some View {
        VStack(spacing: television ? 10 : 0) {
            HStack(spacing: television ? 16 : 4) {
                action(.expand, "arrow.up.right.and.arrow.down.left") {
                    if television { playerOrigin = .expand }
                    expand()
                }
                action(.lyrics, "mic") {
                    if television { playerOrigin = .lyrics }
                    lyrics()
                }
                action(.rate, "heart", perform: rate)
                action(.shuffle, "shuffle", active: player.upcomingOrder.shuffled,
                       enabled: player.upcomingOrder.canToggle(player.index), perform: player.toggleShuffle)
                if player.listeningAlong == nil {
                    action(.repeatMode, player.repeatMode == 1 ? "repeat.1" : "repeat", active: player.repeatMode != 0) {
                        player.repeatMode = (player.repeatMode + 1) % 3
                    }
                }
                if let album = track.albumPin, model.canPin {
                    action(.pin, pinned ? "pin.fill" : "pin", active: pinned) { model.toggle(album) }
                }
                action(.more, "ellipsis", perform: more)
            }
            #if os(tvOS)
            Text(focused.map(label) ?? " ").font(.caption).lineLimit(1)
                .foregroundStyle(colors.accent).accessibilityHidden(true)
            #endif
        }
        .task {
            guard television, let origin = playerOrigin, origin != .header else { return }
            focused = origin == .lyrics ? .lyrics : .expand
            playerOrigin = nil
        }
    }
}
#endif
