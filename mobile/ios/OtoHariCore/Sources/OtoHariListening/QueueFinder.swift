#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

private struct QueueQuery: Equatable {
    let tracks: [Track]
    let query: String
    let start: Int
}

struct QueueFinder: View {
    @ObservedObject var player: LibraryPlayer
    var saved: QueueSnapshot? = nil
    var online = false
    let select: (QueueHit) -> Void
    @Environment(\.appLanguage) private var language
    @Environment(\.dismiss) private var dismiss
    @State private var query = ""
    @FocusState private var inputFocused: Bool
    @State private var requestedPage = false
    @State private var hits = [QueueHit]()
    @State private var loaded: QueueQuery?

    var body: some View {
        let tracks = saved?.tracks ?? player.queue
        let current = saved?.index ?? player.index
        let input = QueueQuery(tracks: tracks, query: query.trimmingCharacters(in: .whitespacesAndNewlines),
                               start: saved?.windowStart ?? player.windowStart)
        let partial = saved == nil && player.partialQueue
        VStack(alignment: .leading, spacing: television ? 28 : 12) {
            HStack {
                Text(language[.findInQueue]).font(.headline)
                Spacer()
                Button(language[.close]) { dismiss() }.listeningSecondary()
            }
            HStack {
                TextField(language[.queuePrompt], text: $query)
                    .focused($inputFocused)
                    .accessibilityIdentifier("queue-search")
                    .onChange(of: query) { value in
                        if value.count > 160 { query = String(value.prefix(160)) }
                    }
                    .listeningInput()
                if !query.isEmpty {
                    Button(language[.clear]) { query = "" }
                        .listeningSecondary()
                        .accessibilityLabel(Text(language[.clearSearch]))
                }
            }
            if partial && !tracks.isEmpty {
                ViewThatFits(in: .horizontal) {
                    HStack { pageControls(input) }
                    VStack(alignment: .leading) { pageControls(input) }
                }
            }
            if input.query.isEmpty {
                Text(language[saved == nil ? .queueJumpHint : .queueStartHint]).font(.caption).foregroundStyle(.secondary)
                HStack {
                    if let first = tracks.first { Button(language[.queueFirst]) { select(QueueHit(0, first, windowStart: input.start)) }.listeningSecondary() }
                    if tracks.indices.contains(current) {
                        Button(language[saved == nil ? .queuePlaying : .queueResume]) {
                            select(QueueHit(current, tracks[current], windowStart: input.start))
                        }.listeningSecondary()
                    }
                    if let last = tracks.last { Button(language[.queueLast]) { select(QueueHit(tracks.count - 1, last, windowStart: input.start)) }.listeningSecondary() }
                }
            } else if loaded != input {
                ProgressView(language[.queueSearching])
            } else if hits.isEmpty {
                Text(language[partial ? .queueNoLoadedMatch : .queueNoMatch]).foregroundStyle(.secondary)
            } else {
                ScrollView {
                    LazyVStack(spacing: television ? 26 : 12) {
                        ForEach(hits, id: \.position) { hit in
                            let song = tracks[hit.position]
                            let active = hit.position == current
                            let spoken = QueueAccessibility(song, index: hit.position, start: input.start, language: language,
                                                            marker: active ? (saved == nil ? .nowPlaying : .queueResume) : nil)
                            Button { select(hit) } label: {
                                HStack {
                                    Text(String(input.start + hit.position + 1)).monospacedDigit()
                                    VStack(alignment: .leading) {
                                        Text(song.title).font(.headline)
                                        Text(song.artistName).font(.caption)
                                    }.lineLimit(1).frame(maxWidth: .infinity, alignment: .leading)
                                    if hit.position == current { Image(systemName: saved == nil ? "waveform" : "bookmark.fill") }
                                }.frame(minHeight: 44)
                            }.accessibilityLabel(Text(spoken.label))
                                .accessibilityValue(Text(spoken.value))
                                .accessibilityAddTraits(active ? .isSelected : [])
                                .accessibilityIdentifier("queue-result-\(input.start + hit.position + 1)")
                        }
                    }.padding(television ? 30 : 4)
                }
            }
            Spacer(minLength: 0)
        }
        .padding(television ? 48 : 20)
        .listeningSheetSurface()
        .task(id: input) {
            guard !input.query.isEmpty else { hits = []; loaded = nil; return }
            do {
                try await Task.sleep(nanoseconds: 150_000_000)
                let result = try await searchQueue(input.tracks, query: input.query, windowStart: input.start)
                try Task.checkCancellation()
                hits = result
                loaded = input
            } catch { /* Replaced by a new query or queue. */ }
        }
        #if os(tvOS)
        .onAppear { inputFocused = true }
        .onChange(of: player.hasMoreSongs) { more in
            if requestedPage && !more {
                inputFocused = true
                requestedPage = false
            }
        }
        .onExitCommand { dismiss() }
        .onPlayPauseCommand { player.playPausePressed() }
        #endif
    }

    @ViewBuilder private func pageControls(_ input: QueueQuery) -> some View {
        Text(language[.queueLoaded] + " · #\(input.start + 1)–\(input.start + input.tracks.count)")
            .font(.caption.monospacedDigit()).foregroundStyle(.secondary).fixedSize(horizontal: true, vertical: false)
        if online && player.hasMoreSongs {
            // Keep one remote focus target through loading and retry.
            let status = player.queueRefill
            let label: InterfaceLabel = status == .loading ? .loadingSongs :
                (status == .retry ? .retryLoadingSongs : .loadMoreSongs)
            Button(language[label]) { [origin = player.queueID] in
                guard origin == player.queueID, status != .loading else { return }
                requestedPage = true
                if status == .retry { player.retryRefill() }
                else { player.loadMoreSongs(origin: origin) }
            }
        }
    }
}
#endif
