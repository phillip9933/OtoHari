#if os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

/// Collection reads can span many pages. Resolve the confirmed snapshot in order
/// and discard it if the category changes or a later playback request supersedes it.
struct PhoneCategoryCommands<Shuffle: View, Filter: View, Options: View>: View {
    let session: DroppedNeedle.LibrarySession
    let player: LibraryPlayer
    let layout: HomeLayout
    let title: String
    let picks: [Pick]
    let tracks: [Track]
    let next: QueueContinuation?
    let expired: () -> Void
    let cancelShuffle: () -> Void
    @ViewBuilder let shuffle: () -> Shuffle
    @ViewBuilder let filter: () -> Filter
    @ViewBuilder let options: () -> Options

    private enum Command: String { case play = "Play", shuffle = "Shuffle", next = "Play next", end = "Add to queue" }
    private struct Batch: Identifiable {
        let id = UUID()
        let command: Command
        let selection: CollectionSelection
    }
    @State private var confirmation: Batch?
    @State private var loading: Batch?
    @State private var issue: String?
    @Environment(\.listeningColors) private var colors

    private func choose(_ command: Command) {
        issue = nil
        if tracks.isEmpty {
            guard var draft = CollectionSelection(picks) else { return }
            draft.all()
            confirmation = Batch(command: command, selection: draft)
        } else {
            cancelShuffle()
            apply(command, tracks, next: next)
        }
    }

    private func apply(_ command: Command, _ songs: [Track], next: QueueContinuation? = nil) {
        switch command {
        case .play: player.play(songs, at: 0, session: session, next: next)
        case .shuffle: player.playShuffled(songs, session: session)
        case .next: player.enqueue(songs, placement: .next, session: session)
        case .end: player.enqueue(songs, placement: .end, session: session)
        }
    }

    @MainActor private func prepare(_ batch: Batch) async {
        let request = batch.command == .play || batch.command == .shuffle ? player.requestPlay() : nil
        defer { if loading?.id == batch.id { loading = nil } }
        do {
            let songs = try await batch.selection.review(session, layout: layout).rows
            try Task.checkCancellation()
            guard loading?.id == batch.id else { return }
            if let request, !player.acceptPlay(request) { return }
            apply(batch.command, songs)
        } catch {
            guard !Task.isCancelled, loading?.id == batch.id else { return }
            switch error {
            case DNError.signedOut: expired()
            case CollectionIssue.empty(let title): issue = "No playable tracks in “\(title)”."
            case CollectionIssue.limit, is SmartLimit: issue = "Too much music. Choose fewer items."
            default: issue = "Couldn’t load the tracks. Try again."
            }
        }
    }

    var body: some View {
        let empty = tracks.isEmpty && !picks.contains { $0.pin.selectableCollection }
        VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 8) {
                PlaylistPlayButton { choose(.play) }.disabled(empty)
                Spacer(minLength: 0)
                if tracks.isEmpty {
                    PhoneAlbumButton(label: "Shuffle", icon: "shuffle") { choose(.shuffle) }.disabled(empty)
                } else { shuffle() }
                filter()
                Menu {
                    Section(title) {
                        Button { choose(.next) } label: { Label("Play next", systemImage: "text.insert") }.disabled(empty)
                        Button { choose(.end) } label: { Label("Add to queue", systemImage: "text.append") }.disabled(empty)
                        options()
                    }
                } label: {
                    AppGlyph(name: "ellipsis_vertical").frame(width: 20, height: 20)
                        .frame(width: 44, height: 44).contentShape(Rectangle())
                }.accessibilityLabel("More options")
            }.disabled(loading != nil)
            if loading != nil {
                HStack {
                    ProgressView("Preparing tracks…")
                    Spacer()
                    Button("Cancel") { loading = nil }.frame(minHeight: 44)
                }
            }
            if let issue { Text(issue).foregroundStyle(colors.text) }
        }
        .confirmationDialog(confirmation?.command.rawValue ?? title,
            isPresented: Binding(get: { confirmation != nil }, set: { if !$0 { confirmation = nil } }),
            titleVisibility: .visible, presenting: confirmation) { batch in
            Button(batch.command.rawValue) { cancelShuffle(); loading = batch }
            Button("Cancel", role: .cancel) {}
        } message: { batch in
            Text("Use all tracks from the loaded items (\(batch.selection.count))? Repeated tracks are kept.")
        }
        .task(id: loading?.id) { if let loading { await prepare(loading) } }
    }
}
#endif
