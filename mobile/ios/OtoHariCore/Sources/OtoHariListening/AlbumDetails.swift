#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariHome
import OtoHariPlayback

struct AlbumDetails {
    var owner: String?
    var profile: AlbumProfile?
    var profileLoaded = false
    var notes: AlbumNotes?
    var flames = [String: Flame]()
    var listens = [String: Int]()
    var loadingListens = false
    var ratings = [String: Int]()
    var ratingError = false

    func title(_ song: Track, index: Int) -> String {
        let disc = (song.discNumber ?? 0) > 1 ? "\(song.discNumber ?? 1)." : ""
        return "\(disc)\(song.trackNumber ?? index + 1)  \(song.title)"
    }

    func subtitle(_ track: Track, album: Pin?, stars: Bool) -> String {
        var parts = [String]()
        if album != nil, let seconds = track.durationSeconds, (0...604800).contains(seconds) {
            parts.append(String(format: "%d:%02d", Int(seconds) / 60, Int(seconds) % 60))
        }
        if stars, let count = ratings[track.id], count > 0 { parts.append(String(repeating: "★", count: count)) }
        if album?.detail != track.artistName { parts.append(track.artistName) }
        return parts.joined(separator: "  ·  ")
    }
}

// Keep optional requests outside the scrolling list. Scrolling past the header shouldn't cancel them.
struct AlbumLoader: View {
    let session: DroppedNeedle.LibrarySession
    let pin: Pin
    let tracks: [Track]
    let complete: Bool
    let stars: Bool
    let refresh: Int
    let membershipRevision: Int
    @Binding var state: AlbumDetails
    let expired: () -> Void

    var body: some View {
        Color.clear
            .onAppear { if state.owner != pin.id { state = AlbumDetails(owner: pin.id) } }
            .task(id: membershipRevision) {
                guard pin.kind == .album else { return }
                defer { if !Task.isCancelled { state.profileLoaded = true } }
                do {
                    let result = try await session.albumProfile(pin)
                    try Task.checkCancellation()
                    state.profile = result
                } catch DNError.signedOut { if !Task.isCancelled { expired() } }
                catch { if !Task.isCancelled { state.profile = nil } }
            }
            .task(id: state.profile?.group) {
                guard state.owner == pin.id, let group = state.profile?.group else { return }
                do {
                    let notes = try await session.albumNotes(group)
                    try Task.checkCancellation()
                    state.notes = notes
                } catch DNError.signedOut { if !Task.isCancelled { expired() } }
                catch { /* Missing notes don't prevent playback. */ }
            }
            .task(id: complete && !session.offlineOnly ? tracks : nil) {
                guard pin.kind == .album, !Task.isCancelled else { return }
                state.flames = [:]
                state.listens = [:]
                state.loadingListens = false
                guard complete, !session.offlineOnly, !tracks.isEmpty else { return }
                state.loadingListens = !television
                defer { if !Task.isCancelled { state.loadingListens = false } }
                do {
                    let popularity = try await session.albumPopularity(tracks, includeListens: !television)
                    try Task.checkCancellation()
                    state.flames = popularity.flames
                    state.listens = popularity.listens
                } catch DNError.signedOut { if !Task.isCancelled { expired() } }
                catch { /* Popularity is optional. */ }
            }
            .task(id: stars ? [String(refresh)] + tracks.map(\.id) : []) {
                state.ratings = [:]
                state.ratingError = false
                guard stars, !session.offlineOnly, !tracks.isEmpty else { return }
                do {
                    let result = try await session.ratings(tracks)
                    try Task.checkCancellation()
                    state.ratings = result
                } catch DNError.signedOut { if !Task.isCancelled { expired() } }
                catch { if !Task.isCancelled { state.ratingError = true } }
            }
    }
}

struct FlameIcon: View {
    let tier: Flame?
    var body: some View {
        Image(systemName: tier == .widelyPlayed ? "flame.fill" : "flame")
            .foregroundStyle(.tint).opacity(tier == nil ? 0 : 1)
            .accessibilityLabel(tier == .widelyPlayed ? "Widely played" : "Album standout")
            .accessibilityHidden(tier == nil)
    }
}

#if os(iOS)
struct CollectionActionHeading: View {
    let title: String
    @Environment(\.listeningColors) private var colors
    var body: some View {
        Text(title).font(.subheadline.weight(.semibold)).foregroundStyle(colors.accent)
            .accessibilityAddTraits(.isHeader).padding(.vertical, 8)
    }
}

// A centered, capped cover is not the navigation boundary on iPad.
// Keep one set of controls in the scroll inset on wide windows and on the
// artwork on compact phones. Size class follows split-screen resizing.
struct PhoneAlbumBar<Actions: View>: View {
    @Environment(\.horizontalSizeClass) private var width
    @Environment(\.listeningColors) private var colors
    @Environment(\.appLanguage) private var language
    let pinned: Bool
    let back: () -> Void
    @ViewBuilder let actions: () -> Actions

    var body: some View {
        if pinned == (width == .regular) {
            HStack {
                SubpageBackButton(label: language[.back], translucent: !pinned, action: back)
                    .accessibilityIdentifier("album-navigation-back")
                Spacer()
                actions()
            }
            .padding(.horizontal, 16).padding(.vertical, 4)
            .background(pinned ? colors.canvas : Color.clear)
        }
    }
}

struct PhoneAlbumButton: View {
    @Environment(\.choosingMusic) private var choosing
    @Environment(\.listeningColors) private var colors
    let label: String
    let icon: String
    var active = false
    var raised = true
    var translucent = false
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            if raised || active {
                SubpageIconBadge(icon: icon, active: active, translucent: translucent)
            } else {
                AppGlyph(name: icon).frame(width: 20, height: 20)
                    .foregroundStyle(colors.muted)
                    .frame(width: 44, height: 44)
                    .contentShape(Rectangle())
            }
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text(label))
        .accessibilityAddTraits(active ? .isSelected : [])
        .opacity(choosing ? 0 : 1)
    }
}

/// Only the album read runs here. The parent slide blocks focus, taps and accessibility.
@MainActor
struct TurningAlbum: View {
    let account: ListeningAccount
    let pin: Pin
    @State private var read: AlbumTurn<UIImage>.Read?
    @State private var cover = AlbumTurn<UIImage>.Cover()
    @State private var page: BrowsePage?

    var body: some View {
        ScrollView {
            VStack(spacing: 0) {
                PhoneAlbumHeader(session: account.session, pin: pin, state: AlbumDetails(),
                                 model: account.model, player: account.player, turnCover: cover, tracks: page?.tracks ?? [],
                                 paged: page?.next != nil, serverPlays: page?.serverPlays ?? [:],
                                 shuffle: { _, _ in PhoneAlbumButton(label: "Shuffle", icon: "shuffle", action: {}) },
                                 action: { _ in })
            }.padding(.horizontal, 18)
        }
        .scrollDisabled(true)
        .task {
            let ticket = account.albumTurn.begin(pin, session: account.session, cover: cover)
            read = ticket
            page = try? await ticket.preview()
        }
        .onDisappear { if let read { account.albumTurn.dismiss(read) } }
    }
}

struct NeedleAlbumHeader: View {
    @Environment(\.listeningColors) private var colors
    @Environment(\.appLanguage) private var language
    let session: DroppedNeedle.LibrarySession
    let pin: Pin
    var turnCover: AlbumTurn<UIImage>.Cover? = nil
    var memoryOnly = false
    let back: () -> Void

    var body: some View {
        VStack(spacing: 6) {
            PhoneAlbumBar(pinned: false, back: back) { EmptyView() }
                .padding(.horizontal, -16)
            NeedleSleeve { side in
                AlbumThumbnail(session: session, id: pin.key, side: side,
                               turnCover: turnCover, group: pin.artworkGroup,
                               memoryOnly: memoryOnly, sleeve: true)
            }
            Text(pin.label(language).uppercased())
                .font(.system(.caption, design: .monospaced, weight: .semibold))
                .tracking(0.7).foregroundStyle(colors.muted)
            Text(pin.title).font(.title2.bold()).needleHeading(pin.title)
                .foregroundStyle(colors.heading).lineLimit(2).accessibilityAddTraits(.isHeader)
        }
        .multilineTextAlignment(.center).frame(maxWidth: .infinity)
    }
}

struct PhoneAlbumHeader<Shuffle: View>: View {
    @Environment(\.needleStyle) private var needleStyle
    enum Action {
        case back, queue, editions, transfers(String), open(Pin), song(Track)
        case play([Track], Int, Bool), select([Track]), playlist([Track]), downloads(DownloadPolicy)
        case cancelShuffle
    }
    @Environment(\.listeningColors) private var colors
    @Environment(\.appLanguage) private var language
    let session: DroppedNeedle.LibrarySession
    let pin: Pin
    let state: AlbumDetails
    @ObservedObject var model: HomeModel
    @ObservedObject var player: LibraryPlayer
    let turnCover: AlbumTurn<UIImage>.Cover?
    let tracks: [Track]
    let paged: Bool
    let serverPlays: [String: Int]
    var membership: AlbumMembership? = nil
    var serverView = false
    var missingTracksExpired: (() -> Void)? = nil
    let shuffle: ([Track], Bool) -> Shuffle
    let action: (Action) -> Void
    @State private var menu = false
    @State private var order = AlbumTrackOrder.number
    @State private var offlineOnly = false
    @State private var saved = Set<String>()
    @State private var ready = false

    private var partial: Bool {
        !serverView && (state.profile?.mineTrackCount != nil ||
            (tracks.contains { $0.membership == .yours } && tracks.contains { $0.membership != .yours }))
    }
    private var naturalOrder: Bool { order == .number && !offlineOnly }
    private var artist: String {
        if let artist = state.profile?.artist { return artist.title }
        return pin.detail.isEmpty ? tracks.first?.albumArtistName ?? "" : pin.detail
    }
    private var artistLink: Pin? {
        state.profile?.artist ?? tracks.first(where: { $0.artistName == artist && $0.artistId != nil })
            .flatMap { TrackLink.artist.target($0) }
    }
    private var metadata: String {
        let year = state.profile?.stats.components(separatedBy: " · ").first.flatMap { Int($0) }
            ?? tracks.lazy.compactMap(\.year).first
        let quality = albumQuality(tracks, language: language, paged: paged, total: state.profile?.trackCount) ?? ""
        return [year.map { String($0) } ?? "", quality, state.profile?.ownershipLabel ?? ""].filter { !$0.isEmpty }.joined(separator: " · ")
    }

    private var cover: some View {
        Color.clear.aspectRatio(1.22, contentMode: .fit).frame(maxWidth: 520)
            .overlay {
                GeometryReader { size in
                    AlbumThumbnail(session: session, id: pin.key, side: size.size.width, turnCover: turnCover, group: pin.artworkGroup)
                        .position(x: size.size.width / 2, y: size.size.height / 2)
                }.clipped()
            }
            .overlay {
                LinearGradient(stops: [
                    .init(color: .clear, location: 0.52),
                    .init(color: colors.canvas.opacity(0.95), location: 0.92),
                    .init(color: colors.canvas, location: 1)
                ], startPoint: .top, endPoint: .bottom)
            }
            .overlay(alignment: .top) {
                PhoneAlbumBar(pinned: false, back: { action(.back) }) { EmptyView() }
            }
            .overlay(alignment: .bottom) {
                VStack(spacing: 2) {
                    Text(pin.label(language).uppercased())
                        .font(.caption.weight(.semibold))
                        .tracking(0.7)
                        .foregroundStyle(colors.muted)
                    Text(pin.title).font(.title2.bold()).foregroundStyle(colors.heading).lineLimit(2)
                        .accessibilityAddTraits(.isHeader)
                }
                .padding(.horizontal, 16)
            }
            .padding(.horizontal, -18)
    }

    @ViewBuilder private func controls(_ rows: [Track]) -> some View {
        let songs = rows.albumPlayback(partial: partial, serverView: serverView)
        if !songs.isEmpty {
            shuffle(songs, naturalOrder && !partial)
            Button { action(.play(songs, 0, naturalOrder)) } label: {
                HStack(spacing: 6) {
                    AppGlyph(name: "play").frame(width: 20, height: 20)
                    Text("Play").font(.headline)
                }.frame(minWidth: 126, minHeight: 44)
                    .foregroundStyle(colors.onAction).phoneSurface(colors.action, in: Capsule(), role: .action)
            }.buttonStyle(.plain)
        }
        if let store = player.downloads, !tracks.isEmpty {
            let allSaved = tracks.allSatisfy { saved.contains($0.id) }
            PhoneAlbumButton(label: "Save album offline", icon: "download", active: allSaved) {
                guard store.ready, !store.busy, !store.offlineOnly else { menu = true; return }
                if paged { store.savePagedAlbum(pin, loaded: tracks) }
                else if tracks.contains(where: { !saved.contains($0.id) }) { store.save(tracks) }
                else { menu = true }
            }
        } else {
            PhoneAlbumButton(label: "Browse editions", icon: "disc_3") { action(.editions) }
        }
        PhoneAlbumButton(label: "Album actions", icon: "ellipsis_vertical") { action(.cancelShuffle); menu = true }
    }

    private var sortMenu: some View {
        let status = AlbumListenStatus.resolve(offline: session.offlineOnly, paged: paged,
                                               loading: state.loadingListens, tracks: tracks, listens: state.listens)
        return Menu {
            Picker(language[.albumSort], selection: $order) {
                ForEach(AlbumTrackOrder.allCases, id: \.self) { choice in
                    Text(language[choice.title]).tag(choice)
                        .disabled(choice.byListens && !status.canSort)
                }
            }
            Text(language[status.label])
        } label: {
            HStack(spacing: 6) {
                Text(language[order.title])
                Image(systemName: "chevron.down").font(.caption)
            }.foregroundStyle(colors.text).frame(minHeight: 44).contentShape(Rectangle())
        }.accessibilityLabel(Text(language[.albumSort])).accessibilityValue(Text(language[order.title]))
    }

    @ViewBuilder private var savedFilter: some View {
        if ready {
            Button { offlineOnly.toggle() } label: {
                HStack(spacing: 6) {
                    AppGlyph(name: offlineOnly ? "check" : "download").frame(width: 17, height: 17)
                    Text(language[.albumSavedOnly])
                }.frame(minHeight: 44).contentShape(Rectangle())
            }
            .foregroundStyle(offlineOnly ? colors.accent : colors.muted)
            .accessibilityAddTraits(offlineOnly ? .isSelected : [])
        }
    }

    private var tools: some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 8) {
                sortMenu.fixedSize(horizontal: true, vertical: false)
                Spacer(minLength: 0)
                savedFilter.fixedSize(horizontal: true, vertical: false)
            }
            VStack(alignment: .leading, spacing: 0) { sortMenu; savedFilter }
                .frame(maxWidth: .infinity, alignment: .leading)
        }.font(.subheadline).buttonStyle(.plain)
    }

    private func row(_ title: String, icon: String, run: @escaping () -> Void) -> some View {
        Button(action: run) {
            HStack(spacing: 12) {
                AppGlyph(name: icon).frame(width: 18, height: 18)
                Text(title)
            }.frame(maxWidth: .infinity, minHeight: 46, alignment: .leading).contentShape(Rectangle())
        }.buttonStyle(.plain)
    }

    private func finish(_ route: Action) { menu = false; action(route) }

    @ViewBuilder private func pinAction(_ item: Pin) -> some View {
        if model.canPin {
            let pinned = model.layout.contains(item)
            let label: InterfaceLabel = item.kind == .radio
                ? (pinned ? .unpinStation : .pinStation)
                : (pinned ? .unpinAlbum : .pinAlbum)
            row(language[label], icon: "pin") {
                model.toggle(item)
            }
        }
    }

    private func actions(_ rows: [Track]) -> some View {
        let songs = rows.albumPlayback(partial: partial, serverView: serverView)
        return VStack(alignment: .leading, spacing: 8) {
            Text("Album actions").font(.headline).accessibilityAddTraits(.isHeader)
            ScrollView {
                VStack(alignment: .leading, spacing: 0) {
                    if let stats = state.profile?.stats, !stats.isEmpty {
                        Text(stats).font(.subheadline).foregroundStyle(colors.muted)
                    }
                    CollectionActionHeading(title: language[.signalPlayback])
                    if !songs.isEmpty {
                        row("Select tracks", icon: "list_checks") { finish(.select(songs)) }
                        row("Play next", icon: "skip_forward") { enqueue(songs, .next) }
                        row("Add to Up Next", icon: "list_video") { enqueue(songs, .upNext) }
                        row("Add to queue", icon: "list_end") { enqueue(songs, .end) }
                        if !session.offlineOnly { row("Add to playlist", icon: "list_music") { finish(.playlist(songs)) } }
                    }
                    if !session.offlineOnly, let radio = state.profile?.radio ?? pin.libraryRadio {
                        row("Play album radio", icon: "radio") { finish(.open(radio)) }
                    }
                    row("Play queue", icon: "list_music") { finish(.queue) }
                    Divider()
                    CollectionActionHeading(title: language[.signalLibraryActions])
                    pinAction(pin)
                    if !session.offlineOnly, let radio = state.profile?.radio ?? pin.libraryRadio {
                        pinAction(radio)
                    }
                    if !session.offlineOnly { row("Copies & editions", icon: "disc_3") { finish(.editions) } }
                    WebDetail(url: session.webPage(pin), label: "Open album in web app") { menu = false }
                    if !session.offlineOnly, let group = state.profile?.group {
                        row("DN downloads", icon: "download") { finish(.transfers(group)) }
                    }
                    if let store = player.downloads, !tracks.isEmpty {
                        DownloadControl(store: store, tracks: tracks, browseAction: true)
                        if let collection = DownloadCollection(pin) {
                            CollectionAction(store: store, source: collection, browseAction: true) { finish(.downloads($0)) }
                        }
                    }
                    if let membership, membership.inMenu { membership }
                }
            }
            Divider()
            Button(language[.close]) { menu = false }.listeningSecondary().controlSize(.large)
                .frame(maxWidth: .infinity, alignment: .trailing)
        }
        .padding(20).foregroundStyle(colors.text).tint(colors.accent)
        .background(colors.surface.ignoresSafeArea())
        .presentationDetents([.height(610), .large]).presentationDragIndicator(.visible)
    }

    private func enqueue(_ songs: [Track], _ placement: QueuePlacement) {
        player.enqueue(songs, placement: placement, session: session)
        menu = false
    }

    private func song(_ songs: [Track], index: Int, original: Int, active: Bool) -> some View {
        let track = songs[index]
        let disc = (track.discNumber ?? 1) > 1 ? "\(track.discNumber ?? 1)." : ""
        return HStack(spacing: 0) {
            Button {
                let playable = songs.albumPlayback(partial: partial, serverView: serverView)
                if let target = playable.firstIndex(where: { $0.id == track.id }) {
                    action(.play(playable, target, naturalOrder))
                } else {
                    action(.play([track], 0, false))
                }
            } label: {
                HStack(alignment: .top, spacing: 7) {
                    if !state.flames.isEmpty { FlameIcon(tier: state.flames[track.id]) }
                    Text(disc + String(track.trackNumber ?? original + 1))
                        .font(needleStyle ? .system(.subheadline, design: .monospaced) : .subheadline.monospacedDigit())
                        .frame(minWidth: 20)
                    VStack(alignment: .leading, spacing: 4) {
                        if let place = track.membership, place != .yours {
                            Text(place.label).font(.caption).foregroundStyle(colors.muted)
                        }
                        Text(track.title).font(.body.weight(.medium))
                            .foregroundStyle(active ? colors.accent : colors.text).lineLimit(2)
                        HStack(spacing: 6) {
                            if let duration = track.durationSeconds, (0...604800).contains(duration) {
                                Text(String(format: "%d:%02d", Int(duration) / 60, Int(duration) % 60))
                            }
                            if let count = state.ratings[track.id], (1...5).contains(count) {
                                Text(String(repeating: "★", count: count)).font(.caption)
                                    .accessibilityLabel("\(count) stars")
                            }
                            if order.byListens, let listens = state.listens[track.id] {
                                Text(listens == 1 ? language[.albumOneListen] :
                                    language[.albumListens].replacingOccurrences(of: "{count}", with: listens.formatted()))
                            }
                            if let plays = serverPlays[track.id] {
                                Text(plays == 1 ? language[.albumServerPlay] :
                                    language[.albumServerPlays].replacingOccurrences(of: "{count}", with: plays.formatted()))
                            }
                            if track.artistName != artist { Text(track.artistName).lineLimit(1) }
                        }.font(needleStyle ? .system(.caption, design: .monospaced) : .subheadline)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }.multilineTextAlignment(.leading).frame(minHeight: 60)
                    .foregroundStyle(colors.muted).contentShape(Rectangle())
            }.buttonStyle(.plain)
                .accessibilityAddTraits(active ? .isSelected : [])
            PhoneAlbumButton(label: "More for " + track.title, icon: "ellipsis_vertical", raised: false) {
                action(.song(track))
            }
        }.selectSong(songs, at: index)
    }

    var body: some View {
        let rows = tracks.indices.filter { !offlineOnly || saved.contains(tracks[$0].id) }
        let positions = order.ordered(rows, tracks: tracks, listens: state.listens)
        let songs = positions.map { tracks[$0] }
        VStack(spacing: 4) {
            if needleStyle {
                NeedleAlbumHeader(session: session, pin: pin, turnCover: turnCover, back: { action(.back) })
            } else { cover }
            if let artist = artistLink {
                Button(artist.title) { action(.open(artist)) }.frame(minHeight: 44)
            } else if !artist.isEmpty {
                Text(artist).foregroundStyle(colors.accent).padding(.vertical, 8)
            }
            if !metadata.isEmpty {
                Text(metadata).font(needleStyle ? .system(.subheadline, design: .monospaced) : .subheadline)
                    .foregroundStyle(colors.muted)
            }
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 6) { controls(songs) }.fixedSize(horizontal: true, vertical: false)
                LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible())]) { controls(songs) }
            }.padding(.vertical, 6)
            if let membership, !membership.inMenu { membership.id(pin.id) }
            if !tracks.isEmpty {
                Divider()
                tools
                if songs.isEmpty { Text(language[.albumNoMatches]).foregroundStyle(colors.muted) }
            }
            if state.ratingError { Text("Ratings unavailable").foregroundStyle(colors.muted) }
            if !state.flames.isEmpty {
                HStack {
                    if state.flames.values.contains(.standout) { FlameIcon(tier: .standout); Text("Album standout") }
                    if state.flames.values.contains(.widelyPlayed) { FlameIcon(tier: .widelyPlayed); Text("Widely played") }
                }.font(.caption).foregroundStyle(colors.muted)
            }
        }
        .multilineTextAlignment(.center).frame(maxWidth: .infinity)
        .sheet(isPresented: $menu) { actions(songs) }
        .onChange(of: order) { _ in action(.cancelShuffle) }
        .onChange(of: offlineOnly) { _ in action(.cancelShuffle) }
        .onChange(of: state.listens.isEmpty) { empty in
            if empty && order.byListens { order = .number }
        }
        .background {
            if let store = player.downloads {
                Color.clear.onReceive(store.$songs) { saved = Set($0.map { $0.track.id }) }
                    .onReceive(store.$ready) { ready = $0 }
            }
        }
        LazyVStack(spacing: 0) {
            let current = songs.playingRow(in: player.queue, at: player.index)
            ForEach(songs.indices, id: \.self) { index in
                song(songs, index: index, original: positions[index], active: current == index)
                    .overlay(alignment: .bottom) {
                        if needleStyle && index + 1 < songs.count {
                            Rectangle().fill(colors.muted.opacity(0.22)).frame(height: 0.5)
                                .allowsHitTesting(false)
                        }
                    }
            }
        }
        .modifier(NeedleTrackPaper(hasRows: !songs.isEmpty))
        if !offlineOnly, let expired = missingTracksExpired, let profile = state.profile {
            MissingAlbumTracks(session: session, player: player, pin: pin, profile: profile,
                               library: tracks, expired: expired)
        }
    }
}
#endif

struct AlbumHeader: View {
    @Environment(\.appLanguage) private var language
    let tracks: [Track]
    let paged: Bool
    let session: DroppedNeedle.LibrarySession
    let pin: Pin
    let state: AlbumDetails
    @Binding var stars: Bool
    let versions: () -> Void
    let transfers: (String) -> Void
    let open: (Pin) -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 18 : 10) {
            HStack(spacing: television ? 32 : 16) {
                AlbumThumbnail(session: session, id: pin.key, side: television ? 190 : 104, group: pin.artworkGroup)
                VStack(alignment: .leading, spacing: television ? 18 : 8) {
                    if let artist = state.profile?.artist { Button(artist.title) { open(artist) }.lineLimit(2) }
                    else if !pin.detail.isEmpty { Text(pin.detail) }
                    if let stats = state.profile?.stats, !stats.isEmpty { Text(stats).foregroundStyle(.secondary) }
                    if let quality = albumQuality(tracks, language: language, paged: paged, total: state.profile?.trackCount) {
                        Text(quality).foregroundStyle(.secondary)
                    }
                    if !session.offlineOnly, let radio = state.profile?.radio ?? pin.libraryRadio { Button("Album radio") { open(radio) } }
                    if !session.offlineOnly { Button("Copies & editions", action: versions) }
                    if !session.offlineOnly, let group = state.profile?.group {
                        Button("DN downloads") { transfers(group) }
                    }
                    Button(stars ? "Hide ratings" : "Show ratings") { stars.toggle() }
                }
            }
            if state.ratingError { Text("Ratings unavailable").foregroundStyle(.secondary) }
            if !state.flames.isEmpty {
                HStack {
                    if state.flames.values.contains(.standout) { FlameIcon(tier: .standout); Text("Album standout") }
                    if state.flames.values.contains(.widelyPlayed) { FlameIcon(tier: .widelyPlayed); Text("Widely played") }
                }
            }
        }.font(.caption).frame(maxWidth: .infinity, alignment: .leading)
    }
}

struct AlbumFooter: View {
    let notes: AlbumNotes?
    let tracks: [Track]
    @State private var reading = false

    private var tags: [String] {
        var seen = Set<String>()
        return (tracks.compactMap(\.genre) + (notes?.tags ?? [])).filter { seen.insert($0.lowercased()).inserted }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            if let text = notes?.summary, !text.isEmpty {
                VStack(alignment: .leading, spacing: 16) {
                    #if os(iOS)
                    Divider()
                    Button { reading = true } label: {
                        VStack(alignment: .leading, spacing: 10) {
                            Text("About this album").font(.headline)
                            Text(text).lineLimit(3).foregroundStyle(.secondary)
                        }.multilineTextAlignment(.leading).frame(maxWidth: .infinity, alignment: .leading)
                    }.buttonStyle(.plain)
                    #else
                    Button("About this album") { reading = true }
                    Text(text).lineLimit(3).foregroundStyle(.secondary)
                    #endif
                }
                    .adaptiveSheet(isPresented: $reading) {
                        VStack(alignment: .leading, spacing: 14) {
                            #if os(iOS)
                            SubpageHeader(title: "About this album", eyebrow: "Album", backLabel: "Close") {
                                reading = false
                            }
                            #else
                            Button("Close") { reading = false }
                            #endif
                            ScrollView {
                                Text(text).frame(maxWidth: .infinity, alignment: .leading)
                                #if os(tvOS)
                                    .focusable()
                                #endif
                            }
                        }.padding(television ? 64 : 24)
                        #if os(iOS)
                        .listeningSheetSurface()
                        #endif
                        #if os(tvOS)
                        .onExitCommand { reading = false }
                        #endif
                    }
            }
            if !tags.isEmpty {
                Text("Genres").font(.headline).foregroundStyle(.tint)
                Text(tags.joined(separator: " · ")).foregroundStyle(.secondary)
            }
        }.frame(maxWidth: .infinity, alignment: .leading)
    }
}
#endif
