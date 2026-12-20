#if os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariHome
import OtoHariPlayback

extension Destination {
    var catalogBucket: CatalogBucket? {
        switch self {
        case .artists: return .artists
        case .albums: return .albums
        case .tracks: return .tracks
        default: return nil
        }
    }

    var supportsInlineCatalog: Bool {
        self == .all || catalogBucket != nil
    }
}

@MainActor
final class InlineCatalogModel: ObservableObject {
    @Published var artists = [CatalogArtist]()
    @Published var albums = [CatalogItem]()
    @Published var tracks = [CatalogItem]()
    @Published var next: CatalogPage?
    @Published var incomplete = false
    @Published var notice: String?
    @Published var loading = false
    @Published var loadingMore = false
    @Published var failed = false
    @Published var receipts = [String: String]()
    private var generation = UUID()
    private var currentKey = ""

    var hasResults: Bool { !artists.isEmpty || !albums.isEmpty || !tracks.isEmpty }

    func clear() {
        generation = UUID()
        currentKey = ""
        artists = []
        albums = []
        tracks = []
        next = nil
        incomplete = false
        notice = nil
        loading = false
        loadingMore = false
        failed = false
        receipts = [:]
    }

    func load(session: DroppedNeedle.LibrarySession, query: String, tab: Destination, expired: @escaping () -> Void) async {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, !SongLink.present(trimmed), tab.supportsInlineCatalog else {
            clear()
            return
        }
        let key = tab.rawValue + ":" + trimmed
        let token = UUID()
        generation = token
        currentKey = key
        artists = []
        albums = []
        tracks = []
        next = nil
        incomplete = false
        notice = nil
        receipts = [:]
        loading = true
        loadingMore = false
        failed = false
        defer { if generation == token { loading = false } }
        do {
            let page = tab.catalogBucket.map { CatalogPage($0) }
            let result = try await session.catalogSearch(trimmed, page: page)
            guard !Task.isCancelled, generation == token else { return }
            artists = result.artists
            albums = result.items.filter { $0.kind == .album }
            tracks = result.items.filter { $0.kind == .track }
            next = result.next
            incomplete = result.incomplete
            notice = result.notice
        } catch DNError.signedOut {
            if !Task.isCancelled, generation == token { expired() }
        } catch {
            if !Task.isCancelled, generation == token { failed = true }
        }
    }

    func loadMore(session: DroppedNeedle.LibrarySession, query: String, expired: @escaping () -> Void) {
        guard !loadingMore, let page = next else { return }
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        let token = generation
        loadingMore = true
        failed = false
        Task { @MainActor in
            defer { if generation == token { loadingMore = false } }
            do {
                let result = try await session.catalogSearch(trimmed, page: page)
                guard !Task.isCancelled, generation == token else { return }
                var seenArtists = Set(artists.map(\.id))
                artists += result.artists.filter { seenArtists.insert($0.id).inserted }
                var seenGroups = Set(albums.compactMap(\.group))
                albums += result.items.filter { item in
                    guard item.kind == .album else { return false }
                    guard let group = item.group else { return true }
                    return seenGroups.insert(group).inserted
                }
                tracks += result.items.filter { $0.kind == .track }
                next = result.next
                incomplete = incomplete || result.incomplete
            } catch DNError.signedOut {
                if !Task.isCancelled, generation == token { expired() }
            } catch {
                if !Task.isCancelled, generation == token { failed = true }
            }
        }
    }
}

struct InlineCatalogResults: View {
    @Environment(\.listeningColors) private var colors
    let session: DroppedNeedle.LibrarySession
    @ObservedObject var player: LibraryPlayer
    @ObservedObject var catalog: InlineCatalogModel
    let query: String
    let tab: Destination
    let display: ShelfDisplay
    let libraryArtistIds: Set<String>
    let expired: () -> Void
    let openArtist: (CatalogArtist) -> Void
    let addRecording: (CatalogRecording) -> Void

    @State private var selectedAlbum: CatalogItem?
    @State private var confirmSong: CatalogRecording?

    private var visibleArtists: [CatalogArtist] {
        catalog.artists.filter { artist in
            guard let local = artist.local else { return true }
            return !libraryArtistIds.contains(local.key)
        }
    }
    private var showArtists: Bool { (tab == .all || tab == .artists) && !visibleArtists.isEmpty }
    private var showAlbums: Bool { (tab == .all || tab == .albums) && !catalog.albums.isEmpty }
    private var showTracks: Bool { (tab == .all || tab == .tracks) && !catalog.tracks.isEmpty }
    private var anyVisible: Bool { showArtists || showAlbums || showTracks }

    private var sectionTitle: String {
        switch tab {
        case .artists: return "Artists beyond your library"
        case .albums: return "Albums beyond your library"
        case .tracks: return "Songs beyond your library"
        default: return "Beyond your library"
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            if catalog.loading || catalog.failed || anyVisible || catalog.notice != nil {
                Divider().background(colors.line).padding(.top, 6)
                HStack {
                    Text(sectionTitle).font(.headline).foregroundStyle(colors.accent)
                    Spacer()
                    if catalog.failed && !catalog.loading {
                        Button("Retry") {
                            Task { await catalog.load(session: session, query: query, tab: tab, expired: expired) }
                        }.frame(minHeight: 44)
                    }
                }
            }
            if catalog.loading {
                HStack(spacing: 8) {
                    ProgressView()
                    Text("Searching beyond your library…").font(.subheadline).foregroundStyle(colors.muted)
                }.padding(.vertical, 4)
            } else if catalog.failed && !anyVisible {
                Text("Couldn’t load results beyond your library.").font(.subheadline).foregroundStyle(colors.muted)
            } else {
                if catalog.incomplete && anyVisible {
                    Text("Some catalog results are still loading.").font(.caption).foregroundStyle(colors.muted)
                }
                if let notice = catalog.notice {
                    Text(notice).font(.subheadline).foregroundStyle(colors.muted)
                }
                if showArtists {
                    if tab == .all {
                        Text("Artists").font(.subheadline.weight(.semibold)).foregroundStyle(colors.muted)
                    }
                    PageRows(display: display) {
                        ForEach(visibleArtists) { artist in
                            if display.grid {
                                artistTile(artist)
                            } else {
                                artistRow(artist)
                            }
                        }
                    }
                }
                if showAlbums {
                    if tab == .all {
                        Text("Albums").font(.subheadline.weight(.semibold)).foregroundStyle(colors.muted).padding(.top, 4)
                    }
                    PageRows(display: display) {
                        ForEach(catalog.albums.indices, id: \.self) { index in
                            let album = catalog.albums[index]
                            if display.grid {
                                albumTile(album)
                            } else {
                                albumRow(album)
                            }
                        }
                    }
                }
                if showTracks {
                    if tab == .all {
                        Text("Songs").font(.subheadline.weight(.semibold)).foregroundStyle(colors.muted).padding(.top, 4)
                    }
                    VStack(alignment: .leading, spacing: 6) {
                        ForEach(catalog.tracks.indices, id: \.self) { index in
                            trackRow(catalog.tracks[index])
                        }
                    }
                }
                if catalog.next != nil {
                    Button(catalog.loadingMore ? "Loading…" : "Load more catalog results") {
                        catalog.loadMore(session: session, query: query, expired: expired)
                    }
                    .listeningSecondary()
                    .disabled(catalog.loadingMore)
                    .frame(maxWidth: .infinity, alignment: .center)
                    .padding(.vertical, 6)
                }
            }
        }
        .fullScreenCover(isPresented: Binding(get: { selectedAlbum != nil }, set: { if !$0 { selectedAlbum = nil } })) {
            if let album = selectedAlbum {
                AlbumVersions(session: session, player: player, pin: nil, profile: nil, expired: expired,
                              open: { _ in }, item: album, close: { selectedAlbum = nil })
            }
        }
        .modalDialog("Request song?", isPresented: Binding(get: { confirmSong != nil },
            set: { if !$0 { confirmSong = nil } }), presenting: confirmSong) { song in
            Button("Request") { request(song) }
            Button("Cancel", role: .cancel) {}
        } message: { song in
            Text("Request “" + song.title + "” by " + song.artist + " on your DN server?")
        }
    }

    private func request(_ song: CatalogRecording) {
        guard catalog.receipts[song.id] == nil else { return }
        catalog.receipts[song.id] = "Requesting…"
        Task { @MainActor in
            do { catalog.receipts[song.id] = try await session.requestRecording(song) }
            catch DNError.signedOut { expired() }
            catch { catalog.receipts[song.id] = "Couldn’t confirm. Check Requests before trying again." }
        }
    }

    private func artistTile(_ artist: CatalogArtist) -> some View {
        let compact = display.density == .compact
        return Button { openArtist(artist) } label: {
            VStack(alignment: .leading, spacing: compact ? 2 : 5) {
                Color.clear.aspectRatio(1, contentMode: .fit).overlay {
                    GeometryReader { geo in
                        AlbumThumbnail(session: session, id: "", side: geo.size.width, tile: "artist:" + artist.id)
                    }
                }.clipShape(Circle())
                Text(artist.name).font(.body.weight(.medium)).foregroundStyle(colors.text).lineLimit(1)
                let sub = artist.detail.isEmpty ? (artist.local != nil ? "In library" : "Catalog") : artist.detail
                Text(sub).font(.caption).foregroundStyle(artist.local != nil ? colors.accent : colors.muted).lineLimit(1)
            }.frame(maxWidth: .infinity, alignment: .leading).contentShape(Rectangle())
        }.buttonStyle(.plain)
    }

    private func artistRow(_ artist: CatalogArtist) -> some View {
        let compact = display.density == .compact
        return Button { openArtist(artist) } label: {
            HStack(spacing: 12) {
                AlbumThumbnail(session: session, id: "", side: compact ? 40 : 48, tile: "artist:" + artist.id)
                    .frame(width: compact ? 40 : 48, height: compact ? 40 : 48)
                    .clipShape(Circle())
                VStack(alignment: .leading, spacing: 2) {
                    Text(artist.name).font(.body.weight(.medium)).foregroundStyle(colors.text).lineLimit(compact ? 1 : 2)
                    let sub = [artist.detail, artist.local != nil ? "In library" : "Catalog"]
                        .filter { !$0.isEmpty }.joined(separator: " · ")
                    Text(sub).font(.caption).foregroundStyle(artist.local != nil ? colors.accent : colors.muted).lineLimit(1)
                }.frame(maxWidth: .infinity, alignment: .leading)
                AppGlyph(name: "chevron_right").frame(width: 18, height: 18).foregroundStyle(colors.muted)
            }.padding(.vertical, compact ? 2 : 4).contentShape(Rectangle())
        }.buttonStyle(.plain)
    }

    private func albumTile(_ album: CatalogItem) -> some View {
        let compact = display.density == .compact
        let sub = [album.artist, album.context, album.requested ? "Requested" : ""]
            .filter { !$0.isEmpty }.joined(separator: " · ")
        return Button {
            if album.group != nil { selectedAlbum = album }
        } label: {
            VStack(alignment: .leading, spacing: compact ? 2 : 5) {
                Color.clear.aspectRatio(1, contentMode: .fit).overlay {
                    GeometryReader { geo in
                        AlbumThumbnail(session: session, id: "", side: geo.size.width, tile: album.group.map { "group:" + $0 })
                    }
                }.clipShape(RoundedRectangle(cornerRadius: 10))
                Text(album.title).font(.body.weight(.medium)).foregroundStyle(colors.text).lineLimit(1)
                if !sub.isEmpty { Text(sub).font(.caption).foregroundStyle(colors.muted).lineLimit(1) }
            }.frame(maxWidth: .infinity, alignment: .leading).contentShape(Rectangle())
        }.buttonStyle(.plain).disabled(album.group == nil)
    }

    private func albumRow(_ album: CatalogItem) -> some View {
        let compact = display.density == .compact
        let sub = [album.artist, album.context, album.requested ? "Requested" : ""]
            .filter { !$0.isEmpty }.joined(separator: " · ")
        return HStack(spacing: 12) {
            Button {
                if album.group != nil { selectedAlbum = album }
            } label: {
                HStack(spacing: 12) {
                    AlbumThumbnail(session: session, id: "", side: compact ? 42 : 52, tile: album.group.map { "group:" + $0 })
                        .frame(width: compact ? 42 : 52, height: compact ? 42 : 52)
                        .clipShape(RoundedRectangle(cornerRadius: 10))
                    VStack(alignment: .leading, spacing: 2) {
                        Text(album.title).font(.body.weight(.medium)).foregroundStyle(colors.text).lineLimit(compact ? 1 : 2)
                        if !sub.isEmpty { Text(sub).font(.caption).foregroundStyle(colors.muted).lineLimit(1) }
                    }.frame(maxWidth: .infinity, alignment: .leading)
                }.contentShape(Rectangle())
            }.buttonStyle(.plain).disabled(album.group == nil)
            MixSampleButton(session: session, player: player, sample: album, expired: expired, onCard: true)
                .frame(width: 44)
            if album.group != nil {
                AppGlyph(name: "chevron_right").frame(width: 18, height: 18).foregroundStyle(colors.muted)
            }
        }.padding(.vertical, compact ? 2 : 4)
    }

    private func trackRow(_ track: CatalogItem) -> some View {
        let compact = display.density == .compact
        let receipt = track.recording.flatMap { catalog.receipts[$0.id] }
        let sub = [track.artist, track.context, track.requested ? "Requested" : (receipt ?? "")]
            .filter { !$0.isEmpty }.joined(separator: " · ")
        return HStack(spacing: 8) {
            VStack(alignment: .leading, spacing: 2) {
                Text(track.title).font(.body.weight(.medium)).foregroundStyle(colors.text).lineLimit(compact ? 1 : 2)
                if !sub.isEmpty {
                    Text(sub).font(.caption)
                        .foregroundStyle(receipt != nil ? colors.accent : colors.muted).lineLimit(1)
                }
            }.frame(maxWidth: .infinity, alignment: .leading)
            MixSampleButton(session: session, player: player, sample: track, expired: expired, onCard: true)
                .frame(width: 44)
            if let recording = track.recording {
                Menu {
                    if recording.canRequest && receipt == nil && !track.requested {
                        Button("Request song") { confirmSong = recording }
                    }
                    Button("Add to playlist") { addRecording(recording) }
                } label: {
                    AppGlyph(name: "ellipsis_vertical").frame(width: 18, height: 18)
                        .foregroundStyle(colors.muted).frame(width: 44, height: 44)
                }.accessibilityLabel("More for " + track.title)
            }
        }.padding(.vertical, compact ? 2 : 4)
    }
}
#endif
