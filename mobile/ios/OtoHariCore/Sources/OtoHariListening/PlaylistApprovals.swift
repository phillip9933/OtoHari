#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore

struct PlaylistApprovals: View {
    let session: DroppedNeedle.LibrarySession
    let notice: String?
    let expired: () -> Void
    let confirm: (RequestDecision) -> Void
    let close: () -> Void

    @State private var refresh = 0
    @State private var failed = false
    @State private var cards: [PlaylistApproval]?
    @State private var selected: PlaylistApproval?
    @State private var excluded = Set<String>()

    private func back() {
        if selected == nil { close() }
        else { selected = nil; excluded = [] }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 24 : 14) {
            HStack {
                Button("Back", action: back)
                Text(selected?.title ?? "Playlist approvals").font(.headline).foregroundStyle(.tint).lineLimit(2)
                Spacer()
                if selected == nil { Button("Refresh") { cards = nil; refresh += 1 } }
            }
            if let notice { Text(notice).font(.caption) }
            if failed { Text("Couldn’t load playlist approvals. Check your account or server version.") }
            else if let selected { selection(selected) }
            else if let cards {
                if cards.isEmpty { Text("No playlists awaiting approval.") }
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: television ? 26 : 12) {
                        ForEach(cards) { card in
                            Text(card.title).font(.headline)
                            Text("Requested by \(card.requester) · Albums \(card.albums.count)").foregroundStyle(.secondary)
                            Button("Review albums") { selected = card }
                            Divider()
                        }
                    }.padding(television ? 30 : 6)
                }
            } else { ProgressView() }
            Spacer(minLength: 0)
        }
        #if os(tvOS)
        .onExitCommand(perform: back)
        #endif
        .task(id: refresh) {
            failed = false
            do {
                let list = try await session.playlistApprovals()
                try Task.checkCancellation()
                cards = list
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch { if !Task.isCancelled { failed = true } }
        }
    }

    @ViewBuilder private func selection(_ card: PlaylistApproval) -> some View {
        let count = card.albums.count - excluded.count
        Text("Requested by \(card.requester) · Unselected albums will be declined.").foregroundStyle(.secondary)
        ScrollView {
            LazyVStack(alignment: .leading, spacing: television ? 26 : 12) {
                ForEach(card.albums) { album in
                    let include = !excluded.contains(album.id)
                    VStack(alignment: .leading, spacing: 8) {
                        Text(album.title).font(.headline)
                        Text(album.artist + (album.songs.map { " · Songs \($0)" } ?? "")).foregroundStyle(.secondary)
                        Button(include ? "✓ Included" : "Excluded") {
                            if include { excluded.insert(album.id) } else { excluded.remove(album.id) }
                        }
                    }
                    Divider()
                }
            }.padding(television ? 30 : 6)
        }
        HStack {
            Button(count == 0 ? "Select all" : "Select none") {
                excluded = count == 0 ? [] : Set(card.albums.map(\.id))
            }
            let label = count == 0 ? "Decline all" : "Approve \(count)"
            Button(label) {
                let approved = Set(card.albums.map(\.id)).subtracting(excluded)
                let summary = "\(card.title) · \(card.requester)\n\nApprove \(count) and decline \(excluded.count)?"
                confirm(RequestDecision(label: label, explanation: summary) {
                    try await session.decidePlaylist(card, approved: approved)
                })
            }
        }
    }
}
#endif
