#if os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariHome
import OtoHariPlayback

/// Browse actions stay attached to the selected song even if playback advances.
struct PhoneTrackActions: View {
    enum Action {
        case close, playlist, player, editLayout, suggestions
        case visual(Visualizer)
        case browse(Pin), follow(TrackLink)
    }

    @Environment(\.listeningColors) private var colors
    @Environment(\.appLanguage) private var language
    @Environment(\.dynamicTypeSize) private var textSize
    let session: DroppedNeedle.LibrarySession
    @ObservedObject var player: LibraryPlayer
    @ObservedObject var model: HomeModel
    let track: Track
    let expired: () -> Void
    let changed: () -> Void
    let hasArtwork: Bool
    let select: (Action) -> Void
    @State private var expanded = false
    @State private var report = false
    @State private var detent = PresentationDetent.height(560)

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 12) {
                Text(track.title).font(.headline).fixedSize(horizontal: false, vertical: true)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .accessibilityAddTraits(.isHeader)
                PhoneAlbumButton(label: language[.close], icon: "x") { select(.close) }
            }
            .padding(.top, 20)
            ScrollView {
                VStack(alignment: .leading, spacing: 0) {
                    primary
                    Feedback(session: session, track: track, store: player.downloads, changed: changed, compact: true)
                        .padding(.vertical, 4)
                    Button { expanded.toggle() } label: {
                        HStack(spacing: 12) {
                            glyph("ellipsis_vertical")
                            Text("More actions")
                            Spacer()
                            glyph("chevron_down").rotationEffect(.degrees(expanded ? 180 : 0))
                        }.frame(minHeight: 46).contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityValue(expanded ? "Expanded" : "Collapsed")
                    if expanded {
                        CopyActions(session: session, track: track, expired: expired, changed: changed).id(track.id)
                        secondary
                    }
                }
                .padding(.bottom, 16)
            }
        }
        .padding(.horizontal, 20)
        .foregroundStyle(colors.text, colors.muted).tint(colors.accent)
        .background(colors.surface.ignoresSafeArea())
        .presentationDragIndicator(.visible)
        .presentationDetents([.height(560), .large], selection: $detent)
        .onAppear { if textSize.isAccessibilitySize { detent = .large } }
        .sheet(isPresented: $report) {
            TrackReportSheet(session: session, player: player, track: track)
        }
    }

    private func glyph(_ icon: String) -> some View {
        AppGlyph(name: icon).frame(width: 18, height: 18)
    }

    private func row(_ title: String, icon: String, perform: @escaping () -> Void) -> some View {
        Button(action: perform) {
            HStack(spacing: 12) {
                glyph(icon)
                Text(title).multilineTextAlignment(.leading)
            }.frame(maxWidth: .infinity, minHeight: 46, alignment: .leading).contentShape(Rectangle())
        }.buttonStyle(.plain)
    }

    private func enqueue(_ placement: QueuePlacement) {
        player.enqueue([track], placement: placement, session: session)
        select(.close)
    }

    @ViewBuilder private var primary: some View {
        if model.canPin {
            row(language[model.layout.contains(track.pin) ? .unpinHome : .pinHome], icon: "pin") {
                model.toggle(track.pin)
            }
        }
        if !session.offlineOnly, let station = track.pin.libraryRadio {
            row("Track radio", icon: "radio") { select(.browse(station)) }
        }
        row("Play next", icon: "list_start") { enqueue(.next) }
        row("Add to Up Next", icon: "list_music") { enqueue(.upNext) }
        row("Add to queue", icon: "list_end") { enqueue(.end) }
        if !session.offlineOnly { row("Add to playlist", icon: "list_plus") { select(.playlist) } }
        if let store = player.downloads {
            VStack(alignment: .leading, spacing: 6) {
                DownloadControl(store: store, tracks: [track], single: true, browseAction: true)
            }
        }
    }

    @ViewBuilder private var secondary: some View {
        Divider()
        row("Track details", icon: "info") { report = true }
        row(TrackLink.artist.rawValue, icon: "user_round") { select(.follow(.artist)) }
        row(TrackLink.album.rawValue, icon: "disc_3") { select(.follow(.album)) }
        if !session.offlineOnly {
            row("Find similar tracks", icon: "list_checks") { select(.browse(track.similarPin)) }
        }
        if !session.offlineOnly, let station = track.soundRadio {
            row("Radio by sound", icon: "audio_lines") { select(.browse(station)) }
        }
        VStack(alignment: .leading, spacing: 14) {
            if !session.offlineOnly {
                JamButton(session: session, player: player, expired: expired, song: track)
                SoundMixPicker(session: session, player: player, track: track, expired: expired) { started in
                    select(started ? .player : .close)
                }
            }
            if player.current?.id == track.id {
                if !session.offlineOnly && player.allowsSuggestions {
                    row(language[.queueSuggestions], icon: "list_music") { select(.suggestions) }
                }
                PlaybackSpeed(player: player)
                VisualChoices(open: { select(.player) }, fullVisual: hasArtwork ? nil : { select(.visual($0)) })
                ScreenSetting()
                if player.preferences.hasListener {
                    row("Edit player layout", icon: "pencil") { select(.editLayout) }
                }
            }
            SignalPath(session: session, player: player, prefs: player.preferences, track: track)
            FadeControls(player: player, prefs: player.preferences, id: track.id)
        }.padding(.vertical, 8)
    }
}
#endif
