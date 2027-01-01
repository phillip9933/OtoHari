#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

private struct QueueHeading: View {
    @Environment(\.appLanguage) private var language
    let group: UpcomingOrder.Group?

    var body: some View {
        switch group {
        case .picks: Text(language[.upNext]).font(.headline).foregroundStyle(.tint)
        case .original: Text(language[.continueQueue]).font(.headline).foregroundStyle(.secondary)
        case nil: EmptyView()
        }
    }
}

struct QueuePanelLabel: View {
    @Environment(\.appLanguage) private var language
    let iconOnly: Bool
    let counter: String?

    var body: some View {
        HStack {
            Image(systemName: "music.note.list")
            if !iconOnly {
                Text(language[.playQueue]).lineLimit(1).minimumScaleFactor(0.7)
                Spacer(minLength: 2)
                if let counter { Text(counter).font(.caption.monospacedDigit()) }
            }
        }.frame(maxWidth: .infinity, minHeight: television ? 50 : 44).contentShape(Rectangle())
    }
}

struct QueuePanelRow<Artwork: View>: View {
    @Environment(\.appLanguage) private var language
    let number: Int
    let active: Bool
    let title: String
    let artist: String
    @ViewBuilder let artwork: () -> Artwork

    var body: some View {
        HStack(spacing: television ? 16 : 6) {
            Group {
                if active { Image(systemName: "waveform").accessibilityLabel(Text(language[.nowPlaying])) }
                else { Text(String(number)).font(.caption.monospacedDigit()) }
            }.frame(minWidth: television ? 54 : 30)
            artwork()
            VStack(alignment: .leading, spacing: 3) {
                Text(title).font(.body.weight(.semibold))
                Text(artist).font(.subheadline).foregroundStyle(.secondary)
            }.lineLimit(1).frame(maxWidth: .infinity, alignment: .leading)
        }.padding(.vertical, 6).frame(minHeight: television ? 72 : 48).contentShape(Rectangle())
    }
}

/// A queue panel exposes loaded history and upcoming songs, independent of the Up next preview.
struct EmbeddedQueue: View {
    @Environment(\.appLanguage) private var language
    @ObservedObject var player: LibraryPlayer
    let session: DroppedNeedle.LibrarySession
    let open: () -> Void

    var body: some View {
        GeometryReader { area in
            let live = player.listeningAlong != nil
            let iconOnly = area.size.width < (television ? 260 : 120)
            VStack(spacing: television ? 18 : 4) {
                Button(action: open) {
                    QueuePanelLabel(iconOnly: iconOnly, counter: !live && area.size.width >= (television ? 440 : 220)
                        ? "\(player.windowStart + player.index + 1) / \(player.queueCount.label)" : nil)
                }.accessibilityLabel(Text(language[.playQueue]))
                if !iconOnly && !live && area.size.height >= (television ? 225 : 100) {
                    rows(showCovers: area.size.width >= (television ? 510 : 208)).id(player.queueID)
                }
            }
            .padding(television ? 16 : 0)
        }
    }

    private func rows(showCovers: Bool) -> some View {
        let songs = player.queue
        let start = player.windowStart
        let generation = player.queueID
        let current = player.index
        let order = player.upcomingOrder
        return ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(alignment: .leading, spacing: television ? 22 : 0) {
                    ForEach(start..<(start + songs.count), id: \.self) { number in
                        let index = number - start
                        VStack(alignment: .leading, spacing: 4) {
                            QueueHeading(group: order.heading(index, current: current))
                            row(songs[index], at: index, start: start, active: index == current,
                                generation: generation, showCovers: showCovers)
                            Divider()
                        }.id(number)
                    }
                }.padding(television ? 18 : 0).padding(.bottom, 24)
            }
            .mask {
                GeometryReader { area in
                    let fade = min(0.18, 24 / max(1, area.size.height))
                    LinearGradient(colors: [.black, .clear], startPoint: UnitPoint(x: 0.5, y: 1 - fade), endPoint: .bottom)
                }
            }
            .preserveVerticalScroll()
            // Open on the current occurrence, then leave scrolling and focus to the listener.
            .onAppear {
                if songs.indices.contains(current) { proxy.scrollTo(start + current, anchor: .top) }
            }
        }
    }

    private func row(_ song: Track, at index: Int, start: Int, active: Bool, generation: UUID, showCovers: Bool) -> some View {
        let destination = QueueHit(index, song, windowStart: start)
        let spoken = QueueAccessibility(song, index: index, start: start, language: language, marker: active ? .nowPlaying : nil)
        return Button {
            guard player.listeningAlong == nil, generation == player.queueID,
                  destination.matches(player.queue, windowStart: player.windowStart) else { return }
            player.jump(to: index)
        } label: {
            QueuePanelRow(number: start + index + 1, active: active, title: song.title, artist: song.artistName) {
                if showCovers {
                    QueueCover(track: song, session: session, player: player, side: television ? 58 : 36)
                }
            }
        }
        #if os(iOS)
        .buttonStyle(.plain)
        #endif
        .accessibilityLabel(Text(spoken.label))
        .accessibilityValue(Text(spoken.value))
        .accessibilityAddTraits(active ? .isSelected : [])
        .overlay(alignment: .leading) {
            if active { Capsule().fill(.tint).frame(width: 3).allowsHitTesting(false) }
        }
    }
}

struct QueueRefill: View {
    @Environment(\.appLanguage) private var language
    let player: LibraryPlayer
    let status: LibraryPlayer.Refill
    var beforeRetry: () -> Void = {}

    var body: some View {
        switch status {
        case .loading: Text(language[.loadingSongs]).font(.caption).foregroundStyle(.secondary)
        case .retry:
            Button(language[.retryLoadingSongs]) {
                beforeRetry()
                player.retryRefill()
            }.font(.caption)
        }
    }
}

struct ShuffleButton: View {
    @Environment(\.appLanguage) private var language
    @ObservedObject var player: LibraryPlayer
    var tile: PlayerTile? = nil

    @ViewBuilder private var icon: some View {
        #if os(iOS)
        if let tile, let glyph = tile.phoneGlyph() {
            PhoneGridGlyph(tile: tile, icon: glyph)
        } else {
            Image(systemName: "shuffle").frame(minWidth: 44, minHeight: 44)
        }
        #else
        Image(systemName: "shuffle").frame(minWidth: 44, minHeight: 44)
        #endif
    }

    var body: some View {
        let order = player.upcomingOrder
        Button(action: player.toggleShuffle) {
            icon
                .overlay(alignment: .bottom) {
                    if order.shuffled { Capsule().fill(.tint).frame(height: 3) }
                }
        }
        .accessibilityLabel(Text(order.shuffled ? language[.restoreOrder] : language[.shuffleUpcoming]))
        .accessibilityAddTraits(order.shuffled ? .isSelected : [])
        .disabled(!order.canToggle(player.index))
    }
}

struct QueueView: View {
    @Environment(\.appLanguage) private var language
    @ObservedObject var player: LibraryPlayer
    @ObservedObject var prefs: PlaybackPreferences
    let session: DroppedNeedle.LibrarySession
    let expired: () -> Void
    let canSave: Bool
    let showSaved: () -> Void
    let savePlaylist: ([Track]) -> Void
    var jamLibrary: JamLibrary? = nil
    var back: (() -> Void)? = nil
    var fromPlayer = false
    var focusCurrentOnAppear = true
    let more: (Track) -> Void
    @FocusState private var focused: Int?
    @State private var editing: UpcomingEdit?
    @State private var options = false
    @State private var finding = false
    @State private var destination: QueueHit?
    @State private var pendingFocus: QueueHit?
    @State private var offline: OfflineQueueReview?
    @State private var confirming = false
    @State private var changed = false
    @State private var restored = 0
    #if !os(iOS)
    @State private var showingGuestDJ = false
    #endif
    #if os(iOS)
    @Environment(\.listeningColors) private var colors
    @Environment(\.dynamicTypeSize) private var textSize
    @Environment(\.verticalSizeClass) private var verticalSizeClass
    private enum QueueAction { case saved, select, shuffle, jump, find, loadMore, playlist, downloaded, restore }
    @State private var selection: QueueAction?
    @State private var selectionQueue: UUID?
    @StateObject private var queueSelection = PhoneSelection()
    @State private var editingRows = false
    @State private var showingJam = false
    @State private var moveScope = UUID()
    @State private var exact: UpcomingEdit?
    #endif

    private var wholeQueue: Bool {
        player.stationStatus == nil && (player.queue.count > 1 || !player.hasMoreSongs)
    }

    private var canEdit: Bool {
        player.queue.indices.contains(player.index) && (wholeQueue || player.index + 1 < player.queue.count)
    }

    var body: some View {
        queueHeader
        .alert(language[.queueKeepLocal], isPresented: $confirming, presenting: offline) { review in
            Button(language[.queueKeepConfirm]) {
                if player.keepDownloads(review) { restored += 1 } else { changed = true }
                offline = nil
            }
            Button(language[.cancel], role: .cancel) { offline = nil }
        } message: { review in
            let result = review.result
            let time = String(format: "%lld:%02lld", result.offsetMs / 60000, result.offsetMs / 1000 % 60)
            let count = language[.queueKeepCount].replacingOccurrences(of: "{n}", with: String(result.tracks.count))
                .replacingOccurrences(of: "{total}", with: String(review.total))
            let pause = language[.queuePauseOn].replacingOccurrences(of: "{song}", with: result.tracks[result.index].title)
            Text(count + "\n" + pause + " · " + time + "\n\n" + language[.queueUndoHint])
        }
        .alert(language[.queueChanged], isPresented: $changed) {
            Button(language[.close], role: .cancel) {}
        } message: { Text(language[.queueCheckAgain]) }
        #if os(tvOS)
        if !prefs.offlineOnly {
            HStack {
                JamButton(session: session, player: player, expired: expired)
                if player.listeningAlong != nil {
                    if player.downloads?.online != false {
                        TVJamGuestShortcut(session: session, page: player.listeningAlong, expired: expired)
                    }
                    Button(player.listeningAlong?.jam?.host == true ? language[.queueStopHosting] : language[.queueStopListening]) { player.stopListeningAlong() }
                } else {
                    AccountQueueButton(session: session, player: player, expired: expired, loaded: {}, label: language[.queueServices])
                }
            }
        }
        #endif
        if let jam = player.listeningAlong?.jam {
            #if os(tvOS)
            if jam.host { JamHostKeys(player: player) } else {
                Button(player.jamPaused ? language[.queueRejoin] : language[.queuePauseHere]) { player.pauseJam(!player.jamPaused) }
                Text(player.jamPaused ? language[.queuePausedHere] : (jam.playing ? language[.queueListening] : language[.queueHostPaused]))
                    .foregroundStyle(.secondary)
            }
            #endif
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 16) {
                    #if os(iOS)
                    VStack(spacing: 8) {
                        let layout = textSize > .large ? AnyLayout(VStackLayout(spacing: 8)) : AnyLayout(HStackLayout(spacing: 8))
                        layout {
                            if !prefs.offlineOnly {
                                Button { showingJam = true } label: {
                                    HStack(spacing: 6) {
                                        AppGlyph(name: "users_round").frame(width: 18, height: 18)
                                        Text(language[.savedJams])
                                    }
                                }.listeningSecondary()
                            }
                            Button(jam.host ? language[.queueStopHosting] : language[.queueStopListening]) { player.stopListeningAlong() }.listeningSecondary()
                        }
                        PhoneJamTransport(player: player, host: jam.host)
                        Text(jam.localStatus(paused: player.jamPaused)).font(.subheadline).foregroundStyle(colors.muted)
                    }.frame(maxWidth: .infinity)
                    #endif
                    ForEach(jam.upcoming) { song in
                        let label = JamQueueLabel(song: song, session: session, player: player)
                        if jam.host, !player.jamPaused, let current = jam.upcoming.first,
                           song.id != current.id, song.track != nil {
                            Button { player.playJamSong(jam.id, from: current.id, song: song.id) } label: { label }
                                #if os(iOS)
                                .buttonStyle(.plain).accessibilityHint(language[.queuePlayEveryone])
                                #endif
                        } else {
                            label
                                .foregroundStyle(song.id == jam.upcoming.first?.id ? Color.accentColor : Color.primary)
                                #if os(tvOS)
                                .focusable()
                                #endif
                        }
                    }
                }
            }
        } else { localQueue }
    }

    #if os(iOS)
    private func option(_ name: String, icon: String, action: QueueAction) -> some View {
        Button(name) {
            selection = action
            selectionQueue = player.queueID
            options = false
        }.buttonStyle(QueueOptionStyle(icon: icon))
    }

    // Present a finder or confirmation only after the options sheet closes.
    private func finishOptions() {
        defer { self.selection = nil; selectionQueue = nil }
        guard let selection, selectionQueue == player.queueID, player.listeningAlong == nil else { return }
        switch selection {
        case .saved: if canSave { showSaved() }
        case .select: queueSelection.activate(player.queue)
        case .shuffle: if player.upcomingOrder.canToggle(player.index) { player.toggleShuffle() }
        case .jump: restored += 1
        case .find: finding = true
        case .loadMore:
            if !prefs.offlineOnly && player.hasMoreSongs && player.queueRefill == nil {
                player.loadMoreSongs(origin: player.queueID)
            }
        case .playlist: if !prefs.offlineOnly { savePlaylist(player.queue) }
        case .downloaded: if offline != nil { confirming = true }
        case .restore:
            if player.previousTitle != nil {
                player.restorePrevious()
                restored += 1
            }
        }
    }

    private var phoneOptions: some View {
        VStack(spacing: 0) {
            HStack {
                Text(language[.queueOptions]).font(.headline).accessibilityAddTraits(.isHeader)
                Spacer()
                PhoneAlbumButton(label: language[.close], icon: "x") { options = false }
            }.padding(.top, 20)
            ScrollView {
                VStack(alignment: .leading, spacing: 0) {
                    if player.listeningAlong == nil && !player.queue.isEmpty {
                        if canSave { option(language[.savedQueues], icon: "list_video", action: .saved) }
                        option(language[.queueSelectTracks], icon: "list_checks", action: .select)
                        let order = player.upcomingOrder
                        if order.canToggle(player.index) {
                            option(language[order.shuffled ? .restoreOrder : .shuffleUpcoming], icon: "shuffle", action: .shuffle)
                                .accessibilityAddTraits(order.shuffled ? .isSelected : [])
                        }
                        option(language[.queueJump], icon: "audio_lines", action: .jump)
                        option(language[.findInQueue], icon: "search", action: .find)
                        if !prefs.offlineOnly {
                            if let status = player.queueRefill {
                                QueueRefill(player: player, status: status)
                                    .buttonStyle(QueueOptionStyle(icon: "list_end")).frame(minHeight: 44)
                            } else if player.hasMoreSongs {
                                option(language[.loadMoreSongs], icon: "list_end", action: .loadMore)
                            }
                            option(player.partialQueue ? language[.queueLoadedPlaylist] : language[.queueToPlaylist],
                                   icon: "list_music", action: .playlist)
                        }
                        if offline != nil { option(language[.queueKeepLocal], icon: "download", action: .downloaded) }
                        if let title = player.previousTitle {
                            option(language[.restoreQueue] + " · " + title, icon: "clock_arrow_left", action: .restore)
                        }
                        if !prefs.offlineOnly { Divider().padding(.vertical, 6) }
                    }
                    if !prefs.offlineOnly {
                        // Keep the Jam presenter mounted while joining or leaving a session.
                        JamButton(session: session, player: player, expired: expired, library: jamLibrary)
                            .buttonStyle(QueueOptionStyle(icon: "users_round"))
                        if player.listeningAlong == nil {
                            AccountQueueButton(session: session, player: player, expired: expired,
                                               loaded: { options = false }, label: language[.queueServices])
                                .buttonStyle(QueueOptionStyle(icon: "list_video"))
                        }
                    }
                }.padding(.bottom, 12)
            }
        }
        .padding(.horizontal, 20)
        .foregroundStyle(colors.text, colors.muted)
        .tint(colors.accent)
        .background(colors.surface.ignoresSafeArea())
        .presentationDragIndicator(.visible)
        .presentationDetents([.medium, .large])
    }
    #endif

    private func showOptions() {
        offline = player.reviewOfflineQueue()
        options = true
    }

    private var queueHeader: some View {
        HStack(spacing: television ? nil : 4) {
            #if os(iOS)
            if let back {
                PhoneAlbumButton(label: language[.back], icon: "chevron_down", raised: false) {
                    if queueSelection.isSelecting { queueSelection.close() } else { back() }
                }
            }
            Text(player.listeningAlong?.jam?.name ?? player.queueName?.name ?? language[.playQueue])
                .font(.title3.bold()).foregroundStyle(colors.accent)
                .lineLimit(verticalSizeClass == .compact || textSize.isAccessibilitySize ? 1 : 2)
                .accessibilityAddTraits(.isHeader)
            Spacer(minLength: 0)
            if player.listeningAlong == nil {
                if canSave && player.queue.isEmpty {
                    PhoneAlbumButton(label: language[.savedQueues], icon: "list_video", action: showSaved)
                }
                if canEdit && !queueSelection.isSelecting {
                    PhoneAlbumButton(label: editingRows ? language[.queueEditDone] : language[.queueEdit],
                                     icon: editingRows ? "check" : "pencil", active: editingRows) {
                        editingRows.toggle()
                        invalidateMoves()
                    }.accessibilityAddTraits(editingRows ? .isSelected : [])
                }
            }
            if !queueSelection.isSelecting && player.listeningAlong == nil && (!prefs.offlineOnly || !player.queue.isEmpty) {
                PhoneAlbumButton(label: language[.queueOptions], icon: "ellipsis_vertical", action: showOptions)
            }
            #else
            Text(player.listeningAlong?.jam?.name ?? player.queueName?.name ?? language[.queue]).font(.headline).foregroundStyle(.tint).lineLimit(1)
            Spacer()
            if player.listeningAlong == nil && !player.queue.isEmpty {
                Button(language[.queueMenu], action: showOptions).font(.caption)
                    .confirmationDialog(language[.queueOptions], isPresented: $options, titleVisibility: .visible) {
                        Button(language[.findInQueue]) { finding = true }
                        if !prefs.offlineOnly {
                            if player.hasMoreSongs && player.queueRefill == nil {
                                Button(language[.loadMoreSongs]) { [origin = player.queueID] in
                                    player.loadMoreSongs(origin: origin)
                                }
                            }
                            Button(player.partialQueue ? language[.queueLoadedPlaylist] : language[.queueToPlaylist]) { savePlaylist(player.queue) }
                        }
                        if offline != nil { Button(language[.queueKeepLocal]) { confirming = true } }
                        if let title = player.previousTitle {
                            Button(language[.restoreQueue] + " · " + title) {
                                player.restorePrevious()
                                restored += 1
                            }
                        }
                        Button(language[.close], role: .cancel) {}
                    }
            }
            if canSave && player.listeningAlong == nil { Button(language[.savedQueues], action: showSaved).font(.caption) }
            #endif
        }
        #if os(iOS)
        // Keep both sheets attached even when starting or stopping local Jam playback changes the header.
        .sheet(isPresented: $options, onDismiss: finishOptions) { phoneOptions }
        .sheet(isPresented: $showingJam) {
            JamPanel(session: session, player: player, expired: expired, song: nil, library: jamLibrary)
        }
        .onChange(of: canEdit) { canEdit in
            if !canEdit { editingRows = false }
        }
        #endif
        .onChange(of: player.queueID) { _ in
            #if os(iOS)
            editingRows = false
            #endif
            destination = nil
            pendingFocus = nil
            finding = false
        }
        #if os(iOS)
        .onChange(of: player.listeningAlong?.jam?.id) { _ in
            editingRows = false
            editing = nil
            invalidateMoves()
            selection = nil
            selectionQueue = nil
            destination = nil
            finding = false
            confirming = false
            offline = options && player.listeningAlong == nil ? player.reviewOfflineQueue() : nil
        }
        #endif
    }

    #if os(iOS)
    @ViewBuilder private var activeQueueSwitcher: some View {
        if canSave && player.listeningAlong == nil,
           player.queueName != nil || !player.queue.isEmpty {
            let active = player.queueName
            let named = active != nil
            HStack {
                Button(action: showSaved) {
                    HStack(spacing: 7) {
                        if named {
                            Circle()
                                .fill(colors.accent)
                                .frame(width: 7, height: 7)
                                .shadow(color: colors.accent.opacity(0.65), radius: 3)
                        }
                        Text(language[named ? .queueNamedActive : .queueSwitchOrSave])
                            .font(.caption.weight(named ? .semibold : .medium))
                            .foregroundStyle(colors.text)
                            .multilineTextAlignment(.leading)
                            .fixedSize(horizontal: false, vertical: true)
                        AppGlyph(name: "chevron_down")
                            .frame(width: 12, height: 12)
                            .foregroundStyle(named ? colors.accent : colors.muted)
                    }
                    .padding(.horizontal, 12)
                    .padding(.vertical, 6)
                    .background(named ? colors.accent.opacity(0.14) : Color.clear, in: Capsule())
                    .phoneSurface(colors.phoneRaised, in: Capsule(), role: .control, visible: !named)
                    .overlay(Capsule().strokeBorder(named ? colors.accent.opacity(0.45) : colors.line, lineWidth: 1))
                    .frame(minHeight: 44, alignment: .leading)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(Text(active.map { language[.queueNamedActive] + " · " + $0.name } ?? language[.queueSwitchOrSave]))
                .accessibilityHint(Text(language[.savedQueues]))
                Spacer(minLength: 0)
            }
        }
    }
    #endif

    private var autoplayMessage: String? {
        if prefs.autoplay && session.offlineOnly { return language[.autoplayOffline] }
        if prefs.autoplay && player.repeatMode != 0 { return language[.autoplayRepeat] }
        return player.radioStatus.map { language[$0.message] }
    }

    @ViewBuilder private var guestDJBadge: some View {
        #if os(iOS)
        let offline = prefs.offlineOnly && player.guestDJ.requiresNetwork
        HStack(spacing: 4) {
            Menu {
                ForEach(player.availableGuestDJModes) { mode in
                    let unavailable = mode.requiresNetwork && prefs.offlineOnly
                    Button {
                        player.setGuestDJ(mode)
                    } label: {
                        if mode == player.guestDJ {
                            Label(mode.title(in: language), systemImage: "checkmark")
                        } else {
                            Text(mode.title(in: language))
                        }
                    }
                    .disabled(unavailable && mode != player.guestDJ)
                }
            } label: {
                HStack(spacing: 8) {
                    AppGlyph(name: player.guestDJ.glyph)
                        .frame(width: 16, height: 16)
                        .foregroundStyle(colors.accent)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(language[.queueMixTitle] + " · " + player.guestDJ.title(in: language))
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(colors.text)
                        if offline {
                            Text(language[.appOffline]).font(.caption.weight(.medium)).foregroundStyle(colors.muted)
                        }
                    }
                    .multilineTextAlignment(.leading)
                    .fixedSize(horizontal: false, vertical: true)
                    .padding(.vertical, 6)
                    AppGlyph(name: "chevron_down")
                        .frame(width: 14, height: 14)
                        .foregroundStyle(colors.accent)
                }
                .frame(minHeight: 44)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(Text(language[.queueMixTitle]))
            .accessibilityValue(Text(player.guestDJ.title(in: language) + (offline ? " · " + language[.appOffline] : "")))
            Spacer(minLength: 4)
            Button {
                player.setGuestDJ(.off)
            } label: {
                AppGlyph(name: "x")
                    .frame(width: 16, height: 16)
                    .foregroundStyle(colors.muted)
                    .frame(width: 44, height: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(Text(language[.queueMixStop]))
        }
        .padding(.leading, 12)
        .padding(.trailing, 4)
        .phoneSurface(colors.accent.opacity(0.12), in: RoundedRectangle(cornerRadius: 12))
        .overlay(
            RoundedRectangle(cornerRadius: 12)
                .strokeBorder(colors.accent.opacity(0.28), lineWidth: 1)
        )
        #else
        HStack(spacing: 10) {
            Label(language[.queueMixTitle] + " · " + player.guestDJ.title(in: language), systemImage: "music.note.list")
                .font(.caption.weight(.semibold))
                .foregroundStyle(.tint)
                .lineLimit(1)
            Spacer()
            Button(language[.queueMixChange]) { showingGuestDJ = true }
                .font(.caption)
                .confirmationDialog(language[.queueMixTitle], isPresented: $showingGuestDJ, titleVisibility: .visible) {
                    ForEach(player.availableGuestDJModes) { mode in
                        Button((mode == player.guestDJ ? "✓ " : "") + mode.title(in: language)) {
                            player.setGuestDJ(mode)
                        }
                        .disabled(mode.requiresNetwork && prefs.offlineOnly && mode != player.guestDJ)
                    }
                    Button(language[.cancel], role: .cancel) {}
                }
            if player.guestDJ.isActive {
                Button(language[.queueMixOff]) { player.setGuestDJ(.off) }
                    .font(.caption)
            }
        }
        .padding(.vertical, 4)
        #endif
    }

    @ViewBuilder private var queueControls: some View {
        #if os(tvOS)
        if let status = player.queueRefill { QueueRefill(player: player, status: status) }
        #endif
        if player.stationStatus != nil, player.queue.count > QueueSnapshot.stationLimit {
            Text(player.queue.count - player.index > QueueSnapshot.stationLimit
                 ? language[.queueLongStation]
                 : language[.queueStationHistory]).font(.caption).foregroundStyle(.secondary)
        } else if player.queue.count > QueueSnapshot.restoreLimit {
            Text(language[.queueLong]).font(.caption).foregroundStyle(.secondary)
        }
        if player.stationStatus != nil { StationControls(player: player) } else {
            #if os(iOS)
            Toggle(isOn: Binding(get: { prefs.autoplay }, set: player.setAutoplay)) {
                VStack(alignment: .leading, spacing: 4) {
                    Text(language[.queueAutoplay]).foregroundStyle(colors.text)
                    if let autoplayMessage {
                        Text(autoplayMessage).font(.caption).foregroundStyle(colors.muted)
                    }
                }
            }
            .accessibilityIdentifier("queue-autoplay")
            .tint(colors.accent).padding(.horizontal, 12).padding(.vertical, 6).frame(minHeight: 48)
            .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 12))
            #else
            Toggle(isOn: Binding(get: { prefs.autoplay }, set: player.setAutoplay)) {
                VStack(alignment: .leading) {
                    Text(language[.autoplay])
                    Text(autoplayMessage ?? language[.autoplayHint])
                        .font(.caption).foregroundStyle(.secondary)
                }
            }.padding(.vertical, television ? 10 : 6)
            #endif
            if player.radioStatus?.canRetry == true, player.canAutoplayNext {
                Button(language[.retryAutoplay]) { [origin = player.queueID, token = player.occurrence] in
                    player.retryAutoplay(origin: origin, token: token)
                }
                #if os(iOS)
                .listeningSecondary()
                #endif
            }
            if player.guestDJ.isActive || (television && !player.queue.isEmpty) {
                guestDJBadge.task(id: prefs.offlineOnly) { await player.checkSoundMixes() }
            }
        }
    }

    #if os(iOS)
    // Keep progress and retry at the same end of a long queue as Load more.
    @ViewBuilder private var phoneQueueFooter: some View {
        if !queueSelection.isSelecting && !editingRows && !prefs.offlineOnly {
            if let status = player.queueRefill {
                QueueRefill(player: player, status: status)
                    .listeningSecondary().controlSize(.large).frame(minHeight: 44).padding(.vertical, 12)
            } else if player.hasMoreSongs {
                Button(language[.loadMoreSongs]) { [origin = player.queueID] in
                    player.loadMoreSongs(origin: origin)
                }.listeningSecondary().controlSize(.large).padding(.vertical, 12)
            }
        }
    }

    // Keep only the navigation row fixed. In landscape the notices, mix and
    // autoplay settings can together exceed the height left above the dock.
    private var phoneQueueControls: some View {
        VStack(alignment: .leading, spacing: 10) {
            activeQueueSwitcher
            queueControls
            if !player.queue.isEmpty && player.partialQueue {
                Text(player.queueCount.position(index: player.index, language: language))
                    .font(.caption).foregroundStyle(colors.muted)
            }
        }.frame(maxWidth: .infinity, alignment: .leading)
    }
    #endif

    @ViewBuilder private var localQueue: some View {
        #if os(tvOS)
        queueControls
        #endif
        if player.queue.isEmpty {
            #if os(iOS)
            ScrollView {
                VStack(spacing: 10) {
                    phoneQueueControls
                    Text(language[.emptyQueueHint]).foregroundStyle(.secondary)
                    phoneQueueFooter
                }
            }
            #else
            Text(language[.emptyQueueHint]).foregroundStyle(.secondary)
            #endif
        } else {
            ScrollViewReader { proxy in
                VStack {
                    #if os(tvOS)
                    let position = player.queueCount.position(index: player.index, language: language)
                    HStack {
                        Text(position).foregroundStyle(.tint)
                        Spacer()
                        if television { Button(language[.queueFind]) { finding = true } }
                        ShuffleButton(player: player)
                        Button(language[.queueJump]) { jumpTo(player.index, proxy) }
                    }.font(.caption)
                    #endif
                    ScrollView {
                        LazyVStack(spacing: television ? 24 : 0) {
                            #if os(iOS)
                            phoneQueueControls.padding(.bottom, 8)
                            #endif
                            // Lazy rows can be evaluated after a queue replacement.
                            // Bind indexes to their own immutable snapshot and reject stale actions.
                            let songs = player.queue
                            let revision = player.queueRevision
                            ForEach(songs.indices, id: \.self) { index in
                                if revision == player.queueRevision {
                                    VStack(alignment: .leading, spacing: 8) {
                                        QueueHeading(group: player.upcomingOrder.heading(index, current: player.index))
                                        editableRow(index, songs: songs, revision: revision)
                                    }.id(index)
                                }
                            }
                            #if os(iOS)
                            phoneQueueFooter
                            #endif
                        }.padding(television ? 28 : 0)
                    }
                    #if os(iOS)
                    .accessibilityIdentifier("queue-scroll")
                    .modifier(PhoneSelectionScope(session: session, player: player, layout: jamLibrary?.layout ?? HomeLayout(),
                                                 route: [player.queueRevision.uuidString], expired: expired,
                                                 add: savePlaylist, model: queueSelection))
                    .onChange(of: player.occurrence) { _ in invalidateMoves() }
                    .onChange(of: player.upcomingOrder) { _ in invalidateMoves() }
                    .onChange(of: player.queueRevision) { _ in invalidateMoves() }
                    .sheet(isPresented: Binding(get: { exact != nil }, set: { if !$0 { exact = nil } })) {
                        if let edit = exact {
                            MoveDialog(title: edit.song.title, scope: language[.queueLoadedTitle], range: edit.moves, entry: edit.entry,
                                       cancel: { exact = nil }) { to in
                                exact = nil
                                if move(edit, to) { jumpTo(to, proxy) }
                            }
                        }
                    }
                    #endif
                    .onChange(of: player.windowStart) { _ in
                        #if os(iOS)
                        invalidateMoves()
                        #endif
                        destination = nil
                        jumpTo(player.index, proxy)
                    }
                    .onChange(of: restored) { _ in jumpTo(player.index, proxy) }
                    .onAppear {
                        #if os(iOS)
                        // At the first song, leave the controls visible. Open a
                        // longer queue around the playing song without following
                        // subsequent playback changes while the user browses.
                        if player.index > 0 { jumpTo(player.index, proxy) }
                        #else
                        if focusCurrentOnAppear { jumpTo(player.index, proxy) }
                        else { proxy.scrollTo(player.index, anchor: .center) }
                        #endif
                    }
                    #if os(tvOS)
                    .modifier(QueueEditMenu(player: player, editing: $editing, more: more) { jumpTo($0, proxy) })
                    #endif
                    .adaptiveSheet(isPresented: $finding, onDismiss: {
                        defer { destination = nil }
                        if let destination, destination.matches(player.queue, windowStart: player.windowStart) { jumpTo(destination.position, proxy) }
                    }) {
                        QueueFinder(player: player, online: !prefs.offlineOnly) { hit in
                            guard hit.matches(player.queue, windowStart: player.windowStart) else { return }
                            destination = hit
                            finding = false
                        }
                    }
                }
            }
        }
    }

    private func jumpTo(_ destination: Int, _ proxy: ScrollViewProxy) {
        guard player.queue.indices.contains(destination) else { return }
        if television { pendingFocus = QueueHit(destination, player.queue[destination], windowStart: player.windowStart) }
        proxy.scrollTo(destination, anchor: .center)
    }

    #if os(iOS)
    private func invalidateMoves() {
        moveScope = UUID()
        exact = nil
    }

    private func move(_ edit: UpcomingEdit, _ to: Int) -> Bool {
        guard player.stationStatus == nil,
              edit.matches(now: player.index, token: player.occurrence, songs: player.queue, latest: player.upcomingOrder, windowStart: player.windowStart)
        else { return false }
        moveScope = UUID()
        return player.editQueue(edit, to: to)
    }

    private func isValidEdit(_ edit: UpcomingEdit, revision: UUID) -> Bool {
        player.queueRevision == revision &&
        edit.matches(now: player.index, token: player.occurrence, songs: player.queue, latest: player.upcomingOrder, windowStart: player.windowStart)
    }

    private func applyQueueEdit(_ edit: UpcomingEdit, to: Int, priority: Bool, revision: UUID) {
        guard isValidEdit(edit, revision: revision) else { return }
        moveScope = UUID()
        _ = player.editQueue(edit, to: to, prioritize: priority)
    }
    #endif

    @ViewBuilder private func editableRow(_ index: Int, songs: [Track], revision: UUID) -> some View {
        #if os(iOS)
        let track = songs[index]
        let current = player.index
        let order = player.upcomingOrder
        let occurrence = player.occurrence
        let start = player.windowStart
        if !queueSelection.isSelecting && wholeQueue && songs.indices.contains(current) && songs.count > 1 {
            MoveRow(scope: $moveScope, index: index, editable: songs.indices, title: track.title, trailingGrip: true, gripIcon: "menu",
                    exact: { if player.queueRevision == revision { exact = player.editTarget(index, wholeQueue: true) } }, move: { from, to in
                if let edit = UpcomingEdit(from, current: current, occurrence: occurrence, queue: songs, order: order, windowStart: start, wholeQueue: true) {
                    _ = move(edit, to)
                }
            }) { row(songs, index: index, revision: revision) }
        } else {
            row(songs, index: index, revision: revision)
        }
        #else
        row(songs, index: index, revision: revision)
        #endif
    }

    @ViewBuilder private func row(_ songs: [Track], index: Int, revision: UUID) -> some View {
        let track = songs[index]
        let active = player.index == index
        let spoken = QueueAccessibility(track, index: index, start: player.windowStart, language: language,
                                        marker: active ? .nowPlaying : nil)
        #if os(iOS)
        let stacked = textSize.isAccessibilitySize
        HStack(spacing: 0) {
            Button { if player.queueRevision == revision { player.jump(to: index) } } label: {
                HStack(spacing: 6) {
                    let marker = Group {
                        if active { AppGlyph(name: "audio_lines").frame(width: 19, height: 19).foregroundStyle(colors.accent) }
                        else { Text(String(player.windowStart + index + 1)).font(.subheadline.monospacedDigit()).foregroundStyle(colors.muted) }
                    }
                    if !stacked { marker.frame(minWidth: 40) }
                    QueueCover(track: track, session: session, player: player, side: 44)
                    VStack(alignment: .leading, spacing: 3) {
                        if stacked { marker }
                        Text(track.title).font(.body.weight(.semibold)).foregroundStyle(colors.text).lineLimit(stacked ? 2 : 1)
                        Text(track.artistName).font(.subheadline).foregroundStyle(colors.muted).lineLimit(1)
                    }.frame(maxWidth: .infinity, alignment: .leading)
                }.padding(.vertical, 8).frame(minHeight: 60).contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(Text(spoken.label))
            .accessibilityValue(Text(spoken.value))
            .accessibilityAddTraits(active ? .isSelected : [])
            .accessibilityIdentifier("queue-play-\(index)")
            .accessibilityAction(named: Text(language[.more])) {
                if player.queueRevision == revision { more(track) }
            }
            .selectSong(songs, at: index)
            if !queueSelection.isSelecting && editingRows, let target = player.editTarget(index, wholeQueue: wholeQueue) {
                Button(role: .destructive) {
                    if isValidEdit(target, revision: revision) { _ = player.editQueue(target, to: nil) }
                } label: {
                    Image(systemName: "minus").foregroundStyle(.red).frame(width: 44, height: 44).contentShape(Rectangle())
                }.buttonStyle(.plain).accessibilityLabel(Text(language[.queueRemove] + " · " + track.title))
                    .accessibilityValue(Text(spoken.value))
            } else if !queueSelection.isSelecting {
                if let target = player.editTarget(index, wholeQueue: wholeQueue) {
                    QueueRowActionMenu(
                        revision: revision,
                        accessibilityLabel: language[.queueMoreFor].replacingOccurrences(of: "{song}", with: track.title),
                        playNext: target.playNext,
                        afterPicks: target.afterPicks,
                        up: target.up,
                        down: target.down,
                        canReposition: target.moves.first < target.moves.last,
                        showDetails: true,
                        useAppGlyph: true,
                        tint: colors.text,
                        onMove: { to, priority in applyQueueEdit(target, to: to, priority: priority, revision: revision) },
                        onReposition: { if isValidEdit(target, revision: revision) { exact = target } },
                        onDetails: { if player.queueRevision == revision { more(target.song) } },
                        onRemove: { if isValidEdit(target, revision: revision) { _ = player.editQueue(target, to: nil) } }
                    ).equatable().accessibilityValue(Text(spoken.value))
                } else {
                    PhoneAlbumButton(label: language[.queueMoreFor].replacingOccurrences(of: "{song}", with: track.title), icon: "ellipsis_vertical", raised: false) {
                        guard player.queueRevision == revision else { return }
                        more(track)
                    }.accessibilityValue(Text(spoken.value))
                }
            }
        }
        .background(active ? colors.accent.opacity(0.16) : Color.clear)
        .overlay(alignment: .leading) { if active { Rectangle().fill(colors.accent).frame(width: 3) } }
        .overlay(alignment: .bottom) { Rectangle().fill(colors.line).frame(height: 0.5) }
        #else
        HStack(spacing: television ? 24 : 12) {
            Button { if player.queueRevision == revision { player.jump(to: index) } } label: {
                HStack {
                    if player.index == index { Image(systemName: "waveform") }
                    else { Text(String(player.windowStart + index + 1)).font(.caption.monospacedDigit()) }
                    QueueCover(track: track, session: session, player: player)
                    VStack(alignment: .leading, spacing: 4) {
                        Text(track.title).font(.headline).lineLimit(1)
                        Text(track.artistName).font(.caption).lineLimit(1)
                    }.frame(maxWidth: .infinity, alignment: .leading)
                }
            }.accessibilityLabel(Text(spoken.label))
                .accessibilityValue(Text(spoken.value))
                .accessibilityAddTraits(active ? .isSelected : [])
                .accessibilityIdentifier("queue-play-\(index)")
                .focused($focused, equals: index)
                .task(id: pendingFocus?.position == index) {
                    // Wait until SwiftUI has created the destination in the lazy queue.
                    guard let target = pendingFocus, target.position == index else { return }
                    await Task.yield()
                    guard !Task.isCancelled, target == pendingFocus else { return }
                    if target.matches(player.queue, windowStart: player.windowStart) { focused = index }
                    pendingFocus = nil
                }
            if wholeQueue || index > player.index {
                Button(language[.editCommand]) {
                    if player.queueRevision == revision { editing = player.editTarget(index, wholeQueue: wholeQueue) }
                }.accessibilityValue(Text(spoken.actionValue))
            } else {
                Button(language[.morePick]) {
                    if player.queueRevision == revision { more(track) }
                }.accessibilityValue(Text(spoken.actionValue))
            }
        }
        #endif
    }
}

#if os(iOS)
private struct QueueOptionStyle: ButtonStyle {
    let icon: String
    func makeBody(configuration: Configuration) -> some View {
        HStack(spacing: 14) {
            AppGlyph(name: icon).frame(width: 20, height: 20)
            configuration.label.multilineTextAlignment(.leading)
        }
        .padding(.horizontal, 12)
        .frame(maxWidth: .infinity, minHeight: 46, alignment: .leading)
        .contentShape(Rectangle())
        .opacity(configuration.isPressed ? 0.55 : 1)
    }
}
#endif

@MainActor
extension LibraryPlayer {
    func editTarget(_ position: Int, wholeQueue: Bool = false) -> UpcomingEdit? {
        UpcomingEdit(position, current: index, occurrence: occurrence, queue: queue, order: upcomingOrder, windowStart: windowStart, wholeQueue: wholeQueue)
    }
}

@MainActor
struct QueueEditMenu: ViewModifier {
    @Environment(\.appLanguage) private var language
    @ObservedObject var player: LibraryPlayer
    @Binding var editing: UpcomingEdit?
    let more: ((Track) -> Void)?
    let moved: (Int) -> Void
    @State private var reposition: UpcomingEdit?

    private func current(_ edit: UpcomingEdit) -> Bool {
        edit.matches(now: player.index, token: player.occurrence, songs: player.queue, latest: player.upcomingOrder, windowStart: player.windowStart) &&
        (more != nil || (player.stationStatus == nil && player.upcomingPositions.contains(edit.position)))
    }

    private func move(_ edit: UpcomingEdit, _ to: Int, priority: Bool = false) {
        guard current(edit) else { return }
        if player.editQueue(edit, to: to, prioritize: priority) { moved(to) }
    }

    func body(content: Content) -> some View {
        content
            .onChange(of: player.occurrence) { _ in editing = nil; reposition = nil }
            .onChange(of: player.upcomingOrder) { _ in editing = nil; reposition = nil }
            .onChange(of: player.windowStart) { _ in editing = nil; reposition = nil }
            .onChange(of: player.queueRevision) { _ in editing = nil; reposition = nil }
            .adaptiveSheet(isPresented: Binding(
                get: { reposition != nil }, set: { if !$0 { reposition = nil } }
            )) {
                if let edit = reposition {
                    MoveDialog(title: edit.song.title, scope: language[.queueLoadedTitle], range: edit.moves, entry: edit.entry,
                               cancel: { reposition = nil }) { destination in
                        reposition = nil
                        move(edit, destination)
                    }
                }
            }
            .confirmationDialog(editing?.song.title ?? language[.queueEdit], isPresented: Binding(
                get: { editing != nil }, set: { if !$0 { editing = nil } }
            ), titleVisibility: .visible, presenting: editing) { edit in
                if current(edit) {
                    if let target = edit.playNext { Button(language[.albumNext]) { move(edit, target, priority: true) } }
                    if let target = edit.afterPicks { Button(language[.addToUpNext]) { move(edit, target, priority: true) } }
                    if let target = edit.up { Button(language[.moveUp]) { move(edit, target) } }
                    if let target = edit.down { Button(language[.moveDown]) { move(edit, target) } }
                    if edit.moves.first < edit.moves.last {
                        Button(language[.queueMoveTo]) { if current(edit) { reposition = edit } }
                    }
                    if let more { Button(language[.queueDetails]) { if current(edit) { more(edit.song) } } }
                    Button(language[.queueRemove], role: .destructive) {
                        if current(edit), player.editQueue(edit, to: nil), !player.queue.isEmpty {
                            moved(min(edit.position, player.queue.count - 1))
                        }
                    }
                }
                Button(language[.cancel], role: .cancel) {}
            }
    }
}

#if os(iOS)
/// Equatable per-row queue menu so 0.5s playback ticks do not redraw and flash an open UIKit menu.
struct QueueRowActionMenu: View, Equatable {
    @Environment(\.appLanguage) private var language
    let revision: UUID
    let accessibilityLabel: String
    let playNext: Int?
    let afterPicks: Int?
    let up: Int?
    let down: Int?
    let canReposition: Bool
    let showDetails: Bool
    let useAppGlyph: Bool
    let tint: Color?
    let onMove: (Int, Bool) -> Void
    let onReposition: () -> Void
    let onDetails: () -> Void
    let onRemove: () -> Void

    static func == (lhs: Self, rhs: Self) -> Bool {
        lhs.revision == rhs.revision &&
        lhs.accessibilityLabel == rhs.accessibilityLabel &&
        lhs.playNext == rhs.playNext &&
        lhs.afterPicks == rhs.afterPicks &&
        lhs.up == rhs.up &&
        lhs.down == rhs.down &&
        lhs.canReposition == rhs.canReposition &&
        lhs.showDetails == rhs.showDetails &&
        lhs.useAppGlyph == rhs.useAppGlyph &&
        lhs.tint == rhs.tint
    }

    var body: some View {
        Menu {
            if let to = playNext { Button(language[.albumNext]) { onMove(to, true) } }
            if let to = afterPicks { Button(language[.addToUpNext]) { onMove(to, true) } }
            if let to = up { Button(language[.moveUp]) { onMove(to, false) } }
            if let to = down { Button(language[.moveDown]) { onMove(to, false) } }
            if canReposition { Button(language[.queueMoveTo], action: onReposition) }
            if showDetails { Button(language[.queueDetails], action: onDetails) }
            Button(language[.queueRemove], role: .destructive, action: onRemove)
        } label: {
            if useAppGlyph {
                AppGlyph(name: "ellipsis_vertical")
                    .frame(width: 21, height: 21)
                    .foregroundStyle(tint ?? .primary)
                    .frame(width: 44, height: 44)
                    .contentShape(Rectangle())
            } else {
                Image(systemName: "ellipsis").frame(minWidth: 44, minHeight: 44)
            }
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text(accessibilityLabel))
    }
}
#endif
#endif
