#if os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariHome
import OtoHariPlayback

/// Keep the selected song stable if playback advances while this sheet is open.
/// Only live controls (seek, speed, etc.) follow the current playback state.
struct PhonePlayerActions: View {
    enum Destination {
        case dismiss, close, edit, suggestions, playlist, mix
        case visual(Visualizer)
        case browse(Pin), follow(TrackLink)
    }

    private enum Tab: CaseIterable {
        case song, mix, audio

        func label(_ language: AppLanguage) -> String {
            switch self {
            case .song: return language[.menuTabSong]
            case .mix: return language[.menuTabMix]
            case .audio: return language[.menuTabAudio]
            }
        }
    }

    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    @Environment(\.dynamicTypeSize) private var textSize
    let session: DroppedNeedle.LibrarySession
    @ObservedObject var player: LibraryPlayer
    @ObservedObject var model: HomeModel
    let track: Track
    let expired: () -> Void
    let changed: () -> Void
    let hasArtwork: Bool
    let select: (Destination) -> Void
    @State private var tab: Tab = .song
    @State private var report = false
    @State private var signal = false
    @Environment(\.verticalSizeClass) private var verticalSize

    private var current: Bool { player.current?.id == track.id }
    private var subtitle: String {
        [track.artistName, track.albumTitle].filter { !$0.isEmpty }.joined(separator: " · ")
    }

    var body: some View {
        // Scroll the header too when the keyboard, rotation or large text
        // leaves too little space for a pinned header and a useful list.
        let compact = verticalSize == .compact || textSize.isAccessibilitySize
        VStack(spacing: 0) {
            if !compact { header }
            ScrollView {
                VStack(spacing: 12) {
                    if compact { header }
                    switch tab {
                    case .song: songTab
                    case .mix: mixTab
                    case .audio: audioTab
                    }
                }
                .padding(.top, compact ? 0 : 12)
                .padding(.bottom, 24)
            }
            .id(tab)
        }
        .padding(.horizontal, 16)
        .foregroundStyle(colors.text, colors.muted)
        .tint(colors.accent)
        .background(colors.surface.ignoresSafeArea())
        .presentationDragIndicator(.visible)
        .presentationDetents([.large])
        .onChange(of: player.occurrence) { _ in signal = false }
        .sheet(isPresented: $signal) {
            SignalReport(session: session, player: player, track: track)
        }
        .sheet(isPresented: $report) {
            TrackReportSheet(session: session, player: player, track: track)
        }
    }

    private var header: some View {
        VStack(spacing: 10) {
            HStack(spacing: 12) {
                AlbumThumbnail(session: session, id: track.albumId, side: 48, preferredCache: player.downloads)
                    .frame(width: 48, height: 48)
                    .clipShape(RoundedRectangle(cornerRadius: 9))
                VStack(alignment: .leading, spacing: 3) {
                    Text(track.title).font(.headline).lineLimit(2)
                    if !subtitle.isEmpty {
                        Text(subtitle).font(.subheadline).foregroundStyle(colors.muted).lineLimit(2)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .accessibilityElement(children: .combine)
                Button { select(.dismiss) } label: {
                    AppGlyph(name: "x").frame(width: 18, height: 18)
                        .frame(width: 44, height: 44).contentShape(Rectangle())
                }.buttonStyle(.plain).accessibilityLabel(Text(language[.close]))
            }
            let layout = textSize.isAccessibilitySize ? AnyLayout(VStackLayout(spacing: 0)) : AnyLayout(HStackLayout(spacing: 4))
            layout {
                ForEach(Tab.allCases, id: \.self) { item in
                    let active = tab == item
                    Button { tab = item } label: {
                        Text(item.label(language))
                            .font(.subheadline.weight(.semibold))
                            .multilineTextAlignment(.center).fixedSize(horizontal: false, vertical: true)
                            .foregroundStyle(active ? colors.onAction : colors.text)
                            .padding(.horizontal, 4)
                            .frame(maxWidth: .infinity, minHeight: 44)
                            .background(active ? colors.action : Color.clear, in: RoundedRectangle(cornerRadius: 10))
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(active ? .isSelected : [])
                }
            }
            .padding(3)
            .background(colors.raised, in: RoundedRectangle(cornerRadius: 13))
        }.padding(.top, 22)
    }

    private func row(_ name: String, icon: String, detail: String? = nil,
                     action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 14) {
                AppGlyph(name: icon).frame(width: 20, height: 20).foregroundStyle(colors.accent)
                VStack(alignment: .leading, spacing: 2) {
                    Text(name).foregroundStyle(colors.text)
                    if let detail, !detail.isEmpty {
                        Text(detail).font(.caption).foregroundStyle(colors.muted).lineLimit(2)
                    }
                }
                .multilineTextAlignment(.leading)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.vertical, 7)
            }
            .padding(.horizontal, 12)
            .frame(maxWidth: .infinity, minHeight: 46, alignment: .leading)
            .contentShape(Rectangle())
        }.buttonStyle(.plain)
    }

    private func queuePill(_ title: String, icon: String, accessibility: String,
                           placement: QueuePlacement) -> some View {
        Button { enqueue(placement) } label: {
            VStack(spacing: 5) {
                AppGlyph(name: icon).frame(width: 20, height: 20).foregroundStyle(colors.accent)
                Text(title).font(.caption.weight(.semibold)).multilineTextAlignment(.center).fixedSize(horizontal: false, vertical: true)
            }
            .foregroundStyle(colors.text)
            .padding(.vertical, 9)
            .frame(maxWidth: .infinity, minHeight: 56)
            .background(colors.raised, in: RoundedRectangle(cornerRadius: 12))
            .contentShape(RoundedRectangle(cornerRadius: 12))
        }
        .buttonStyle(.plain)
        .accessibilityLabel(accessibility)
    }

    private func card<Content: View>(@ViewBuilder _ content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            content()
        }
        .padding(.vertical, 4)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(colors.raised, in: RoundedRectangle(cornerRadius: 14))
    }

    private func enqueue(_ placement: QueuePlacement) {
        player.enqueue([track], placement: placement, session: session)
        select(.dismiss)
    }

    @ViewBuilder private var songTab: some View {
        Feedback(session: session, track: track, store: player.downloads, changed: changed, compact: true)
            .frame(maxWidth: .infinity)
        let layout = textSize.isAccessibilitySize ? AnyLayout(VStackLayout(spacing: 8)) : AnyLayout(HStackLayout(spacing: 8))
        layout {
            queuePill("Play next", icon: "list_start", accessibility: "Play next", placement: .next)
            queuePill("Up Next", icon: "list_music", accessibility: "Add to Up Next", placement: .upNext)
            queuePill("Queue", icon: "list_end", accessibility: "Add to queue", placement: .end)
        }
        card {
            if !session.offlineOnly { row("Add to playlist", icon: "plus") { select(.playlist) } }
            if let store = player.downloads {
                DownloadControl(store: store, tracks: [track], single: true, browseAction: true)
                    .padding(.horizontal, 12)
            }
            if !session.offlineOnly {
                JamButton(session: session, player: player, expired: expired, song: track, menuRow: true)
                    .padding(.horizontal, 12)
            }
        }
        card {
            row(TrackLink.artist.rawValue, icon: "user_round", detail: track.artistName) { select(.follow(.artist)) }
            row(TrackLink.album.rawValue, icon: "disc_3", detail: track.albumTitle) { select(.follow(.album)) }
            if model.canPin {
                pinRow(track.pin)
                if let album = track.albumPin { pinRow(album) }
            }
            row(language[.signalTrackDetails], icon: "info") { report = true }
        }
        card {
            if player.preferences.hasListener {
                row(language[.signalEditPlayer], icon: "pencil") { select(.edit) }
            }
            row(language[.closePlayer], icon: "chevron_down") { select(.close) }
        }
    }

    private func pinRow(_ pin: Pin) -> some View {
        let pinned = model.layout.contains(pin)
        let labelKey: InterfaceLabel = pin.kind == .album
            ? (pinned ? .unpinAlbumShort : .pinAlbumShort)
            : (pinned ? .unpinSongShort : .pinSongShort)
        return row(language[labelKey], icon: "pin") { model.toggle(pin) }
            .accessibilityAddTraits(pinned ? .isSelected : [])
    }

    @ViewBuilder private var mixTab: some View {
        if session.offlineOnly {
            card {
                Text("Connect to DroppedNeedle to start a radio or sonic mix.")
                    .font(.subheadline).foregroundStyle(colors.muted)
                    .padding(14)
            }
        } else {
            card {
                row("Track radio", icon: "radio", detail: "Sonic & Mood DJ") { select(.mix) }
                if current && player.allowsSuggestions {
                    row(language[.findSimilarTracks], icon: "list_plus") { select(.suggestions) }
                }
            }
            card {
                if let station = track.pin.libraryRadio {
                    row("Library radio", icon: "radio") { select(.browse(station)) }
                }
                row("Songs like this one", icon: "audio_lines") { select(.browse(track.similarPin)) }
                if let station = track.soundRadio {
                    row("Radio by sound", icon: "audio_lines") { select(.browse(station)) }
                }
            }
        }
    }

    @ViewBuilder private var audioTab: some View {
        card {
            if current {
                row(language[.signalPath], icon: "audio_lines") { signal = true }
            } else {
                SignalPath(session: session, player: player, prefs: player.preferences, track: track)
                    .padding(12)
            }
            if current {
                VStack(alignment: .leading, spacing: 12) {
                    HStack(spacing: 10) {
                        HStack(spacing: 8) {
                            Button { player.seek(by: -10) } label: { Label("Back ten seconds", systemImage: "gobackward.10") }
                            Button { player.seek(by: 10) } label: { Label("Forward ten seconds", systemImage: "goforward.10") }
                        }
                        .labelStyle(.iconOnly).listeningSecondary().controlSize(.regular).disabled(!player.canSeek)
                        Spacer(minLength: 4)
                        PlaybackSpeed(player: player)
                    }
                    VisualChoices(open: { select(.dismiss) }, fullVisual: hasArtwork ? nil : { select(.visual($0)) })
                    ScreenSetting()
                }
                .padding(.horizontal, 12).padding(.vertical, 8)
            }
        }
        card {
            FadeControls(player: player, prefs: player.preferences, id: track.id)
                .padding(12)
        }
    }
}
#endif
