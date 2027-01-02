#if os(tvOS) || os(iOS)
import SwiftUI
import Combine
import OtoHariCore
import OtoHariHome
import OtoHariPlayback

struct UnavailablePlaylistRow: View {
    let session: DroppedNeedle.LibrarySession
    @ObservedObject var player: LibraryPlayer
    let entry: MissingPlaylistTrack
    let position: Int
    let expired: () -> Void
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors

    var body: some View {
        let online = !session.offlineOnly && player.downloads?.online != false && player.listeningAlong == nil
        let sample = online ? entry.sample : nil
        HStack(spacing: television ? 24 : 8) {
            Text(String(position + 1)).font(.caption.monospacedDigit()).frame(minWidth: 25)
            VStack(alignment: .leading, spacing: 3) {
                if !entry.title.isEmpty { Text(entry.title).font(.headline).foregroundStyle(colors.text).lineLimit(2) }
                Text([entry.artist, entry.album, entry.waiting ? AlbumPlace.waiting.label : language[.playlistUnavailable]].filter { !$0.isEmpty }.joined(separator: " · "))
                    .font(.caption).fixedSize(horizontal: false, vertical: true)
            }.frame(maxWidth: .infinity, alignment: .leading)
            if let sample {
                MixSampleButton(session: session, player: player, sample: sample, expired: expired, onCard: true)
                    .frame(maxWidth: television ? 250 : 116)
            }
        }
        .foregroundStyle(colors.muted)
        .padding(.vertical, 6)
        .overlay(alignment: .bottom) { Rectangle().fill(colors.line).frame(height: 1) }
        #if os(tvOS)
        .focusable(sample == nil)
        #endif
    }
}

extension Library {
    #if os(iOS)
    func playerActionSheet(_ track: Track, target: LayoutTarget) -> some View {
        PhonePlayerActions(session: session, player: player, model: model, track: track, expired: forget, changed: {
            playerFeedbackRevision += 1
            feedbackChanged()
        }, hasArtwork: hasArtwork(target), immersive: target.resolve(player.preferences.grids)?.immersive == true) { destination in
            playerActions = nil
            actions = nil
            switch destination {
            case .visual(let style): fullVisual = style
            case .dismiss: break
            case .membershipChanged: libraryChanged()
            case .close: collapsePlayer()
            case .player: playerPane(.playing)
            case .queue: playerPane(.queue)
            case .edit: gridTarget = target
            case .suggestions: showQueueSuggestions = true
            case .playlist: playlistTool = .add([track])
            case .browse(let pin): openLinked(pin)
            case .follow(let link): follow(track, link)
            case .mix: radioTrack = track
            }
        }
    }
    #endif

    private func hasArtwork(_ target: LayoutTarget) -> Bool {
        guard let layout = target.resolve(player.preferences.grids) else { return true }
        return layout.item(.artwork) != nil
    }

    func playerPanel(target: LayoutTarget, portrait: Bool = false, layout: PlayerGrid? = nil) -> some View {
        #if os(iOS)
        let revision = playerFeedbackRevision
        #else
        let revision = 0
        #endif
        return NowPlaying(player: player, session: session, model: model, expanded: $expanded, playerOrigin: $playerOrigin,
                   collapse: collapsePlayer, showLyrics: { lyrics = true }, inlineLyrics: $inlineLyrics, showActions: {
                       shuffling = nil
                       #if os(iOS)
                       if portrait { playerActions = player.current; return }
                       #endif
                       actions = player.current
                   },
                   showRating: { ratingTrack = player.current }, feedbackChanged: feedbackChanged, showQueue: { playerPane(.queue) },
                   grid: layout ?? target.resolve(player.preferences.grids), artworkOpen: artwork, follow: follow, showSettings: { settings = true }, showSleep: { timerOpen = true }, expired: forget,
                   playlist: { playlistTool = .add([$0]) }, soundMix: { radioTrack = $0 },
                   fullVisual: { fullVisual = $0 }, feedbackRevision: revision)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    func openLinked(_ pin: Pin) {
        expanded = false
        go(tab, pin)
    }

    private func follow(_ track: Track, _ link: TrackLink) {
        #if os(iOS)
        playerActions = nil
        #endif
        actions = nil
        if let pin = link.target(track) { openLinked(pin) }
        else { pendingLink = PendingLink(song: track, link: link) }
    }

    #if os(iOS)
    func browseTrackMenu(_ track: Track, target: LayoutTarget) -> some View {
        PhonePlayerActions(session: session, player: player, model: model, track: track,
                           expired: forget, changed: feedbackChanged, hasArtwork: hasArtwork(target), browsing: true) { action in
            actions = nil
            switch action {
            case .dismiss, .close: break
            case .membershipChanged: libraryChanged()
            case .mix: radioTrack = track
            case .playlist: playlistTool = .add([track])
            case .visual(let style):
                quickQueue = false
                playerPane(.playing)
                fullVisual = style
            case .player:
                quickQueue = false
                playerPane(.playing)
            case .queue: playerPane(.queue)
            case .edit:
                quickQueue = false
                if playerQueue { playerPane(.playing) }
                gridTarget = target
            case .suggestions: showQueueSuggestions = true
            case .browse(let pin): openLinked(pin)
            case .follow(let link): follow(track, link)
            }
        }
    }
    #endif

    func trackMenu(_ track: Track, target: LayoutTarget) -> some View {
        let fromPlayer = expanded && !playerQueue
        return ScrollView {
            VStack(spacing: 24) {
                Text(track.title).font(.title.bold())
                Text(track.artistName).foregroundStyle(.secondary)
                TrackReportButton(session: session, player: player, track: track)
                if fromPlayer && !session.offlineOnly {
                    Button("Track radio") { actions = nil; radioTrack = track }
                    if player.current?.id == track.id && player.allowsSuggestions {
                        Button(language[.findSimilarTracks]) { actions = nil; showQueueSuggestions = true }
                    }
                }
                if let store = player.downloads { DownloadControl(store: store, tracks: [track], single: true) }
                if player.current?.id == track.id {
                    if expanded && target.resolve(player.preferences.grids)?.immersive == true {
                        Button("Play queue") { actions = nil; playerPane(.queue) }
                        Button("Sleep timer") { actions = nil; timerOpen = true }
                        if television { Button("Artwork") { actions = nil; artwork = true } }
                    }
                    if !fromPlayer && !session.offlineOnly && player.allowsSuggestions {
                        Button(language[.queueSuggestions]) { actions = nil; showQueueSuggestions = true }
                    }
                    #if os(iOS)
                    if expanded && target.resolve(player.preferences.grids)?.immersive != true {
                        HStack {
                            Button("Back ten seconds") { player.seek(by: -10) }
                            Button("Forward ten seconds") { player.seek(by: 10) }
                        }.disabled(!player.canSeek)
                        if let album = track.albumPin { PinButton(album, model: model, specifyKind: true) }
                    }
                    #endif
                    PlaybackSpeed(player: player)
                    VisualChoices(open: { actions = nil; expanded = true },
                                  fullVisual: hasArtwork(target) ? nil : { actions = nil; fullVisual = $0 })
                    ScreenSetting()
                    if player.preferences.hasListener {
                        Button("Edit player layout") { actions = nil; gridTarget = target }
                    }
                }
                SignalPath(session: session, player: player, prefs: player.preferences, track: track).id(track.id)
                #if os(tvOS)
                TelevisionQueueActions(player: player, tracks: [track]) { actions = nil }.id(track.id)
                #else
                Button("Play next") { player.enqueue([track], placement: .next, session: session); actions = nil }
                Button("Add to Up Next") { player.enqueue([track], placement: .upNext, session: session); actions = nil }
                Button("Add to queue") { player.enqueue([track], placement: .end, session: session); actions = nil }
                #endif
                if !session.offlineOnly {
                    Button("Add to playlist") { actions = nil; playlistTool = .add([track]) }
                    JamButton(session: session, player: player, expired: forget, song: track).id(track.id)
                }
                if !session.offlineOnly {
                    if let station = track.pin.libraryRadio {
                        Button(fromPlayer ? "Library radio" : "Track radio") { actions = nil; expanded = false; go(tab, station) }
                    }
                    if let station = track.soundRadio {
                        Button("Radio by sound") { actions = nil; expanded = false; go(tab, station) }
                    }
                    if !fromPlayer {
                        SoundMixPicker(session: session, player: player, track: track, expired: forget) { started in
                            actions = nil
                            if started { expanded = true }
                        }.id(track.id)
                    }
                    Button(fromPlayer ? "Songs like this one" : "Find similar tracks") {
                        actions = nil; expanded = false; go(tab, track.similarPin)
                    }
                }
                Button(TrackLink.artist.rawValue) { follow(track, .artist) }
                Button(TrackLink.album.rawValue) { follow(track, .album) }
                PinButton(track.pin, model: model, specifyKind: true)
                FadeControls(player: player, prefs: player.preferences, id: track.id)
                Feedback(session: session, track: track, store: player.downloads, changed: feedbackChanged).id(track.id)
                Button("Close") { actions = nil }
            }.padding(32)
        }.frame(maxWidth: .infinity)
    }


    private var phoneTrackCollection: Bool {
        guard !television, let kind = detail?.kind else { return false }
        return kind == .genre || kind == .similar || kind == .customMix
    }

    #if os(iOS)
    private func trackCollectionHeader(_ pin: Pin) -> some View {
        SubpageHeader(title: pin.title, eyebrow: pin.label(language),
                      subtitle: pin.detail.isEmpty ? nil : pin.caption(language),
                      backLabel: language[.back], back: backToList) {
            CatalogPinAction(pin: pin)
            if pin.kind == .genre { genreActions(pin) }
        }
    }

    @ViewBuilder private func genreActions(_ pin: Pin) -> some View {
        let station = pin.libraryRadio
        let target = genreGuide(pin.key)
        let songs = tracks
        if station != nil || target != nil || !songs.isEmpty {
            Menu {
                if station != nil || target != nil {
                    Section {
                        if let station {
                            Button { go(tab, station) } label: {
                                Label(language[.exploreGenreRadio], systemImage: "radio")
                            }
                        }
                        if let target {
                            Button { guide = target } label: {
                                Label(language[.exploreGenre], systemImage: "safari")
                            }
                        }
                    }
                }
                if !songs.isEmpty {
                    let scope = language[songs.count == 1 ? .sortLoadedTrack : .sortLoadedTracks]
                        .replacingOccurrences(of: "{n}", with: String(songs.count))
                    Section(scope) { phoneLoadedTrackActions(songs) }
                }
            } label: {
                SubpageIconBadge(icon: "ellipsis_vertical")
            }.accessibilityLabel(Text(language[.more]))
        }
    }

    @ViewBuilder func phoneLoadedTrackActions(_ songs: [Track]) -> some View {
        Button(language[.queueSelectTracks]) {
            shuffling = nil
            phoneSelection.activate(songs, local: tab == .downloads && detail == nil)
        }
        Button(language[.albumNext]) { shuffling = nil; player.enqueue(songs, placement: .next, session: session) }
        Button(language[.addToUpNext]) { shuffling = nil; player.enqueue(songs, placement: .upNext, session: session) }
        Button(language[.albumQueueEnd]) { shuffling = nil; player.enqueue(songs, placement: .end, session: session) }
        if !session.offlineOnly {
            Button(language[.queueToPlaylist]) { shuffling = nil; playlistTool = .add(songs) }
        }
    }
    #endif

    @ViewBuilder var resultDetail: some View {
        if let detail {
            let candidate = player.downloads != nil && !loading && !failed ? detail.remembering(tracks) : detail
            if phoneArtistPin == nil && !phonePlaylistDetail && !phoneTrackCollection &&
                (television || (detail.kind != .album && detail.kind != .mix && detail.kind != .radio)) {
                HStack {
                    Button("Back", action: backToList)
                    Text(detail.title).lineLimit(1).foregroundStyle(.tint)
                    Spacer()
                    PinButton(candidate, model: model)
                }
            }
            #if os(tvOS)
            if let sequence, sequence.count > 1 || detailRequest != nil {
                DetailControls(run: sequence, refocus: $refocus, move: advance, loading: pendingDetail != nil,
                               moreLabel: detailMoreLabel, load: requestMoreDetails)
            }
            #else
            if detailRequest != nil, sequence?.next == nil {
                if pendingDetail != nil { Text("Loading more…").foregroundStyle(.secondary) }
                else { Button(detailMoreLabel, action: requestMoreDetails) }
            }
            #endif
            #if os(iOS)
            if phoneTrackCollection {
                trackCollectionHeader(candidate)
            } else if detail.kind == .mix || detail.kind == .radio {
                let parts = daily.map { CollectionArt(mix: $0).parts } ?? []
                PhonePlaylistTitle(session: session, pin: candidate,
                                   parts: parts.isEmpty ? model.gallery.art(detail.id).parts : parts,
                                   backTitle: playlistBackLabel, back: backToList, pinModel: model)
            } else if detail.hasCoverEditor {
                playlistHeading(detail)
            }
            #else
            if detail.hasCoverEditor {
                HStack {
                    CollectionCover(session: session, parts: model.gallery.art(detail.id).parts,
                                    side: television ? 106 : 54, pin: detail)
                    PlaylistCoverButton(session: session, pin: detail, tracks: tracks, expired: forget,
                                        changed: applyCover)
                }
            }
            if detail.hasCoverEditor { Button("Manage playlist") { managePlaylist(detail) } }
            WebDetail(url: session.webPage(detail), label: "Open in web app")
            #endif
            if source.isSmartPlaylist && !session.offlineOnly && !failed && (!loading || reloadingBoard) {
                smartRefresh(detail)
            }
            if detail.kind == .album {
                #if os(iOS)
                LibraryContent { self.phoneAlbum(candidate) }
                #else
                if let access, !session.offlineOnly, album.profileLoaded {
                    AlbumMembership(session: session, access: access, pin: detail, place: album.profile?.place, expired: forget, changed: libraryChanged)
                        .id(detail.id + String(membershipRevision))
                }
                AlbumHeader(tracks: tracks, paged: next != nil, session: session, pin: detail, state: album, stars: $showRatings, versions: { editions = true },
                            transfers: { albumTransfers = $0 }) { go(tab, $0) }
                #endif
            } else if detail.kind == .artist {
                LibraryContent { self.artistHeader(detail) }
            } else if !phonePlaylistDetail && !phoneTrackCollection, let station = detail.libraryRadio {
                Button(detail.kind == .genre ? language[.exploreGenreRadio] : detail.label + " radio") { go(tab, station) }
            }
            if !phoneTrackCollection && detail.kind == .genre, let target = genreGuide(detail.key) {
                Button(language[.exploreGenre]) { guide = target }
            }
            if detail.kind == .radio && (!loading || reloadingBoard) && !failed {
                radioControls(detail)
                    .font(.caption).foregroundStyle(.secondary)
            }
        }
    }

    @ViewBuilder private func radioControls(_ pin: Pin) -> some View {
        let start: () -> Void = {
            shuffling = nil
            player.startStation(Station(radio: pin), tracks: tracks, session: session)
            expanded = true
        }
        let newMix: () -> Void = {
            guard !loading else { return }
            if !tracks.isEmpty { model.rememberBatch(pin, songs: tracks) }
            refreshBoard()
        }
        if television { Text(pin.caption(language)).font(.caption).foregroundStyle(.secondary) }
        if let refreshNotice { Text(language[refreshNotice]).foregroundStyle(.secondary) }
        #if os(iOS)
        if tracks.isEmpty {
            Button(language[.mixRadioNew], action: newMix).listeningSecondary()
            Text(language[.exploreStationEmpty]).foregroundStyle(.secondary)
        } else {
            HStack {
                Button(action: start) {
                    Label(language[.exploreStationStart], systemImage: "radio")
                }.listeningPrimary()
                Spacer(minLength: 4)
                PhoneAlbumButton(label: language[.mixRadioNew], icon: "refresh_cw", action: newMix)
            }
            Text(language[.radioInfo]).font(.subheadline).foregroundStyle(.secondary)
            Divider()
            HStack(spacing: 4) {
                Text(language[tracks.count == 1 ? .queueOneTrack : .queueManyTracks]
                    .replacingOccurrences(of: "{n}", with: String(tracks.count))).font(.headline)
                Spacer(minLength: 0)
                PhoneAlbumButton(label: language[.radioPlayOnce], icon: "play") {
                    shuffling = nil
                    player.play(tracks, at: 0, session: session, next: more)
                }
                shuffleButton(tracks, query: more == nil ? nil : source, albumStyle: true)
                PhoneAlbumButton(label: language[.morePick], icon: "ellipsis_vertical") { offerTracks(tracks) }
            }
        }
        #else
        HStack {
            if !tracks.isEmpty { Button(language[.exploreStationStart], action: start) }
            Button(language[.mixRadioNew], action: newMix)
        }.font(.caption)
        Text(language[tracks.isEmpty ? .exploreStationEmpty : .radioInfo]).font(.caption).foregroundStyle(.secondary)
        #endif
    }

    #if os(iOS)
    private var missingTracksExpiration: (() -> Void)? {
        guard completeAlbum else { return nil }
        return { forget() }
    }

    private func phoneAlbum(_ pin: Pin) -> some View {
        let membership: AlbumMembership? = access.flatMap { permissions in
            guard !session.offlineOnly, album.profileLoaded else { return nil }
            let place = album.profile?.place
            return AlbumMembership(session: session, access: permissions, pin: pin, place: place, expired: forget,
                                   changed: libraryChanged, inMenu: place == .yours, mine: album.profile?.mineTrackCount)
        }
        return PhoneAlbumHeader(session: session, pin: pin, state: album, model: model, player: player,
                         turnCover: account.albumTurn.cover(for: pin, revision: revision), tracks: tracks, paged: next != nil, serverPlays: serverPlays,
                         membership: membership, serverView: serverAlbum, missingTracksExpired: missingTracksExpiration,
                         shuffle: { songs, natural in
            shuffleButton(songs, query: natural && more != nil && !home ? source : nil, albumStyle: true)
        }, action: { action in
            shuffling = nil
            switch action {
            case .back: backToList()
            case .queue: quickQueue = true
            case .editions: editions = true
            case .transfers(let group): albumTransfers = group
            case .open(let target): go(tab, target)
            case .song(let track): actions = track
            case .play(let songs, let position, let natural):
                let partial = !serverAlbum && (album.profile?.mineTrackCount != nil || songs.count != tracks.count)
                let next = natural ? more?.forAlbum(partial: partial) : nil
                player.play(songs, at: position, session: session, next: next)
            case .select(let songs): phoneSelection.activate(songs)
            case .playlist(let songs): playlistTool = .add(songs)
            case .downloads(let draft): downloadDraft = draft
            case .cancelShuffle: shuffleError = nil
            }
        }).id(pin.id)
    }
    #endif

    #if os(iOS)
    private var playlistBackLabel: String {
        if history.last?.fromSmart == true { return language[.pinBackSmart] }
        if fromSearch { return language[.pinBackSearch] }
        if tab == .home { return language[.pinBackHome] }
        if tab == .playlists { return language[.pinBackPlaylists] }
        if tab == .discover && detail?.kind == .mix { return language[.pinBackDiscover] }
        return language[.back]
    }

    @ViewBuilder var playlistOptions: some View {
        if canOrganizePlaylists {
            Button { playlistFolderPanel = .create } label: { Label("New folder", systemImage: "folder.badge.plus") }
        }
        if model.canEdit {
            if model.library.pages[.playlists].grid { gridColumnPicker(.playlists) }
            compactRowsOption(.playlists)
        }
        Button("Mix Builder") { builder = .library }
        if player.downloads != nil {
            Button("Search downloads") { openFiles(search) }
            Button("Downloads") { go(.downloads) }
        }
        Button("Your Year") { recap = 0 }
        ForEach(Destination.library.filter { $0 != .playlists }, id: \.self) { category in
            Button(navigationLabel(category)) { go(category) }
        }
    }

    func playlistGrid(metrics: AdaptiveLayoutMetrics, split: Bool) -> some View {
        let display = phoneSearch ? PhonePlaylistDisplay() : playlistDisplay
        let page = adaptiveDisplay(phoneSearch ? searchResultDisplay : model.library.pages[.playlists],
                                   metrics: metrics, split: split)
        return PhonePlaylistGrid(session: session, model: model, picks: picks, display: display,
                          remember: player.downloads != nil, open: { pick, rows in
            openCollection(pick, shelf: "item:rows:Playlists", neighbors: rows)
        }, editSmart: editSmartPlaylist, file: canOrganizePlaylists ? { playlistFolderPanel = .file([$0]) } : nil,
                          player: player, expired: forget, page: page)
    }

    func smartEditor(_ pin: Pin, close: @escaping () -> Void) -> SmartPlaylists {
        SmartPlaylists(session: session, model: model, player: player, initial: nil,
                       expired: forget, select: { _ in }, open: { _ in }, target: pin,
                       changed: smartChanged, close: close)
    }

    @ViewBuilder private func playlistActions(_ pin: Pin, shown: [Track], open: Binding<Bool>,
                                               editingSmart: Binding<Bool>) -> some View {
        if model.canPin || currentPlaylist?.canEdit == true || pin.kind == .smart || pin.kind == .localSmart {
            CollectionActionHeading(title: language[.signalLibraryActions])
        }
        if model.canPin {
            Button { model.toggle(pin) } label: {
                Label(language[model.layout.contains(pin) ? .unpinHome : .pinHome], systemImage: "pin")
            }
        }
        if let doc = currentPlaylist, doc.canEdit, !doc.entries.isEmpty {
            Button {
                open.wrappedValue = false
                editingPlaylist = true
            } label: { Label("Edit tracks", systemImage: "list.bullet.indent") }
        } else if pin.kind == .smart || pin.kind == .localSmart {
            Button { editingSmart.wrappedValue = true } label: {
                Label("Edit smart playlist", systemImage: "pencil")
            }
        }
        if !shown.isEmpty || pin.libraryRadio != nil {
            Divider()
            CollectionActionHeading(title: language[.signalPlayback])
            if let radio = pin.libraryRadio {
                Button { open.wrappedValue = false; go(tab, radio) } label: { Label("Playlist radio", systemImage: "radio") }
            }
            if !shown.isEmpty {
                PhonePlaylistQueueActions(online: !session.offlineOnly) { action in
                    open.wrappedValue = false
                    shuffling = nil
                    switch action {
                    case .select: phoneSelection.activate(shown)
                    case .next: player.enqueue(shown, placement: .next, session: session)
                    case .upNext: player.enqueue(shown, placement: .upNext, session: session)
                    case .end: player.enqueue(shown, placement: .end, session: session)
                    case .playlist: playlistTool = .add(shown)
                    }
                }
            }
            Divider()
        }
        if pin.kind == .playlist, canOrganizePlaylists {
            PhoneFolderAction(label: "Move to folder", icon: "folder", sheet: folderSheet(.file([pin])) {
                open.wrappedValue = false
            })
        }
        WebDetail(url: session.webPage(pin), label: "Open playlist in web app") { open.wrappedValue = false }
        PlaylistCoverButton(session: session, pin: pin, tracks: tracks, expired: forget, changed: applyCover)
        if currentPlaylist?.canShare == true {
            Button { open.wrappedValue = false; playlistTool = .sharing(pin, leave: false) } label: {
                Label(language[.sharePlaylist], systemImage: "person.2")
            }
        }
        if pin.kind == .playlist, !session.offlineOnly, player.downloads?.online != false {
            Button { open.wrappedValue = false; playlistTool = .export(pin) } label: {
                Label(language[.exportPlaylist], systemImage: "square.and.arrow.down")
            }
        }
        if account.remembered, let owner = model.storageKey {
            PlaylistActionButton(owner: owner, pin: pin)
        }
        if let store = player.downloads, !tracks.isEmpty {
            if !shown.isEmpty { DownloadControl(store: store, tracks: shown, browseAction: true) }
            if let collection = DownloadCollection(pin) {
                CollectionAction(store: store, source: collection, browseAction: true) { open.wrappedValue = false; downloadDraft = $0 }
            }
        }
        if source.isSmartPlaylist {
            SmartDeleteAction(pin: pin, session: session, model: model, online: player.downloads?.online != false,
                              expired: forget) { deletion in
                open.wrappedValue = false
                deleteSmartPlaylist(pin, deletion)
            }
        }
        if currentPlaylist?.canLeave == true {
            Divider()
            Button { open.wrappedValue = false; playlistTool = .sharing(pin, leave: true) } label: {
                Label(language[.leavePlaylist], systemImage: "rectangle.portrait.and.arrow.right")
            }
        }
        if let doc = currentPlaylist, doc.canDelete {
            Divider()
            DeletePlaylistButton(name: doc.pin.title) {
                open.wrappedValue = false
                changePlaylist(doc, change: .delete)
            }
        }
    }

    private var playlistRefreshAction: (() -> Void)? {
        guard source.isSmartPlaylist, !session.offlineOnly, !failed, !loading || reloadingBoard else { return nil }
        return { refreshBoard() }
    }

    private var pendingPlaylistRead: Bool {
        (loading || failed) && next == nil && tracks.isEmpty && (detail?.kind == .playlist || detail?.kind == .smart)
    }

    @ViewBuilder func playlistSongs(_ pin: Pin) -> some View {
        if pendingPlaylistRead, let store = player.downloads {
            PhoneDownloadedPlaylist(store: store, layout: model.layout, pin: pin, session: session, player: player,
                                    showRows: failed) { choice in
                shuffling = nil
                player.play(choice.tracks, at: choice.index, session: session)
            }
        } else {
            livePlaylistSongs(pin)
        }
    }

    private func livePlaylistSongs(_ pin: Pin) -> some View {
        PhonePlaylistSongs(session: session, player: player, order: playlistOrder, unavailable: unavailableRow, tracks: tracks, paged: next != nil, downloads: player.downloads,
                                  queue: player.queue, playingIndex: player.index,
                                  refresh: playlistRefreshAction, refreshing: loading,
                                  play: { songs, index, natural in
            shuffling = nil
            player.play(songs, at: index, session: session, next: natural ? more : nil)
        }, more: { track in shuffling = nil; actions = track },
           actions: { playlistActions(pin, shown: $0, open: $1, editingSmart: $2) },
           smartEditor: { open in smartEditor(pin) { open.wrappedValue = false } },
           shuffle: playlistShuffle).id(pin.id)
    }

    private func playlistShuffle(_ songs: [Track]) -> some View {
        Button {
            shuffling = nil
            shuffleError = nil
            player.playShuffled(songs, session: session)
        } label: {
            HStack(spacing: 5) {
                AppGlyph(name: "shuffle").frame(width: 18, height: 18)
                Text("Shuffle")
            }.font(.body.weight(.semibold)).padding(.horizontal, 10).frame(minHeight: 44)
                .foregroundStyle(uiColors.text)
                .phoneSurface(uiColors.surface, in: RoundedRectangle(cornerRadius: 12))
                .overlay(RoundedRectangle(cornerRadius: 12).strokeBorder(uiColors.line))
        }.buttonStyle(.plain)
    }

    private func phoneTransport(_ tracks: [Track], actionsLabel: String?, next: QueueContinuation? = nil) -> some View {
        let play: () -> Void = {
            shuffling = nil
            player.play(tracks, at: 0, session: session, next: next)
        }
        let moreButton = actionsLabel.map { label in
            PageAction(label: label, icon: "ellipsis_vertical") { offerTracks(tracks) }
        }
        return ViewThatFits(in: .horizontal) {
            HStack(spacing: 8) {
                PlaylistPlayButton { play() }
                if next != nil { shuffleButton(tracks, query: source, albumStyle: true) }
                else { playlistShuffle(tracks) }
                Spacer(minLength: 0)
                moreButton
            }
            HStack {
                PhoneAlbumButton(label: language[.play], icon: "play", active: true, action: play)
                shuffleButton(tracks, query: next == nil ? nil : source, albumStyle: true)
                Spacer()
                moreButton
            }
        }
    }
    #endif

    private var serverAlbum: Bool {
        history.last?.source.albumView == .server && session.libraryAccess?.restricted == false
    }

    private func songTransport(_ rows: [Track]) -> some View {
        let partial = detail?.kind == .album && !serverAlbum && album.profile?.mineTrackCount != nil
        let tracks = detail?.kind == .album ? rows.albumPlayback(partial: partial, serverView: serverAlbum) : rows
        let ownedOnly = partial || tracks.count != rows.count
        let next = more?.forAlbum(partial: ownedOnly)
        return HStack {
            if !phoneArtist && !tracks.isEmpty {
                Button("Play") { shuffling = nil; player.play(tracks, at: 0, session: session, next: next) }
                shuffleButton(tracks, query: next != nil && !ownedOnly && !home ? source : nil)
            }
            Button { offerTracks(tracks) } label: {
                Label("More for \(tracks.count) tracks", systemImage: "ellipsis.circle")
                    .labelStyle(.iconOnly)
            }
            if detail?.kind != .mix || daily == nil {
                Text(tracks.count == 1 ? "1 track" : "\(tracks.count) tracks").lineLimit(1).foregroundStyle(.secondary)
            }
            Spacer()
        }.font(.caption)
    }

    @ViewBuilder func songRows(_ tracks: [Track], metrics: AdaptiveLayoutMetrics? = nil, split: Bool = false) -> some View {
        if (!phoneSearch || searchSongActions) && !tracks.isEmpty && (television || albumPin == nil) {
            #if os(iOS)
            if detail?.kind == .mix, daily != nil { phoneTransport(tracks, actionsLabel: "Mix actions") }
            else if phoneTrackCollection {
                phoneTransport(tracks, actionsLabel: detail?.kind == .genre ? nil : "More for \(tracks.count) tracks", next: more)
            }
            else if tab == .downloads && detail == nil { phoneTransport(tracks, actionsLabel: "More for \(tracks.count) tracks") }
            else if !phoneCategory && detail?.kind != .radio { songTransport(tracks) }
            #else
            songTransport(tracks)
            #endif
        }
        if !phoneSearch || searchSongActions, let store = player.downloads, !tracks.isEmpty, tab != .downloads || detail != nil {
            DownloadControl(store: store, tracks: tracks, browseAction: phoneLibraryPage == .favorites)
            if let detail, let source = DownloadCollection(detail) {
                CollectionAction(store: store, source: source) { downloadDraft = $0 }
            }
        }
        if detail?.kind == .mix, let daily {
            mixRows(daily)
        } else if shelves && !tracks.isEmpty {
            TelevisionShelf(session: session, picks: tracks.map { Pick($0.pin, home ? "Recently added" : "Tracks") },
                            model: model, showPin: false, songActions: shelfSongActions) { index, _ in
                player.play(tracks, at: index, session: session, next: more)
            }
        } else {
            #if os(iOS)
            if detail?.kind == .artist && source.artistSection == .popularity {
                let current = tracks.playingRow(in: player.queue, at: player.index)
                ForEach(tracks.indices, id: \.self) { index in
                    let track = tracks[index]
                    ArtistSongRow(
                        session: session, player: player, track: track, index: index,
                        current: current == index, listens: listenBrainzCounts[track.id],
                        rating: nil, play: {
                            shuffling = nil
                            player.play(tracks, at: index, session: session, next: more)
                        }, more: { shuffling = nil; actions = track }
                    ).selectSong(tracks, at: index)
                }
            } else if phoneTrackCollection || detail?.kind == .radio || (phoneSearch && tab == .all) {
                phoneLibraryTracks(tracks, page: .tracks, metrics: metrics, split: split)
            } else if let page = phoneLibraryPage ?? searchPage, page == .tracks || page == .favorites {
                phoneLibraryTracks(tracks, page: page, metrics: metrics, split: split)
            } else { regularSongRows(tracks) }
            #else
            regularSongRows(tracks)
            #endif
        }
        if next != nil && !loading && !failed {
            #if os(iOS)
            Button(language[.loadMore]) { refresh() }
                .listeningSecondary()
                .accessibilityIdentifier("library-results-load-more")
            #else
            Button("Load more") { refresh() }
            #endif
        }
    }

    @ViewBuilder private func regularSongRows(_ tracks: [Track]) -> some View {
        let current = tracks.playingRow(in: player.queue, at: player.index)
        if detail?.kind == .playlist, let playlistOrder {
            ForEach(playlistOrder.indices, id: \.self) { position in
                switch playlistOrder[position] {
                case .missing(let entry):
                    unavailableRow(entry, position: position)
                case .playable(let index):
                    if tracks.indices.contains(index) {
                        regularSong(tracks, index: index, current: current, position: position)
                    }
                }
            }
        } else {
            ForEach(tracks.indices, id: \.self) { index in
                regularSong(tracks, index: index, current: current, position: nil)
            }
        }
    }

    private func unavailableRow(_ entry: MissingPlaylistTrack, position: Int) -> UnavailablePlaylistRow {
        UnavailablePlaylistRow(session: session, player: player, entry: entry, position: position, expired: forget)
    }

    @ViewBuilder private func regularSong(_ tracks: [Track], index: Int, current: Int?, position: Int?) -> some View {
        let track = tracks[index]
        HStack(spacing: !television && albumPin != nil ? 8 : 24) {
            let active = current == index
            if albumPin != nil && !album.flames.isEmpty { FlameIcon(tier: album.flames[track.id]) }
            let title = albumPin == nil ? track.title : album.title(track, index: index)
            let subtitle = tab == .downloads && detail == nil ? DownloadSearch.songDetail(track) :
                source.artistSection == .appearances ? track.albumTitle + " · " + track.artistName :
                album.subtitle(track, album: albumPin, stars: stars)
            let marks = tab == .downloads && detail == nil ? player.downloads?.feedback.summary(track.id) ?? "" :
                serverPlays[track.id].map { $0 == 1 ? "1 server play" : "\($0) server plays" } ?? ""
            musicRow(position.map { String($0 + 1) + "  " + title } ?? title, marks.isEmpty ? subtitle : marks + " · " + subtitle, active: active) {
                shuffling = nil
                player.play(tracks, at: index, session: session, next: more)
            }
            #if os(iOS)
            .selectSong(tracks, at: index, local: tab == .downloads && detail == nil)
            #else
            .contextMenu {
                Button("Select tracks") { shuffling = nil; selection = TrackSelection(tracks, start: index) }
            }
            #endif
            #if os(iOS)
            if albumPin != nil {
                PhoneAlbumButton(label: "More for " + track.title, icon: "ellipsis_vertical", raised: false) {
                    shuffling = nil; actions = track
                }
            } else { Button("More") { shuffling = nil; actions = track } }
            #else
            Button("More") { shuffling = nil; actions = track }
            #endif
        }
    }

    @ViewBuilder private func mixRows(_ mix: DailyMix) -> some View {
        let current = mix.tracks.playingRow(in: player.queue, at: player.index)
        let available = !session.offlineOnly && !player.preferences.offlineOnly &&
            player.downloads?.online != false && player.listeningAlong == nil
        let artwork = mix.entries.contains { $0.tile != nil }
        Text(mix.summary(language)).font(.caption).foregroundStyle(.secondary)
        ForEach(mix.entries.indices, id: \.self) { position in
            let entry = mix.entries[position]
            let anchor = "mix:" + String(position)
            let stacked = !television && entry.queueIndex == nil
            let layout = stacked ? AnyLayout(VStackLayout(alignment: .leading, spacing: 6)) :
                AnyLayout(HStackLayout(spacing: television ? 24 : 8))
            layout {
                HStack(spacing: television ? 18 : 10) {
                    if artwork {
                        let side: CGFloat = television ? 76 : 46
                        if let tile = entry.tile, !session.offlineOnly && !player.preferences.offlineOnly && player.downloads?.online != false {
                            AlbumThumbnail(session: session, id: "", side: side, tile: tile)
                                .clipShape(RoundedRectangle(cornerRadius: 8)).accessibilityHidden(true)
                        } else {
                            Image(systemName: "music.note").frame(width: side, height: side)
                                .background(uiColors.surface, in: RoundedRectangle(cornerRadius: 8)).accessibilityHidden(true)
                        }
                    }
                    if let index = entry.queueIndex {
                        musicRow(entry.title, entry.subtitle(language), active: current == index) {
                            shuffling = nil
                            player.play(mix.tracks, at: index, session: session)
                        }
                        #if os(iOS)
                        .selectSong(mix.tracks, at: index)
                        #else
                        .contextMenu {
                            Button("Select tracks") { shuffling = nil; selection = TrackSelection(mix.tracks, start: index) }
                        }
                        #endif
                    } else {
                        VStack(alignment: .leading, spacing: 4) {
                            Text(entry.title).font(.headline).lineLimit(2)
                            Text(entry.subtitle(language)).font(.caption).foregroundStyle(.secondary).lineLimit(2)
                            if let reason = entry.reason {
                                Text(reason).font(.caption).foregroundStyle(.secondary).lineLimit(2)
                            }
                        }.frame(maxWidth: .infinity, alignment: .leading)
                    }
                }.frame(maxWidth: .infinity, alignment: .leading)
                HStack(spacing: television ? 24 : 8) {
                    if television && available, let song = entry.request { mixRequest(song) }
                    if available, let sample = entry.sample {
                        MixSampleButton(session: session, player: player, sample: sample, expired: forget, onCard: true)
                            .frame(width: television ? 220 : (stacked ? 104 : 44))
                    }
                    Group {
                        if let index = entry.queueIndex {
                            #if os(iOS)
                            PhoneAlbumButton(label: "More for " + entry.title, icon: "ellipsis_vertical", raised: false) {
                                shuffling = nil; actions = mix.tracks[index]
                            }
                            #else
                            ShelfSongMenu(actions: shelfSongActions, track: mix.tracks[index], compact: true).id(mix.tracks[index].id)
                            #endif
                        } else if let album = entry.localAlbum {
                            Button("Album") { go(tab, album, shelf: anchor) }
                                .accessibilityLabel("Open " + entry.album)
                                .focused($homeLinkFocus, equals: anchor)
                                .task(id: restored?.anchor) {
                                    guard restored?.anchor == anchor else { return }
                                    await Task.yield()
                                    if !Task.isCancelled { homeLinkFocus = anchor; restored = nil }
                                }
                        } else if let item = entry.details {
                            CatalogDetails(session: session, player: player, item: item, expired: forget, label: "Album")
                        }
                    }.frame(width: television ? 180 : nil, alignment: .trailing)
                    if stacked && available, let song = entry.request { mixRequest(song) }
                }
            }.id(anchor)
        }
    }

    private func mixRequest(_ song: CatalogRecording) -> some View {
        SongRequestButton(session: session, player: player, song: song, receipts: $mixReceipts, expired: forget)
            .id(song.id)
    }

    func heading(_ title: String) -> some View {
        Text(title).font(.headline).foregroundStyle(uiColors.heading).frame(maxWidth: .infinity, alignment: .leading)
            #if os(iOS)
            .needleHeading(title)
            #endif
    }

    func musicRow(_ title: String, _ subtitle: String, active: Bool = false,
                          play: @escaping () -> Void) -> some View {
        Button(action: play) {
            HStack {
                if active { Image(systemName: "waveform") }
                VStack(alignment: .leading, spacing: 4) {
                    let face: Font.Design = theme.style?.typeface == "serif" ? .serif : .default
                    Text(title).font(.system(.headline, design: face)).lineLimit(1)
                    Text(subtitle).font(.system(.caption, design: face)).opacity(0.75).lineLimit(1)
                }.frame(maxWidth: .infinity, alignment: .leading)
            }
        }.accessibilityAddTraits(active ? .isSelected : [])
    }

    #if os(iOS)
    private var widgetActionTarget: some View {
        WidgetActionTarget(player: player, changed: {
            playerFeedbackRevision += 1
            feedbackChanged()
        }) {
            quickQueue = false
            playerPane(.playing)
        }
    }

    var playlistActionTarget: some View {
        PlaylistActionTarget(owner: model.storageKey) { pin in
            let target = pin.kind == .localSmart ? model.layout.smart.first { $0.pin.id == pin.id }?.pin : pin
            guard let target else { return }
            history = []
            search = ""
            expanded = false
            source = BrowseSource(.playlists, artistScope: source.artistScope)
            go(.playlists, target, replaceCopy: true)
        }
        .background { widgetActionTarget }
        .background {
            RequestAlertTarget(session: session, ready: phase == .active && model.storageKey != nil &&
                !settings && !requests && !session.offlineOnly && pendingSong == nil && actions == nil) { _ in
                expanded = false
                openRequestsTab()
            }
        }
        .task(id: phase == .active && model.storageKey != nil && !session.offlineOnly &&
              pendingSong == nil && !libraryOnly && actions == nil && !catalog) {
            guard phase == .active, model.storageKey != nil, !session.offlineOnly,
                  !libraryOnly, pendingSong == nil, actions == nil, !catalog,
                  WidgetActions.shared.sink != nil, let link = SharedSongInbox.pending() else { return }
            // Reuse the normal confirmation. The extension never makes a DN request.
            quickQueue = false
            expanded = false
            go(.all)
            search = link
            pendingSong = link
        }
    }
    #endif

    private func editSmartPlaylist(_ pin: Pin) {
        guard pin.kind == .smart || pin.kind == .localSmart else { return }
        smartTarget = pin
        #if os(tvOS)
        smart = true
        #endif
    }

    #if os(tvOS)
    func managePlaylist(_ pin: Pin) {
        if pin.kind == .playlist { playlistTool = .manage(pin) }
        else { editSmartPlaylist(pin) }
    }
    #else
    var currentPlaylist: PlaylistDocument? {
        guard !loading, !failed, !session.offlineOnly, player.downloads?.online != false,
              let playlistDocument, playlistDocument.pin.id == detail?.id else { return nil }
        return playlistDocument
    }

    var playlistRemoval: PlaylistRemoval? {
        guard let doc = currentPlaylist, doc.canEdit, playlistWrite == nil else { return nil }
        return PlaylistRemoval(document: doc, tracks: tracks, order: playlistOrder) { changePlaylist(doc, change: $0) }
    }

    private func playlistHeading(_ detail: Pin) -> some View {
        let rename: ((String) -> Void)?
        if let doc = currentPlaylist, doc.canRename, !editingPlaylist {
            rename = { changePlaylist(doc, change: .rename($0)) }
        } else { rename = nil }
        return PhonePlaylistTitle(session: session, pin: currentPlaylist?.pin ?? detail,
                                  parts: model.gallery.art(detail.id).parts,
                                  backTitle: playlistBackLabel, back: backToList, rename: rename,
                                  artworkTracks: pendingPlaylistRead ? nil : tracks, expired: forget, changed: applyCover)
    }

    private func deleteSmartPlaylist(_ pin: Pin, _ deletion: SmartDeletion) {
        guard playlistWrite == nil, detail?.id == pin.id else { return }
        let owner = model.storageKey
        playlistWrite = Task { @MainActor in
            defer { playlistWrite = nil }
            do {
                switch deletion {
                case let .local(list):
                    guard list.pin.id == pin.id, model.canSaveSmart, model.layout.smart.contains(list) else {
                        playlistProblem = "Playlist changed. Reopen it before editing."
                        return
                    }
                    model.removeSmart(list)
                    guard !model.layout.smart.contains(where: { $0.id == list.id }) else {
                        playlistProblem = "Couldn’t delete this playlist from the device."
                        return
                    }
                    if let store = player.downloads { await store.rememberMatches(list, songs: []) }
                case let .account(list):
                    guard list.pin.id == pin.id, list.editable, !session.offlineOnly else { return }
                    try await session.deleteAccountList(list)
                }
                guard !Task.isCancelled, owner == model.storageKey else { return }
                let viewing = detail?.id == pin.id
                invalidatePlaylist(pin)
                reconcilePlaylist(pin, true)
                if viewing { backToList() }
            } catch DNError.signedOut { if !Task.isCancelled { forget() } }
            catch {
                guard !Task.isCancelled, owner == model.storageKey, detail?.id == pin.id else { return }
                playlistProblem = error is PlaylistChanged
                    ? "Playlist changed. Reopen it before editing."
                    : "Couldn’t confirm the change. Check DroppedNeedle before trying again."
            }
        }
    }

    func changePlaylist(_ before: PlaylistDocument, change: PlaylistChange) {
        guard playlistWrite == nil, currentPlaylist == before else { return }
        let origin = revision
        let owner = model.storageKey
        playlistWrite = Task { @MainActor in
            defer { playlistWrite = nil }
            do {
                let result = try await session.changePlaylistPage(before, change: change)
                guard !Task.isCancelled, owner == model.storageKey else { return }
                let pin = result?.playlistDocument?.pin ?? before.pin
                invalidatePlaylist(pin)
                if result == nil, let owner {
                    let key = "playlistDestination." + owner
                    if UserDefaults.standard.string(forKey: key) == pin.key { UserDefaults.standard.removeObject(forKey: key) }
                }
                if let result { model.rememberArt([], detail: pin, songs: result.tracks) }
                let viewing = detail?.id == pin.id
                reconcilePlaylist(pin, result == nil)
                guard viewing else { return }
                guard let result else { backToList(); return }
                guard revision == origin else { refresh(reset: true); return }
                playlistDocument = result.playlistDocument
                playlistOrder = result.playlistOrder
                tracks = result.tracks
                if result.playlistDocument?.canEdit != true || result.playlistDocument?.entries.isEmpty == true {
                    editingPlaylist = false
                }
            } catch DNError.signedOut { if !Task.isCancelled { forget() } }
            catch {
                guard !Task.isCancelled, owner == model.storageKey else { return }
                invalidatePlaylist(before.pin)
                guard detail?.id == before.pin.id, revision == origin else { return }
                editingPlaylist = false
                playlistDocument = nil
                playlistProblem = error is PlaylistChanged
                    ? "The playlist changed. Reload to see the latest tracks before editing again."
                    : "Couldn’t confirm the change. Reload to check DroppedNeedle before trying again."
            }
        }
    }

    private func invalidatePlaylist(_ pin: Pin) {
        board.invalidate(.playlists)
        visits = visits.filter {
            $0.value.source.destination != .playlists && $0.value.source.destination != .all &&
            $0.value.source.detail?.id != pin.id
        }
        for i in history.indices {
            let parent = history[i].source
            if parent.destination == .playlists || parent.destination == .all || parent.isHome || parent.detail?.id == pin.id {
                history[i].reload = true
            }
        }
    }
    #endif

    func closeSmart() {
        smart = false
        smartInitial = nil
        smartTarget = nil
    }

    func smartChanged(_ pin: Pin, _ deleted: Bool) {
        #if os(iOS)
        invalidatePlaylist(pin)
        #else
        visits = visits.filter { $0.value.source.destination != .playlists }
        for i in history.indices {
            let parent = history[i].source
            if parent.destination == .playlists || parent.isHome { history[i].reload = true }
        }
        #endif
        if smartTarget?.id == pin.id && deleted { closeSmart() }
        if detail?.id == pin.id {
            if deleted { backToList() }
            else {
                source = BrowseSource(tab, detail: pin, query: source.query, artistScope: source.artistScope)
                refresh(reset: true)
            }
        } else if detail == nil && (tab == .playlists || home || tab == .all) { refresh(reset: true) }
    }

    func reconcilePlaylist(_ pin: Pin, _ deleted: Bool) {
        #if os(iOS)
        if let owner = model.storageKey, PlaylistActions.shared.links(owner).contains(pin) {
            PlaylistActions.shared.update(pin, owner: owner, remove: deleted)
        }
        #endif
        model.reconcilePlaylist(pin, deleted: deleted)
        if detail?.id == pin.id {
            source = BrowseSource(tab, detail: deleted ? nil : pin, query: source.query, artistScope: source.artistScope)
        }
    }

    private func applyCover(_ result: Pick) {
        visits = visits.filter { $0.value.source.destination != .playlists }
        model.rememberArt([result])
        board.invalidate(.playlists)
        for i in history.indices {
            let rows = history[i].picks
            guard rows.contains(where: { $0.pin.id == result.pin.id }) else { continue }
            history[i].picks = rows.map { item in
                item.pin.id == result.pin.id ? item.replacingArt(result.art) : item
            }
        }
    }

    func closePlaylist(_ dirty: Bool) {
        playlistTool = nil
        playlistEdited(dirty)
    }

    func playlistEdited(_ dirty: Bool) {
        if dirty { visits = visits.filter { $0.value.source.destination != .playlists } }
        if dirty { board.invalidate(.playlists) }
        if dirty && (tab == .playlists || tab == .all || detail?.kind == .playlist || home) {
            history = []
            restored = nil
            refreshShelves = []
            shelfRetry += 1
            refresh(reset: true)
        }
    }
}
#endif
