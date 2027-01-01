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
    @Environment(\.landscapeDeck) private var landscapeDeck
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
    let expired: () -> Void
    let playlist: (Track) -> Void
    let soundMix: (Track) -> Void
    let fullVisual: (Visualizer) -> Void
    @AppStorage(Visualizer.signalPreference) private var lastSignal = Visualizer.defaultSignal
    var feedbackRevision = 0
    @FocusState private var splitFocus: PlayerField?
    @State private var embeddedTransport = false
    @State private var naturalHeight: CGFloat = .infinity
    @State private var art: (key: String, image: UIImage)?
    @State private var details: Track?
    @State private var showSignalReport = false
    @State private var showJamPanel = false
    @FocusState private var transportFocus: Bool

    // Both progress controls share one decoder for this queue occurrence.
    @Environment(\.scenePhase) private var phase
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    #if os(iOS)
    @State private var containerSize = CGSize.zero
    @State private var orientationTick = 0
    #endif
    @State private var waveform: PlaybackWaveform?
    private var request: UUID? {
        let builtIn = player.preferences.timeline.style == .waveform
        let wanted = expanded ? (grid?.usesWaveform ?? (television || builtIn)) : builtIn
        return PlaybackWaveform.request(player, active: !artworkOpen && phase == .active && wanted)
    }
    private var values: [Float] { waveform?.occurrence == request ? waveform?.peaks ?? [] : [] }
    private var partialWaveform: Bool { waveform?.occurrence == request ? waveform?.partial ?? false : false }
    private var waveformStatus: String? { waveform?.occurrence == request ? waveform?.status : nil }

    var body: some View {
        content.readWaveform(player, request: request, result: $waveform)
            #if os(iOS)
            .background {
                GeometryReader { geo in
                    Color.clear
                        .onAppear { containerSize = geo.size }
                        .onChange(of: geo.size) { next in
                            if containerSize != .zero && next != containerSize {
                                containerSize = next
                                orientationTick &+= 1
                            } else {
                                containerSize = next
                            }
                        }
                }
                .allowsHitTesting(false)
                .accessibilityHidden(true)
            }
            .animation(reduceMotion ? nil : .spring(response: 0.36, dampingFraction: 0.86), value: grid)
            .animation(reduceMotion ? nil : .spring(response: 0.36, dampingFraction: 0.86), value: orientationTick)
            #endif
            .onPreferenceChange(LyricArea.self) { size in
                area = size
                if !canEmbed(size) { inlineLyrics = false }
            }
            .onChange(of: visual) { _ in inlineLyrics = false }
            .onChange(of: grid) { _ in inlineLyrics = false }
            .onChange(of: player.occurrence) { _ in showSignalReport = false }
            .sheet(item: $details) { song in
                TrackReportSheet(session: session, player: player, track: song)
            }
            .sheet(isPresented: $showSignalReport) {
                if let track = player.current {
                    SignalReport(session: session, player: player, track: track)
                }
            }
            .sheet(isPresented: $showJamPanel) {
                JamPanel(session: session, player: player, expired: expired, song: nil, library: nil)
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
                calderaTelevisionStage(track)
                    .task {
                        await Task.yield()
                        if !Task.isCancelled { transportFocus = true }
                    }
            } else {
                stackedPlayer(track)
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

    private var nextPanel: some View {
        NextPanel(player: player, session: session, artwork: false, close: showQueue)
    }

    private func calderaVisibleArt(for track: Track) -> UIImage? {
        let key = track.artworkKey
        let limit = 2048
        return (art?.key == key ? art?.image : nil)
            ?? player.cachedCurrentArtwork(key, limit: limit).map { UIImage(cgImage: $0) }
    }

    private func calderaSignalLabel(for track: Track) -> String {
        if let format = player.streamInfo?.format, !format.isEmpty {
            return format
        }
        let reportAudio = TrackReport(track).audio
        if !reportAudio.isEmpty { return reportAudio }
        if let codec = CodecBadgeFormatter.badge(for: track, compact: false) { return codec }
        return language[.signalQuality]
    }

    private var calderaTimelineOptions: TimelineOptions {
        let base = player.preferences.timeline
        return TimelineOptions(
            seekStyle: .waveform,
            showElapsed: base.showElapsed,
            showDuration: base.showDuration,
            showRemaining: base.showRemaining
        )
    }

    @ViewBuilder
    private func calderaBackdrop(for track: Track) -> some View {
        let visibleArt = calderaVisibleArt(for: track)
        ZStack {
            uiColors.canvas
            if visual.audioReactive && phase == .active && player.rendering && !player.failed {
                PlayerVisual(player: player, backdrop: true)
                    .opacity(0.28)
                    .blur(radius: 12)
                    .allowsHitTesting(false)
                    .accessibilityHidden(true)
            } else if let visibleArt {
                Image(uiImage: visibleArt)
                    .resizable()
                    .scaledToFill()
                    .blur(radius: 96)
                    .opacity(0.24)
                    .allowsHitTesting(false)
                    .accessibilityHidden(true)
            }
            RadialGradient(
                colors: [uiColors.accent.opacity(0.08), uiColors.canvas.opacity(0.45), uiColors.canvas.opacity(0.92)],
                center: .topLeading,
                startRadius: 80,
                endRadius: 1100
            )
            LinearGradient(
                colors: [uiColors.canvas.opacity(0.35), uiColors.canvas.opacity(0.78)],
                startPoint: .top,
                endPoint: .bottom
            )
        }
        .ignoresSafeArea()
    }

    private func calderaTelevisionStage(_ track: Track) -> some View {
        let canJam = !session.offlineOnly && player.downloads?.online != false
        let jamTitle = player.listeningAlong?.jam?.name ?? "Listen Together"
        let jamActive = player.listeningAlong != nil

        return GeometryReader { stage in
            let stageWidth = stage.size.width
            let artColumnWidth = min(560.0, max(340.0, stageWidth * 0.38))
            let peekWidth = min(330.0, max(250.0, stageWidth * 0.19))

            VStack(spacing: 24) {
                // Top quiet stage bar
                HStack(spacing: 18) {
                    HStack(spacing: 14) {
                        AppGlyph(name: "symbol")
                            .frame(width: 44, height: 28)
                            .foregroundStyle(uiColors.accent.opacity(0.92))
                            .accessibilityLabel("OtoHari")
                        Text((player.queueName?.name ?? "NOW PLAYING") + "  ·  \(player.windowStart + player.index + 1) / \(player.queueCount.label)")
                            .font(.callout.monospacedDigit())
                            .foregroundStyle(uiColors.muted.opacity(0.85))
                            .lineLimit(1)
                    }
                    Spacer(minLength: 16)
                    HStack(spacing: 14) {
                        Button {
                            showSignalReport = true
                        } label: {
                            HStack(spacing: 8) {
                                Image(systemName: "waveform.path.ecg")
                                    .foregroundStyle(uiColors.accent)
                                Text(calderaSignalLabel(for: track))
                                    .lineLimit(1)
                            }
                            .font(.caption.weight(.semibold).monospacedDigit())
                        }
                        .buttonStyle(CalderaStagePillStyle(highlighted: player.streamInfo != nil))
                        .accessibilityLabel(Text(language[.signalPath]))
                        .accessibilityValue(Text(calderaSignalLabel(for: track)))

                        if canJam {
                            Button {
                                showJamPanel = true
                            } label: {
                                HStack(spacing: 8) {
                                    Image(systemName: "person.2.wave.2.fill")
                                        .foregroundStyle(jamActive ? uiColors.onAction : uiColors.accent)
                                    Text(jamTitle)
                                        .lineLimit(1)
                                }
                                .font(.caption.weight(.semibold))
                            }
                            .buttonStyle(CalderaStagePillStyle(filled: jamActive, highlighted: jamActive))
                            .accessibilityLabel(Text("Listen Together"))
                            #if os(tvOS)
                            TVJamGuestShortcut(session: session, page: player.listeningAlong, expired: expired)
                                .font(.caption.weight(.semibold))
                                .buttonStyle(CalderaStagePillStyle())
                            #endif
                        }
                    }
                }
                .padding(.horizontal, 12)

                // 10-foot 3-zone living-room stage
                HStack(alignment: .center, spacing: 40) {
                    // Left (~42%): Square artwork + ambient elevation glow + live L/R VU level bar
                    VStack(spacing: 18) {
                        artwork(track)
                            .frame(width: artColumnWidth, height: artColumnWidth)
                            .shadow(color: uiColors.accent.opacity(0.14), radius: 34, y: 12)
                            .shadow(color: .black.opacity(0.65), radius: 28, y: 16)
                        CalderaStereoVUMeter(player: player)
                            .frame(width: artColumnWidth, height: 34)
                    }
                    .frame(width: artColumnWidth)

                    // Center-Right (~42%): 10-foot typography, waveform scrub, D-pad transport, 5-action bar
                    VStack(alignment: .leading, spacing: 24) {
                        VStack(alignment: .leading, spacing: 10) {
                            metadata(track, field: .title) {
                                Text(track.title)
                                    .font(.system(size: 42, weight: .bold))
                                    .foregroundStyle(uiColors.text)
                                    .lineLimit(2)
                                    .multilineTextAlignment(.leading)
                                    .frame(maxWidth: .infinity, alignment: .leading)
                            }
                            .trackSwipe(player, session: session)

                            if player.reconnecting {
                                Text("Reconnecting…").font(.title3).foregroundStyle(uiColors.muted)
                            } else if player.buffering {
                                Text(language[.buffering]).font(.title3).foregroundStyle(uiColors.muted)
                            } else if player.failed {
                                Text(session.offlineOnly ? "Can’t play this track offline" : "Can’t stream this track")
                                    .font(.title3)
                                    .foregroundStyle(uiColors.muted)
                            } else {
                                HStack(spacing: 10) {
                                    if !track.artistName.isEmpty {
                                        metadata(track, field: .artist) {
                                            Text(track.artistName)
                                                .font(.title3.weight(.medium))
                                                .foregroundStyle(uiColors.muted)
                                                .lineLimit(1)
                                        }
                                    }
                                    if !track.artistName.isEmpty && !track.albumTitle.isEmpty {
                                        Text("·").font(.title3).foregroundStyle(uiColors.muted.opacity(0.65))
                                    }
                                    if !track.albumTitle.isEmpty {
                                        metadata(track, field: .album) {
                                            Text(track.albumTitle)
                                                .font(.title3)
                                                .foregroundStyle(uiColors.muted.opacity(0.85))
                                                .lineLimit(1)
                                        }
                                    }
                                    if let year = track.year {
                                        Text("· \(year)")
                                            .font(.title3.monospacedDigit())
                                            .foregroundStyle(uiColors.muted.opacity(0.75))
                                            .lineLimit(1)
                                    }
                                }
                                .trackSwipe(player, session: session)
                            }
                        }

                        PlaybackBar(
                            player: player,
                            options: calderaTimelineOptions,
                            values: values,
                            partial: partialWaveform,
                            status: waveformStatus
                        )
                        .tint(uiColors.accent)

                        // Clean D-pad focus-ordered transport row
                        HStack(spacing: 28) {
                            Button(action: player.previous) {
                                Image(systemName: "backward.end.fill")
                                    .font(.system(size: 28, weight: .semibold))
                                    .frame(width: 68, height: 68)
                            }
                            .buttonStyle(CalderaTransportButtonStyle(primary: false))
                            .accessibilityLabel(Text(language[.previous]))

                            calderaPlayButton

                            Button(action: player.next) {
                                Image(systemName: "forward.end.fill")
                                    .font(.system(size: 28, weight: .semibold))
                                    .frame(width: 68, height: 68)
                            }
                            .buttonStyle(CalderaTransportButtonStyle(primary: false))
                            .accessibilityLabel(Text(language[.next]))
                        }
                        .focusSectionIfAvailable()

                        StationControls(player: player)

                        // Compact 5-action stage bar: Lyrics, Visuals, Queue, Radio, More
                        HStack(spacing: 12) {
                            Button(action: toggleLyrics) {
                                Label(inlineLyrics ? language[.hideLyrics] : language[.lyrics], systemImage: "music.mic")
                                    .lineLimit(1)
                            }
                            .accessibilityAddTraits(inlineLyrics ? .isSelected : [])
                            .overlay(alignment: .bottom) {
                                if inlineLyrics {
                                    Capsule().fill(uiColors.accent).frame(width: 28, height: 3).offset(y: 4)
                                }
                            }

                            VisualChoices(open: {})

                            Button(action: showQueue) {
                                Label(language[.queue], systemImage: "music.note.list")
                                    .lineLimit(1)
                            }

                            Button {
                                soundMix(track)
                            } label: {
                                Label("Radio", systemImage: "dot.radiowaves.left.and.right")
                                    .lineLimit(1)
                            }
                            .disabled(session.offlineOnly)

                            Button(action: showActions) {
                                Label(language[.more], systemImage: "ellipsis")
                                    .lineLimit(1)
                            }
                            .accessibilityIdentifier("player-more-actions")
                        }
                        .font(.caption.weight(.semibold))
                        .buttonStyle(CalderaStagePillStyle())
                        .focusSectionIfAvailable()
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)

                    // Far right edge: Translucent glass Up Next peek panel (next 3 upcoming tracks)
                    CalderaUpNextPeek(
                        player: player,
                        session: session,
                        openQueue: showQueue
                    )
                    .frame(width: peekWidth)
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .center)
            }
            .padding(.horizontal, 28)
            .padding(.vertical, 20)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
        .background { calderaBackdrop(for: track) }
        .foregroundStyle(uiColors.text, uiColors.muted)
        .tint(uiColors.accent)
    }

    private var calderaPlayButton: some View {
        let finding = player.radioStatus == .finding
        let label = finding ? language[.stopAutoplay] : player.failed ? language[.retry] : player.playing ? language[.pause] : language[.play]
        let icon = finding ? "stop.fill" : player.failed ? "arrow.clockwise" : player.playing ? "pause.fill" : "play.fill"
        return Button(action: player.toggle) {
            Image(systemName: icon)
                .font(.system(size: 34, weight: .bold))
                .frame(width: 90, height: 90)
        }
        .buttonStyle(CalderaTransportButtonStyle(primary: true))
        .focused($transportFocus)
        .accessibilityLabel(Text(label))
    }

    private func customPlayer(_ track: Track, _ layout: PlayerGrid) -> some View {
        let playing = player.playing
        let lyricsVisible = inlineLyrics
        let online = !session.offlineOnly
        let fireplaceTile = layout.immersive ? layout.item(.fireplace) : nil
        let backdrop = fireplaceTile.flatMap { $0.isVisible(playing: playing, lyricsVisible: lyricsVisible, online: online) ? $0 : nil }
        let visibleTiles = layout.displayTiles.filter {
            ($0.field != .fireplace || fireplaceTile == nil) &&
                $0.isVisible(playing: playing, lyricsVisible: lyricsVisible, online: online)
        }
        let fallback = layout.needsToggle && !embeddedTransport
        let artTile = layout.item(.artwork)
        let art = artTile?.artwork
        let deck = art?.hasTransport == true
        let treatment = layout.backgroundTreatment ?? .theme
        let hasCustomBackdrop = treatment != .theme || layout.backdropDim != nil || layout.backdropBlur != nil
        let artKey = track.artworkKey
        let artLimit = television ? 2048 : 1536
        let visibleArt: UIImage? = (self.art?.key == artKey ? self.art?.image : nil)
            ?? player.cachedCurrentArtwork(artKey, limit: artLimit).map { UIImage(cgImage: $0) }
        let oledFallback = treatment == .oledBlack && !uiColors.dark
        let resolvedColors = oledFallback ? ListeningColors(ThemePreset.dark.resolve(dark: true)) : uiColors
        return VStack(spacing: 0) {
            // The grid clips tiles to its bounds. Draw a full-size fireplace behind
            // it so the image reaches the edges while controls stay inside the safe area.
            PlayerCanvas(grid: layout, tiles: visibleTiles, cardImage: visibleArt.map { Image(uiImage: $0) }) { tile in
                gridItem(track, tile)
                    .environment(\.deckArtwork, tile.field == .artwork && tile.artwork.hasTransport ? tile : nil)
                    .font(.system(size: CGFloat(tile.iconSize ?? (television ? 28 : 20))))
                    .buttonStyle(GridKeyStyle(style: tile.keyStyle(art), finish: tile.buttonFinish, tile: tile,
                                              active: keyActive(tile.field)))
                    .modifier(TileContentFrame(tile: tile))
            }
            .environment(\.deckPlaying, playing)
            .background {
                if let backdrop {
                    fireplace(backdrop).ignoresSafeArea(.container)
                } else if hasCustomBackdrop && !(landscapeDeck && (layout.playerSkin?.surface ?? .theme) != .theme) {
                    GridBackdropLayer(
                        treatment: treatment,
                        dim: layout.backdropDim,
                        blur: layout.backdropBlur,
                        artworkImage: visibleArt,
                        finish: artTile?.playerFinish ?? .theme
                    )
                    .ignoresSafeArea(.container)
                }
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
            }
        }
        .environment(\.listeningColors, resolvedColors)
        .foregroundStyle(resolvedColors.text, resolvedColors.muted)
        .tint(resolvedColors.accent)
        .transformEnvironment(\.colorScheme) { if oledFallback { $0 = .dark } }
        .onPreferenceChange(EmbeddedTransport.self) { embeddedTransport = $0 }
        .task(id: (treatment == .albumBlur || treatment == .albumGradient) ? artKey : "") {
            guard treatment == .albumBlur || treatment == .albumGradient else { return }
            if (self.art?.key == artKey ? self.art?.image : nil) != nil { return }
            if let hit = player.cachedCurrentArtwork(artKey, limit: artLimit) {
                self.art = (artKey, UIImage(cgImage: hit))
                return
            }
            if let data = await player.currentArtwork(artKey),
               let image = await AlbumThumbnail.decode(data, limit: artLimit), !Task.isCancelled {
                player.cacheCurrentArtwork(image, for: artKey, limit: artLimit)
                self.art = (artKey, UIImage(cgImage: image))
            }
        }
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
        case .vu: StereoVu(player: player, running: player.rendering && !player.failed && !artworkOpen)
        case .artwork:
            #if os(iOS)
            if let skin = grid?.playerSkin, skin.media != .original, !visual.audioReactive {
                artwork(track, onGrid: true, bleed: true)
            } else if tile.phoneCoverFade && !inlineLyrics {
                artwork(track, onGrid: true, bleed: true).modifier(GridCoverFade(enabled: !visual.audioReactive))
            } else { artwork(track, onGrid: true) }
            #else
            artwork(track, onGrid: true)
            #endif
        case .volume: PlayerVolume(player: player, tile: tile)
        case .timeline, .seek:
            if tile.rotary == true { SeekDial(player: player, tile: tile) }
            else {
                PlaybackBar(player: player, options: tile.timeline, values: values,
                            partial: partialWaveform, status: waveformStatus, tile: tile)
                    #if os(iOS)
                    .seekBarSheetGuard(enabled: expanded)
                    #endif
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
        case .trackRadio: control("Track radio", "dot.radiowaves.left.and.right", tile: tile) { soundMix(track) }
        case .previous: control(language[.previous], "backward.end.fill", tile: tile, player.previous)
        case .next:
            control(language[.next], "forward.end.fill", tile: tile, player.next)
                .disabled(!television && !player.canAdvanceFromControls)
        case .repeatMode:
            control([language[.repeatOff], language[.repeatOne], language[.repeatAll]][player.repeatMode],
                    player.repeatMode == 1 ? "repeat.1" : "repeat", tile: tile) { player.repeatMode = (player.repeatMode + 1) % 3 }
                .disabled(player.listeningAlong != nil)
                .overlay(alignment: .bottom) { if player.repeatMode != 0 { Capsule().fill(.tint).frame(height: 3) } }
        case .shuffle: ShuffleButton(player: player, tile: tile)
        case .close: control(language[.closePlayer], "chevron.down", tile: tile) { collapse() }
        case .favorite, .rating:
            PlayerFeedback(player: player, session: session, track: track,
                           field: tile.field == .favorite ? .favorite : .rating, open: showRating, changed: feedbackChanged,
                           style: tile.keyStyle(grid?.item(.artwork)?.artwork), tile: tile)
                .id(feedbackRevision)
        case .playlist:
            control("Add to playlist", "text.badge.plus", tile: tile) { playlist(track) }
                .disabled(session.offlineOnly)
        case .quality: SignalShortcut(session: session, player: player, track: track, badge: true)
        case .sleep: control(player.sleepLabel.map { "Sleep · " + $0 } ?? language[.timer], player.sleepLabel == nil ? "moon" : "moon.fill", tile: tile, showSleep)
        case .output:
            AudioOutput(player: player, compact: true)
        case .more:
            control(language[.more], "ellipsis", tile: tile, showActions)
                .accessibilityIdentifier("player-more-actions")
        case .queue: control(language[.queue], "music.note.list", tile: tile, showQueue)
        case .lyrics:
            control(inlineLyrics ? language[.hideLyrics] : language[.lyrics], "music.mic", tile: tile, toggleLyrics)
                .accessibilityAddTraits(inlineLyrics ? .isSelected : [])
                .overlay(alignment: .bottom) {
                    if inlineLyrics { Capsule().fill(.tint).frame(height: 3) }
                }
        case .settings: control("Player settings", "gearshape", tile: tile, showSettings)
        case .levels:
            Button {
                if grid?.item(.artwork) == nil {
                    fullVisual(visual.signal(last: lastSignal))
                } else {
                    let next = visual.toggled(last: lastSignal)
                    if visual.audioReactive { lastSignal = visual.upgraded }
                    inlineLyrics = false
                    visual = next
                }
            } label: { gridSymbol("waveform", tile: tile, primary: false) }
            .accessibilityLabel(language[.playbackVisual])
            .accessibilityValue(Text(grid?.item(.artwork) == nil ? language[.fullScreen] : visual.playbackMode.label(language)))
        default:
            metadata(track, field: tile.field) {
                StyledDeckCaption(tile: tile, text: gridCaption(track, tile), hearth: grid?.item(.fireplace) != nil)
            }
            #if os(iOS)
            .trackSwipe(player, session: session)
            #endif
        }
    }

    private func gridCaption(_ track: Track, _ tile: PlayerTile) -> String {
        func clock(_ time: Double) -> String {
            guard time.isFinite, time >= 0, time <= 604800 else { return "–:––" }
            return String(format: "%d:%02d", Int(time) / 60, Int(time) % 60)
        }
        switch tile.field {
        #if os(iOS)
        case .artist where player.reconnecting: return "Reconnecting…"
        case .artist where player.buffering: return language[.buffering]
        case .artist where player.failed: return session.offlineOnly ? "Can’t play this track offline" : "Can’t stream this track"
        case .artist where track.artistName.isEmpty: return track.albumTitle
        #endif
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
            .overlay { artworkLayer(track, onGrid: onGrid, fits: fits, bleed: bleed) }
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

    @ViewBuilder
    private func artworkLayer(_ track: Track, onGrid: Bool, fits: Bool, bleed: Bool) -> some View {
        if inlineLyrics && expanded && !artworkOpen {
            LyricsView(session: session, track: track, player: player, expand: showLyrics,
                       close: { inlineLyrics = false })
                .id(track.id).buttonStyle(.automatic).preserveVerticalScroll()
        } else if onGrid, let skin = grid?.playerSkin, skin.media != .original, !visual.audioReactive {
            skinCover(skin, key: track.artworkKey)
                .trackSwipe(player, session: session)
        } else {
            DeckPlacement { playerCover(onGrid: onGrid, fits: fits, bleed: bleed) }
        }
    }

    private func coverImage(for key: String) -> UIImage? {
        if let art, art.key == key { return art.image }
        return player.cachedCurrentArtwork(key, limit: television ? 2048 : 1536).map { UIImage(cgImage: $0) }
    }

    private func skinCover(_ skin: PlayerSkin, key: String) -> some View {
        let action: (() -> Void)?
        if skin.media == .realistic && !artworkOpen {
            action = { player.toggle() }
        } else {
            action = nil
        }
        let progress = player.duration > 0 ? player.position / player.duration : 0
        return SkinMedia(skin: skin, artwork: grid?.item(.artwork)?.artwork,
                         player: player, image: coverImage(for: key), progress: progress,
                         running: player.rendering && !player.failed && !artworkOpen,
                         armDown: player.playing && !player.failed, toggleArm: action)
    }

    private func playerCover(onGrid: Bool, fits: Bool, bleed: Bool) -> some View {
        let visibleArt = coverImage(for: player.current?.artworkKey ?? "")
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
        #if !os(iOS)
        .playerSwipe(.playing, enabled: expanded && !onGrid && fits) { pane in
            if pane == .mini { expanded = false } else { showQueue() }
        }
        #endif
        .trackSwipe(player, session: session)
    }

    @ViewBuilder
    private func metadata<Label: View>(_ track: Track, field: PlayerField, @ViewBuilder label: () -> Label) -> some View {
        let link: TrackLink? = field == .album ? .album
            : field == .artist ? .artist
            : (field == .title && (TrackLink.album.target(track) != nil || !track.albumTitle.isEmpty)) ? .album : nil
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
            #if os(iOS)
            .seekBarSheetGuard(enabled: expanded)
            #endif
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
                    .frame(width: television ? 64 : 44)
                PlayerFeedback(player: player, session: session, track: track, field: .rating,
                               open: showRating, changed: feedbackChanged)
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
        #if os(iOS)
        if icon != "stop.fill", icon != "arrow.clockwise",
           let glyph = tile.phoneGlyph(playing: player.playing, repeatOne: player.repeatMode == 1) {
            PhoneGridGlyph(primary: primary && tile.keyStyle(grid?.item(.artwork)?.artwork) == nil && (grid?.playerSkin?.face(for: tile) ?? .original) == .original,
                           tile: tile, icon: glyph)
        } else {
            systemGridSymbol(icon, tile: tile, primary: primary)
        }
        #else
        systemGridSymbol(icon, tile: tile, primary: primary)
        #endif
    }

    @ViewBuilder private func systemGridSymbol(_ icon: String, tile: PlayerTile, primary: Bool) -> some View {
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
        .adaptiveSheet(isPresented: Binding(get: { reposition != nil }, set: { if !$0 { reposition = nil } })) {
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
    var memoryOnly = false
    var sleeve = false
    @Environment(\.portraitScope) private var portraits
    @State private var loaded: (key: String, image: UIImage)?

    private var portraitKey: String? { portraits.key(artist, tile) }

    private var pixels: Int { portraitFull || side > 512 ? 1024 : side > 120 ? 512 : 168 }

    private var coverVersion: Int64? {
        guard artist == nil else { return nil }
        if let tile { return tile.hasPrefix("album:") ? session.coverVersion(String(tile.dropFirst(6))) : nil }
        if let reportTrack { return session.coverVersion(reportTrack.albumId) }
        if currentPlayer != nil, id.hasPrefix("album:") { return session.coverVersion(String(id.dropFirst(6))) }
        return session.coverVersion(id)
    }

    private var artID: String {
        let version = coverVersion.map { "v\($0):" } ?? ""
        let origin = version + (tile.map { "tile:" + $0 } ?? ((artist != nil ? "artist:" : "album:") + id))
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
                Image(uiImage: art).resizable().aspectRatio(contentMode: portraitFull || sleeve ? .fit : .fill)
            }
            else { Image(systemName: artist != nil || tile?.hasPrefix("artist:") == true ? "person.fill" : "opticaldisc").foregroundStyle(.secondary) }
        }
        .frame(width: side, height: side)
        .clipShape(RoundedRectangle(cornerRadius: portraitFull || sleeve || tile != nil ? 0 : artist != nil ? side / 2 : 8))
        .task(id: artID) {
            // A navigation preview can reuse decoded artwork but must not start requests.
            guard !memoryOnly else { return }
            let key = artID
            if let hit = (pixels <= 512 ? portraits.thumbnails?.cached(key) : nil)
                ?? (coverVersion == nil || session.offlineOnly ? currentPlayer?.cachedCurrentArtwork(id, limit: pixels) : nil) {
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
            if coverVersion != nil, !session.offlineOnly, let fresh = try? await session.cover(reportTrack) { data = fresh }
            else if let saved = await preferredCache?.cover(reportTrack) { data = saved }
            else if session.offlineOnly { data = await session.cachedArtwork(reportTrack) }
            else { data = try? await session.cover(reportTrack) }
        }
        else if let cacheOnly {
            if let saved = await cacheOnly.cover(id) { data = saved }
            else { data = await session.cachedArtwork(id, artist: artist, tile: tile) }
        }
        else if let tile { data = try? await session.artwork(tile) }
        else if let artist { data = try? await session.artistImage(artist) }
        else if coverVersion != nil && !session.offlineOnly {
            let album = currentPlayer != nil && id.hasPrefix("album:") ? String(id.dropFirst(6)) : id
            if let fresh = try? await session.cover(albumId: album, cache: true, group: group) { data = fresh }
            else if let currentPlayer { data = await currentPlayer.currentArtwork(id) }
            else { data = await preferredCache?.cover(id) }
        }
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

/// Smooths stereo L/R VU levels under the tvOS Caldera album artwork via `Canvas`.
private final class CalderaVUMeterBuffer: ObservableObject {
    var targetLeft: Double = 0
    var targetRight: Double = 0
    var smoothLeft: Double = 0
    var smoothRight: Double = 0
    var peakLeft: Double = 0
    var peakRight: Double = 0
    private var lastStep: Date?

    func reset() {
        targetLeft = 0
        targetRight = 0
        smoothLeft = 0
        smoothRight = 0
        peakLeft = 0
        peakRight = 0
        lastStep = nil
    }

    func push(_ pair: [Double]?) {
        guard let pair, pair.count >= 2,
              pair[0].isFinite, pair[1].isFinite else {
            targetLeft = 0
            targetRight = 0
            return
        }
        targetLeft = max(0, min(1, pair[0]))
        targetRight = max(0, min(1, pair[1]))
    }

    func step(at date: Date, reduced: Bool) {
        let dt = lastStep.map { min(0.05, max(0, date.timeIntervalSince($0))) } ?? (1.0 / 60.0)
        lastStep = date
        if reduced {
            smoothLeft = targetLeft
            smoothRight = targetRight
            peakLeft = targetLeft
            peakRight = targetRight
            return
        }
        let attack = min(1.0, dt * 28.0)
        let decay = min(1.0, dt * 11.0)
        smoothLeft += (targetLeft - smoothLeft) * (targetLeft > smoothLeft ? attack : decay)
        smoothRight += (targetRight - smoothRight) * (targetRight > smoothRight ? attack : decay)
        let peakDecay = dt * 0.42
        peakLeft = max(smoothLeft, max(0, peakLeft - peakDecay))
        peakRight = max(smoothRight, max(0, peakRight - peakDecay))
    }
}

private struct CalderaStereoVUMeter: View {
    @ObservedObject var player: LibraryPlayer
    @Environment(\.listeningColors) private var uiColors
    @Environment(\.scenePhase) private var phase
    @Environment(\.accessibilityReduceMotion) private var reduced
    @StateObject private var buffer = CalderaVUMeterBuffer()

    private var active: Bool {
        phase == .active && player.playing && player.rendering && !player.failed
    }

    var body: some View {
        TimelineView(.animation(minimumInterval: reduced ? 0.3 : 1.0 / 60.0, paused: !active)) { timeline in
            Canvas { context, size in
                buffer.step(at: timeline.date, reduced: reduced)
                let labelWidth: CGFloat = 22
                let trackX = labelWidth + 8
                let trackW = max(1, size.width - trackX)
                let barH: CGFloat = 6
                let rowYs = [size.height * 0.30, size.height * 0.72]
                let channels = [
                    ("L", buffer.smoothLeft, buffer.peakLeft),
                    ("R", buffer.smoothRight, buffer.peakRight)
                ]
                let accent = uiColors.accent
                let amber = uiColors.statusColors(.warning)?.foreground ?? Color.orange
                let red = uiColors.statusColors(.error)?.foreground ?? Color.red
                let gradient = Gradient(stops: [
                    .init(color: accent.opacity(0.85), location: 0),
                    .init(color: accent, location: 0.68),
                    .init(color: amber, location: 0.86),
                    .init(color: red, location: 1.0)
                ])

                for (idx, item) in channels.enumerated() {
                    let y = rowYs[idx] - barH / 2
                    let text = Text(item.0)
                        .font(.system(size: 13, weight: .semibold, design: .monospaced))
                        .foregroundColor(uiColors.muted.opacity(0.85))
                    context.draw(text, at: CGPoint(x: 10, y: rowYs[idx]))

                    let bgRect = CGRect(x: trackX, y: y, width: trackW, height: barH)
                    context.fill(Path(roundedRect: bgRect, cornerRadius: barH / 2), with: .color(uiColors.text.opacity(0.12)))

                    let fillW = trackW * CGFloat(max(0, min(1, item.1)))
                    if fillW > 1 {
                        let fillRect = CGRect(x: trackX, y: y, width: fillW, height: barH)
                        context.fill(
                            Path(roundedRect: fillRect, cornerRadius: barH / 2),
                            with: .linearGradient(
                                gradient,
                                startPoint: CGPoint(x: trackX, y: rowYs[idx]),
                                endPoint: CGPoint(x: trackX + trackW, y: rowYs[idx])
                            )
                        )
                    }

                    let peakX = trackX + trackW * CGFloat(max(0, min(1, item.2)))
                    if item.2 > 0.04 {
                        let peakRect = CGRect(x: max(trackX, peakX - 1.5), y: y - 1, width: 3, height: barH + 2)
                        context.fill(Path(roundedRect: peakRect, cornerRadius: 1), with: .color(uiColors.text.opacity(0.9)))
                    }
                }
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text("Stereo output level meter"))
        .task(id: active) {
            guard active else {
                buffer.reset()
                return
            }
            let token = player.observeVisuals()
            defer {
                player.stopVisuals(token)
                buffer.reset()
            }
            while !Task.isCancelled {
                buffer.push(player.visualSample(bands: false))
                do {
                    try await Task.sleep(nanoseconds: reduced ? 250_000_000 : 16_666_667)
                } catch {
                    return
                }
            }
        }
    }
}

/// Translucent glass Up Next peek card showing the next 3 upcoming tracks on tvOS.
private struct CalderaUpNextPeek: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var uiColors
    @ObservedObject var player: LibraryPlayer
    let session: DroppedNeedle.LibrarySession
    let openQueue: () -> Void

    var body: some View {
        let nextPositions = Array(player.upcomingPositions.prefix(3))
        Button(action: openQueue) {
            VStack(alignment: .leading, spacing: 16) {
                HStack(spacing: 8) {
                    Text(language[.upNext].uppercased())
                        .font(.caption.weight(.bold))
                        .tracking(1.1)
                        .foregroundStyle(uiColors.accent)
                    Spacer(minLength: 4)
                    Image(systemName: "chevron.right")
                        .font(.caption.weight(.bold))
                        .foregroundStyle(uiColors.muted.opacity(0.85))
                }
                if nextPositions.isEmpty {
                    Text(player.stoppingAfterSong ? language[.sleepAfterSong] : language[.queueEnd])
                        .font(.caption)
                        .foregroundStyle(uiColors.muted)
                        .lineLimit(3)
                } else {
                    VStack(alignment: .leading, spacing: 14) {
                        ForEach(nextPositions, id: \.self) { pos in
                            if player.queue.indices.contains(pos) {
                                let song = player.queue[pos]
                                HStack(spacing: 12) {
                                    QueueCover(track: song, session: session, player: player, side: 48)
                                        .clipShape(RoundedRectangle(cornerRadius: 8))
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(song.title)
                                            .font(.callout.weight(.semibold))
                                            .foregroundStyle(uiColors.text)
                                            .lineLimit(1)
                                        Text((player.upcomingOrder.picked(pos) ? "Your pick · " : "") + song.artistName)
                                            .font(.caption)
                                            .foregroundStyle(uiColors.muted)
                                            .lineLimit(1)
                                    }
                                    Spacer(minLength: 0)
                                }
                            }
                        }
                    }
                }
                Spacer(minLength: 0)
                Text(language[.fullQueue])
                    .font(.caption2.weight(.semibold))
                    .foregroundStyle(uiColors.muted.opacity(0.9))
            }
            .padding(20)
            .frame(maxWidth: .infinity, minHeight: 280, maxHeight: 380, alignment: .topLeading)
        }
        .buttonStyle(CalderaGlassPeekButtonStyle())
        .accessibilityLabel(Text(language[.upNext] + " · " + language[.fullQueue]))
    }
}

private struct CalderaGlassPeekButtonStyle: ButtonStyle {
    @Environment(\.isFocused) private var focused
    @Environment(\.listeningColors) private var uiColors

    func makeBody(configuration: Configuration) -> some View {
        let fill = uiColors.surface.opacity(focused ? 0.92 : (uiColors.dark ? 0.72 : 0.86))
        configuration.label
            .background(
                RoundedRectangle(cornerRadius: 22)
                    .fill(fill)
            )
            .overlay(
                RoundedRectangle(cornerRadius: 22)
                    .strokeBorder(focused ? uiColors.accent : uiColors.line.opacity(0.45), lineWidth: focused ? 2.5 : 1)
            )
            .scaleEffect(configuration.isPressed ? 0.98 : (focused ? 1.03 : 1.0))
            .shadow(color: focused ? uiColors.accent.opacity(0.24) : Color.black.opacity(uiColors.dark ? 0.35 : 0.12),
                    radius: focused ? 20 : 12, y: 8)
            .animation(.easeOut(duration: 0.16), value: focused)
    }
}

private struct CalderaTransportButtonStyle: ButtonStyle {
    @Environment(\.isFocused) private var focused
    @Environment(\.listeningColors) private var uiColors
    let primary: Bool

    func makeBody(configuration: Configuration) -> some View {
        let fg: Color = (primary || focused) ? uiColors.onAction : uiColors.text
        let secondaryFill = uiColors.dark ? uiColors.raised.opacity(0.75) : uiColors.surface.opacity(0.88)
        let bg: Color = focused ? uiColors.action : (primary ? uiColors.action.opacity(0.90) : secondaryFill)
        let border: Color = focused ? uiColors.text.opacity(0.85) : uiColors.line.opacity(0.45)
        configuration.label
            .foregroundStyle(fg)
            .background(Circle().fill(bg))
            .overlay(Circle().strokeBorder(border, lineWidth: focused ? 2.5 : 1))
            .scaleEffect(configuration.isPressed ? 0.94 : (focused ? 1.12 : 1.0))
            .shadow(color: focused ? uiColors.action.opacity(0.45) : .clear, radius: 18)
            .animation(.easeOut(duration: 0.15), value: focused)
    }
}

private struct CalderaStagePillStyle: ButtonStyle {
    @Environment(\.isFocused) private var focused
    @Environment(\.listeningColors) private var uiColors
    var filled = false
    var highlighted = false

    func makeBody(configuration: Configuration) -> some View {
        let activeFill = filled || focused
        let secondaryFill = uiColors.dark ? uiColors.raised.opacity(0.68) : uiColors.surface.opacity(0.88)
        let bg = focused ? uiColors.action : (filled ? uiColors.action.opacity(0.90) : secondaryFill)
        let fg = activeFill ? uiColors.onAction : uiColors.text
        let border = focused ? uiColors.text.opacity(0.85)
            : (highlighted ? uiColors.accent.opacity(0.55) : uiColors.line.opacity(0.45))
        configuration.label
            .foregroundStyle(fg)
            .padding(.horizontal, 16)
            .padding(.vertical, 10)
            .background(Capsule().fill(bg))
            .overlay(Capsule().strokeBorder(border, lineWidth: focused ? 2 : 1))
            .scaleEffect(configuration.isPressed ? 0.96 : (focused ? 1.06 : 1.0))
            .animation(.easeOut(duration: 0.14), value: focused)
    }
}

private extension View {
    @ViewBuilder func focusSectionIfAvailable() -> some View {
        #if os(tvOS)
        focusSection()
        #else
        self
        #endif
    }
}

#endif
