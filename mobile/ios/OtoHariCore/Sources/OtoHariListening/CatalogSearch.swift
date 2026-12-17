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
    private enum PagingFocus: Hashable { case previous, next }
    @FocusState private var pagingFocus: PagingFocus?
    @State private var requested: CatalogPage?
    @State private var failed = false
    @State private var loading = true
    @State private var revision = 0

    var body: some View {
        PreviewHost(player: player, expired: expired, back: back) {
            ZStack {
                if initial == nil {
                    search.opacity(selected == nil ? 1 : 0).disabled(selected != nil).accessibilityHidden(selected != nil)
                }
                if let artist = initial ?? selected {
                    ArtistCatalog(session: session, player: player, artist: artist, showLibrary: initial == nil,
                                  expired: expired, open: open, play: play, close: back)
                }
            }
        }
        .confirmationDialog("Request song?", isPresented: Binding(get: { confirm != nil },
            set: { if !$0 { confirm = nil } }), titleVisibility: .visible, presenting: confirm) { song in
            Button("Request") { request(song) }
            Button("Cancel", role: .cancel) {}
        } message: { song in
            Text("Request “" + song.title + "” by " + song.artist + " on your DN server?")
        }
        .task(id: revision) {
            guard initial == nil else { return }
            loading = true
            failed = false
            defer { if !Task.isCancelled { loading = false } }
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
        guard receipts[song.id] == nil else { return }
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
            HStack(spacing: television ? 28 : 12) {
                Button("Top") { go(nil) }
                    .accessibilityAddTraits(matches?.page == nil ? .isSelected : [])
                    .foregroundStyle(matches?.page == nil ? uiColors.accent : .primary)
                ForEach(CatalogBucket.allCases, id: \.self) { bucket in
                    Button(bucket.rawValue.capitalized) { go(CatalogPage(bucket)) }
                        .accessibilityAddTraits(matches?.page?.bucket == bucket ? .isSelected : [])
                        .foregroundStyle(matches?.page?.bucket == bucket ? uiColors.accent : .primary)
                }
            }.padding(television ? 24 : 2)
        }
    }

    private var search: some View {
        Group {
            VStack(alignment: .leading, spacing: television ? 24 : 10) {
                HStack {
                    Button("Back", action: close)
                    Text(SongLink.present(query) ? "Song matches" : "Beyond your library").font(.headline).foregroundStyle(.tint)
                    Spacer()
                    Button(failed ? "Retry" : "Refresh") { revision += 1 }.disabled(loading)
                }
                Text(query).lineLimit(1)
                if !SongLink.present(query) { categories }
                if let page = matches?.page {
                    HStack(spacing: television ? 28 : 12) {
                        if let previous = page.previous {
                            Button("Previous") { go(previous) }.focused($pagingFocus, equals: .previous)
                        }
                        Text("Page " + String(page.number)).foregroundStyle(.secondary)
                        if let next = matches?.next {
                            Button("Next") { go(next) }.focused($pagingFocus, equals: .next)
                        }
                    }
                }
                if loading { ProgressView() }
                if failed {
                    Text(matches == nil ? "Couldn’t search the catalog. Check your connection or server version."
                         : "Couldn’t load the results. Showing the previous list.")
                }
                if let matches { rows(matches).id(matches.page) }
                Spacer(minLength: 0)
            }
        }
    }

    @ViewBuilder private func rows(_ results: CatalogMatches) -> some View {
        if results.incomplete {
            Text("Some results are unavailable or still loading. Refresh to check again.").foregroundStyle(.secondary)
        }
        if let notice = results.notice { Text(notice).foregroundStyle(.secondary) }
        else if results.local.isEmpty && results.collections.isEmpty && results.artists.isEmpty && results.items.isEmpty && !loading { Text("No catalog results.") }
        ScrollView {
            LazyVStack(alignment: .leading, spacing: television ? 30 : 16) {
                if !results.local.isEmpty || !results.collections.isEmpty {
                    Text("In your library").font(.headline).foregroundStyle(.tint)
                }
                ForEach(results.collections) { pin in
                    HStack {
                        VStack(alignment: .leading) {
                            Text(pin.title).font(.headline)
                            if !pin.detail.isEmpty { Text(pin.detail).font(.caption).foregroundStyle(.secondary) }
                        }
                        Spacer()
                        Button("Open") { open(pin) }
                    }
                }
                ForEach(results.local.indices, id: \.self) { index in
                    let song = results.local[index]
                    HStack {
                        VStack(alignment: .leading) {
                            Text(song.title).font(.headline)
                            Text([song.artistName, song.albumTitle].filter { !$0.isEmpty }.joined(separator: " · "))
                                .font(.caption).foregroundStyle(.secondary)
                        }
                        Spacer()
                        Button("Play") {
                            if results.page == nil { play([song], 0) }
                            else { play(results.local, index) }
                        }
                    }
                }
                if !results.artists.isEmpty { Text("Artists").font(.headline).foregroundStyle(.tint) }
                ForEach(results.artists) { artist in
                    HStack {
                        AlbumThumbnail(session: session, id: "", tile: "artist:" + artist.id).clipShape(Circle())
                        VStack(alignment: .leading) {
                            Text(artist.name).font(.headline).lineLimit(2)
                            if !artist.detail.isEmpty { Text(artist.detail).font(.caption).foregroundStyle(.secondary) }
                            if artist.local != nil { Text("In library").font(.caption).foregroundStyle(.tint) }
                        }
                        Spacer()
                        Button("View") { selected = artist }
                    }
                }
                ForEach(results.items.indices, id: \.self) { index in
                    let item = results.items[index]
                    if index == 0 || item.kind != results.items[index - 1].kind {
                        Text(item.kind == .album ? "Albums" : "Tracks").font(.headline).foregroundStyle(.tint)
                    }
                    HStack {
                        VStack(alignment: .leading) {
                            Text(item.title).font(.headline).lineLimit(2)
                            Text([item.artist, item.context, item.requested ? "Requested" : ""]
                                .filter { !$0.isEmpty }.joined(separator: " · ")).font(.caption).foregroundStyle(.secondary)
                        }
                        Spacer()
                        VStack(spacing: television ? 24 : 8) {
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
                }
            }.padding(television ? 36 : 6)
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

private struct SamplePopup: ViewModifier {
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
            opened = player.preview.open(item, session: session, player: player)
            if opened { openPanel() }
        }
        .disabled(player.listeningAlong != nil || session.offlineOnly)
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
