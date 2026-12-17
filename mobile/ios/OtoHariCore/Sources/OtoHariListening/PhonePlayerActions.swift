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
        case browse(Pin), follow(TrackLink)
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
    let select: (Destination) -> Void
    @State private var report = false
    @State private var signal = false
    @State private var library = false
    @State private var playback = false
    @State private var detent = PresentationDetent.height(506)

    private var current: Bool { player.current?.id == track.id }
    private var line: some View { Rectangle().fill(colors.line).frame(height: 1) }

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                Text(language[.more]).font(.headline).accessibilityAddTraits(.isHeader)
                Spacer()
                PhoneAlbumButton(label: language[.close], icon: "x") { select(.dismiss) }
            }.padding(.top, 20)
            ScrollView {
                VStack(alignment: .leading, spacing: 0) {
                    VStack(alignment: .leading, spacing: 6) {
                        Text(track.title).font(.headline).lineLimit(2)
                        Text(track.artistName).foregroundStyle(colors.muted).lineLimit(2)
                    }.padding(12).accessibilityElement(children: .combine)
                    primaryActions
                    line
                    disclosure("Library actions", icon: "library_big", open: $library)
                    if library { libraryActions }
                    line
                    disclosure("Playback options", icon: "sliders_horizontal", open: $playback)
                    if playback { playbackOptions }
                    line
                    Text(language[.nowPlaying]).font(.subheadline.bold()).foregroundStyle(colors.muted)
                        .padding(.horizontal, 12).padding(.vertical, 10).accessibilityAddTraits(.isHeader)
                    if player.preferences.hasListener {
                        row("Edit player layout", icon: "pencil") { select(.edit) }
                    }
                    row(language[.closePlayer], icon: "chevron_down") { select(.close) }
                }.padding(.bottom, 12)
            }
        }
        .padding(.horizontal, 20)
        .foregroundStyle(colors.text, colors.muted)
        .tint(colors.accent)
        .background(colors.surface.ignoresSafeArea())
        .presentationDragIndicator(.visible)
        .presentationDetents([.height(506), .large], selection: $detent)
        .onAppear { if textSize.isAccessibilitySize { detent = .large } }
        .onChange(of: player.occurrence) { _ in signal = false }
        .sheet(isPresented: $signal) {
            SignalReport(session: session, player: player, track: track)
        }
        .sheet(isPresented: $report) {
            TrackReportSheet(session: session, player: player, track: track)
        }
    }

    private func row(_ name: String, icon: String,
                     action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 14) {
                AppGlyph(name: icon).frame(width: 20, height: 20)
                Text(name).multilineTextAlignment(.leading)
            }
            .padding(.horizontal, 12)
            .frame(maxWidth: .infinity, minHeight: 46, alignment: .leading)
            .contentShape(Rectangle())
        }.buttonStyle(.plain)
    }

    private func disclosure(_ name: String, icon: String, open: Binding<Bool>) -> some View {
        Button {
            open.wrappedValue.toggle()
            if open.wrappedValue { detent = .large }
        } label: {
            HStack(spacing: 14) {
                AppGlyph(name: icon).frame(width: 20, height: 20)
                Text(name).font(.headline)
                Spacer(minLength: 0)
                AppGlyph(name: "chevron_down").frame(width: 16, height: 16)
                    .rotationEffect(.degrees(open.wrappedValue ? 180 : 0))
            }.padding(.horizontal, 12).frame(minHeight: 48).contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityValue(open.wrappedValue ? "Expanded" : "Collapsed")
    }

    @ViewBuilder private var primaryActions: some View {
        row("Track details", icon: "info") { report = true }
        if !session.offlineOnly {
            row("Track radio", icon: "radio") { select(.mix) }
            if current && player.allowsSuggestions {
                row(language[.findSimilarTracks], icon: "list_plus") { select(.suggestions) }
            }
        }
    }

    private func enqueue(_ placement: QueuePlacement) {
        player.enqueue([track], placement: placement, session: session)
        select(.dismiss)
    }

    private var libraryActions: some View {
        VStack(alignment: .leading, spacing: 0) {
            row(TrackLink.artist.rawValue, icon: "user_round") { select(.follow(.artist)) }
            row(TrackLink.album.rawValue, icon: "disc_3") { select(.follow(.album)) }
            if !session.offlineOnly { row("Add to playlist", icon: "plus") { select(.playlist) } }
            VStack(alignment: .leading, spacing: 10) {
                if let store = player.downloads { DownloadControl(store: store, tracks: [track], single: true) }
                if !session.offlineOnly { JamButton(session: session, player: player, expired: expired, song: track) }
                PinButton(track.pin, model: model, suffix: " song")
                if let album = track.albumPin { PinButton(album, model: model, suffix: " album") }
                Feedback(session: session, track: track, store: player.downloads, changed: changed)
                    .frame(maxWidth: .infinity)
            }.padding(.horizontal, 12).padding(.bottom, 16)
        }
    }

    private var playbackOptions: some View {
        VStack(alignment: .leading, spacing: 0) {
            if current {
                row("Signal path", icon: "audio_lines") { signal = true }
            }
            row("Play next", icon: "list_start") { enqueue(.next) }
            row("Add to Up Next", icon: "list_music") { enqueue(.upNext) }
            row("Add to queue", icon: "list_end") { enqueue(.end) }
            if !session.offlineOnly {
                if let station = track.pin.libraryRadio {
                    row("Library radio", icon: "radio") { select(.browse(station)) }
                }
                row("Songs like this one", icon: "audio_lines") { select(.browse(track.similarPin)) }
                if let station = track.soundRadio {
                    row("Radio by sound", icon: "audio_lines") { select(.browse(station)) }
                }
            }
            VStack(alignment: .leading, spacing: 14) {
                if current {
                    HStack {
                        Button { player.seek(by: -10) } label: { Label("Back ten seconds", systemImage: "gobackward.10") }
                        Button { player.seek(by: 10) } label: { Label("Forward ten seconds", systemImage: "goforward.10") }
                    }.labelStyle(.iconOnly).listeningSecondary().controlSize(.large).disabled(!player.canSeek)
                    PlaybackSpeed(player: player)
                    VisualChoices(open: { select(.dismiss) })
                    ScreenSetting()
                } else {
                    SignalPath(session: session, player: player, prefs: player.preferences, track: track)
                }
                FadeControls(player: player, prefs: player.preferences, id: track.id)
            }.padding(12)
        }
    }
}
#endif
