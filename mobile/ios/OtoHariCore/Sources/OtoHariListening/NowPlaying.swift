#if os(tvOS) || os(iOS)
import SwiftUI
import ImageIO
import OtoHariCore
import OtoHariHome
import OtoHariPlayback

extension LibraryPlayer {
    @MainActor var canAdvanceFromControls: Bool {
        preview.item != nil || listeningAlong != nil || canRequestStationNext ||
            index < queue.count - 1 || canPageForward || repeatMode == 2 ||
            canAutoplayNext
    }
}

struct RepeatButton: View {
    @Environment(\.appLanguage) private var language
    @ObservedObject var player: LibraryPlayer

    var body: some View {
        Button([language[.repeatOff], language[.repeatOne], language[.repeatAll]][player.repeatMode]) {
            player.repeatMode = (player.repeatMode + 1) % 3
        }.disabled(player.listeningAlong != nil)
    }
}

private struct LyricArea: PreferenceKey {
    static let defaultValue = CGSize.zero
    static func reduce(value: inout CGSize, nextValue: () -> CGSize) { value = nextValue() }
}

struct NowPlaying: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var uiColors
    @ObservedObject var player: LibraryPlayer
    let session: DroppedNeedle.LibrarySession
    @ObservedObject var model: HomeModel
    @Binding var expanded: Bool
    @Binding var playerOrigin: PlayerOrigin?
    let collapse: () -> Void
    let showLyrics: () -> Void
    @Binding var inlineLyrics: Bool
    @State private var area = CGSize.zero
    @AppStorage(Visualizer.preference) private var visual = Visualizer.none
    let showActions: () -> Void
    let showRating: () -> Void
    let feedbackChanged: () -> Void
    let showQueue: () -> Void
    let grid: PlayerGrid?
    let artworkOpen: Bool
    let follow: (Track, TrackLink) -> Void
    let showSettings: () -> Void
    let showSleep: () -> Void
    let playlist: (Track) -> Void
    let soundMix: (Track) -> Void
    let fullVisual: (Visualizer) -> Void
    @AppStorage(Visualizer.signalPreference) private var lastSignal = Visualizer.spectrum
    @AppStorage(Visualizer.artworkPreference) private var previousArtwork = Visualizer.none
    var portrait = false
    var feedbackRevision = 0
    @FocusState private var splitFocus: PlayerField?
    @State private var embeddedTransport = false
    @State private var naturalHeight: CGFloat = .infinity
    @State private var art: (key: String, image: UIImage)?
    @State private var details: Track?
    @FocusState private var transportFocus: Bool

    // Both progress controls share one decoder for this queue occurrence.
    @Environment(\.scenePhase) private var phase
    @State private var waveform: PlaybackWaveform?
    private var request: UUID? {
        let builtIn = player.preferences.timeline.style == .waveform
        let wanted = expanded ? (grid?.usesWaveform ?? builtIn) : builtIn
        return PlaybackWaveform.request(player, active: !artworkOpen && phase == .active && wanted)
    }
    private var values: [Float] { waveform?.occurrence == request ? waveform?.peaks ?? [] : [] }
    private var partialWaveform: Bool { waveform?.occurrence == request ? waveform?.partial ?? false : false }
    private var waveformStatus: String? { waveform?.occurrence == request ? waveform?.status : nil }

    var body: some View {
        content.readWaveform(player, request: request, result: $waveform)
            .onPreferenceChange(LyricArea.self) { size in
                area = size
                if !canEmbed(size) { inlineLyrics = false }
            }
            .onChange(of: visual) { _ in inlineLyrics = false }
            .onChange(of: grid) { _ in inlineLyrics = false }
            .sheet(item: $details) { song in
                TrackReportSheet(session: session, player: player, track: song)
            }
    }

    private func canEmbed(_ size: CGSize) -> Bool {
        let mode = grid?.item(.lyrics)?.lyricsMode ?? .artwork
        return expanded && size.width.isFinite && size.height.isFinite && (grid == nil || grid?.item(.artwork) != nil)
            && mode.fits(width: Int(size.width), height: Int(size.height), television: television)
    }

    private func toggleLyrics() {
        if canEmbed(area) { inlineLyrics.toggle() }
        else { showLyrics() }
    }

    @ViewBuilder private var content: some View {
        if let track = player.current {
            if expanded, let grid {
                customPlayer(track, grid)
            } else if television && expanded {
                HStack(spacing: 64) {
                    artwork(track)
                    ScrollView {
                        VStack(alignment: .leading, spacing: 24) {
                            Text((player.queueName?.name ?? "NOW PLAYING") + "   ·   \(player.windowStart + player.index + 1) / \(player.queueCount.label)").lineLimit(1)
                                .font(.caption.monospacedDigit()).foregroundStyle(.secondary)
                            controls(track)
                            nextPanel
                        }.padding(32)
                    }
                    .frame(maxWidth: .infinity)
                }
                .task {
                    await Task.yield()
                    if !Task.isCancelled { transportFocus = true }
                }
            } else {
                #if os(iOS)
                if expanded && portrait { portraitPlayer(track) }
                else if expanded { phonePlayer(track) }
                else { stackedPlayer(track) }
                #else
                stackedPlayer(track)
                #endif
            }
        } else {
            Text("Select a track to play").foregroundStyle(.secondary)
        }
    }

    private func stackedPlayer(_ track: Track) -> some View {
        GeometryReader { viewport in
            ScrollView {
                VStack(spacing: television ? 18 : 20) {
                    artwork(track, fits: naturalHeight <= viewport.size.height)
                    controls(track)
                }.padding(television ? 24 : 4)
                .background(GeometryReader { content in
                    Color.clear.onAppear { naturalHeight = content.size.height }
                        .onChange(of: content.size.height) { naturalHeight = $0 }
                })
            }
        }
    }

    #if os(iOS)
    @Namespace private var playerViewport
    @State private var controlScroll = PlayerScroll.scrolling

    private func scrollingPlayer<Content: View>(_ height: CGFloat, @ViewBuilder content: () -> Content) -> some View {
        ScrollView {
            content().background(GeometryReader { area in
                let edge = PlayerScroll(height: Double(area.size.height),
                                        bottom: Double(area.frame(in: .named(playerViewport)).maxY),
                                        viewport: Double(height))
                Color.clear.onAppear { controlScroll = edge }
                    .onChange(of: edge) { controlScroll = $0 }
            })
        }
        .coordinateSpace(name: playerViewport)
        .scrollDisabled(controlScroll == .fits && !inlineLyrics && player.stationStatus == nil)
    }

    private func portraitPlayer(_ track: Track) -> some View {
        GeometryReader { viewport in
            let size = viewport.size
            let cover = visual == .none && !inlineLyrics
            let reserve: CGFloat = player.stationStatus == nil ? 330 : 418
            let bottom: CGFloat = 8
            let height = min(cover ? size.width * 1.18 : size.width, max(150, size.height - reserve - bottom))
            scrollingPlayer(size.height) {
                VStack(spacing: 0) {
                    if cover {
                        artwork(track, fits: controlScroll == .fits, bleed: true)
                            .frame(width: size.width, height: height)
                            .mask(LinearGradient(colors: [.black, .clear], startPoint: UnitPoint(x: 0.5, y: 0.7), endPoint: .bottom))
                    } else {
                        phoneArtwork(track, side: height, fits: controlScroll == .fits)
                    }
                    phoneControls(track, height: max(0, size.height - height - bottom))
                        .padding(.horizontal, 14)
                        .padding(.bottom, bottom)
                }
            }
        }
        // Only album art may extend under the system status bar. Keep the
        // lyric reader and interactive visualizers clear of the top controls.
        .ignoresSafeArea(.container, edges: visual == .none && !inlineLyrics ? .top : [])
        .overlay(alignment: .top) {
            if visual == .none && !inlineLyrics { portraitHeader }
        }
        .safeAreaInset(edge: .top, spacing: 0) {
            if visual != .none || inlineLyrics { portraitHeader }
        }
    }

    private var portraitHeader: some View {
        HStack(spacing: 6) {
            Button(action: collapse) {
                AppGlyph(name: "chevron_down").frame(width: 22, height: 22)
                    .frame(width: 44, height: 44).background(uiColors.canvas.opacity(0.78), in: Circle())
            }.accessibilityLabel("Back to music")
            Spacer()
            HStack(spacing: 0) {
                AudioOutput(player: player, compact: true)
                Button(action: showSleep) {
                    AppGlyph(name: "timer").frame(width: 20, height: 20)
                        .foregroundStyle(player.sleepLabel == nil ? uiColors.text : uiColors.accent)
                        .frame(width: 44, height: 44).contentShape(Rectangle())
                }.accessibilityLabel(Text(player.sleepLabel.map { "Sleep · " + $0 } ?? "Sleep timer"))
            }.background(uiColors.canvas.opacity(0.78), in: Capsule())
        }
        .foregroundStyle(uiColors.text).buttonStyle(.plain).padding(.horizontal, 14)
        .playerSwipe(.playing) { pane in
            if pane == .mini { expanded = false } else { showQueue() }
        }
    }

    private func phonePlayer(_ track: Track) -> some View {
        GeometryReader { viewport in
            let size = viewport.size
            let wide = size.width > size.height && size.width >= 540
            let side = wide ? min(size.width * 0.45, size.height) :
                min(size.width, max(150, size.height - 320))
            if wide {
                HStack(spacing: 16) {
                    phoneArtwork(track, side: side, fits: true)
                    scrollingPlayer(size.height) {
                        phoneControls(track, height: size.height)
                    }
                }
            } else {
                scrollingPlayer(size.height) {
                    VStack(spacing: 0) {
                        phoneArtwork(track, side: side, fits: controlScroll == .fits)
                        phoneControls(track, height: max(0, size.height - side))
                    }
                }
            }
        }
    }

    private func phoneArtwork(_ track: Track, side: CGFloat, fits: Bool) -> some View {
        artwork(track, fits: fits)
            .frame(width: side, height: side)
            .mask {
                if visual == .none && !inlineLyrics {
                    LinearGradient(colors: [.black, .clear], startPoint: UnitPoint(x: 0.5, y: 0.78), endPoint: .bottom)
                } else { Color.black }
            }
    }

    private func phoneControls(_ track: Track, height: CGFloat) -> some View {
        VStack(spacing: 0) {
            phoneMetadata(track)
            PlaybackBar(player: player, options: player.preferences.timeline, values: values,
                        partial: partialWaveform, status: waveformStatus, stacked: true)
                .padding(.horizontal, 12)
            PlayerFeedback(player: player, session: session, track: track, field: .rating,
                           open: showRating, changed: feedbackChanged)
                .id(feedbackRevision)
                .frame(maxWidth: 220).frame(height: 44)
            Spacer(minLength: 4)
            phoneTransport
            Spacer(minLength: 10)
            HStack(spacing: 0) {
                Button(action: toggleLyrics) {
                    AppGlyph(name: "mic_vocal").frame(width: 22, height: 22)
                        .foregroundStyle(inlineLyrics ? uiColors.accent : uiColors.text)
                        .frame(width: 48, height: 48).contentShape(Rectangle())
                }
                .accessibilityLabel(Text(inlineLyrics ? language[.hideLyrics] : language[.lyrics]))
                .accessibilityAddTraits(inlineLyrics ? .isSelected : [])
                .frame(maxWidth: .infinity)
                if !portrait {
                    VisualChoices(phoneTools: true).foregroundStyle(uiColors.text)
                        .frame(maxWidth: .infinity)
                }
                Button(action: showQueue) {
                    AppGlyph(name: "list_music").frame(width: 22, height: 22).foregroundStyle(uiColors.text)
                        .frame(width: 48, height: 48).contentShape(Rectangle())
                }
                .accessibilityLabel(Text(language[.queue]))
                .frame(maxWidth: .infinity)
            }.buttonStyle(.plain)
                .padding(.horizontal, portrait ? -14 : 0)
            StationControls(player: player)
        }
        .frame(maxWidth: .infinity, minHeight: height)
        .contentShape(Rectangle())
        .playerSwipe(.playing, scroll: controlScroll) { pane in
            if pane == .mini { expanded = false } else { showQueue() }
        }
    }

    private func phoneMetadata(_ track: Track) -> some View {
        HStack(alignment: .top, spacing: 4) {
            VStack(alignment: .leading, spacing: 0) {
                metadata(track, field: .title) {
                    Text(track.title).font(.title3.bold()).lineLimit(1)
                        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                }
                if player.reconnecting || player.buffering || player.failed {
                    Text(player.reconnecting ? "Reconnecting…" : player.buffering ? language[.buffering] :
                            session.offlineOnly ? "Can’t play this track offline" : "Can’t stream this track")
                        .font(.subheadline).foregroundStyle(uiColors.muted).frame(minHeight: 44)
                } else {
                    HStack(spacing: 6) {
                        if !track.artistName.isEmpty {
                            metadata(track, field: .artist) {
                                Text(track.artistName).foregroundStyle(uiColors.text).frame(minHeight: 44)
                            }
                        }
                        if !portrait && !track.artistName.isEmpty && !track.albumTitle.isEmpty { Text("·") }
                        if !track.albumTitle.isEmpty && (!portrait || track.artistName.isEmpty) {
                            metadata(track, field: .album) {
                                Text(track.albumTitle).foregroundStyle(uiColors.muted).frame(minHeight: 44)
                            }
                        }
                    }.font(.body).lineLimit(1)
                }
            }
            .padding(.leading, 12).trackSwipe(player, session: session)
            PlayerFeedback(player: player, session: session, track: track, field: .favorite,
                           open: showRating, changed: feedbackChanged)
                .id(feedbackRevision)
                .frame(width: 44, height: 44)
            Button(action: showActions) {
                AppGlyph(name: "ellipsis_vertical").frame(width: 21, height: 21)
                    .foregroundStyle(uiColors.text)
                    .frame(width: 44, height: 44).contentShape(Rectangle())
            }.buttonStyle(.plain).accessibilityLabel(Text(language[.more]))
                .accessibilityIdentifier("player-more-actions")
        }
    }

    private var phoneTransport: some View {
        let order = player.upcomingOrder
        let finding = player.radioStatus == .finding
        let playLabel = finding ? language[.stopAutoplay] : player.failed ? language[.retry] :
            player.playing ? language[.pause] : language[.play]
        let playSymbol = player.failed ? "refresh_cw" : player.playing ? "pause_filled" : "play_filled"
        let canAdvance = player.canAdvanceFromControls
        return HStack(spacing: 0) {
            Button { player.repeatMode = (player.repeatMode + 1) % 3 } label: {
                AppGlyph(name: player.repeatMode == 1 ? "repeat_1" : "repeat").frame(width: 18, height: 18)
                    .foregroundStyle(player.repeatMode == 0 ? uiColors.text : uiColors.accent)
                    .frame(width: 44, height: 44).background(player.repeatMode == 0 ? .clear : uiColors.phoneRaised, in: Circle())
                    .frame(maxWidth: .infinity, minHeight: 56).contentShape(Rectangle())
            }
            .accessibilityLabel(Text([language[.repeatOff], language[.repeatOne], language[.repeatAll]][player.repeatMode]))
            .accessibilityAddTraits(player.repeatMode != 0 ? .isSelected : [])
            .disabled(player.listeningAlong != nil)
            Button(action: player.previous) {
                AppGlyph(name: "skip_back").frame(width: 28, height: 28)
                    .frame(maxWidth: .infinity, minHeight: 56).contentShape(Rectangle())
            }.accessibilityLabel(Text(language[.previousTrack]))
            Button(action: player.toggle) {
                Group {
                    if finding { Image(systemName: "stop.fill").resizable().scaledToFit().padding(6) }
                    else { AppGlyph(name: playSymbol) }
                }
                .frame(width: 30, height: 30).foregroundStyle(uiColors.onAction)
                .frame(width: 54, height: 54).background(uiColors.action, in: Circle())
                .frame(maxWidth: .infinity, minHeight: 56).contentShape(Rectangle())
            }.accessibilityLabel(Text(playLabel))
            Button(action: player.next) {
                AppGlyph(name: "skip_forward").frame(width: 28, height: 28)
                    .frame(maxWidth: .infinity, minHeight: 56).contentShape(Rectangle())
            }
            .accessibilityLabel(Text(language[.nextTrack]))
            .disabled(!canAdvance).opacity(canAdvance ? 1 : 0.55)
            Button(action: player.toggleShuffle) {
                AppGlyph(name: "shuffle").frame(width: 18, height: 18)
                    .foregroundStyle(order.shuffled ? uiColors.accent : uiColors.text)
                    .frame(width: 44, height: 44).background(order.shuffled ? uiColors.phoneRaised : .clear, in: Circle())
                    .frame(maxWidth: .infinity, minHeight: 56).contentShape(Rectangle())
            }
            .accessibilityLabel(Text(order.shuffled ? language[.restoreOrder] : language[.shuffleUpcoming]))
            .accessibilityAddTraits(order.shuffled ? .isSelected : [])
            .disabled(!order.canToggle(player.index)).opacity(order.canToggle(player.index) ? 1 : 0.55)
        }
        .buttonStyle(.plain)
        .foregroundStyle(uiColors.text)
    }
    #endif

    private var nextPanel: some View {
        NextPanel(player: player, session: session, artwork: false, close: showQueue)
    }

    private func customPlayer(_ track: Track, _ layout: PlayerGrid) -> some View {
        let backdrop = layout.immersive ? layout.item(.fireplace) : nil
        let fallback = layout.needsToggle && !embeddedTransport
        let art = layout.item(.artwork)?.artwork
        let deck = art?.hasTransport == true
        return VStack(spacing: 0) {
            // The grid clips tiles to its bounds. Draw a full-size fireplace behind
            // it so the image reaches the edges while controls stay inside the safe area.
            PlayerCanvas(grid: layout, tiles: backdrop == nil ? nil : layout.displayTiles.filter { $0.field != .fireplace }) { tile in
                gridItem(track, tile)
                    .environment(\.deckArtwork, tile.field == .artwork && tile.artwork.hasTransport ? tile : nil)
                    .font(.system(size: CGFloat(tile.iconSize ?? (television ? 28 : 20))))
                    .buttonStyle(GridKeyStyle(style: tile.keyStyle(art), finish: tile.buttonFinish, tile: tile,
                                              active: keyActive(tile.field)))
                    .padding(CGFloat(tile.padding))
            }
            .background {
                if let backdrop { fireplace(backdrop).ignoresSafeArea(.container) }
            }
            if !layout.immersive && (fallback || layout.item(.more) == nil) {
                HStack {
                    if fallback {
                        if deck && layout.item(.previous) == nil { control(language[.previous], "backward.end.fill", player.previous) }
                        playControl
                        if deck && layout.item(.next) == nil {
                            control(language[.next], "forward.end.fill", player.next)
                                .disabled(!television && !player.canAdvanceFromControls)
                        }
                    }
                    if layout.item(.more) == nil { control(language[.more], "ellipsis", showActions) }
                }
            }
            if !layout.immersive {
                StationControls(player: player)
                #if os(iOS)
                if layout.item(.output) == nil { AudioOutput(player: player) }
                #endif
            }
        }.onPreferenceChange(EmbeddedTransport.self) { embeddedTransport = $0 }
        .task(id: embeddedTransport) {
            await Task.yield()
            guard television, !Task.isCancelled, !embeddedTransport else { return }
            if layout.splitTransport { splitFocus = player.playing || player.radioStatus == .finding ? .pause : .play }
            else { transportFocus = true }
        }
    }

    private func keyActive(_ field: PlayerField) -> Bool {
        switch field {
        case .repeatMode: return player.repeatMode != 0
        case .shuffle: return player.upcomingOrder.shuffled
        case .lyrics: return inlineLyrics
        case .sleep: return player.sleepLabel != nil
        default: return false
        }
    }

    private func fireplace(_ tile: PlayerTile) -> some View {
        Fireplace(tile: tile, active: phase == .active && !artworkOpen,
                  volume: tile.fireplaceVolume(rendering: player.playing && player.rendering && !player.failed,
                                               localVolume: player.volumePolicy.receiver ? nil : player.volume))
    }

    @ViewBuilder private func gridItem(_ track: Track, _ tile: PlayerTile) -> some View {
        switch tile.field {
        case .fireplace: fireplace(tile)
        case .clock: PlayerClock(tile: tile, active: phase == .active && !artworkOpen)
        case .artwork: artwork(track, onGrid: true)
        case .volume: PlayerVolume(player: player, tile: tile)
        case .timeline, .seek:
            if tile.rotary == true { SeekDial(player: player, tile: tile) }
            else {
                PlaybackBar(player: player, options: tile.timeline, values: values,
                            partial: partialWaveform, status: waveformStatus, tile: tile)
                    .background {
                        if tile.showsFader {
                            RoundedRectangle(cornerRadius: 6).fill(ListeningColors.rgb(0x1b2328))
                                .opacity(Double(tile.appearance.faderOpacity ?? 100) / 100)
                        }
                    }
            }
        case .download:
            if let store = player.downloads {
                GridDownload(store: store, track: track).id(track.id)
            } else {
                Text("Downloads unavailable").font(.caption).minimumScaleFactor(0.5)
            }
        case .upNext:
            if tile.preview {
                ScrollView {
                    VStack(alignment: .leading, spacing: television ? 16 : 6) {
                        Button(action: showQueue) {
                            if tile.buttonLabel == nil {
                                Label(tile.customTitle ?? language[.upNext], systemImage: "music.note.list")
                                    .lineLimit(1).minimumScaleFactor(0.55)
                            } else {
                                Image(systemName: "music.note.list")
                                    .accessibilityLabel(Text(tile.customTitle ?? language[.upNext]))
                            }
                        }.frame(maxWidth: .infinity, minHeight: television ? 72 : 48)
                        NextPanel(player: player, session: session, artwork: false, close: showQueue, compact: true)
                            .buttonStyle(.automatic).font(.body)
                    }.padding(television ? 12 : 2)
                }.preserveVerticalScroll()
            } else if let title = tile.customTitle, tile.buttonLabel == nil {
                Button(action: showQueue) { Text(title).lineLimit(1).minimumScaleFactor(0.55) }
            } else {
                control(tile.customTitle ?? language[.upNext], "music.note.list", tile: tile, showQueue)
            }
        case .queuePanel:
            EmbeddedQueue(player: player, session: session, open: showQueue)
                .buttonStyle(.automatic).font(.body)
        case .toggle:
            let finding = player.radioStatus == .finding
            let label = finding ? language[.stopAutoplay] : player.failed ? language[.retry] : player.playing ? language[.pause] : language[.play]
            let icon = finding ? "stop.fill" : player.failed ? "arrow.clockwise" : player.playing ? "pause.fill" : tile.playIcon ? "play" : "play.fill"
            Button(action: player.toggle) {
                gridSymbol(icon, tile: tile, primary: true)
            }.focused($transportFocus).accessibilityLabel(Text(label))
        case .play, .pause:
            let pause = tile.field == .pause
            let finding = player.radioStatus == .finding
            let available = pause == (player.playing || finding)
            let icon = pause ? (finding ? "stop.fill" : "pause.fill") : (player.failed ? "arrow.clockwise" : tile.playIcon ? "play" : "play.fill")
            let label = pause ? (finding ? language[.stopAutoplay] : language[.pause]) : (player.failed ? language[.retry] : language[.play])
            control(label, icon, tile: tile) {
                guard available else { return }
                if pause { player.pause() } else { player.resume() }
            }
            .focused($splitFocus, equals: tile.field)
            .disabled(!television && !available)
            .opacity(available ? 1 : 0.55)
        case .trackRadio: control("Track radio", "dot.radiowaves.left.and.right") { soundMix(track) }
        case .previous: control(language[.previous], "backward.end.fill", tile: tile, player.previous)
        case .next:
            control(language[.next], "forward.end.fill", tile: tile, player.next)
                .disabled(!television && !player.canAdvanceFromControls)
        case .repeatMode:
            control([language[.repeatOff], language[.repeatOne], language[.repeatAll]][player.repeatMode],
                    player.repeatMode == 1 ? "repeat.1" : "repeat") { player.repeatMode = (player.repeatMode + 1) % 3 }
                .disabled(player.listeningAlong != nil)
                .overlay(alignment: .bottom) { if player.repeatMode != 0 { Capsule().fill(.tint).frame(height: 3) } }
        case .shuffle: ShuffleButton(player: player)
        case .close: control(language[.closePlayer], "chevron.down") { collapse() }
        case .favorite, .rating:
            PlayerFeedback(player: player, session: session, track: track,
                           field: tile.field == .favorite ? .favorite : .rating, open: showRating, changed: feedbackChanged,
                           style: tile.keyStyle(grid?.item(.artwork)?.artwork), tile: tile)
                .id(feedbackRevision)
        case .playlist:
            control("Add to playlist", "text.badge.plus") { playlist(track) }
                .disabled(session.offlineOnly)
        case .quality: SignalShortcut(session: session, player: player, track: track, badge: true)
        case .sleep: control(player.sleepLabel.map { "Sleep · " + $0 } ?? language[.timer], player.sleepLabel == nil ? "moon" : "moon.fill", showSleep)
        case .output:
            AudioOutput(player: player, compact: true)
        case .more: control(language[.more], "ellipsis", showActions)
        case .queue: control(language[.queue], "music.note.list", showQueue)
        case .lyrics:
            control(inlineLyrics ? language[.hideLyrics] : language[.lyrics], "music.mic", toggleLyrics)
                .accessibilityAddTraits(inlineLyrics ? .isSelected : [])
                .overlay(alignment: .bottom) {
                    if inlineLyrics { Capsule().fill(.tint).frame(height: 3) }
                }
        case .settings: control("Player settings", "gearshape", showSettings)
        case .levels:
            Button {
                if grid?.item(.artwork) == nil {
                    fullVisual(visual.signal(last: lastSignal))
                } else {
                    let next = visual.toggled(last: lastSignal, artwork: previousArtwork)
                    if visual.audioReactive { lastSignal = visual } else { previousArtwork = visual }
                    inlineLyrics = false
                    visual = next
                }
            } label: { gridSymbol("waveform", tile: tile, primary: false) }
            .accessibilityLabel(language[.playbackVisual])
            .accessibilityValue(Text(grid?.item(.artwork) == nil ? language[.fullScreen] : visual.label(language)))
        default:
            metadata(track, field: tile.field) {
                DeckCaption(tile: tile, text: gridCaption(track, tile), hearth: grid?.item(.fireplace) != nil)
            }
        }
    }

    private func gridCaption(_ track: Track, _ tile: PlayerTile) -> String {
        func clock(_ time: Double) -> String {
            guard time.isFinite, time >= 0, time <= 604800 else { return "–:––" }
            return String(format: "%d:%02d", Int(time) / 60, Int(time) % 60)
        }
        switch tile.field {
        case .elapsed: return clock(player.position)
        case .duration: return player.duration > 0 ? clock(player.duration) : "–:––"
        case .remaining: return player.duration > 0 ? "−" + clock(max(0, player.duration - player.position)) : "–:––"
        default:
            return tile.caption(title: track.title, artist: track.artistName, album: track.albumTitle,
                                index: player.windowStart + player.index, count: player.queueCount.total, position: player.position,
                                duration: player.duration, moreUnknown: player.queueCount.unknown)
        }
    }

    private func artwork(_ track: Track, onGrid: Bool = false, fits: Bool = false, bleed: Bool = false) -> some View {
        Group {
            if bleed { Color.clear }
            else { Color.clear.aspectRatio(1, contentMode: .fit) }
        }
            .frame(maxWidth: onGrid || (!television && expanded) ? .infinity : television && expanded ? 710 : 320,
                   maxHeight: onGrid ? .infinity : nil)
            .background(GeometryReader { proxy in
                Color.clear.preference(key: LyricArea.self, value: proxy.size)
            })
            .overlay {
                if inlineLyrics && expanded && !artworkOpen {
                    LyricsView(session: session, track: track, player: player, expand: showLyrics,
                               close: { inlineLyrics = false })
                        .id(track.id).buttonStyle(.automatic)
                } else {
                    DeckPlacement { playerCover(onGrid: onGrid, fits: fits, bleed: bleed) }
                }
            }
            .task(id: track.artworkKey) {
                let limit = television ? 2048 : 1536
                if let hit = player.cachedCurrentArtwork(track.artworkKey, limit: limit) {
                    art = (track.artworkKey, UIImage(cgImage: hit))
                    return
                }
                art = nil
                if let data = await player.currentArtwork(track.artworkKey),
                   let image = await AlbumThumbnail.decode(data, limit: limit), !Task.isCancelled {
                    player.cacheCurrentArtwork(image, for: track.artworkKey, limit: limit)
                    art = (track.artworkKey, UIImage(cgImage: image))
                }
            }
            .onDisappear { art = nil }
    }

    private func playerCover(onGrid: Bool, fits: Bool, bleed: Bool) -> some View {
        let key = player.current?.artworkKey ?? ""
        let limit = television ? 2048 : 1536
        let visibleArt: UIImage? = (art?.key == key ? art?.image : nil)
            ?? player.cachedCurrentArtwork(key, limit: limit).map { UIImage(cgImage: $0) }
        return Group {
            if bleed { Color.clear }
            else { Color.clear.aspectRatio(1, contentMode: .fit) }
        }.overlay {
            if let visibleArt {
                Image(uiImage: visibleArt).resizable().aspectRatio(contentMode: bleed ? .fill : .fit)
            } else {
                Image(systemName: "music.note").font(.system(size: 120)).foregroundStyle(.tint)
            }
        }
        .background(uiColors.surface)
        .modifier(CoverDisplay(player: player, expanded: expanded, visible: !artworkOpen,
                               artwork: onGrid ? grid?.item(.artwork) : nil,
                               primary: onGrid && grid?.needsToggle == true && (grid?.item(.artwork)?.artwork.hasTransport == true)))
        .clipShape(RoundedRectangle(cornerRadius: bleed ? 0 : 26))
        .playerSwipe(.playing, enabled: expanded && (onGrid || fits)) { pane in
            if pane == .mini { expanded = false } else { showQueue() }
        }
        .trackSwipe(player, session: session)
    }

    @ViewBuilder
    private func metadata<Label: View>(_ track: Track, field: PlayerField, @ViewBuilder label: () -> Label) -> some View {
        let link: TrackLink? = field == .album ? .album : field == .artist ? .artist : nil
        let visible = field == .artist ? !track.artistName.isEmpty : field == .album ? !track.albumTitle.isEmpty : !track.title.isEmpty
        if visible && (field == .title || link != nil) {
            #if os(tvOS)
            Button {
                if let link { follow(track, link) } else { details = track }
            } label: { label() }
            .buttonStyle(GridKeyStyle())
            .accessibilityHint(Text(link?.rawValue ?? "Track details"))
            #else
            label().foregroundStyle(field == .title ? uiColors.accent : Color.secondary)
                .contentShape(Rectangle())
                .onTapGesture { if let link { follow(track, link) } else { details = track } }
                .accessibilityAddTraits(.isButton)
                .accessibilityHint(Text(link?.rawValue ?? "Track details"))
            #endif
        } else { label().foregroundStyle(.secondary) }
    }

    @ViewBuilder
    private func controls(_ track: Track) -> some View {
        metadata(track, field: .title) {
            Text(track.title).font(television && expanded ? .title.bold() : .title2.bold()).lineLimit(1)
                .frame(minHeight: 40)
        }.trackSwipe(player, session: session)
        if player.reconnecting { Text("Reconnecting…").foregroundStyle(.secondary) }
        else if player.buffering { Text(language[.buffering]).foregroundStyle(.secondary) }
        else if player.failed { Text(session.offlineOnly ? "Can’t play this track offline" : "Can’t stream this track").foregroundStyle(.secondary) }
        else {
            HStack {
                if !track.artistName.isEmpty {
                    metadata(track, field: .artist) { Text(track.artistName).lineLimit(1).frame(minHeight: 40) }
                }
                if !track.artistName.isEmpty && !track.albumTitle.isEmpty { Text("·").foregroundStyle(.secondary) }
                if !track.albumTitle.isEmpty {
                    metadata(track, field: .album) { Text(track.albumTitle).lineLimit(1).frame(minHeight: 40) }
                }
            }.trackSwipe(player, session: session)
        }
        PlaybackBar(player: player, options: player.preferences.timeline, values: values)
        HStack(spacing: television ? 26 : 10) {
            control(language[.previous], "backward.end.fill", player.previous)
            control("Back ten seconds", "gobackward.10") { player.seek(by: -10) }
            playControl
            control("Forward ten seconds", "goforward.10") { player.seek(by: 10) }
            control(language[.next], "forward.end.fill", player.next)
        }
        if expanded {
            HStack(spacing: television ? 24 : 8) {
                PlayerFeedback(player: player, session: session, track: track, field: .favorite,
                               open: showRating, changed: feedbackChanged)
                    .id(feedbackRevision)
                    .frame(width: television ? 64 : 44)
                PlayerFeedback(player: player, session: session, track: track, field: .rating,
                               open: showRating, changed: feedbackChanged)
                    .id(feedbackRevision)
                    .frame(maxWidth: television ? 320 : 225)
            }.frame(height: television ? 64 : 44)
        }
        if expanded {
            HStack {
                Button(inlineLyrics ? language[.hideLyrics] : language[.lyrics], action: toggleLyrics)
                VisualChoices()
                Button("More", action: showActions)
            }.font(.caption)
        } else {
            SplitPlayerActions(player: player, model: model, track: track, playerOrigin: $playerOrigin,
                               expand: { expanded = true },
                               lyrics: toggleLyrics, rate: showRating, more: showActions)
        }
        StationControls(player: player)
        #if os(iOS)
        AudioOutput(player: player)
        #endif
        if expanded {
            HStack {
                ShuffleButton(player: player)
                RepeatButton(player: player)
                if let album = track.albumPin { PinButton(album, model: model, specifyKind: true) }
            }.font(.caption)
        }
    }

    private var playControl: some View {
        let finding = player.radioStatus == .finding
        return control(finding ? language[.stopAutoplay] : player.failed ? language[.retry] : player.playing ? language[.pause] : language[.play],
                       finding ? "stop.fill" : player.failed ? "arrow.clockwise" : player.playing ? "pause.fill" : "play.fill",
                       player.toggle).focused($transportFocus)
    }

    @ViewBuilder private func gridSymbol(_ icon: String, tile: PlayerTile, primary: Bool) -> some View {
        if tile.appearance.iconMode == "fill" {
            GeometryReader { bounds in
                let side = min(bounds.size.width, bounds.size.height) * 0.58
                Image(systemName: icon).resizable().scaledToFit().frame(width: side, height: side)
                    .position(x: bounds.size.width / 2, y: bounds.size.height / 2)
            }.contentShape(Rectangle())
        } else if primary {
            Image(systemName: icon).font(.system(size: CGFloat(tile.iconSize ?? (television ? 38 : 30))))
                .frame(maxWidth: .infinity, maxHeight: .infinity)
        } else {
            Image(systemName: icon).frame(width: television ? 48 : 40, height: 44)
        }
    }

    private func control(_ text: String, _ icon: String, tile: PlayerTile? = nil, _ action: @escaping () -> Void) -> some View {
        Button(action: action) {
            if let tile { gridSymbol(icon, tile: tile, primary: false) }
            else { Image(systemName: icon).frame(width: television ? 48 : 40, height: 44) }
        }.accessibilityLabel(Text(text))
    }
}

struct NextPanel: View {
    @Environment(\.appLanguage) private var language
    @ObservedObject var player: LibraryPlayer
    let session: DroppedNeedle.LibrarySession
    let artwork: Bool
    let close: () -> Void
    var compact = false
    var focusBackOnAppear = true
    @FocusState private var focused: Bool

    @State private var editing: UpcomingEdit?
    #if os(iOS)
    @State private var reposition: UpcomingEdit?
    #endif

    private var header: some View {
        HStack {
            Text(language[.upNext]).font(.headline).foregroundStyle(.tint)
            Spacer()
            Button(artwork ? language[.backToArtwork] : language[.fullQueue], action: close)
                .font(.caption).focused($focused)
                .task {
                    if artwork && focusBackOnAppear {
                        await Task.yield()
                        if !Task.isCancelled { focused = true }
                    }
                }
        }
        #if os(tvOS)
        .modifier(QueueEditMenu(player: player, editing: $editing, more: nil, moved: { _ in }))
        #else
        .onChange(of: player.occurrence) { _ in reposition = nil }
        .onChange(of: player.upcomingOrder) { _ in reposition = nil }
        .onChange(of: player.windowStart) { _ in reposition = nil }
        .onChange(of: player.queueRevision) { _ in reposition = nil }
        .fullScreenCover(isPresented: Binding(get: { reposition != nil }, set: { if !$0 { reposition = nil } })) {
            if let edit = reposition {
                MoveDialog(title: edit.song.title, scope: "Loaded queue", range: edit.moves, entry: edit.entry,
                           cancel: { reposition = nil }) { destination in
                    reposition = nil
                    if edit.matches(now: player.index, token: player.occurrence, songs: player.queue,
                                    latest: player.upcomingOrder, windowStart: player.windowStart) {
                        _ = player.editQueue(edit, to: destination)
                    }
                }
            }
        }
        #endif
    }

    var body: some View {
        if !compact {
            Divider()
            header
        }
        if player.stoppingAfterSong {
            Text(language[.sleepAfterSong]).foregroundStyle(.secondary)
        } else if let status = player.queueRefill {
            QueueRefill(player: player, status: status) {
                if !compact { focused = true }
            }
        } else if player.upcomingPositions.isEmpty && player.hasMoreSongs {
            if player.canPageForward {
                Button(language[.loadMoreSongs]) { [origin = player.queueID] in
                    if !compact { focused = true }
                    player.loadMoreSongs(origin: origin)
                }.font(.caption)
            } else {
                Text(language[.queueOffline]).foregroundStyle(.secondary)
            }
        } else if player.upcomingPositions.isEmpty && player.stationStatus == nil {
            QueueTail(prefs: player.preferences, status: player.radioStatus, repeating: player.repeatMode != 0)
        }
        if player.upcomingPositions.isEmpty && !player.stoppingAfterSong && player.queueRefill == nil,
           let station = player.stationStatus {
            switch station.phase {
            case .loading:
                Text(language[.loadingSongs]).foregroundStyle(.secondary)
            case .failed, .exhausted:
                if artwork {
                    Button(station.phase == .failed ? language[.retryLoadingSongs] : language[.checkMoreSongs]) {
                        focused = true
                        player.steer()
                    }
                } else {
                    Text(station.phase == .failed ? language[.loadSongsFailed] : language[.noMoreMatches]).foregroundStyle(.secondary)
                }
            case .ready:
                EmptyView()
            }
        }
        ForEach(player.upcomingPositions, id: \.self) { index in
            if player.queue.indices.contains(index) { nextSong(index) }
        }
    }

    private func nextSong(_ index: Int) -> some View {
        let song = player.queue[index]
        let revision = player.queueRevision
        let spoken = QueueAccessibility(song, index: index, start: player.windowStart, language: language)
        let token = player.occurrence
        let now = player.index
        @MainActor func stillCurrent() -> Bool {
            player.queueRevision == revision && player.occurrence == token && player.index == now &&
                player.queue.indices.contains(index) &&
                player.queue[index].id == song.id
        }
        let prefix = index == player.index ? "Repeating · " : (player.upcomingOrder.picked(index) ? "Your pick · " : "")
        return HStack(spacing: 24) {
            Button {
                guard stillCurrent() else { return }
                player.jump(to: index)
                if artwork { close() }
            } label: {
                HStack(spacing: 24) {
                    if !compact { QueueCover(track: song, session: session, player: player) }
                    VStack(alignment: .leading) {
                        Text(song.title).bold()
                        Text(prefix + song.artistName).font(.caption)
                    }.lineLimit(1)
                    Spacer()
                    Image(systemName: "play.fill")
                }
            }
            .accessibilityLabel(Text(prefix + spoken.label))
            .accessibilityValue(Text(spoken.value))
            if !compact && player.stationStatus == nil && index > now {
                #if os(iOS)
                if let edit = player.editTarget(index) {
                    QueueRowActionMenu(
                        revision: revision,
                        accessibilityLabel: language[.editCommand] + " · " + song.title,
                        playNext: edit.playNext,
                        afterPicks: edit.afterPicks,
                        up: edit.up,
                        down: edit.down,
                        canReposition: edit.moves.first < edit.moves.last,
                        showDetails: false,
                        useAppGlyph: false,
                        tint: nil,
                        onMove: { to, priority in
                            if stillCurrent() { _ = player.editQueue(edit, to: to, prioritize: priority) }
                        },
                        onReposition: { if stillCurrent() { reposition = edit } },
                        onDetails: {},
                        onRemove: { if stillCurrent() { _ = player.editQueue(edit, to: nil) } }
                    ).equatable().accessibilityValue(Text(spoken.value))
                }
                #else
                Button {
                    if stillCurrent() { editing = player.editTarget(index) }
                } label: { Image(systemName: "ellipsis").frame(minWidth: 44, minHeight: 44) }
                    .accessibilityLabel(Text(language[.editCommand] + " · " + song.title))
                    .accessibilityValue(Text(spoken.value))
                #endif
            }
            if !compact && player.stationStatus == nil && index > player.index + 1 {
                Button(language[.albumNext]) {
                    guard stillCurrent(), player.stationStatus == nil else { return }
                    player.moveUpcoming(from: index, to: now + 1, prioritize: true)
                    if artwork { close() }
                }.font(.caption).accessibilityValue(Text(spoken.actionValue))
            }
        }
    }

}

private struct QueueTail: View {
    @Environment(\.appLanguage) private var language
    @ObservedObject var prefs: PlaybackPreferences
    let status: RadioStatus?
    let repeating: Bool

    var body: some View {
        Text(language[message]).foregroundStyle(.secondary)
    }

    private var message: InterfaceLabel {
        if repeating { return .repeatMode }
        if !prefs.autoplay { return .queueEnd }
        if prefs.offlineOnly { return .autoplayOffline }
        return status?.message ?? .similarQueue
    }
}

@MainActor
struct AlbumThumbnail: View {
    let session: DroppedNeedle.LibrarySession
    let id: String
    var side: CGFloat = television ? 84 : 48
    var artist: Pin? = nil
    var tile: String? = nil
    var cacheOnly: SavedMusic? = nil
    var preferredCache: SavedMusic? = nil
    var currentPlayer: LibraryPlayer? = nil
    var portraitFull = false
    var turnCover: AlbumTurn<UIImage>.Cover? = nil
    var group: String? = nil
    var reportTrack: Track? = nil
    @Environment(\.portraitScope) private var portraits
    @State private var loaded: (key: String, image: UIImage)?

    private var portraitKey: String? { portraits.key(artist, tile) }

    private var pixels: Int { portraitFull || side > 512 ? 1024 : side > 120 ? 512 : 168 }

    private var artID: String {
        let origin = tile.map { "tile:" + $0 } ?? ((artist != nil ? "artist:" : "album:") + id)
        let mode = reportTrack != nil ? "report" : cacheOnly != nil ? "saved" : preferredCache != nil ? "preferred" : currentPlayer != nil ? "current" : "library"
        // Scope coalescing to one session and representation. A refresh can replace the same URL.
        let source = "\(session.sessionScope):\(session.offlineOnly):\(mode):\(pixels):\(portraits.sharedCoverRevision):\(origin):\(group ?? "")"
        guard let key = portraitKey else { return source }
        return "portrait:" + key + ":" + String(portraits.revisions[key] ?? 0) + ":" + source
    }

    var body: some View {
        let cachedArt: UIImage? = turnCover?.image
            ?? (loaded?.key == artID ? loaded?.image : nil)
            ?? (pixels <= 512 ? portraits.thumbnails?.cached(artID).map { UIImage(cgImage: $0) } : nil)
            ?? currentPlayer?.cachedCurrentArtwork(id, limit: pixels).map { UIImage(cgImage: $0) }
        Group {
            if let art = cachedArt {
                Image(uiImage: art).resizable().aspectRatio(contentMode: portraitFull ? .fit : .fill)
            }
            else { Image(systemName: artist != nil || tile?.hasPrefix("artist:") == true ? "person.fill" : "opticaldisc").foregroundStyle(.secondary) }
        }
        .frame(width: side, height: side)
        .clipShape(RoundedRectangle(cornerRadius: portraitFull || tile != nil ? 0 : artist != nil ? side / 2 : 8))
        .task(id: artID) {
            let key = artID
            if let hit = (pixels <= 512 ? portraits.thumbnails?.cached(key) : nil)
                ?? currentPlayer?.cachedCurrentArtwork(id, limit: pixels) {
                loaded = (key, UIImage(cgImage: hit))
                return
            }
            loaded = nil
            let result: UIImage?
            if let turnCover {
                result = await turnCover.resolve { await load() }
            } else {
                result = await load()
            }
            if !Task.isCancelled, let result { loaded = (key, result) }
        }
        .onDisappear { loaded = nil }
    }

    @MainActor private func load() async -> UIImage? {
        let image: CGImage?
        if pixels <= 512, let pool = portraits.thumbnails {
            image = await pool.image(artID) { await self.readThumbnail() }
        } else { image = await readThumbnail() }
        guard !Task.isCancelled, let image else { return nil }
        return UIImage(cgImage: image)
    }

    private func readThumbnail() async -> CGImage? {
        let data: Data?
        if let key = portraitKey, let custom = await PortraitFiles.shared.read(key) { data = custom }
        else if let reportTrack {
            if let saved = await preferredCache?.cover(reportTrack) { data = saved }
            else if session.offlineOnly { data = await session.cachedArtwork(reportTrack) }
            else { data = try? await session.cover(reportTrack) }
        }
        else if let cacheOnly {
            if let saved = await cacheOnly.cover(id) { data = saved }
            else { data = await session.cachedArtwork(id, artist: artist, tile: tile) }
        }
        else if let tile { data = try? await session.artwork(tile) }
        else if let artist { data = try? await session.artistImage(artist) }
        else if let currentPlayer { data = await currentPlayer.currentArtwork(id) }
        else if let saved = await preferredCache?.cover(id) { data = saved }
        else { data = try? await session.cover(albumId: id, cache: true, group: group) }
        guard let data else { return nil }
        return await Self.decode(data, limit: pixels)
    }

    // Decode on the generic executor before the image reaches SwiftUI.
    nonisolated static func decode(_ data: Data, limit: Int) async -> CGImage? {
        guard !Task.isCancelled, let source = CGImageSourceCreateWithData(data as CFData, nil) else { return nil }
        let options: [CFString: Any] = [kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true, kCGImageSourceShouldCacheImmediately: true,
            kCGImageSourceThumbnailMaxPixelSize: limit]
        return CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary)
    }

}

#endif
