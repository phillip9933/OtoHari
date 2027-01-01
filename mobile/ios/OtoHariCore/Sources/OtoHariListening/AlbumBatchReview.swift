#if os(iOS)
import SwiftUI
import OtoHariCore

private extension AlbumBatch {
    var action: String {
        switch before {
        case .server: return needsApproval ? "Ask to add" : "Add to my library"
        case .yours: return "Remove from my library"
        case .waiting: return "Stop pending additions"
        case .missing: return "Unavailable"
        }
    }
}

struct AlbumBatchReview: View {
    let session: DroppedNeedle.LibrarySession
    let pins: [Pin]
    let expired: () -> Void
    let close: (Bool) -> Void
    @Environment(\.listeningColors) private var colors
    @State private var batches = [AlbumBatch]()
    @State private var active = 0
    @State private var submitting = false
    @State private var changed = false
    @State private var started = false
    @State private var message: String?
    @State private var undo: AlbumUndo?

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            HStack {
                Text("My library").font(.title2.bold())
                Spacer()
                if !submitting || message != nil {
                    Button(message == nil ? "Cancel" : "Done") { close(changed) }
                        .foregroundStyle(colors.accent).frame(minHeight: 44)
                }
            }
            if let message {
                Text(message)
                if let undo {
                    Button("Undo") { restore(undo) }.listeningSecondary()
                }
            } else if submitting || batches.isEmpty {
                ProgressView(submitting ? "Updating library…" : "Checking selected albums…")
            } else {
                let batch = batches[active]
                if batches.count > 1 {
                    Menu {
                        Picker("Action", selection: $active) {
                            ForEach(batches.indices, id: \.self) { index in Text(batches[index].action).tag(index) }
                        }
                    } label: {
                        Label(batch.action, systemImage: "chevron.down").frame(minHeight: 44)
                    }.foregroundStyle(colors.accent)
                }
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 14) {
                        Text("\(batch.rows.count) of \(batch.selected) selected").foregroundStyle(colors.accent)
                        Text(explanation(batch)).font(.subheadline)
                        ForEach(batch.rows) { row in
                            VStack(alignment: .leading, spacing: 3) {
                                Text(row.title).font(.headline)
                                if !row.artist.isEmpty { Text(row.artist).font(.subheadline).foregroundStyle(colors.muted) }
                                if let mine = row.mine, let total = row.tracks {
                                    Text("\(mine) of \(total) tracks in your library").foregroundStyle(colors.muted).font(.caption)
                                }
                                if row.partial, let tracks = row.tracks, let expected = row.expected {
                                    Text("Incomplete · \(tracks) of \(expected) tracks").foregroundStyle(colors.accent).font(.caption)
                                }
                            }
                        }
                    }.frame(maxWidth: .infinity, alignment: .leading)
                }.id(active)
                if batch.before == .server {
                    Button(batch.action) { submitting = true }.listeningPrimary()
                } else {
                    Button(batch.action, role: .destructive) { submitting = true }.frame(minHeight: 44)
                }
            }
            Spacer(minLength: 0)
        }
        .padding().foregroundStyle(colors.text).background(colors.canvas.ignoresSafeArea())
        .interactiveDismissDisabled(submitting || changed)
        .task(id: submitting) { await update() }
    }

    private func explanation(_ batch: AlbumBatch) -> String {
        switch batch.before {
        case .server:
            return "Incomplete albums may request missing tracks and use your request quota." +
                (batch.needsApproval ? " An administrator must approve additions." : "")
        case .waiting: return "Stops waiting for these albums. If approval arrives first, the album will be removed from your library. Files stay on the server."
        default: return "This also stops pending additions for these albums. Server files and downloads stay in place."
        }
    }

    @MainActor private func restore(_ receipt: AlbumUndo) {
        guard undo != nil else { return }
        undo = nil
        message = nil
        Task { @MainActor in
            do {
                try await session.restoreAlbums(receipt)
                message = "Restored to your library."
            } catch DNError.signedOut { expired() }
              catch { message = "Couldn’t confirm restoration. Check your library." }
        }
    }

    @MainActor private func update() async {
        do {
            guard pins.count <= 100 else { message = "Choose up to 100 albums at a time."; return }
            if !submitting {
                guard batches.isEmpty, message == nil else { return }
                let checked = try await session.reviewAlbums(pins)
                try Task.checkCancellation()
                active = 0
                batches = checked
                if batches.isEmpty { message = "None of these albums can be changed here." }
                return
            }
            guard !started, batches.indices.contains(active) else { return }
            started = true
            let batch = batches[active]
            let result = try await session.applyAlbums(batch)
            try Task.checkCancellation()
            changed = true
            undo = result.undo
            message = [("Removed", result.removalRequested), ("Added", result.added), ("Waiting for approval", result.waiting),
                       ("Unavailable", result.unavailable)]
                .filter { $0.1 > 0 }.map { "\($0.0) · \($0.1)" }.joined(separator: "\n")
        } catch is CancellationError {
            if started {
                changed = true
                message = "Couldn’t confirm changes. Check your library before trying again."
            }
        }
          catch DNError.signedOut { expired() }
          catch is RequestChanged { changed = true; message = "Your library changed. Review the selection again." }
          catch {
              changed = submitting
              message = submitting ? "Couldn’t confirm changes. Check your library before trying again."
                                   : "Couldn’t check the selected albums. Try again."
          }
    }
}
#endif
