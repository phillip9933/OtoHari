#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

/// Catalog rows stay outside the playable, selectable and downloadable album tracks.
struct MissingAlbumTracks: View {
    let session: DroppedNeedle.LibrarySession
    @ObservedObject var player: LibraryPlayer
    let pin: Pin
    let profile: AlbumProfile
    let library: [Track]
    let expired: () -> Void
    @State private var rows: [MissingAlbumTrack]?
    @State private var receipts = [String: String]()

    var body: some View {
        if !session.offlineOnly && !player.preferences.offlineOnly && player.downloads?.online != false &&
            player.listeningAlong == nil {
            VStack(alignment: .leading, spacing: television ? 24 : 10) {
                if let rows, !rows.isEmpty {
                    Divider()
                    Text("Missing tracks").font(.headline).foregroundStyle(.tint)
                        .accessibilityAddTraits(.isHeader)
                    ForEach(rows, id: \.song.number) { row in
                        HStack(spacing: television ? 24 : 10) {
                            Text(row.song.number).monospacedDigit().foregroundStyle(.secondary)
                            VStack(alignment: .leading, spacing: 4) {
                                Text(row.sample.title).lineLimit(2)
                                if !row.song.duration.isEmpty {
                                    Text(row.song.duration).font(.caption).foregroundStyle(.secondary)
                                }
                            }.frame(maxWidth: .infinity, alignment: .leading)
                            MixSampleButton(session: session, player: player, sample: row.sample, expired: expired,
                                            onCard: true).frame(width: television ? 220 : 44)
                            if let recording = row.sample.recording {
                                SongRequestButton(session: session, player: player, song: recording,
                                                 receipts: $receipts, expired: expired)
                            }
                        }
                    }
                }
            }.frame(maxWidth: .infinity, alignment: .leading)
            .task {
                guard rows == nil else { return }
                do {
                    let result = try await session.missingAlbumTracks(pin, profile: profile, library: library)
                    try Task.checkCancellation()
                    rows = result
                } catch DNError.signedOut { if !Task.isCancelled { expired() } }
                catch { /* Optional catalog metadata must never block the library. */ }
            }
        }
    }
}

struct SongRequestButton: View {
    let session: DroppedNeedle.LibrarySession
    let player: LibraryPlayer
    let song: CatalogRecording
    @Binding var receipts: [String: String]
    let expired: () -> Void
    @State private var confirm = false

    var body: some View {
        if let receipt = receipts[song.id] {
            Text(receipt).font(.caption).foregroundStyle(.tint)
        } else if song.canRequest {
            Button("Request song") { confirm = true }
                .accessibilityLabel("Request song “" + song.title + "”")
                .confirmationDialog("Request song?", isPresented: $confirm, titleVisibility: .visible) {
                    Button("Request", action: request)
                    Button("Cancel", role: .cancel) {}
                } message: {
                    Text("Request “" + song.title + "” by " + song.artist + " on your DN server?")
                }
        }
    }

    private func request() {
        guard receipts[song.id] == nil, !session.offlineOnly, !player.preferences.offlineOnly,
              player.downloads?.online != false, player.listeningAlong == nil else { return }
        receipts[song.id] = "Requesting…"
        Task { @MainActor in
            do { receipts[song.id] = try await session.requestRecording(song) }
            catch DNError.signedOut { expired() }
            catch { receipts[song.id] = "Couldn’t confirm. Check Requests before trying again." }
        }
    }
}
#endif
