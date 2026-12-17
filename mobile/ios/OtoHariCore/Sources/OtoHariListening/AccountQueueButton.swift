#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

extension QueueSnapshot {
    var accountSummary: String {
        let song = tracks[index]
        let seconds = offsetMs / 1000
        let time = String(seconds / 60) + ":" + String(format: "%02d", Int(seconds % 60))
        return "\(song.title) · \(song.artistName)\n\(index + 1) of \(tracks.count) · \(time)"
    }
}

/// The optional account route is read only on queue screens.
struct AccountQueueButton: View {
    let session: DroppedNeedle.LibrarySession
    @ObservedObject var player: LibraryPlayer
    let expired: () -> Void
    let loaded: () -> Void
    var label = "DN queue"
    @State private var observed: AccountQueue?
    @State private var open = false
    @State private var auto = false
    @State private var origin: UUID?
    @State private var pending: Task<Void, Never>?
    @State private var confirmation: Confirmation?
    @State private var message = ""
    @State private var stale = false

    private enum Confirmation {
        case load
        case save(QueueSnapshot)
        var title: String {
            switch self {
            case .load: return "Replace this device’s queue?"
            case .save: return "Replace the DN queue?"
            }
        }
    }

    var body: some View {
        HStack {
            if observed != nil {
                Button(label) { auto = player.sharedQueue != nil; open = true }.font(.caption)
            }
        }
        .task {
            if let active = player.sharedQueue { observed = active }
            do {
                let result = try await session.accountQueue()
                try Task.checkCancellation()
                observed = result ?? player.sharedQueue
            } catch DNError.signedOut {
                if !Task.isCancelled { expired() }
            } catch { /* Leave local queues available on servers without this route. */ }
        }
        .onChange(of: player.sharedQueue) { if let latest = $0 { observed = latest } }
        .sheet(isPresented: $open) {
            if let observed { controls(observed).listeningSheetSurface() }
        }
        .onDisappear { pending?.cancel(); pending = nil }
    }

    private func controls(_ remote: AccountQueue) -> some View {
        VStack(alignment: .leading, spacing: television ? 32 : 16) {
            HStack {
                Text("Shared play queue").font(.headline).foregroundStyle(.tint)
                Spacer()
                Button("Close") { open = false }.disabled(pending != nil)
            }
            ScrollView {
                VStack(alignment: .leading, spacing: television ? 32 : 16) {
                    if pending != nil { ProgressView() }
                    if !message.isEmpty { Text(message).foregroundStyle(.tint) }
                    Text(remote.snapshot?.accountSummary ?? "No playable songs saved on DN.")
                    Text("Save your place or pick up where another device left off.").foregroundStyle(.secondary)
                    if player.sharedQueue != nil {
                        Button("Stop sharing on pause") { player.shareOnPause(); auto = false }
                    } else {
                        if player.sharingStopped { Text("Sharing stopped. Refresh to check the DN queue.") }
                        Toggle("Share on pause", isOn: $auto)
                        Text("After loading or saving, update DN each time you pause until you change queues or close the app.").font(.caption)
                    }
                    if !stale {
                        if remote.snapshot != nil { Button("Load paused") { confirmation = .load } }
                        Button("Save current to DN") {
                            guard let state = player.accountSnapshot() else {
                                message = "Choose a fully loaded queue of 1–500 songs outside radio."
                                return
                            }
                            origin = player.queueID
                            confirmation = .save(state)
                        }
                    }
                    Button("Refresh") {
                        run {
                            let latest = try await session.accountQueue()
                            try Task.checkCancellation()
                            if latest == nil { player.shareOnPause(); open = false }
                            if player.sharingStopped { player.shareOnPause() }
                            observed = latest
                            stale = false
                        }
                    }
                }.frame(maxWidth: .infinity, alignment: .leading).padding(television ? 36 : 4)
            }.disabled(pending != nil)
        }
        .padding(television ? 56 : 20)
        .interactiveDismissDisabled(pending != nil)
        .confirmationDialog(confirmation?.title ?? "", isPresented: Binding(
            get: { confirmation != nil }, set: { if !$0 { confirmation = nil } }
        ), titleVisibility: .visible, presenting: confirmation) { action in
            switch action {
            case .load:
                Button("Load paused") {
                    run {
                        try await player.resumeAccountQueue(remote, session: session)
                        if auto { player.shareOnPause(remote) }
                        open = false
                        loaded()
                    }
                }
            case .save(let draft):
                Button("Save to DN") {
                    run {
                        guard origin == player.queueID else { throw AccountQueueError.changed }
                        player.shareOnPause()
                        let latest = try await session.saveAccountQueue(remote, source: draft)
                        try Task.checkCancellation()
                        if auto && origin == player.queueID { player.shareOnPause(latest) }
                        observed = latest
                        message = "Saved to DN."
                    }
                }
            }
            Button("Cancel", role: .cancel) {}
        } message: { action in
            switch action {
            case .load:
                Text("Playback will pause. Other players won’t change.")
            case .save(let draft):
                Text(draft.accountSummary + "\nSaves this order and position for your other players. DN may omit unavailable songs. Named queues stay on this device.")
            }
        }
    }

    private func run(_ action: @escaping @MainActor () async throws -> Void) {
        guard pending == nil else { return }
        message = ""
        pending = Task { @MainActor in
            defer { pending = nil }
            do { try await action() }
            catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch AccountQueueError.changed {
                stale = true
                message = "The queue changed. Refresh and check it again."
            } catch {
                if Task.isCancelled { return }
                stale = true
                message = "Couldn’t verify the DN queue. Refresh before trying again."
            }
        }
    }
}
#endif
