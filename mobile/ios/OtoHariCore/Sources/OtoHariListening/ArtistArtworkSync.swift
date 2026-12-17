#if os(iOS)
import SwiftUI
import OtoHariCore

struct ArtistArtworkSync: View {
    let session: DroppedNeedle.LibrarySession
    let cache: ViewedMedia
    let expired: () -> Void
    let refresh: () -> Void
    @State private var operation: UUID?
    @State private var status: String?
    @State private var counts: ArtistArtworkProgress?

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Button(operation == nil ? "Sync artist artwork" : "Stop artwork sync") {
                if operation != nil {
                    operation = nil
                    status = "Sync stopped."
                } else {
                    counts = nil
                    status = nil
                    operation = UUID()
                }
            }.frame(minHeight: 44)
            if operation != nil {
                if let counts {
                    ProgressView(value: Double(counts.checked), total: Double(max(1, counts.total))) {
                        Text("Checking artists · \(counts.checked) / \(counts.total)")
                    }
                } else {
                    ProgressView("Loading artists…")
                }
            } else if let status {
                Text(status).font(.subheadline).foregroundStyle(.secondary)
            }
        }
        .task(id: operation) {
            guard let id = operation else { return }
            await sync(id)
        }
        .onDisappear { operation = nil }
        .onChange(of: ObjectIdentifier(session.policy)) { _ in operation = nil; status = nil }
        .onChange(of: ObjectIdentifier(cache)) { _ in operation = nil; status = nil }
    }

    @MainActor private func sync(_ id: UUID) async {
        defer {
            if operation == id { operation = nil }
            refresh()
        }
        do {
            let result = try await session.syncArtistArtwork(cache: cache) { next in
                if !Task.isCancelled, operation == id { counts = next }
            }
            guard !Task.isCancelled, operation == id else { return }
            status = "Checked \(result.checked) artists. Updated \(result.updated) images."
        } catch {
            guard !Task.isCancelled, operation == id else { return }
            switch error {
            case DNError.signedOut: expired()
            case ArtistArtworkError.cacheDisabled: status = "Choose an artwork cache limit first."
            case ArtistArtworkError.cacheChanged: status = "Artwork settings changed. Start the sync again."
            case ArtistArtworkError.repeatedPage: status = "DN repeated an artwork page."
            case ArtistArtworkError.offline:
                status = "Connect to DN and turn off offline mode to sync artwork."
            case let failure as URLError where [.notConnectedToInternet, .networkConnectionLost].contains(failure.code):
                status = "Connect to DN and turn off offline mode to sync artwork."
            default: status = "Couldn’t sync artwork. Try again."
            }
        }
    }
}
#endif
