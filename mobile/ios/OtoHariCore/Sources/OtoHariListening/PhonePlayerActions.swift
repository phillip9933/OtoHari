#if os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariHome
import OtoHariPlayback

/// Keep the selected song stable if playback advances while this sheet is open.
/// Only live controls (seek, speed, etc.) follow the current playback state.
struct PhonePlayerActions: View {
    enum Destination {
        case dismiss, close, edit, suggestions, playlist, mix, player, queue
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
    var browsing = false
    var immersive = false
    let select: (Destination) -> Void
    @State private var timer = false
    @State private var tab: Tab = .song
    @State private var report = false
    @State private var signal = false
    @State private var detent = PresentationDetent.height(560)

    private var current: Bool { player.current?.id == track.id }
    private var subtitle: String {
        [track.artistName, track.albumTitle].filter { !$0.isEmpty }.joined(separator: " · ")
    }

    var body: some View {
        if #available(iOS 16.4, *) {
            // Keep a drag in the scrolling song list from first resizing this sheet.
            content.presentationContentInteraction(.scrolls)
        } else {
            content
        }
    }

    private var content: some View {
        VStack(spacing: 12) {
            // Compact track header
            HStack(spacing: 12) {
                AlbumThumbnail(session: session, id: track.albumId, side: 48, preferredCache: player.downloads)
                    .clipShape(RoundedRectangle(cornerRadius: 10))
                VStack(alignment: .leading, spacing: 2) {
                    Text(track.title).font(.headline).lineLimit(2)
                    if !subtitle.isEmpty {
                        Text(subtitle).font(.caption).foregroundStyle(colors.muted).lineLimit(1)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .accessibilityElement(children: .combine)
                PhoneAlbumButton(label: language[.close], icon: "x") { select(.dismiss) }
            }
            .padding(.top, 20)

            // Segmented 3-tab switcher
            HStack(spacing: 4) {
                ForEach(Tab.allCases, id: \.self) { item in
                    let active = tab == item
                    Button { tab = item } label: {
                        Text(item.label(language))
                            .font(.subheadline.weight(active ? .bold : .semibold))
                            .lineLimit(1).minimumScaleFactor(0.85)
                            .foregroundStyle(active ? colors.onAction : colors.muted)
                            .frame(maxWidth: .infinity, minHeight: 44)
                            .background(active ? colors.action : Color.clear, in: RoundedRectangle(cornerRadius: 10))
                            .contentShape(RoundedRectangle(cornerRadius: 10))
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(active ? .isSelected : [])
                }
            }
            .padding(4)
            .phoneSurface(colors.raised, in: RoundedRectangle(cornerRadius: 14), role: .control)

            // Scrollable tab content
            ScrollViewReader { proxy in
                ScrollView {
                    VStack(alignment: .leading, spacing: 12) {
                        // Offline sync messages and stacked rating controls can be
                        // taller than the available space in a landscape sheet.
                        VStack(spacing: 8) {
                            Feedback(session: session, track: track, store: player.downloads, changed: changed, compact: true)
                        }
                        .padding(.horizontal, 10).padding(.vertical, 4)
                        .frame(maxWidth: .infinity)
                        .phoneSurface(colors.raised, in: RoundedRectangle(cornerRadius: 12))
                        .id("song-feedback")
                        switch tab {
                        case .song: songTab
                        case .mix: mixTab
                        case .audio: audioTab
                        }
                    }
                    .padding(.bottom, 16)
                }
                // Return to the top without tearing down in-flight rating updates.
                .onChange(of: tab) { _ in proxy.scrollTo("song-feedback", anchor: .top) }
            }
        }
        .padding(.horizontal, 20)
        .foregroundStyle(colors.text, colors.muted)
        .tint(colors.accent)
        .background(colors.surface.ignoresSafeArea())
        .presentationDragIndicator(.visible)
        .presentationDetents([.height(560), .large], selection: $detent)
        .onAppear { if textSize.isAccessibilitySize { detent = .large } }
        .onChange(of: player.occurrence) { _ in signal = false }
        .sheet(isPresented: $signal) {
            SignalReport(session: session, player: player, track: track)
        }
        .sheet(isPresented: $timer) {
            SleepPanel(player: player) { timer = false }
                .presentationDragIndicator(.visible)
        }
        .sheet(isPresented: $report) {
            TrackReportSheet(session: session, player: player, track: track)
        }
    }

    private func row(_ name: String, icon: String, detail: String? = nil,
                     action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 14) {
                AppGlyph(name: icon).frame(width: 20, height: 20).foregroundStyle(colors.accent)
                Text(name).multilineTextAlignment(.leading).foregroundStyle(colors.text)
                Spacer(minLength: 8)
                if let detail, !detail.isEmpty {
                    Text(detail).font(.caption).foregroundStyle(colors.muted).lineLimit(1)
                }
            }
            .padding(.horizontal, 12)
            .frame(maxWidth: .infinity, minHeight: 46, alignment: .leading)
            .contentShape(Rectangle())
        }.buttonStyle(.plain)
    }

    private func queuePill(_ title: String, icon: String, accessibility: String,
                           placement: QueuePlacement) -> some View {
        Button { enqueue(placement) } label: {
            VStack(spacing: 4) {
                AppGlyph(name: icon).frame(width: 18, height: 18).foregroundStyle(colors.accent)
                Text(title).font(.caption.weight(.semibold)).multilineTextAlignment(.center)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .foregroundStyle(colors.text)
            .padding(.horizontal, 4).padding(.vertical, 8)
            .frame(maxWidth: .infinity, minHeight: 44)
            .phoneSurface(colors.raised, in: RoundedRectangle(cornerRadius: 12), role: .control)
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
        .phoneSurface(colors.raised, in: RoundedRectangle(cornerRadius: 14), role: .panel)
    }

    private func enqueue(_ placement: QueuePlacement) {
        player.enqueue([track], placement: placement, session: session)
        select(.dismiss)
    }

    @ViewBuilder private var songTab: some View {
        let queueLayout = textSize.isAccessibilitySize ? AnyLayout(VStackLayout(spacing: 8)) : AnyLayout(HStackLayout(spacing: 8))
        queueLayout {
            queuePill("Play next", icon: "list_start", accessibility: "Play next", placement: .next)
            queuePill("Up Next", icon: "list_music", accessibility: "Add to Up Next", placement: .upNext)
            queuePill("Add to queue", icon: "list_end", accessibility: "Add to queue", placement: .end)
        }
        card {
            if !session.offlineOnly { row("Add to playlist", icon: "plus") { select(.playlist) } }
            if let store = player.downloads {
                DownloadControl(store: store, tracks: [track], single: true, browseAction: true)
                    .padding(.horizontal, 12)
            }
            row(TrackLink.artist.rawValue, icon: "user_round", detail: track.artistName) { select(.follow(.artist)) }
            row(TrackLink.album.rawValue, icon: "disc_3", detail: track.albumTitle) { select(.follow(.album)) }
            if model.canPin {
                pinRow(track.pin)
                if let album = track.albumPin { pinRow(album) }
            }
            if !session.offlineOnly {
                JamButton(session: session, player: player, expired: expired, song: track)
                    .padding(.horizontal, 12).padding(.vertical, 6)
            }
            row(language[.signalTrackDetails], icon: "info") { report = true }
            if browsing {
                CopyActions(session: session, track: track, expired: expired, changed: changed).id(track.id)
            }
        }
        if !browsing || (current && player.preferences.hasListener) {
            card {
                if player.preferences.hasListener {
                    row(language[.signalEditPlayer], icon: "pencil") { select(.edit) }
                }
                if !browsing {
                    row(language[.closePlayer], icon: "chevron_down") { select(.close) }
                }
            }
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

    private var guestDJStatusLine: String {
        if player.listeningAlong != nil {
            return "Paused while listening in a Jam."
        }
        if session.offlineOnly && player.guestDJ.requiresNetwork {
            return "Offline mode · using downloaded tracks."
        }
        return player.guestDJ.isActive ? player.guestDJ.subtitle : "Add songs between the tracks in your queue."
    }

    private var guestDJCard: some View {
        card {
            HStack(spacing: 10) {
                AppGlyph(name: player.guestDJ.glyph)
                    .frame(width: 18, height: 18)
                    .foregroundStyle(player.guestDJ.isActive ? colors.accent : colors.muted)
                VStack(alignment: .leading, spacing: 2) {
                    Text("Queue Mix")
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(colors.text)
                    Text(guestDJStatusLine)
                        .font(.caption)
                        .foregroundStyle(colors.muted)
                        .fixedSize(horizontal: false, vertical: true)
                }
                Spacer(minLength: 8)
                Text(player.guestDJ.shortLabel)
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(player.guestDJ.isActive ? colors.onAction : colors.muted)
                    .padding(.horizontal, 10)
                    .padding(.vertical, 4)
                    .background(
                        player.guestDJ.isActive ? colors.action : colors.surface.opacity(0.6),
                        in: Capsule()
                    )
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 8)
            Divider().overlay(colors.line.opacity(0.5))
            ForEach(GuestDJMode.allCases) { mode in
                let selected = player.guestDJ == mode
                let unavailable = (mode.requiresNetwork && session.offlineOnly) || player.listeningAlong != nil
                Button {
                    player.setGuestDJ(mode)
                } label: {
                    HStack(spacing: 12) {
                        AppGlyph(name: mode.glyph)
                            .frame(width: 18, height: 18)
                            .foregroundStyle(selected ? colors.accent : colors.muted)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(mode.title)
                                .font(.subheadline.weight(selected ? .semibold : .regular))
                                .foregroundStyle(colors.text)
                            Text(mode.subtitle)
                                .font(.caption)
                                .foregroundStyle(colors.muted)
                                .lineLimit(2)
                        }
                        Spacer(minLength: 8)
                        if selected {
                            AppGlyph(name: "check")
                                .frame(width: 16, height: 16)
                                .foregroundStyle(colors.accent)
                        }
                    }
                    .padding(.horizontal, 12)
                    .padding(.vertical, 6)
                    .frame(maxWidth: .infinity, minHeight: 46, alignment: .leading)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .disabled(unavailable && !selected)
                .opacity(unavailable && !selected ? 0.45 : 1)
                .accessibilityLabel(Text(mode.title))
                .accessibilityValue(Text(selected ? "Selected" : mode.subtitle))
                .accessibilityAddTraits(selected ? .isSelected : [])
            }
        }
    }

    @ViewBuilder private var mixTab: some View {
        if !browsing || current { guestDJCard }
        if session.offlineOnly {
            card {
                Text("Connect to DroppedNeedle to start a radio or sonic mix.")
                    .font(.subheadline).foregroundStyle(colors.muted)
                    .padding(14)
            }
        } else {
            card {
                if browsing {
                    SoundMixPicker(session: session, player: player, track: track, expired: expired) { started in
                        select(started ? .player : .dismiss)
                    }.padding(12)
                } else {
                    row("Track radio", icon: "radio", detail: "By sound or mood") { select(.mix) }
                }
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
        }
        if current {
            card {
                if immersive { row(language[.queue], icon: "list_music") { select(.queue) } }
                row(language[.timer], icon: "timer", detail: player.sleepLabel) { timer = true }
                PlaybackSpeed(player: player, menuRow: true)
                if player.canSeek {
                    row("Back ten seconds", icon: "skip_back") { player.seek(by: -10) }
                    row("Forward ten seconds", icon: "skip_forward") { player.seek(by: 10) }
                }
            }
            card {
                VisualChoices(open: { select(browsing ? .player : .dismiss) }, menuRow: true,
                              fullVisual: hasArtwork ? nil : { select(.visual($0)) })
            }
            card {
                ScreenSetting().padding(12)
            }
        }
        card {
            FadeControls(player: player, prefs: player.preferences, id: track.id)
                .padding(12)
        }
    }
}
#endif
