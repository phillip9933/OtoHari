#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

extension LibraryPlayer {
    // A guest cannot modify the host's queue or audition clips over a Jam.
    var allowsSuggestions: Bool { stationStatus == nil && listeningAlong == nil }
}

struct SuggestionList: View {
    let session: DroppedNeedle.LibrarySession
    @ObservedObject var player: LibraryPlayer
    let expired: () -> Void
    let close: () -> Void

    @Environment(\.appLanguage) private var language
    #if os(iOS)
    @Environment(\.verticalSizeClass) private var verticalSize
    @Environment(\.dynamicTypeSize) private var textSize
    private var compact: Bool { verticalSize == .compact || textSize.isAccessibilitySize }
    #else
    private var compact: Bool { false }
    #endif
    @State private var revision = 0
    @State private var suggestions: QueueSuggestions?
    @State private var available = [Track]()
    @State private var failed = false
    @State private var receipt = ""
    @State private var selected: String?
    @State private var returnIndex: Int?
    private enum Focus: Hashable { case refresh, song(String) }
    @FocusState private var focused: Focus?

    private struct Request: Equatable {
        let origin: UUID
        let revision: Int
        let active: Bool
        let online: Bool
    }

    private var online: Bool {
        !session.offlineOnly && !player.preferences.offlineOnly && player.downloads?.online != false
    }

    private var hint: some View {
        Text(language[.suggestionHint]).font(.subheadline).foregroundStyle(.secondary)
    }

    var body: some View {
        let request = Request(origin: player.queueID, revision: revision,
                              active: player.current != nil && player.allowsSuggestions && !player.queue.isEmpty, online: online)
        VStack(alignment: .leading, spacing: television ? 26 : 12) {
            HStack {
                #if os(iOS)
                PhoneAlbumButton(label: language[.back], icon: "chevron_left", action: close)
                // A confirmation should stay visible even after adding a song far down the list.
                VStack(alignment: .leading, spacing: 2) {
                    Text(language[.similarTracks]).font(.title2.bold()).foregroundStyle(.tint)
                        .lineLimit(compact ? 1 : nil).accessibilityAddTraits(.isHeader)
                    if compact && !receipt.isEmpty {
                        Text(receipt).font(.caption).foregroundStyle(.tint).lineLimit(1)
                    }
                }
                Spacer()
                if !online || failed { Button(language[.retry]) { revision += 1 } }
                else if online && suggestions != nil {
                    PhoneAlbumButton(label: language[.refreshSuggestions], icon: "refresh_cw") { revision += 1 }
                }
                #else
                Button(language[.back], action: close)
                Text(language[.queueSuggestions]).font(.headline).foregroundStyle(.tint)
                Spacer()
                if !online || suggestions != nil || failed {
                    Button(!online || failed ? language[.retry] : language[.refresh]) { revision += 1 }.focused($focused, equals: .refresh)
                }
                #endif
            }
            if !compact {
                if online && !failed && !available.isEmpty { hint }
                if !receipt.isEmpty { Text(receipt).foregroundStyle(.tint).lineLimit(2) }
            }
            if !online {
                Text(language[.suggestionsOffline]).foregroundStyle(.secondary)
            } else if failed {
                Text(language[.autoplayFailed])
            } else if suggestions == nil {
                ProgressView()
            } else if player.radioStatus == .finding {
                Text(language[.addingSuggestions])
            } else if available.isEmpty {
                Text(language[.suggestionsEmpty]).foregroundStyle(.secondary)
            } else {
                ScrollViewReader { proxy in
                    ScrollView {
                        LazyVStack(spacing: television ? 30 : 12) {
                            if compact { hint.frame(maxWidth: .infinity, alignment: .leading) }
                            ForEach(available) { song in
                                HStack(spacing: television ? 32 : 8) {
                                    choice(song, origin: request.origin)
                                        .focused($focused, equals: .song(song.id))
                                    if player.listeningAlong == nil {
                                        MixSampleButton(session: session, player: player,
                                                        sample: session.suggestionPreview(song), expired: expired, onCard: true)
                                            .frame(width: television ? 230 : 48)
                                    }
                                }
                            }
                        }.padding(television ? 28 : 4)
                    }
                    #if os(iOS)
                    .accessibilityIdentifier("queue-suggestions-scroll")
                    #endif
                    .task(id: returnIndex) {
                        guard let index = returnIndex, !available.isEmpty else { return }
                        let id = available[min(index, available.count - 1)].id
                        proxy.scrollTo(id)
                        await Task.yield()
                        guard !Task.isCancelled else { return }
                        focused = .song(id)
                        returnIndex = nil
                    }
                }
            }
            Spacer(minLength: 0)
        }
        .task(id: request) {
            guard request.active else { close(); return }
            selected = nil
            returnIndex = nil
            suggestions = nil
            available = []
            receipt = ""
            failed = false
            guard request.online else { return }
            do {
                let list = QueueSuggestions(try await session.autoplay(player.queue))
                try Task.checkCancellation()
                guard request.origin == player.queueID else { return }
                suggestions = list
                available = list.available(in: player.queue)
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch { if !Task.isCancelled { failed = true } }
        }
        .onChange(of: player.queue) { songs in
            if let selected {
                returnIndex = available.firstIndex { $0.id == selected }
                self.selected = nil
            }
            available = suggestions?.available(in: songs) ?? []
            if available.isEmpty && returnIndex != nil {
                focused = .refresh
                returnIndex = nil
            }
        }
    }

    private func choice(_ song: Track, origin: UUID) -> some View {
        Button {
            if player.enqueueSuggestion(origin: origin, song: song) {
                if television { selected = song.id }
                receipt = language[.addedToUpNext] + " · " + song.title
            } else { receipt = language[.refreshChangedQueue] }
        } label: {
            HStack(spacing: television ? 24 : 12) {
                AlbumThumbnail(session: session, id: song.albumId, preferredCache: player.downloads)
                VStack(alignment: .leading) {
                    Text(song.title).bold()
                    Text([song.artistName, song.albumTitle].filter { !$0.isEmpty }.joined(separator: " · "))
                        .font(.caption).foregroundStyle(.secondary)
                }.lineLimit(1).frame(maxWidth: .infinity, alignment: .leading)
                Image(systemName: "plus")
            }
        }.accessibilityHint(Text(language[.addToUpNext]))
    }
}
#endif
