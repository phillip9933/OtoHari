#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

struct MiniPlayer: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var uiColors
    let session: DroppedNeedle.LibrarySession
    @ObservedObject var player: LibraryPlayer
    @ObservedObject var prefs: PlaybackPreferences
    let expand: () -> Void
    @Binding var quickQueue: Bool
    @Binding var playerOrigin: PlayerOrigin?
    @FocusState private var trackFocused: Bool
    @FocusState private var queueFocused: Bool

    var body: some View {
        if let track = player.current {
            let layout = prefs.mini
            let subtitle = if !television && player.reconnecting {
                "Reconnecting…"
            } else if player.stationStatus?.phase == .loading && player.canRequestStationNext {
                language[.loadingSongs]
            } else {
                layout.secondary.display(artist: track.artistName, album: track.albumTitle)
            }
            let radius: CGFloat = television ? 16 : CGFloat(prefs.theme.style?.corners ?? 12)
            VStack(spacing: 4) {
                HStack(spacing: television ? 32 : 0) {
                    Button(action: expand) {
                        HStack(spacing: television ? 20 : 12) {
                            if layout.artwork {
                                AlbumThumbnail(session: session, id: track.artworkKey, side: television ? 84 : 46,
                                               currentPlayer: player)
                            }
                            VStack(alignment: .leading, spacing: 2) {
                                Text(track.title).font(television ? .headline : .callout.bold())
                                if !subtitle.isEmpty {
                                    if television { Text(subtitle).font(.caption).foregroundStyle(.secondary) }
                                    else { Text(subtitle).font(.footnote) }
                                }
                            }.lineLimit(1).frame(maxWidth: .infinity, alignment: .leading)
                        }.padding(.trailing, television ? 0 : 6).frame(minHeight: 44).contentShape(Rectangle())
                    }
                    .focused($trackFocused)
                    .task {
                        guard television, let origin = playerOrigin, origin != .header else { return }
                        trackFocused = true
                        playerOrigin = nil
                    }
                    .accessibilityIdentifier("mini-player-track")
                    .accessibilityValue(Text(player.elapsed))
                    .accessibilityHint("Expand player")
                    shortcut(layout.before)
                    if player.radioStatus == .finding { key(language[.stopAutoplay], "stop.fill", player.toggle) }
                    else if player.failed && (television || !player.reconnecting) { key(language[.retry], "arrow.clockwise", player.toggle) }
                    else if player.playing || (!television && player.reconnecting) { key(language[.pause], "pause.fill", player.toggle) }
                    else { key(language[.play], "play.fill", player.toggle) }
                    shortcut(layout.after)
                }.padding(television ? EdgeInsets(top: 20, leading: 20, bottom: 20, trailing: 20)
                                     : EdgeInsets(top: 7, leading: 10, bottom: 7, trailing: 5))
                    .playerSwipe(.mini) { _ in expand() }.trackSwipe(player, session: session)
                if television && layout.progress {
                    ProgressView(value: player.progress).progressViewStyle(.linear).tint(uiColors.accent)
                        .accessibilityLabel("Track progress")
                }
            }
            #if os(iOS)
            .buttonStyle(.plain)
            .foregroundStyle(uiColors.text)
            .overlay(alignment: .bottom) {
                if layout.progress && player.duration.isFinite && player.duration > 0 {
                    GeometryReader { area in
                        uiColors.line.overlay(alignment: .leading) {
                            uiColors.accent.frame(width: area.size.width * CGFloat(player.progress))
                        }
                    }
                    .frame(height: 2).clipShape(Capsule()).padding(.horizontal, 9)
                    .allowsHitTesting(false)
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel("Track progress")
                    .accessibilityValue(Text(player.elapsed))
                }
            }
            #endif
            .phoneSurface(television ? uiColors.surface : uiColors.raised, in: RoundedRectangle(cornerRadius: radius), role: .dock)
            #if os(tvOS)
            .onChange(of: quickQueue) { showing in
                if !showing { queueFocused = true }
            }
            #else
            .clipShape(RoundedRectangle(cornerRadius: radius)).preserveHorizontalScroll()
            .shadow(color: prefs.interfaceAppearance.floating ? .black.opacity(0.16) : .clear, radius: 6, y: 3)
            #endif
        }
    }

    @ViewBuilder private func shortcut(_ button: MiniButton) -> some View {
        switch button {
        case .none: EmptyView()
        case .queue: key(language[.queue], "music.note.list") { quickQueue = true }.focused($queueFocused)
        case .next:
            let enabled = television || player.canAdvanceFromControls
            key(language[.nextTrack], "forward.end.fill", player.next).disabled(!enabled).opacity(enabled ? 1 : 0.55)
        case .previous: key(language[.previousTrack], "backward.end.fill", player.previous)
        }
    }

    private func key(_ label: String, _ icon: String, _ action: @escaping () -> Void) -> some View {
        Button(action: action) {
            #if os(tvOS)
            Image(systemName: icon).frame(width: 58, height: 44).contentShape(Rectangle())
            #else
            miniIcon(icon).frame(width: 44, height: 44).contentShape(Rectangle())
            #endif
        }.accessibilityLabel(Text(label))
    }

    #if os(iOS)
    @ViewBuilder private func miniIcon(_ symbol: String) -> some View {
        switch symbol {
        case "play.fill": glyph("oh_play")
        case "pause.fill": glyph("oh_pause")
        case "forward.end.fill": glyph("oh_skip_forward")
        case "backward.end.fill": glyph("oh_skip_back")
        case "music.note.list": glyph("oh_list_music")
        case "arrow.clockwise": glyph("oh_refresh_cw")
        default: Image(systemName: symbol)
        }
    }

    private func glyph(_ name: String) -> some View {
        Image(name, bundle: .module).renderingMode(.template).resizable().scaledToFit()
            .frame(width: 24, height: 24)
    }
    #endif
}
#endif
