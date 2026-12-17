#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

struct TrackPicker: View {
    let session: DroppedNeedle.LibrarySession
    let player: LibraryPlayer
    @Binding var draft: TrackSelection
    let add: ([Track]) -> Void
    var cancel: (() -> Void)? = nil
    let close: () -> Void
    @State private var actions = false

    var body: some View {
        VStack(spacing: television ? 20 : 10) {
            HStack {
                Button(actions || cancel != nil ? "Back" : "Cancel", action: back)
                Spacer()
                Text("\(draft.count) of \(draft.rows.count) loaded").foregroundStyle(.tint)
            }
            if actions {
                options(draft.selected())
            } else {
                CheckRows(entries: draft.rows, count: draft.count, contains: { draft.contains($0) },
                          toggle: { draft.toggle($0) }, title: { $0.title },
                          subtitle: { [$0.artistName, $0.albumTitle].filter { !$0.isEmpty }.joined(separator: " · ") },
                          all: { draft.all() }, clear: { draft.clear() },
                          action: "Actions", next: { actions = true })
            }
        }
        .font(.caption)
        #if os(tvOS)
        .onExitCommand(perform: back)
        #else
        .listeningSecondary()
        #endif
    }

    private func back() {
        if actions { actions = false } else { (cancel ?? close)() }
    }

    private func options(_ tracks: [Track]) -> some View {
        ScrollView {
            VStack(spacing: television ? 28 : 12) {
                Button("Play") { player.play(tracks, at: 0, session: session); close() }
                Button("Shuffle") { player.playShuffled(tracks, session: session); close() }
                #if os(tvOS)
                TelevisionQueueActions(player: player, tracks: tracks, close: close)
                #else
                Button("Play next") { player.enqueue(tracks, placement: .next, session: session); close() }
                Button("Add to Up Next") { player.enqueue(tracks, placement: .upNext, session: session); close() }
                Button("Add to queue") { player.enqueue(tracks, placement: .end, session: session); close() }
                #endif
                if !session.offlineOnly { Button("Add to playlist") { add(tracks) } }
                if let store = player.downloads { DownloadControl(store: store, tracks: tracks) }
            }.padding(television ? 30 : 4)
        }
    }
}

private struct CheckRows<Item>: View {
    let entries: [Item]
    let count: Int
    let contains: (Int) -> Bool
    let toggle: (Int) -> Void
    let title, subtitle: (Item) -> String
    let all, clear: () -> Void
    let action: String
    let next: () -> Void
    @FocusState private var focus: Int?

    var body: some View {
        #if os(tvOS)
        HStack(alignment: .top, spacing: 36) {
            rows
            VStack(spacing: 26) { choices }.frame(maxHeight: .infinity, alignment: .top).focusSection()
        }
        #else
        VStack {
            rows
            ViewThatFits {
                HStack { choices }
                VStack { choices }
            }
        }
        #endif
    }

    private var choices: some View {
        Group {
            Button("Select all", action: all)
            Button("Clear", action: clear)
            Button(action, action: next).disabled(count == 0)
        }
    }

    private var rows: some View {
        ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(spacing: television ? 22 : 6) {
                    ForEach(entries.indices, id: \.self) { i in
                        row(i).focused($focus, equals: i).id(i)
                    }
                }.padding(television ? 30 : 4)
            }
            .onAppear {
                if let index = entries.indices.first(where: contains) ?? (television ? entries.indices.first : nil) {
                    proxy.scrollTo(index, anchor: .center)
                    if television { focus = index }
                }
            }
        }
    }

    private func row(_ i: Int) -> some View {
        let picked = contains(i)
        return Button { toggle(i) } label: {
            HStack {
                Image(systemName: picked ? "checkmark.circle.fill" : "circle").accessibilityHidden(true)
                VStack(alignment: .leading) {
                    Text(title(entries[i])).font(.headline).lineLimit(1)
                    Text(subtitle(entries[i])).lineLimit(1).opacity(0.8)
                }
                Spacer()
                Text("\(i + 1)").monospacedDigit()
            }.frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
        }
        .accessibilityAddTraits(picked ? .isSelected : [])
    }
}

struct CollectionPicker: View {
    let session: DroppedNeedle.LibrarySession
    let player: LibraryPlayer
    let layout: HomeLayout
    @Binding var draft: CollectionSelection
    let expired: () -> Void
    let add: ([Track]) -> Void
    let close: () -> Void
    @State private var review: TrackSelection?
    @State private var pending = false
    @State private var message: String?

    var body: some View {
        if let tracks = Binding($review) {
            TrackPicker(session: session, player: player, draft: tracks, add: add, cancel: { review = nil }, close: close)
        } else {
            VStack(spacing: television ? 20 : 10) {
                HStack {
                    Button("Cancel", action: back)
                    Spacer()
                    Text("\(draft.count) of \(draft.rows.count) loaded").foregroundStyle(.tint)
                }
                if pending {
                    ProgressView("Preparing selected music…").task { await load() }
                } else {
                    Text(message ?? "Tracks follow the order you select. Repeated songs are kept.").foregroundStyle(.secondary)
                    CheckRows(entries: draft.rows, count: draft.count, contains: { draft.contains($0) },
                              toggle: { draft.toggle($0); message = nil }, title: { $0.title },
                              subtitle: { [$0.label, $0.detail].filter { !$0.isEmpty }.joined(separator: " · ") },
                              all: { draft.all(); message = nil }, clear: { draft.clear(); message = nil },
                              action: "Review tracks", next: { message = nil; pending = true })
                }
            }
            .font(.caption)
            #if os(tvOS)
            .onExitCommand(perform: back)
            #else
            .listeningSecondary()
            #endif
        }
    }

    private func back() {
        if pending { pending = false } else { close() }
    }

    @MainActor private func load() async {
        do {
            let tracks = try await draft.review(session, layout: layout)
            guard !Task.isCancelled, pending else { return }
            review = tracks
        } catch {
            guard !Task.isCancelled, pending else { return }
            switch error {
            case DNError.signedOut: expired()
            case CollectionIssue.empty(let title): message = "No playable library tracks in “\(title)”."
            case CollectionIssue.limit: message = "Too much music. Choose fewer items."
            case is SmartLimit: message = "A smart playlist has too many matches. Narrow its rules."
            default: message = "Couldn’t load the selection. Try again."
            }
        }
        pending = false
    }
}
#endif
