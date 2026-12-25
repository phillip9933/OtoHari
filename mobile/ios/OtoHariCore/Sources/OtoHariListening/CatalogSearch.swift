#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

struct CatalogSearch: View {
    let session: DroppedNeedle.LibrarySession
    let player: LibraryPlayer
    let query: String
    let initial: CatalogArtist?
    let expired: () -> Void
    let open: (Pin) -> Void
    let play: ([Track], Int) -> Void
    let addRecording: (CatalogRecording) -> Void
    @State private var confirm: CatalogRecording?
    @State private var receipts = [String: String]()
    @State private var selected: CatalogArtist?
    let close: () -> Void
    @State private var matches: CatalogMatches?
    @Environment(\.listeningColors) private var uiColors
    @Environment(\.isEnabled) private var enabled
    @Environment(\.catalogHome) private var home
    #if os(iOS)
    @Environment(\.choosingMusic) private var choosing
    #endif
    private var offlineMode: Bool {
        session.offlineOnly || player.preferences.offlineOnly || player.downloads?.online == false
    }
    private enum ResultFocus: Hashable { case play(Int), artist(String) }
    @FocusState private var resultFocus: ResultFocus?
    @State private var returnFocus: ResultFocus?
    private enum PagingFocus: Hashable { case previous, next }
    @FocusState private var pagingFocus: PagingFocus?
    @State private var requested: CatalogPage?
    @State private var failed = false
    @State private var loading = true
    @State private var revision = 0

    var body: some View {
        PreviewHost(player: player, expired: expired, back: back) {
            #if os(iOS)
            if let artist = initial {
                ArtistCatalog(session: session, player: player, artist: artist, showLibrary: false,
                              expired: expired, open: open, play: play, close: back)
            } else {
                search
                    .navigationDestination(isPresented: Binding(
                        get: { selected != nil },
                        set: { if !$0 { selected = nil } }
                    )) {
                        if let artist = selected {
                            ArtistCatalog(session: session, player: player, artist: artist, showLibrary: true,
                                          expired: expired, open: open, play: play, close: back)
                                .padding(14)
                                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                                .background(uiColors.canvas.ignoresSafeArea())
                                .toolbar(.hidden, for: .navigationBar)
                                .interactivePop(enabled: enabled && !choosing && confirm == nil)
                        }
                    }
            }
            #else
            ZStack {
                if initial == nil {
                    search.opacity(selected == nil ? 1 : 0).disabled(selected != nil).accessibilityHidden(selected != nil)
                }
                if let artist = initial ?? selected {
                    ArtistCatalog(session: session, player: player, artist: artist, showLibrary: initial == nil,
                                  expired: expired, open: open, play: play, close: back)
                }
            }
            #endif
        }
        #if !os(iOS)
        .onChange(of: enabled && selected == nil) { visible in
            if visible, let target = returnFocus {
                resultFocus = target
                returnFocus = nil
            }
        }
        #endif
        .modalDialog("Request song?", isPresented: Binding(get: { confirm != nil },
            set: { if !$0 { confirm = nil } }), presenting: confirm) { song in
            Button("Request") { request(song) }
            Button("Cancel", role: .cancel) {}
        } message: { song in
            Text("Request “" + song.title + "” by " + song.artist + " on your DN server?")
        }
        .task(id: "\(revision)-\(offlineMode)-\(player.downloads?.songs.count ?? -1)-\(player.downloads?.ready ?? false)") {
            guard initial == nil else { return }
            loading = true
            failed = false
            defer { if !Task.isCancelled { loading = false } }
            if offlineMode {
                do {
                    if let store = player.downloads {
                        if !store.ready { await store.awaitInitialScan() }
                        guard !Task.isCancelled else { return }
                        let lists = home?.layout.smart ?? []
                        var cached = [UUID: [String]]()
                        for list in lists {
                            let matched = await store.matches(list)
                            if !matched.isEmpty { cached[list.id] = matched }
                        }
                        guard !Task.isCancelled else { return }
                        matches = try await QuickMusic.offlineCatalogSearch(
                            query,
                            page: requested,
                            downloads: store.downloadedLibrary,
                            layout: home?.layout ?? HomeLayout(),
                            matches: cached
                        )
                    } else {
                        matches = try await QuickMusic.offlineCatalogSearch(
                            query,
                            page: requested,
                            downloads: DownloadedLibrary([], index: nil, feedback: FeedbackLedger())
                        )
                    }
                } catch { if !Task.isCancelled { failed = true } }
                return
            }
            do {
                let result = try await session.catalogSearch(query, page: requested)
                guard !Task.isCancelled else { return }
                let direction = pagingFocus
                matches = result
                if television, let direction, let page = result.page {
                    await Task.yield()
                    guard !Task.isCancelled, pagingFocus == nil || pagingFocus == direction else { return }
                    if direction == .next && result.next == nil && page.previous != nil { pagingFocus = .previous }
                    if direction == .previous && page.previous == nil && result.next != nil { pagingFocus = .next }
                }
            }
            catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch { if !Task.isCancelled { failed = true } }
        }
    }

    private func request(_ song: CatalogRecording) {
        guard !offlineMode, receipts[song.id] == nil else { return }
        receipts[song.id] = "Requesting…"
        Task { @MainActor in
            do { receipts[song.id] = try await session.requestRecording(song) }
            catch DNError.signedOut { expired() }
            catch { receipts[song.id] = "Couldn’t confirm. Check Requests before trying again." }
        }
    }

    private func back() {
        if selected != nil { selected = nil } else { close() }
    }

    private func go(_ page: CatalogPage?) {
        requested = page
        revision += 1
    }

    private var categories: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: television ? 28 : 8) {
                #if os(iOS)
                let topSelected = matches?.page == nil
                Button { go(nil) } label: {
                    Text("Top").font(.subheadline.weight(topSelected ? .semibold : .regular))
                        .foregroundStyle(topSelected ? uiColors.onAction : uiColors.text)
                        .padding(.horizontal, 12).padding(.vertical, 8)
                        .phoneSurface(topSelected ? uiColors.action : uiColors.surface, in: Capsule(),
                                      role: topSelected ? .action : .control)
                        .overlay(Capsule().stroke(topSelected ? uiColors.action : uiColors.line))
                }.buttonStyle(.plain).accessibilityAddTraits(topSelected ? .isSelected : [])
                ForEach(CatalogBucket.allCases, id: \.self) { bucket in
                    let active = matches?.page?.bucket == bucket
                    Button { go(CatalogPage(bucket)) } label: {
                        Text(bucket.rawValue.capitalized).font(.subheadline.weight(active ? .semibold : .regular))
                            .foregroundStyle(active ? uiColors.onAction : uiColors.text)
                            .padding(.horizontal, 12).padding(.vertical, 8)
                            .phoneSurface(active ? uiColors.action : uiColors.surface, in: Capsule(),
                                          role: active ? .action : .control)
                            .overlay(Capsule().stroke(active ? uiColors.action : uiColors.line))
                    }.buttonStyle(.plain).accessibilityAddTraits(active ? .isSelected : [])
                }
                #else
                Button("Top") { go(nil) }
                    .accessibilityAddTraits(matches?.page == nil ? .isSelected : [])
                    .foregroundStyle(matches?.page == nil ? uiColors.accent : .primary)
                ForEach(CatalogBucket.allCases, id: \.self) { bucket in
                    Button(bucket.rawValue.capitalized) { go(CatalogPage(bucket)) }
                        .accessibilityAddTraits(matches?.page?.bucket == bucket ? .isSelected : [])
                        .foregroundStyle(matches?.page?.bucket == bucket ? uiColors.accent : .primary)
                }
                #endif
            }.padding(television ? 24 : 2)
        }
    }

    private var search: some View {
        let headingText = SongLink.present(query) ? "Song matches" : "Beyond your library"
        return Group {
            VStack(alignment: .leading, spacing: television ? 24 : 10) {
                #if os(iOS)
                HStack(spacing: 8) {
                    PhoneAlbumButton(label: "Back", icon: "arrow_left", raised: false, action: close)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(headingText).font(.title3.bold()).foregroundStyle(uiColors.text)
                            .lineLimit(1).accessibilityAddTraits(.isHeader)
                        Text(query).font(.caption).foregroundStyle(uiColors.muted).lineLimit(1)
                    }
                    Spacer(minLength: 0)
                    PhoneAlbumButton(label: failed ? "Retry" : "Refresh", icon: "refresh_cw", raised: false) {
                        revision += 1
                    }.disabled(loading)
                }
                #else
                HStack {
                    Button("Back", action: close)
                    Text(headingText).font(.headline).foregroundStyle(.tint)
                    Spacer()
                    Button(failed ? "Retry" : "Refresh") { revision += 1 }.disabled(loading)
                }
                Text(query).lineLimit(1)
                #endif
                if !SongLink.present(query) { categories }
                if let page = matches?.page {
                    HStack(spacing: television ? 28 : 10) {
                        if let previous = page.previous {
                            Button("Previous") { go(previous) }.focused($pagingFocus, equals: .previous)
                                #if os(iOS)
                                .listeningSecondary()
                                #endif
                        }
                        Text("Page " + String(page.number)).foregroundStyle(.secondary)
                        if let next = matches?.next {
                            Button("Next") { go(next) }.focused($pagingFocus, equals: .next)
                                #if os(iOS)
                                .listeningSecondary()
                                #endif
                        }
                    }
                }
                if loading { ProgressView() }
                if failed {
                    Text(matches == nil ? "Couldn’t search the catalog. Check your connection or server version."
                         : "Couldn’t load the results. Showing the previous list.").foregroundStyle(.secondary)
                }
                if let matches { rows(matches).id(matches.page) }
                Spacer(minLength: 0)
            }
        }
    }

    @ViewBuilder private func rows(_ results: CatalogMatches) -> some View {
        if results.incomplete {
            Text("Some results are unavailable or still loading. Refresh to check again.").font(.caption).foregroundStyle(.secondary)
        }
        if let notice = results.notice { Text(notice).foregroundStyle(.secondary) }
        else if results.local.isEmpty && results.collections.isEmpty && results.artists.isEmpty && results.items.isEmpty && !loading {
            Text("No catalog results.").foregroundStyle(.secondary)
        }
        ScrollView {
            LazyVStack(alignment: .leading, spacing: television ? 30 : 12) {
                if !results.local.isEmpty || !results.collections.isEmpty {
                    Text("In your library").font(.headline).foregroundStyle(.tint)
                }
                ForEach(results.collections) { pin in
                    HStack(spacing: 12) {
                        #if os(iOS)
                        AppGlyph(name: pin.kind == .artist ? "user_round" : "disc_3")
                            .frame(width: 20, height: 20).foregroundStyle(uiColors.accent)
                        #endif
                        VStack(alignment: .leading, spacing: 2) {
                            Text(pin.title).font(.headline).lineLimit(1)
                            if !pin.detail.isEmpty { Text(pin.detail).font(.caption).foregroundStyle(.secondary).lineLimit(1) }
                        }
                        Spacer()
                        Button("Open") { open(pin) }.listeningSecondary()
                    }
                    #if os(iOS)
                    .padding(12)
                    .phoneSurface(uiColors.surface, in: RoundedRectangle(cornerRadius: 14))
                    .overlay(RoundedRectangle(cornerRadius: 14).stroke(uiColors.line))
                    #endif
                }
                ForEach(results.local.indices, id: \.self) { index in
                    let song = results.local[index]
                    HStack(spacing: 12) {
                        #if os(iOS)
                        AlbumThumbnail(session: session, id: song.albumId, side: 48,
                                       cacheOnly: offlineMode ? player.downloads : nil,
                                       preferredCache: player.downloads)
                            .clipShape(RoundedRectangle(cornerRadius: 8))
                        #endif
                        VStack(alignment: .leading, spacing: 2) {
                            Text(song.title).font(.headline).lineLimit(1)
                            Text([song.artistName, song.albumTitle].filter { !$0.isEmpty }.joined(separator: " · "))
                                .font(.caption).foregroundStyle(.secondary).lineLimit(1)
                        }
                        Spacer()
                        Button("Play") {
                            if television { returnFocus = .play(index) }
                            if results.page == nil { play([song], 0) }
                            else { play(results.local, index) }
                        }.listeningPrimary().focused($resultFocus, equals: .play(index))
                            .accessibilityIdentifier("catalog-play-\(index)")
                    }
                    #if os(iOS)
                    .padding(12)
                    .phoneSurface(uiColors.surface, in: RoundedRectangle(cornerRadius: 14))
                    .overlay(RoundedRectangle(cornerRadius: 14).stroke(uiColors.line))
                    #endif
                }
                if !results.artists.isEmpty { Text("Artists").font(.headline).foregroundStyle(.tint) }
                ForEach(results.artists) { artist in
                    HStack(spacing: 12) {
                        AlbumThumbnail(session: session, id: "", tile: "artist:" + artist.id).clipShape(Circle())
                        VStack(alignment: .leading, spacing: 2) {
                            Text(artist.name).font(.headline).lineLimit(2)
                            if !artist.detail.isEmpty { Text(artist.detail).font(.caption).foregroundStyle(.secondary).lineLimit(1) }
                            if artist.local != nil { Text("In library").font(.caption.weight(.semibold)).foregroundStyle(.tint) }
                        }
                        Spacer()
                        Button("View") {
                            if television { returnFocus = .artist(artist.id) }
                            selected = artist
                        }.listeningSecondary().focused($resultFocus, equals: .artist(artist.id))
                    }
                    #if os(iOS)
                    .padding(12)
                    .phoneSurface(uiColors.surface, in: RoundedRectangle(cornerRadius: 14))
                    .overlay(RoundedRectangle(cornerRadius: 14).stroke(uiColors.line))
                    #endif
                }
                ForEach(results.items.indices, id: \.self) { index in
                    let item = results.items[index]
                    if index == 0 || item.kind != results.items[index - 1].kind {
                        Text(item.kind == .album ? "Albums" : "Tracks").font(.headline).foregroundStyle(.tint)
                    }
                    #if os(iOS)
                    VStack(alignment: .leading, spacing: 10) {
                        HStack(spacing: 12) {
                            if let group = item.group {
                                AlbumThumbnail(session: session, id: "", side: 54, tile: "group:" + group)
                                    .clipShape(RoundedRectangle(cornerRadius: 8))
                            } else {
                                AppGlyph(name: item.kind == .album ? "disc_3" : "eighth_note")
                                    .frame(width: 24, height: 24).foregroundStyle(uiColors.accent)
                            }
                            VStack(alignment: .leading, spacing: 2) {
                                Text(item.title).font(.headline).foregroundStyle(uiColors.text).lineLimit(2)
                                Text([item.artist, item.context, item.requested ? "Requested" : ""]
                                    .filter { !$0.isEmpty }.joined(separator: " · "))
                                    .font(.caption).foregroundStyle(uiColors.muted).lineLimit(2)
                            }
                            Spacer(minLength: 0)
                        }
                        HStack(spacing: 8) {
                            CatalogSampleButton(session: session, player: player, item: item).disabled(loading).listeningSecondary()
                            CatalogDetails(session: session, player: player, item: item, expired: expired).listeningSecondary()
                        }
                        if !session.offlineOnly, let song = item.recording {
                            HStack(spacing: 8) {
                                if song.canRequest && receipts[song.id] == nil {
                                    Button("Request song") { confirm = song }.listeningPrimary()
                                } else if !item.requested, let receipt = receipts[song.id] {
                                    Text(receipt).font(.caption).foregroundStyle(.tint)
                                }
                                Button("Add to playlist") { addRecording(song) }.listeningSecondary()
                            }
                        }
                    }
                    .padding(12)
                    .phoneSurface(uiColors.surface, in: RoundedRectangle(cornerRadius: 14))
                    .overlay(RoundedRectangle(cornerRadius: 14).stroke(uiColors.line))
                    #else
                    HStack {
                        VStack(alignment: .leading) {
                            Text(item.title).font(.headline).lineLimit(2)
                            Text([item.artist, item.context, item.requested ? "Requested" : ""]
                                .filter { !$0.isEmpty }.joined(separator: " · ")).font(.caption).foregroundStyle(.secondary)
                        }
                        Spacer()
                        VStack(spacing: 24) {
                            CatalogSampleButton(session: session, player: player, item: item).disabled(loading)
                            CatalogDetails(session: session, player: player, item: item, expired: expired)
                        }
                    }
                    if !session.offlineOnly, let song = item.recording {
                        if song.canRequest && receipts[song.id] == nil {
                            Button("Request song") { confirm = song }
                        } else if !item.requested, let receipt = receipts[song.id] {
                            Text(receipt).foregroundStyle(.tint)
                        }
                        Button("Add to playlist") { addRecording(song) }
                    }
                    #endif
                }
            }.padding(television ? 36 : 4)
        }
    }
}

// Only the initiating view presents the sample. Some catalog screens also contain mix cards.
private struct OpenCatalogPreview: EnvironmentKey {
    static let defaultValue: () -> Void = {}
}
private extension EnvironmentValues {
    var openCatalogPreview: () -> Void {
        get { self[OpenCatalogPreview.self] }
        set { self[OpenCatalogPreview.self] = newValue }
    }
}

struct SamplePopup: ViewModifier {
    @Binding var showing: Bool
    let player: LibraryPlayer
    let expired: () -> Void
    var restore: () -> Void = {}

    func body(content: Content) -> some View {
        #if os(iOS)
        content.sheet(isPresented: $showing, onDismiss: dismiss) {
            panel.presentationDetents([.height(390), .large]).presentationDragIndicator(.visible)
        }
        #else
        content.fullScreenCover(isPresented: $showing, onDismiss: dismiss) {
            panel.frame(maxWidth: 1050, maxHeight: 840)
                .background(.thinMaterial, in: RoundedRectangle(cornerRadius: 30))
                .onPlayPauseCommand { player.playPausePressed() }
                .onExitCommand { player.preview.close() }
        }
        #endif
    }

    private var panel: some View {
        SampleTransport(player: player, preview: player.preview)
            .padding(television ? 42 : 20)
            .onReceive(player.preview.$item) { if $0 == nil { showing = false } }
            .onReceive(player.preview.$expired) { if $0 { showing = false; expired() } }
    }

    private func dismiss() {
        player.preview.close()
        restore()
    }
}

struct PreviewHost<Content: View>: View {
    let player: LibraryPlayer
    let expired: () -> Void
    let back: () -> Void
    @ViewBuilder let content: () -> Content
    @State private var presenting = false

    var body: some View {
        content()
            .environment(\.openCatalogPreview, { presenting = true })
            .disabled(presenting)
            .modifier(SamplePopup(showing: $presenting, player: player, expired: expired))
            #if os(tvOS)
            .onExitCommand { if presenting { player.preview.close() } else { back() } }
            #endif
    }
}

struct CatalogSampleButton: View {
    let session: DroppedNeedle.LibrarySession
    @ObservedObject var player: LibraryPlayer
    let item: CatalogItem
    @Environment(\.openCatalogPreview) private var openPanel
    @Environment(\.appLanguage) private var language
    @Environment(\.isEnabled) private var enabled
    @State private var opened = false
    @FocusState private var focused: Bool

    var body: some View {
        Button(language[.previewMusic]) {
            guard !session.offlineOnly, player.downloads?.online != false else { return }
            opened = player.preview.open(item, session: session, player: player)
            if opened { openPanel() }
        }
        .disabled(player.listeningAlong != nil || session.offlineOnly || player.downloads?.online == false)
        .accessibilityLabel(Text(language[.previewMusic] + " " + item.title + " · " + item.artist))
        .focused($focused)
        .onChange(of: enabled) { active in
            guard active, opened else { return }
            opened = false
            if television { focused = true }
        }
    }
}

struct MixSampleButton: View {
    let session: DroppedNeedle.LibrarySession
    @ObservedObject var player: LibraryPlayer
    let sample: CatalogItem
    let expired: () -> Void
    var detail: String? = nil
    var weekly: WeeklyAlbum? = nil
    var onCard = false
    var beforeOpen: () -> Void = {}
    @Environment(\.listeningColors) private var colors
    @Environment(\.appLanguage) private var language
    @FocusState private var previewFocused: Bool
    @State private var showing = false

    private var previewLabel: String {
        let artist = weekly?.artist ?? detail ?? (onCard ? sample.artist : "")
        return language[.previewMusic] + " " + sample.title + (artist.isEmpty ? "" : " · " + artist)
    }

    var body: some View {
        Button {
            guard player.downloads?.online != false,
                  player.preview.open(sample, session: session, player: player, weekly: weekly) else { return }
            beforeOpen()
            showing = true
        } label: {
            if onCard {
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 6) {
                        AppGlyph(name: "headphones").frame(width: television ? 30 : 17, height: television ? 30 : 17)
                        Text(language[.previewMusic]).font(television ? .caption.bold() : .body.weight(.semibold))
                    }.fixedSize(horizontal: true, vertical: false)
                    AppGlyph(name: "headphones").frame(width: television ? 32 : 20, height: television ? 32 : 20)
                }
                .foregroundStyle(previewFocused ? colors.onAccent : colors.accent)
                .frame(minWidth: 44, maxWidth: television ? .infinity : nil, minHeight: television ? 64 : 44)
                .background(previewFocused ? colors.accent : television ? colors.surface : Color.clear,
                            in: RoundedRectangle(cornerRadius: 12))
                .contentShape(Rectangle())
            } else if let detail {
                HStack {
                    VStack(alignment: .leading) {
                        Text(sample.title).font(.headline)
                        Text(detail).font(.caption).opacity(0.78)
                    }.lineLimit(1).frame(maxWidth: .infinity, alignment: .leading)
                    Text(language[.previewMusic]).font(.caption)
                }
            } else { Text(language[.previewMusic]) }
        }
        .disabled(player.listeningAlong != nil || session.offlineOnly)
        .focused($previewFocused)
        .accessibilityLabel(Text(previewLabel))
        .modifier(SamplePopup(showing: $showing, player: player, expired: expired) {
            if television && (onCard || weekly != nil) { previewFocused = true }
        })
    }
}

private struct SampleTransport: View {
    @ObservedObject var player: LibraryPlayer
    @ObservedObject var preview: PreviewPlayer
    @FocusState private var closeFocused: Bool
    @Environment(\.appLanguage) private var language

    private var clip: PreviewClip? {
        preview.clips.indices.contains(preview.index) ? preview.clips[preview.index] : nil
    }

    private func sampleDetail(_ sample: PreviewClip) -> String {
        let guest = sample.artist.caseInsensitiveCompare(preview.item?.artist ?? "") == .orderedSame ? nil : sample.artist
        return [sample.role.map { language[$0] }, guest].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: " · ")
    }

    private func subtitle(_ item: CatalogItem) -> String {
        let artist = clip?.artist ?? item.artist
        if let clip, item.kind == .album, clip.title != item.title {
            return [artist, item.title].filter { !$0.isEmpty }.joined(separator: " · ")
        }
        return artist
    }

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 24 : 10) {
            HStack {
                Label(language[preview.item?.previewLabel ?? .previewMusic], systemImage: "headphones").foregroundStyle(.tint).font(.headline)
                Spacer()
                if television { resumeQueue }
                Button { preview.close() } label: {
                    Image(systemName: "xmark.circle.fill").font(.title2).frame(minWidth: 44, minHeight: 44)
                }
                .accessibilityLabel(Text(language[.close]))
                .focused($closeFocused)
                .onAppear { if television { closeFocused = true } }
            }
            // Keep transport and current metadata in view while focus moves down the TV list.
            if television { nowPlaying }
            if !television || preview.clips.count > 1 {
                samples
            }
            if !television { resumeQueue.frame(maxWidth: .infinity) }
        }
    }

    @ViewBuilder private var resumeQueue: some View {
        if player.current != nil && !player.playing {
            Button(language[.resumeQueue]) { preview.close(); player.resume() }
                .frame(minHeight: 44)
        }
    }

    @ViewBuilder private var nowPlaying: some View {
        if let item = preview.item {
            VStack(alignment: .leading, spacing: 4) {
                Text(clip?.title ?? item.title).font(.title2.bold())
                Text(subtitle(item)).foregroundStyle(.secondary)
            }.lineLimit(television ? 1 : nil).id("sample-title")
        }
        if preview.loading { ProgressView(language[.findingSample]) }
        else if preview.failed {
            Text(language[.sampleFailed])
            Button(language[.tryAgain]) { preview.select(preview.index) }
        } else if preview.clips.isEmpty {
            Text(language[.sampleMissing])
        } else { controls }
    }

    private var samples: some View {
        ScrollViewReader { proxy in
            ScrollView {
                VStack(alignment: .leading, spacing: television ? 24 : 12) {
                    if !television { nowPlaying }
                    if preview.clips.count > 1 {
                        Divider()
                        Text(language[.availablePreviews]).font(.subheadline.bold()).foregroundStyle(.secondary)
                        ForEach(preview.clips.indices, id: \.self) { index in
                            let sample = preview.clips[index]
                            let detail = sampleDetail(sample)
                            Button {
                                preview.select(index)
                                if !television { proxy.scrollTo("sample-title", anchor: .top) }
                            } label: {
                                HStack {
                                    Image(systemName: index == preview.index ? "speaker.wave.2" : "music.note")
                                        .frame(width: television ? 54 : 26)
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(sample.rowTitle(index)).lineLimit(2)
                                        if !detail.isEmpty {
                                            Text(detail).font(.caption).foregroundStyle(.secondary).lineLimit(2)
                                        }
                                    }.multilineTextAlignment(.leading)
                                    Spacer()
                                }.frame(minHeight: 44).contentShape(Rectangle())
                            }.accessibilityAddTraits(index == preview.index ? .isSelected : [])
                        }
                    }
                }.frame(maxWidth: .infinity, alignment: .leading).padding(television ? 32 : 4)
            }
        }
    }

    private var controls: some View {
        HStack(spacing: 16) {
            #if os(tvOS)
            Button(language[.sampleBackward]) { preview.seek(preview.position - 5) }
            #endif
            Button { preview.toggle() } label: {
                Image(systemName: preview.playing ? "pause.circle.fill" : "play.circle.fill")
                    .font(.system(size: television ? 60 : 48))
            }.accessibilityLabel(Text(language[preview.playing ? .pause : .play]))
            #if os(tvOS)
            Button(language[.sampleForward]) { preview.seek(preview.position + 5) }
            ProgressView(value: preview.position, total: max(1, preview.length))
                .accessibilityLabel(Text(language[.samplePosition]))
            #else
            Slider(value: Binding(get: { preview.position }, set: { preview.seek($0) }),
                   in: 0...max(1, preview.length)).accessibilityLabel(Text(language[.samplePosition]))
            #endif
            Text(String(format: "0:%02d / 0:%02d", Int(preview.position), Int(preview.length))).font(.caption).monospacedDigit()
        }
    }
}
#endif
