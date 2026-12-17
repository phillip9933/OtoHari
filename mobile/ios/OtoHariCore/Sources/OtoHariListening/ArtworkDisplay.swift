#if os(tvOS)
import SwiftUI
import OtoHariCore
import OtoHariHome
import OtoHariPlayback

/// One remote target keeps the artwork and labels in place while focus moves back to transport on dismissal.
struct ArtworkDisplay: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var uiColors
    @Environment(\.frostedCover) private var glass
    @Environment(\.playerFinish) private var finish
    @ObservedObject var player: LibraryPlayer
    let session: DroppedNeedle.LibrarySession
    let expired: () -> Void
    @ObservedObject var model: HomeModel
    @Binding var history: QuickHistory
    let savedQueues: SavedQueues?
    let changed: () -> Void
    let playlistEdited: (Bool) -> Void
    let fullQueue: () -> Void
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var phase
    @State private var waveform: PlaybackWaveform?
    private var timeline: TimelineOptions { player.preferences.timeline }
    private var isControls: Bool {
        if case .controls = pane { return true }
        return false
    }
    private var childHandlesExit: Bool {
        switch pane {
        case .browser, .savedQueues, .playlist: return true
        default: return false
        }
    }
    private var request: UUID? {
        PlaybackWaveform.request(player, active: phase == .active && (pane == .display || isControls) && timeline.style == .waveform)
    }
    private var peaks: [Float] { waveform?.occurrence == request ? waveform?.peaks ?? [] : [] }
    @State private var lyrics = false
    @State private var pane = ArtworkPane.display
    @State private var queueReturn: (id: UUID, downloadsOnly: Bool)?
    @FocusState private var control: ArtworkPane.Action?
    @State private var hints = true
    @FocusState private var focused: Bool

    var body: some View {
        GeometryReader { bounds in
            if let song = player.current {
                switch pane {
                case .browser:
                    QuickBrowser(session: session, player: player, song: song, model: model, history: $history,
                                 expired: expired, savePlaylist: { pane = .playlist($0, from: .browser) }) { selected in
                        pane = selected ? .display : pane.back()
                    }
                case .savedQueues:
                    if let savedQueues {
                        SavedQueueList(player: player, store: savedQueues, session: session, expired: expired,
                                       playlist: { tracks, id, downloadsOnly in
                                           queueReturn = (id, downloadsOnly)
                                           pane = .playlist(tracks, from: .savedQueues)
                                       }, downloadsOnly: queueReturn?.downloadsOnly ?? false,
                                       initialReview: queueReturn?.id, loaded: { pane = .display },
                                       close: { pane = pane.back() })
                            .padding(44)
                    } else {
                        Color.clear.onAppear { pane = .controls(nil) }
                    }
                case .playlist(let songs, _):
                    PlaylistTools(session: session, tool: .add(songs), owner: model.storageKey, expired: expired,
                                  changed: { model.reconcilePlaylist($0, deleted: $1) }, close: { dirty in
                        pane = pane.back()
                        playlistEdited(dirty)
                    }).padding(44)
                case .rating(let track):
                    ScrollView {
                        VStack(alignment: .leading, spacing: 24) {
                            Button("Back") { pane = pane.back() }
                            Text(track.title).font(.title2.bold()).lineLimit(2)
                            Text(track.artistName).foregroundStyle(.secondary)
                            Feedback(session: session, track: track, store: player.downloads, changed: changed).id(track.id)
                        }.padding(44)
                    }.frame(maxWidth: .infinity, maxHeight: .infinity)
                case .lyrics:
                    LyricsView(session: session, track: song, player: player, close: { pane = pane.back() })
                        .id(song.id).padding(32)
                case .timer:
                    SleepPanel(player: player) { pane = pane.back() }
                case .suggestions:
                    SuggestionList(session: session, player: player, expired: expired) { pane = pane.back() }
                        .id(player.queueID)
                        .padding(32)
                case .controls:
                    controls(song, bounds)
                case .display:
                    transport(song, bounds)
                }
            }
        }
        .background {
            if let glass { Image(uiImage: glass).resizable().interpolation(.high).ignoresSafeArea() }
            else if finish.palette != nil { FinishBackground(finish: finish).ignoresSafeArea() }
            else {
                LinearGradient(colors: [uiColors.accent.opacity(0.11), uiColors.canvas], startPoint: .leading, endPoint: .trailing)
                    .background(uiColors.canvas).ignoresSafeArea()
            }
        }
        .onExitCommand(perform: childHandlesExit ? nil : {
            if pane == .display { dismiss() }
            else { pane = pane.back() }
        })
        .readWaveform(player, request: request, result: $waveform)
        .background { PlayerScreen(player: player) }
        .onPlayPauseCommand { player.playPausePressed() }
        .onChange(of: player.current == nil) { empty in if empty { dismiss() } }
    }

    private func controls(_ song: Track, _ bounds: GeometryProxy) -> some View {
        let restore = pane.focus(station: !player.allowsSuggestions)
        return HStack(spacing: 80) {
            AlbumThumbnail(session: session, id: song.artworkKey,
                           side: min(bounds.size.height * 0.90, bounds.size.width * 0.40), currentPlayer: player)
                .clipShape(RoundedRectangle(cornerRadius: 28))
            ScrollView {
                VStack(alignment: .leading, spacing: 24) {
                    Text(song.title).font(.title2.bold()).lineLimit(1)
                    Text(song.artistName).foregroundStyle(.secondary).lineLimit(1)
                    PlaybackBar(player: player, options: timeline, values: peaks)
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 28) {
                            Button(action, action: player.toggle)
                            PlayerVolume(player: player)
                            Button(history.atRoot ? "Choose music" : "Resume browsing") { pane = .browser }
                                .focused($control, equals: .browser)
                            Button(language[.fullQueue], action: fullQueue)
                            Button(language[.fullLyrics]) { pane = .lyrics }
                                .focused($control, equals: .lyrics)
                            VisualChoices(open: { pane = .display })
                        }.font(.caption).padding(22)
                    }
                    songActions(song)
                    NextPanel(player: player, session: session, artwork: true,
                              close: { pane = .display }, focusBackOnAppear: restore == nil)
                    VStack(alignment: .leading, spacing: 24) {
                        if savedQueues != nil {
                            Button(language[.savedQueues]) { queueReturn = nil; pane = .savedQueues }
                                .focused($control, equals: .savedQueues)
                        }
                        if player.allowsSuggestions {
                            Button(language[.queueSuggestions]) { pane = .suggestions }
                                .focused($control, equals: .suggestions)
                        }
                    }.font(.caption)
                }.padding(32)
            }.frame(maxWidth: .infinity)
        }.frame(maxWidth: .infinity, maxHeight: .infinity)
        .task {
            guard let restore else { return }
            await Task.yield()
            if !Task.isCancelled { control = restore }
        }
    }

    private func songActions(_ song: Track) -> some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 28) {
                Button("Rate & favorite") { pane = .rating(song) }
                    .focused($control, equals: .rating)
                if !session.offlineOnly {
                    Button("Add to playlist") { pane = .playlist([song], from: .current) }
                        .focused($control, equals: .playlist)
                }
                ShuffleButton(player: player)
                RepeatButton(player: player)
                Button(player.sleepLabel.map { "Sleep · " + $0 } ?? "Sleep timer") { pane = .timer }
                    .focused($control, equals: .timer)
                PlaybackSpeed(player: player)
                SignalShortcut(session: session, player: player, track: song, badge: false)
                if let album = song.albumPin { PinButton(album, model: model, suffix: " album") }
            }.font(.caption).padding(22)
        }
    }

    private func transport(_ song: Track, _ bounds: GeometryProxy) -> some View {
        Button(action: player.toggle) {
            HStack(spacing: 80) {
                AlbumThumbnail(session: session, id: song.artworkKey,
                               side: min(bounds.size.height * 0.90, bounds.size.width * 0.45), currentPlayer: player)
                    .modifier(CoverDisplay(player: player, interactive: false,
                                          artwork: (player.preferences.layoutOverride ?? LayoutTarget.tv).resolve(player.preferences.grids)?.item(.artwork)))
                    .clipShape(RoundedRectangle(cornerRadius: 28))
                    .shadow(color: .black.opacity(0.38), radius: 30, y: 12)
                details(song)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
        .buttonStyle(DisplayStyle())
        .focused($focused)
        .accessibilityHint(Text("Select to " + action + ". Up for lyrics. Down for seek, volume and Up next. Back for controls."))
        .onMoveCommand { direction in
            switch direction {
            case .left: player.previousTrack()
            case .right: player.next()
            case .up: lyrics.toggle()
            case .down: pane = .controls(nil)
            default: break
            }
        }
        .task { await Task.yield(); if !Task.isCancelled { focused = true } }
        .task(id: [player.playing, lyrics, phase == .active]) {
            hints = true
            if player.playing && phase == .active {
                try? await Task.sleep(nanoseconds: 6_000_000_000)
                if !Task.isCancelled { hints = false }
            }
        }
    }

    private var action: String {
        if player.failed { return "Retry" }
        if player.radioStatus == .finding { return language[.stopAutoplay] }
        return player.playing ? "Pause" : "Play"
    }

    private var caption: String {
        if player.reconnecting { return "Reconnecting…" }
        if player.failed { return "Can’t stream this track" }
        if let radio = player.radioStatus { return language[radio.message] }
        if player.stoppingAfterSong { return "Sleep after this song" }
        guard let next = player.upcomingPositions.first, player.queue.indices.contains(next) else { return "" }
        return next == player.index ? "Repeating this song" : "Up next  ·  " + player.queue[next].title
    }

    private func details(_ song: Track) -> some View {
        VStack(alignment: .leading, spacing: 22) {
            Text(player.stationStatus?.station.label ?? player.queueName?.name ?? "NOW PLAYING")
                .font(.caption).foregroundStyle(.tint)
            Text(song.title).font(.system(size: 76, weight: .bold)).lineLimit(2)
            Text(song.artistName).font(.title2)
            if lyrics && phase == .active { DisplayLyrics(session: session, song: song, player: player).id(song.id) }
            else if !song.albumTitle.isEmpty { Text(song.albumTitle).foregroundStyle(.secondary) }
            Rail(style: timeline.style, progress: player.progress, buffered: player.bufferedProgress,
                 peaks: peaks, animate: player.playing)
                .accessibilityElement().accessibilityLabel("Track position").accessibilityValue(player.elapsed)
            HStack {
                Text(timeline.stamp(position: player.position, length: player.duration))
                Spacer()
                Text("\(player.windowStart + player.index + 1) / \(player.windowStart + player.queue.count)")
            }.font(.caption.monospacedDigit()).foregroundStyle(.secondary)
            Text(caption).foregroundStyle(.tint)
            let up = language[lyrics ? .hideLyrics : .lyrics]
            Text(hints ? "↑  " + up + "    ↓  Controls & Up next    ← / →  Skip    Select  " + action : " ")
                .font(.caption).foregroundStyle(.secondary).minimumScaleFactor(0.72)
        }
        .lineLimit(1)
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private struct DisplayStyle: ButtonStyle {
        func makeBody(configuration: Configuration) -> some View {
            configuration.label.opacity(configuration.isPressed ? 0.84 : 1)
        }
    }
}

private struct DisplayLyrics: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var uiColors
    let session: DroppedNeedle.LibrarySession
    let song: Track
    @ObservedObject var player: LibraryPlayer
    @State private var current: LyricRow?
    @State private var next: String?
    @State private var word: Int?
    @State private var message: InterfaceLabel? = .loadingLyrics
    @State private var untimed = false

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            if let current { highlightedWords(current, word, uiColors).font(.title3).lineLimit(3) }
            else {
                let hint = untimed ? " · ↓ " + language[.fullLyrics] : ""
                Text((message.map { language[$0] } ?? "♪") + hint).foregroundStyle(.tint).lineLimit(2)
            }
            Text(next ?? " ").font(.body).foregroundStyle(.secondary).lineLimit(2)
        }
        .multilineTextAlignment(.leading)
        .task(id: song.id) {
            guard let rows = try? await session.lyrics(song).lyricSheet() else {
                message = .lyricsError
                return
            }
            let timeline = LyricTimeline(rows)
            guard timeline.timed else {
                untimed = !rows.isEmpty
                message = rows.isEmpty ? .noLyrics : .untimedLyrics
                return
            }
            message = nil
            var previous: Int?
            var initial = true
            while !Task.isCancelled {
                let window = timeline.frame(at: player.lyricPosition, rate: player.lyricSpeed)
                if initial || previous != window.current {
                    current = window.current.map { rows[$0] }
                    next = window.next.map { rows[$0].text }
                    initial = false
                    previous = window.current
                }
                if word != window.word { word = window.word }
                do { try await Task.sleep(for: .milliseconds(window.waitMs)) } catch { return }
            }
        }
    }
}
#endif
