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
    @Environment(\.listeningColors) private var colors
    #if os(iOS)
    @Environment(\.verticalSizeClass) private var verticalSize
    @Environment(\.dynamicTypeSize) private var textSize
    #endif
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
        VStack(alignment: .leading, spacing: television ? 28 : 14) {
            #if os(iOS)
            // In short windows and at large type the keyboard can leave less
            // room than the heading and pager alone. Keep one scroll owner.
            let scrollHeader = verticalSize == .compact || textSize.isAccessibilitySize
            if !scrollHeader { phoneHeader }
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    if scrollHeader { phoneHeader }
                    searchPanel(input, partial: partial)
                    results(input, current: current, partial: partial)
                }
                .padding(.bottom, 16)
            }
            .scrollDismissesKeyboard(.interactively)
            .accessibilityIdentifier("queue-find-scroll")
            #else
            HStack {
                Text(language[.findInQueue]).font(.title2.bold()).foregroundStyle(colors.heading)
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
            results(input, current: current, partial: partial)
            Spacer(minLength: 0)
            #endif
        }
        #if os(iOS)
        .padding(.horizontal, 16)
        .padding(.top, verticalSize == .compact ? 8 : 20)
        #else
        .padding(48)
        #endif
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

    @ViewBuilder private func results(_ input: QueueQuery, current: Int, partial: Bool) -> some View {
        let tracks = input.tracks
        if input.query.isEmpty {
            #if os(iOS)
            StoragePanel {
                Text(language[saved == nil ? .queueJumpHint : .queueStartHint])
                    .font(.subheadline)
                    .foregroundStyle(colors.muted)
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 8) { quickJumpButtons(tracks: tracks, current: current, start: input.start) }
                    VStack(alignment: .leading, spacing: 8) { quickJumpButtons(tracks: tracks, current: current, start: input.start) }
                }
            }
            .overlay(RoundedRectangle(cornerRadius: 13).stroke(colors.line.opacity(0.5), lineWidth: 1))
            #else
            Text(language[saved == nil ? .queueJumpHint : .queueStartHint]).font(.caption).foregroundStyle(colors.muted)
            HStack { quickJumpButtons(tracks: tracks, current: current, start: input.start) }
            #endif
        } else if loaded != input {
            #if os(iOS)
            StoragePanel {
                HStack(spacing: 10) {
                    ProgressView()
                    Text(language[.queueSearching]).font(.subheadline).foregroundStyle(colors.muted)
                }
            }
            .overlay(RoundedRectangle(cornerRadius: 13).stroke(colors.line.opacity(0.5), lineWidth: 1))
            #else
            ProgressView(language[.queueSearching])
            #endif
        } else if hits.isEmpty {
            #if os(iOS)
            StoragePanel {
                Text(language[partial ? .queueNoLoadedMatch : .queueNoMatch])
                    .font(.subheadline)
                    .foregroundStyle(colors.muted)
            }
            .overlay(RoundedRectangle(cornerRadius: 13).stroke(colors.line.opacity(0.5), lineWidth: 1))
            #else
            Text(language[partial ? .queueNoLoadedMatch : .queueNoMatch]).foregroundStyle(colors.muted)
            #endif
        } else {
            #if os(iOS)
            LazyVStack(spacing: 0) {
                ForEach(hits, id: \.position) { hit in
                    phoneResult(hit, input: input, current: current)
                        .overlay(alignment: .top) {
                            if hit.position != hits.first?.position { Divider().overlay(colors.line.opacity(0.45)) }
                        }
                }
            }
            .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
            .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line.opacity(0.5), lineWidth: 1))
            #else
            ScrollView {
                LazyVStack(spacing: 26) {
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
                }.padding(30)
            }
            #endif
        }
    }

    #if os(iOS)
    private func phoneResult(_ hit: QueueHit, input: QueueQuery, current: Int) -> some View {
        let song = input.tracks[hit.position]
        let layout = textSize.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4)) :
            AnyLayout(HStackLayout(spacing: 12))
        let active = hit.position == current
        let spoken = QueueAccessibility(song, index: hit.position, start: input.start, language: language,
                                        marker: active ? (saved == nil ? .nowPlaying : .queueResume) : nil)
        return Button { select(hit) } label: {
            layout {
                Text(String(input.start + hit.position + 1))
                    .font(.caption.monospacedDigit())
                    .foregroundStyle(active ? colors.accent : colors.muted)
                    .frame(minWidth: 28, alignment: .trailing)
                VStack(alignment: .leading, spacing: 2) {
                    Text(song.title)
                        .font(.body.weight(active ? .semibold : .medium))
                        .foregroundStyle(active ? colors.accent : colors.text)
                    Text(song.artistName)
                        .font(.caption)
                        .foregroundStyle(colors.muted)
                }
                .lineLimit(textSize.isAccessibilitySize ? 2 : 1)
                .frame(maxWidth: .infinity, alignment: .leading)
                if active {
                    Image(systemName: saved == nil ? "waveform" : "bookmark.fill")
                        .foregroundStyle(colors.accent)
                }
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 8)
            .frame(minHeight: 48)
            .background(active ? colors.accent.opacity(0.10) : Color.clear)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text(spoken.label))
        .accessibilityValue(Text(spoken.value))
        .accessibilityAddTraits(active ? .isSelected : [])
        .accessibilityIdentifier("queue-result-\(input.start + hit.position + 1)")
    }

    private var phoneHeader: some View {
        HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 2) {
                if verticalSize != .compact {
                    Text(language[saved == nil ? .playQueue : .savedQueues].uppercased())
                        .font(.caption.weight(.semibold))
                        .tracking(0.7)
                        .foregroundStyle(colors.muted)
                }
                Text(language[.findInQueue])
                    .font(.title2.bold())
                    .foregroundStyle(colors.heading)
                    .accessibilityAddTraits(.isHeader)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            SubpageIconButton(label: language[.close], icon: "x") { dismiss() }
                .accessibilityIdentifier("queue-find-close")
        }
    }

    private func searchPanel(_ input: QueueQuery, partial: Bool) -> some View {
        StoragePanel {
            HStack(spacing: 10) {
                Image(systemName: "magnifyingglass")
                    .font(.subheadline)
                    .foregroundStyle(colors.muted)
                    .accessibilityHidden(true)
                TextField(language[.queuePrompt], text: $query)
                    .textFieldStyle(.plain)
                    .foregroundStyle(colors.text)
                    .tint(colors.accent)
                    .focused($inputFocused)
                    .submitLabel(.search)
                    .onSubmit { inputFocused = false }
                    .accessibilityIdentifier("queue-search")
                    .onChange(of: query) { value in
                        if value.count > 160 { query = String(value.prefix(160)) }
                    }
                if !query.isEmpty {
                    Button { query = "" } label: {
                        Image(systemName: "xmark.circle.fill")
                            .foregroundStyle(colors.muted)
                            .frame(width: 44, height: 44)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(Text(language[.clearSearch]))
                }
            }
            .padding(.horizontal, 12)
            .frame(minHeight: 46)
            .background(colors.phoneRaised, in: RoundedRectangle(cornerRadius: 11))
            .overlay(RoundedRectangle(cornerRadius: 11).stroke(colors.line.opacity(0.5), lineWidth: 1))
            if partial && !input.tracks.isEmpty {
                Divider().overlay(colors.line.opacity(0.45))
                ViewThatFits(in: .horizontal) {
                    HStack { pageControls(input) }
                    VStack(alignment: .leading) { pageControls(input) }
                }
            }
        }
        .overlay(RoundedRectangle(cornerRadius: 13).stroke(colors.line.opacity(0.5), lineWidth: 1))
    }
    #endif

    @ViewBuilder private func quickJumpButtons(tracks: [Track], current: Int, start: Int) -> some View {
        if let first = tracks.first {
            Button(language[.queueFirst]) { select(QueueHit(0, first, windowStart: start)) }.listeningSecondary()
        }
        if tracks.indices.contains(current) {
            Button(language[saved == nil ? .queuePlaying : .queueResume]) {
                select(QueueHit(current, tracks[current], windowStart: start))
            }.listeningSecondary()
        }
        if let last = tracks.last {
            Button(language[.queueLast]) { select(QueueHit(tracks.count - 1, last, windowStart: start)) }.listeningSecondary()
        }
    }

    @ViewBuilder private func pageControls(_ input: QueueQuery) -> some View {
        Text(language[.queueLoaded] + " · #\(input.start + 1)–\(input.start + input.tracks.count)")
            .font(.caption.monospacedDigit()).foregroundStyle(colors.muted)
            .fixedSize(horizontal: television, vertical: !television)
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
            #if os(iOS)
            .listeningSecondary()
            #endif
        }
    }
}
#endif
