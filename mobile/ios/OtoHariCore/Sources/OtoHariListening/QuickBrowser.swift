#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariHome
import OtoHariPlayback

@MainActor
extension LibraryPlayer {
    func playQuick(_ selection: QuickSelection, session: DroppedNeedle.LibrarySession) -> Bool {
        guard selection.downloaded || !session.offlineOnly else { return false }
        if selection.downloaded {
            guard let files = downloads, files.ready, selection.available(ids: Set(files.songs.map(\.track.id))) else { return false }
        }
        if let station = selection.station {
            startStation(station, tracks: selection.tracks, session: session, index: selection.index)
        } else {
            play(selection.tracks, at: selection.index, session: session, next: selection.next)
        }
        return true
    }
}

#if os(tvOS)
struct QuickBrowser: View {
    @Environment(\.appLanguage) private var language
    let session: DroppedNeedle.LibrarySession
    @ObservedObject var player: LibraryPlayer
    let song: Track
    @ObservedObject var model: HomeModel
    @Binding var history: QuickHistory
    let expired: () -> Void
    let savePlaylist: ([Track]) -> Void
    let close: (Bool) -> Void
    @State private var screen: QuickMusic.Screen?
    @State private var adding: (origin: UUID, title: String, tracks: [Track], mix: Bool)?
    @State private var notice = ""
    @State private var loading: QuickMusic?
    @State private var shuffling: UUID?
    @State private var failed: QuickMusic?
    @State private var request = UUID()
    @FocusState private var focus: QuickTarget?

    private var canAdd: Bool { player.stationStatus == nil || !session.offlineOnly }
    private var page: QuickPage { history.current }
    private var searching: Bool { page.query != nil && loading == nil && failed == nil }

    var body: some View {
        if let screen {
            destination(screen).padding(52)
        } else {
            browser
        }
    }

    @ViewBuilder private func destination(_ target: QuickMusic.Screen) -> some View {
        switch target {
        case .choices:
            DiscoverChoicesScreen(session: session, initial: "", expired: expired) { screen = nil }
        case .requests:
            RequestList(session: session, player: player, expired: expired) { screen = nil }
        case .weeklyPicks:
            WeeklyPicks(session: session, player: player, initial: .week, selected: nil, expired: expired,
                        open: { pin in open(.fromPin(pin)) }, played: { close(true) }, close: { screen = nil })
        case .weeklySettings:
            WeeklySettings(session: session, expired: expired) { screen = nil }
        case .year:
            YearReview(session: session, player: player, model: model, initial: 0, expired: expired, open: { pin in
                screen = nil
                open(.fromPin(pin))
            }, close: { screen = nil })
        }
    }

    private var browser: some View {
        GeometryReader { bounds in
            HStack(spacing: 72) {
                VStack(alignment: .leading, spacing: 20) {
                    Text("NOW PLAYING").font(.caption.bold()).foregroundStyle(.tint)
                    AlbumThumbnail(session: session, id: song.artworkKey,
                                   side: min(bounds.size.height * 0.53, bounds.size.width * 0.36), currentPlayer: player)
                        .clipShape(RoundedRectangle(cornerRadius: 28))
                    Text(song.title).font(.title2.bold()).lineLimit(1)
                    Text(song.artistName).foregroundStyle(.secondary).lineLimit(1)
                    Button("Back to controls") { close(false) }.font(.caption)
                    if !history.atRoot && loading == nil && shuffling == nil && adding == nil {
                        Button("Start over") {
                            request = UUID()
                            failed = nil
                            notice = ""
                            history = QuickHistory()
                        }.font(.caption)
                    }
                }.frame(width: bounds.size.width * 0.39, alignment: .leading)
                VStack(alignment: .leading, spacing: 16) {
                    HStack {
                        Text((loading ?? failed)?.title ?? page.title)
                            .font(.title2.bold()).lineLimit(1)
                        Spacer()
                        if loading == nil && shuffling == nil && failed == nil && !searching && adding == nil {
                            Button("Search") { notice = ""; history.beginSearch() }
                                .font(.caption).focused($focus, equals: .search)
                        }
                        Button(loading == nil && shuffling == nil && !searching && adding == nil ? "Back" : "Cancel", action: back).font(.caption).focused($focus, equals: .back)
                    }.padding(.horizontal, 24)
                    if !notice.isEmpty { Text(notice).foregroundStyle(.tint).lineLimit(1).padding(.horizontal, 24) }
                    if searching { search }
                    else if let adding { queueActions(adding.title, tracks: adding.tracks, origin: adding.origin) }
                    else if shuffling != nil { ProgressView("Shuffling…").frame(maxWidth: .infinity, maxHeight: .infinity) }
                    else if loading != nil { ProgressView("Loading…").frame(maxWidth: .infinity, maxHeight: .infinity) }
                    else if let failed {
                        Text("Couldn’t load music.").foregroundStyle(.secondary)
                        Button("Retry") { open(failed) }.focused($focus, equals: .retry)
                        Spacer()
                    } else {
                        if page.start != nil || !page.tracks.isEmpty { collectionActions(page) }
                        list(history.atRoot ? [QuickMusic.fromSong(song)] + QuickMusic.shortcuts(
                            model.layout, filters: model.filters, displays: model.displays) : page.visibleRows(model.layout.pins))
                            .id(page.id)
                    }
                }.frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
        .padding(52)
        .onExitCommand(perform: back)
        .task(id: request) {
            let current = request
            if let origin = shuffling, let start = page.start {
                do {
                    let selection = try await start.shuffledStart(session)
                    guard !Task.isCancelled, request == current else { return }
                    if player.acceptPlay(origin) {
                        player.playShuffled(selection.tracks, session: session, next: selection.next, server: true)
                        close(true)
                    } else { notice = "Shuffle canceled. Try again." }
                } catch DNError.signedOut {
                    if !Task.isCancelled && request == current { expired() }
                } catch {
                    if !Task.isCancelled && request == current { notice = "Couldn’t shuffle. Try again." }
                }
                if request == current { shuffling = nil }
                return
            }
            guard let folder = loading else { return }
            do {
                let result = try await folder.read(session, layout: model.layout, discover: model.discover,
                                                 filters: model.filters, displays: model.displays, playing: song,
                                                 libraryLayout: model.library, includeSamples: true, language: language)
                guard !Task.isCancelled, request == current else { return }
                if page.query != nil, let hint = folder.searchHint {
                    model.rememberSearch(hint.term, hint.destination, scope: hint.scope)
                }
                if result.opened != nil || !result.picks.isEmpty {
                    model.refreshDailyMixes(result.picks, opened: result.opened)
                    model.rememberArt(result.picks, detail: result.opened, songs: result.mix?.tracks ?? [], mix: result.mix)
                }
                history.open(folder, rows: result.rows, opened: result.opened)
                loading = nil
            } catch let notice as QuickMenuNotice {
                guard !Task.isCancelled, request == current else { return }
                history.open(folder, rows: [], empty: notice.message)
                loading = nil
            } catch let error as SoundUnavailable {
                guard !Task.isCancelled, request == current else { return }
                history.open(folder, rows: [], empty: language[error.label])
                loading = nil
            } catch DNError.signedOut {
                if !Task.isCancelled && request == current { expired() }
            } catch {
                guard !Task.isCancelled, request == current else { return }
                failed = folder
                loading = nil
                focus = .retry
            }
        }
    }

    private var search: some View {
        let query = page.query ?? ""
        let recent = page.recent(model.searches)
        return VStack(alignment: .leading, spacing: 32) {
            TextField("Search your library", text: Binding(get: { page.query ?? "" }, set: { history.editQuery($0) }))
                .focused($focus, equals: .query)
                .submitLabel(.search)
                .onSubmit {
                    guard let folder = QuickMusic.searchAll(page.query ?? "") else { return }
                    history.remember(.all)
                    open(folder)
                }
            if SongLink.present(query) && SongLink.extract(query) == nil {
                Text("Unsupported song link. Search by title and artist instead.").font(.caption)
            }
            ScrollViewReader { proxy in
                ScrollView {
                    VStack(alignment: .leading, spacing: 32) {
                        if let all = QuickMusic.searchAll(query) {
                            Button("Artists, albums and tracks") {
                                history.remember(.all)
                                open(all)
                            }.focused($focus, equals: .all)
                            LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible())], spacing: 32) {
                                ForEach(QuickMusic.searchBlocks, id: \.self) { block in
                                    Button(block.title) {
                                        history.remember(.category(block))
                                        open(.search(query, in: block))
                                    }.focused($focus, equals: .category(block)).id(QuickTarget.category(block))
                                }
                            }
                        }
                        if !session.offlineOnly, let catalog = QuickMusic.catalog(query) {
                            let link = SongLink.present(query)
                            VStack(alignment: .leading, spacing: 20) {
                                Text(link ? "DN may contact the music provider to identify this song."
                                          : "DN may send this search to MusicBrainz.").foregroundStyle(.secondary)
                                Button(link ? "Look up song" : "Search beyond library") {
                                    history.remember(.catalog)
                                    open(catalog)
                                }.focused($focus, equals: .catalog).id(QuickTarget.catalog)
                            }
                        }
                        if !recent.isEmpty {
                            Text("Recent searches").font(.headline).foregroundStyle(.tint)
                            ForEach(recent) { hint in
                                Button(hint.label + " · " + hint.term) {
                                    guard let folder = QuickMusic.repeatSearch(hint) else { return }
                                    history.remember(.recent(hint.id))
                                    open(folder)
                                }.lineLimit(1).focused($focus, equals: .recent(hint.id)).id(QuickTarget.recent(hint.id))
                            }
                            if query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                                Button("Clear history") {
                                    focus = .query
                                    model.clearSearches()
                                }
                            }
                        }
                    }.font(.caption).frame(maxWidth: .infinity, alignment: .leading).padding(24)
                }.task {
                    let destination = page.destination([], station: false, recent: recent)
                    proxy.scrollTo(destination, anchor: .center)
                    await Task.yield()
                    if !Task.isCancelled { focus = destination }
                }
            }
        }.padding(24)
    }

    private func collectionActions(_ page: QuickPage) -> some View {
        HStack(spacing: 28) {
            Button(page.rows.contains { $0.sample != nil } ? "Play \(page.tracks.count)" : "Play all") {
                history.remember(.play)
                player.play(page.start?.tracks ?? page.tracks, at: 0, session: session, next: page.start?.next)
                close(true)
            }.focused($focus, equals: .play)
            Button("Shuffle") {
                history.remember(.shuffle)
                notice = ""
                if page.start != nil {
                    shuffling = player.requestPlay()
                    request = UUID()
                    focus = .back
                } else {
                    player.playShuffled(page.tracks, session: session)
                    close(true)
                }
            }.focused($focus, equals: .shuffle)
            if page.start == nil && canAdd {
                Button(player.stationStatus == nil ? "Add \(page.tracks.count)" : "Playlist") {
                    history.remember(.queueAll)
                    add(page.title, tracks: page.tracks)
                }.focused($focus, equals: .queueAll)
            }
        }.font(.caption).padding(.horizontal, 24)
    }

    private func add(_ title: String, tracks: [Track], mix: Bool = false) {
        notice = ""
        if player.stationStatus == nil { adding = (player.queueID, title, tracks, mix) }
        else if !session.offlineOnly { savePlaylist(tracks) }
    }

    private func queueActions(_ title: String, tracks: [Track], origin: UUID) -> some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 28) {
                Text(title).font(.title2.bold()).foregroundStyle(.tint).lineLimit(2)
                Text(tracks.count == 1 ? tracks[0].artistName : "\(tracks.count) tracks").foregroundStyle(.secondary).lineLimit(1)
                if adding?.mix == true {
                    Text(session.offlineOnly ? "Skip songs already in the queue." :
                            "Queue skips songs already queued. Playlists get the whole mix.").foregroundStyle(.secondary)
                }
                Button("Play next") { enqueue(tracks, origin, .next) }.focused($focus, equals: .placement)
                Button("Add to Up Next") { enqueue(tracks, origin, .upNext) }
                Button("Add to queue") { enqueue(tracks, origin, .end) }
                if !session.offlineOnly { Button("Add to playlist") { savePlaylist(tracks) } }
            }.frame(maxWidth: .infinity, alignment: .leading).padding(24)
        }.onAppear { focus = .placement }
    }

    private func enqueue(_ tracks: [Track], _ origin: UUID, _ placement: QueuePlacement) {
        guard let pick = adding else { return }
        let batch = pick.mix ? unqueuedMixTracks(tracks, queue: player.queue) : tracks
        if origin != player.queueID || player.stationStatus != nil {
            notice = "Queue changed or unavailable. Try again."
        } else if batch.isEmpty {
            notice = "These songs are already in the queue."
        } else {
            let ok = player.enqueueQuick(origin: origin, tracks: batch, placement: placement)
            notice = ok ? "Queued · " + pick.title : "Queue changed or unavailable. Try again."
        }
        adding = nil
    }

    private func rowLabel(_ row: QuickRow) -> some View {
        VStack(alignment: .leading) {
            Text(row.title).font(.headline)
            if !row.detail.isEmpty { Text(row.detail).font(.caption).opacity(0.78) }
        }.lineLimit(1).frame(maxWidth: .infinity, alignment: .leading)
    }

    @ViewBuilder private func list(_ rows: [QuickRow]) -> some View {
        if rows.isEmpty {
            Text(page.empty).foregroundStyle(.secondary).padding(24)
            Spacer().onAppear { focus = page.destination([], station: false) }
        } else {
            ScrollViewReader { proxy in
                ScrollView {
                    VStack(spacing: 28) {
                        ForEach(rows.indices, id: \.self) { index in
                            let row = rows[index]
                            HStack(spacing: 24) {
                                if let sample = row.sample {
                                    MixSampleButton(session: session, player: player, sample: sample, expired: expired,
                                                    detail: row.detail, weekly: row.weekly) {
                                        history.rememberRow(index, rows: rows)
                                        notice = ""
                                    }.focused($focus, equals: .row(index))
                                } else {
                                    Button {
                                        history.rememberRow(index, rows: rows)
                                        notice = ""
                                        if let folder = row.folder { open(folder) }
                                        else if let choice = row.selection, player.playQuick(choice, session: session) { close(true) }
                                    } label: {
                                        HStack {
                                            rowLabel(row)
                                            Image(systemName: row.folder == nil ? "play.fill" : "chevron.right").font(.caption)
                                        }
                                    }.focused($focus, equals: .row(index))
                                }
                                if let explore = row.explore {
                                    Button(row.exploreLabel) {
                                        history.remember(.explore(index))
                                        notice = ""
                                        open(explore)
                                    }.font(.caption)
                                        .accessibilityLabel(row.exploreLabel + " " + row.title + " · " + row.detail)
                                        .focused($focus, equals: .explore(index))
                                } else if let pin = row.homePin {
                                    PinButton(pin, model: model, specifyKind: pin.kind == .track) {
                                        if page.followsPins { history.remember(.row(index)) }
                                    }
                                    .accessibilityHint("On Home · " + row.title + " · " + row.detail)
                                }
                                if let choice = row.selection, canAdd {
                                    Button {
                                        history.remember(.row(index, enqueue: true))
                                        if choice.startsMix { add(page.title, tracks: choice.tracks, mix: true) }
                                        else { add(choice.song.title, tracks: [choice.song]) }
                                    } label: {
                                        if player.stationStatus != nil {
                                            Image(systemName: "text.badge.plus")
                                        } else if choice.startsMix {
                                            Label("Mix", systemImage: "plus").font(.caption)
                                        } else {
                                            Image(systemName: "plus")
                                        }
                                    }
                                        .accessibilityLabel(Text((player.stationStatus == nil ? "Add " : "Add to playlist · ") +
                                                                 (choice.startsMix ? "mix" : row.title)))
                                        .focused($focus, equals: .row(index, enqueue: true))
                                }
                            }.id(index)
                        }
                    }.padding(32)
                }
                .task(id: page.followsPins ? model.layout.pins : []) {
                    let destination = page.destination(rows, station: !canAdd)
                    switch destination {
                    case .row(let position, _), .explore(let position): proxy.scrollTo(position, anchor: .center)
                    default: break
                    }
                    await Task.yield()
                    if !Task.isCancelled { focus = destination }
                }
            }
        }
    }

    private func open(_ folder: QuickMusic) {
        if let target = folder.screen {
            screen = target
            return
        }
        failed = nil
        loading = folder
        focus = .back
        request = UUID()
    }

    private func back() {
        request = UUID()
        notice = ""
        if shuffling != nil { shuffling = nil }
        else if adding != nil { adding = nil }
        else if loading != nil || failed != nil { loading = nil; failed = nil }
        else if !history.back() { close(false) }
    }
}
#endif
#endif
