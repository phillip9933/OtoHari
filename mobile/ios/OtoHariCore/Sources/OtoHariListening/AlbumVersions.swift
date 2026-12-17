#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

struct AlbumVersions: View {
    let session: DroppedNeedle.LibrarySession
    @ObservedObject var player: LibraryPlayer
    var library: [Track] = []
    var libraryComplete = true
    let pin: Pin?
    let profile: AlbumProfile?
    let expired: () -> Void
    let open: (Pin) -> Void
    var item: CatalogItem? = nil
    var weekly: WeeklyAlbum? = nil
    let close: () -> Void
    @State private var flames = [String: Flame]()
    @State private var samples = [Int: CatalogItem]()
    @State private var songReceipts = [String: String]()
    @State private var notes: AlbumNotes?
    @State private var expanded = false
    @State private var confirm = false
    @State private var coverTarget: AlbumCoverTarget?
    @State private var confirmCover = false
    @State private var sending = false
    @State private var receipt = ""

    @State private var copies: [AlbumCopy]?
    @State private var editions: [AlbumEdition]?
    @State private var songs: [EditionSong]?
    @State private var selected: AlbumEdition?
    @State private var copyAttempt = 1
    @State private var editionAttempt = 0
    @State private var songAttempt = 0
    @State private var copyError = false
    @State private var editionError = false
    @State private var songError = false
    @FocusState private var focused: String?

    var body: some View {
        ScrollViewReader { scroll in
            VStack(alignment: .leading, spacing: television ? 28 : 14) {
                HStack {
                    Button("Back") { back(scroll) }
                    Text(pin?.title ?? item?.title ?? "").foregroundStyle(.tint).lineLimit(2)
                }
                if !receipt.isEmpty { Text(receipt).foregroundStyle(.tint) }
                if sending { ProgressView() }
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: television ? 22 : 12) {
                        if let pin { library(pin) }
                        if let item { remote(item) }
                        catalog
                    }.padding(television ? 28 : 6)
                }
            }
            #if os(tvOS)
            .onExitCommand { back(scroll) }
            #endif
        }
        .font(television ? .caption : .body)
        .task(id: pin?.id) {
            coverTarget = nil
            guard let pin, let profile else { return }
            do { coverTarget = try await session.albumCoverTarget(pin, profile: profile) }
            catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch { /* Cover refresh is optional. */ }
        }
        .task(id: copyAttempt) {
            guard let pin else { return }
            copyError = false
            await load({ try await session.albumCopies(pin) }, into: $copies, failed: $copyError)
        }
        .task(id: editionAttempt) {
            guard editionAttempt > 0 || item != nil else { return }
            editionError = false
            if let pin {
                let copy = pin.completeAlbumCopy(library, profile: profile) ?? pin
                await load({ try await session.albumEditions(copy) }, into: $editions, failed: $editionError)
            }
            else if let item { await load({ try await session.albumEditions(item) }, into: $editions, failed: $editionError) }
        }
        .task(id: songAttempt) {
            samples = [:]
            flames = [:]
            guard let selected else { return }
            songError = false
            let copy = pin?.completeAlbumCopy(library, profile: profile)
            if let pin { await load({ try await session.editionSongs(copy ?? pin, edition: selected) }, into: $songs, failed: $songError) }
            else if let item { await load({ try await session.editionSongs(item, edition: selected) }, into: $songs, failed: $songError) }
            guard !Task.isCancelled, self.selected == selected, let songs, !songError else { return }
            if libraryComplete && (pin == nil || copy != nil) {
                let artist = item?.artist ?? profile?.artist?.title ?? library.first?.albumArtistName ?? pin?.detail ?? ""
                let current = profile?.release.map { $0 == selected.release } ?? selected.owned
                samples = selected.songPreviews(songs, library: library, artist: artist,
                                                album: item?.title ?? pin?.title ?? "", currentCopy: current)
            }
            do {
                let result = try await session.editionFlames(songs)
                if !Task.isCancelled && self.selected == selected { flames = result }
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch { /* Optional popularity should never block the track list. */ }
        }
        .task {
            guard let group = item?.group else { return }
            do { notes = try await session.albumNotes(group) }
            catch DNError.signedOut { expired() }
            catch { /* Notes are optional. */ }
        }
        .alert("Request " + (item?.title ?? "") + " on DN?", isPresented: $confirm) {
            Button("Cancel", role: .cancel) {}
            Button("Request") { sending = true }
        } message: {
            Text((item?.artist ?? "") + "\n" + (selected?.description ?? "Any edition"))
        }
        .task(id: sending) {
            guard sending else { return }
            defer { sending = false }
            do {
                if let item { receipt = try await session.requestAlbum(item, edition: selected) }
                else if let coverTarget { receipt = try await session.refreshAlbumCover(coverTarget) }
            }
            catch DNError.signedOut { expired() }
            catch {
                receipt = item == nil ? "Couldn’t confirm the cover refresh. Reopen the album to check."
                    : "Couldn’t confirm the request. Check Requests before trying again."
            }
        }
    }

    private func back(_ scroll: ScrollViewProxy) {
        guard !sending else { return }
        guard let selected else { close(); return }
        self.selected = nil
        songAttempt += 1
        scroll.scrollTo(selected.release, anchor: .center)
        focused = selected.release
    }

    @MainActor
    private func load<T: Sendable>(_ fetch: () async throws -> [T], into rows: Binding<[T]?>, failed: Binding<Bool>) async {
        do {
            let result = try await fetch()
            try Task.checkCancellation()
            rows.wrappedValue = result
        } catch DNError.signedOut { if !Task.isCancelled { expired() } }
        catch { if !Task.isCancelled { failed.wrappedValue = true } }
    }

    private var canRequest: Bool {
        guard let item, item.requestable, !item.requested, !item.artist.isEmpty, receipt.isEmpty, !sending,
              editions != nil || editionError else { return false }
        return editions?.contains(where: { $0.owned }) != true
    }

    private func remote(_ item: CatalogItem) -> some View {
        HStack(alignment: .top, spacing: television ? 32 : 14) {
            AlbumThumbnail(session: session, id: "", side: television ? 190 : 94, tile: "group:" + (item.group ?? ""))
            VStack(alignment: .leading, spacing: 12) {
                Text(item.artist).foregroundStyle(.tint)
                if !item.context.isEmpty { Text(item.context).foregroundStyle(.secondary) }
                if item.requested { Text("Requested") }
                else if selected == nil && canRequest { Button("Request album") { confirm = true } }
                WebDetail(url: session.webAlbum(item.group), label: "Open album in web app")
                if let notes {
                    if !notes.tags.isEmpty { Text(notes.tags.joined(separator: " · ")).foregroundStyle(.secondary) }
                    if !notes.summary.isEmpty {
                        Button(expanded ? "Less" : "About") { expanded.toggle() }
                        if expanded {
                            Text(notes.summary)
                            #if os(tvOS)
                            .focusable()
                            #endif
                        }
                    }
                }
            }
        }
    }

    @ViewBuilder private func library(_ pin: Pin) -> some View {
        Text("In your library").font(.headline)
        VStack(alignment: .leading) {
            Text("Current copy").foregroundStyle(.tint)
            Text(profile.flatMap { $0.copyLabel.isEmpty ? nil : $0.copyLabel } ?? pin.title)
            if coverTarget != nil && !sending {
                Button("Refresh cover") { confirmCover = true }
                    .alert("Refresh cover on DN?", isPresented: $confirmCover) {
                        Button("Cancel", role: .cancel) {}
                        Button("Refresh") { receipt = ""; sending = true }
                    } message: {
                        Text("Ask DN to fetch new artwork for \(pin.title) from Cover Art Archive for everyone on this server. Local files stay unchanged.")
                    }
            }
        }
        if copyError { Button("Retry library copies") { copyAttempt += 1 } }
        else if let copies {
            if copies.isEmpty { Text("No other copies found.").foregroundStyle(.secondary) }
            ForEach(copies, id: \.pin.id) { copy in
                HStack(spacing: television ? 24 : 12) {
                    AlbumThumbnail(session: session, id: copy.pin.key, side: television ? 96 : 60)
                    Text(copy.description).frame(maxWidth: .infinity, alignment: .leading)
                    Button("Open") { open(copy.pin) }
                }
            }
        } else { ProgressView() }
    }

    @ViewBuilder private var catalog: some View {
        Text("Catalog editions").font(.headline)
        if editionAttempt == 0 && item == nil { Button("Browse editions") { editionAttempt += 1 } }
        else if editionError { Button("Retry editions") { editionAttempt += 1 } }
        else if let editions {
            if editions.isEmpty {
                Text("No editions found.").foregroundStyle(.secondary)
                albumSample
            }
            else if selected == nil { Text("Select an edition to see its track list.").foregroundStyle(.secondary) }
            ForEach(editions, id: \.release) { edition in
                HStack(spacing: television ? 24 : 12) {
                    VStack(alignment: .leading) {
                        if profile?.release == edition.release { Text("Current copy").foregroundStyle(.tint) }
                        else if edition.owned || copies?.contains(where: { $0.release == edition.release }) == true {
                            Text("In library").foregroundStyle(.tint)
                        }
                        if edition.pinned { Text("Pinned").foregroundStyle(.tint) }
                        Text(edition.description)
                    }.frame(maxWidth: .infinity, alignment: .leading)
                    Button(selected == edition ? "Hide" : "Tracks") {
                        songs = nil
                        songError = false
                        selected = selected == edition ? nil : edition
                        songAttempt += 1
                    }.disabled(sending).focused($focused, equals: edition.release)
                }.id(edition.release)
                if selected == edition {
                    if canRequest { Button("Request this edition") { confirm = true } }
                    trackList(edition)
                }
            }
        } else { ProgressView() }
    }

    private var canPreview: Bool {
        !session.offlineOnly && !player.preferences.offlineOnly && player.downloads?.online != false && player.listeningAlong == nil
    }

    @ViewBuilder private var albumSample: some View {
        if canPreview, let item, !item.artist.isEmpty, !item.title.isEmpty {
            MixSampleButton(session: session, player: player, sample: item, expired: expired, weekly: weekly, onCard: true)
        }
    }

    @ViewBuilder private func trackList(_ edition: AlbumEdition) -> some View {
        if songError { Button("Retry track list") { songAttempt += 1 } }
        else if let songs {
            if songs.isEmpty {
                Text("No tracks listed.").foregroundStyle(.secondary)
                if !edition.owned { albumSample }
            }
            ForEach(songs.indices, id: \.self) { index in
                let song = songs[index]
                let sample = canPreview ? samples[index] : nil
                HStack {
                    if !flames.isEmpty { FlameIcon(tier: song.recording.flatMap { flames[$0] }) }
                    Text(song.number).foregroundStyle(.secondary)
                    Text(song.title).frame(maxWidth: .infinity, alignment: .leading)
                    Text(song.duration).foregroundStyle(.secondary)
                    if let sample {
                        MixSampleButton(session: session, player: player, sample: sample, expired: expired, weekly: weekly, onCard: true)
                            .frame(width: television ? 220 : 44)
                    }
                }
                #if os(tvOS)
                .focusable(sample == nil)
                #endif
                if let recording = sample?.recording {
                    SongRequestButton(session: session, player: player, song: recording,
                                     receipts: $songReceipts, expired: expired)
                }
            }
        } else { ProgressView() }
    }
}

struct CatalogDetails: View {
    let session: DroppedNeedle.LibrarySession
    let player: LibraryPlayer
    let item: CatalogItem
    let expired: () -> Void
    var weekly: WeeklyAlbum? = nil
    var label = "Details"
    @State private var showing = false

    var body: some View {
        if item.kind == .album && item.group != nil {
            Button(label) {
                showing = true
                if let weekly { Task { await session.reportOpened(weekly) } }
            }
                .fullScreenCover(isPresented: $showing) {
                    AlbumVersions(session: session, player: player, pin: nil, profile: nil, expired: expired, open: { _ in },
                                  item: item, weekly: weekly, close: { showing = false })
                        .padding(television ? 64 : 16)
                }
        }
    }
}
#endif
