#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariHome
import OtoHariPlayback

struct FilteredShelf: View {
    let session: DroppedNeedle.LibrarySession
    let model: HomeModel
    let player: LibraryPlayer
    let section: FilteredSection
    let home: Bool
    let revision: Int
    let focus: String?
    let restored: () -> Void
    let expired: () -> Void
    let browse: () -> Void
    let songActions: ShelfSongActions
    let open: (Pin, [Pin]) -> Void

    @FocusState private var headingFocused: Bool
    @State private var sample: FilterSample?
    @State private var failed = false
    @State private var retry = 0
    @State private var historyRevision = 0
    @State private var error = false
    @State private var pending: Task<Void, Never>?

    @State private var loaded: Request?
    private struct Request: Equatable {
        let home: Bool
        let section: FilteredSection
        let revision, retry, history: Int
    }

    var body: some View {
        let request = Request(home: home, section: section, revision: revision, retry: retry,
                              history: section.rules.usesPlayHistory ? historyRevision : 0)
        VStack(alignment: .leading, spacing: television ? 20 : 12) {
            Button(action: browse) {
                HStack { Text(section.name); Image(systemName: "chevron.right") }.font(.headline).frame(minHeight: 44)
            }
            .focused($headingFocused)
            .task(id: focus) {
                guard focus == section.key else { return }
                await Task.yield()
                guard !Task.isCancelled else { return }
                if television { headingFocused = true }
                restored()
            }
            if let display = section.slot(home)?.style(section.kind, tv: television), display.preview {
                if failed { Button("Retry " + section.name) { retry += 1 } }
                if let sample {
                    if sample.picks.isEmpty { Text("No matches.").foregroundStyle(.secondary) }
                    if error { Text("Couldn’t start playback. Open the section to refresh.").foregroundStyle(.secondary) }
                    if pending != nil { ProgressView("Preparing playback…") }
                    ShelfPreview(session: session, model: model, display: display, picks: sample.picks,
                                 restoreID: focus == section.key ? nil : focus, restored: restored, songActions: songActions) { index in
                        let pin = sample.picks[index].pin
                        if pin.kind == .track { play(sample, index) }
                        else { open(pin, sample.picks.map(\.pin)) }
                    }
                } else if !failed { ProgressView("Loading…") }
            }
        }
        .font(.caption)
        .onReceive(player.$historyRevision) { historyRevision = $0 }
        .task(id: request) {
            guard loaded != request else { return }
            // Keep a usable sample during refresh, never across a filter edit.
            if loaded?.section != section || loaded?.home != home {
                sample = nil
                loaded = nil
            }
            // A confirmed play can refresh the shelf while the listener starts another song.
            if loaded?.history == request.history || loaded == nil {
                pending?.cancel()
                pending = nil
            }
            failed = false
            error = false
            do {
                let result = try await session.filterSample(section, onHome: home, tv: television)
                try Task.checkCancellation()
                sample = result
                loaded = request
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch { if !Task.isCancelled { failed = true } }
        }
        .onDisappear { pending?.cancel(); pending = nil }
    }

    private func play(_ sample: FilterSample, _ index: Int) {
        pending?.cancel()
        error = false
        let request = player.requestPlay()
        pending = Task { @MainActor in
            defer { if !Task.isCancelled { pending = nil } }
            do {
                let (songs, start, next) = try await sample.playback(session, index: index)
                try Task.checkCancellation()
                if player.acceptPlay(request) { player.play(songs, at: start, session: session, next: next) }
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch { if !Task.isCancelled { self.error = true } }
        }
    }
}
#endif
