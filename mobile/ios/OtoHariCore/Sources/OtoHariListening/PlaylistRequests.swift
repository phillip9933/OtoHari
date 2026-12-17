#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore

struct PlaylistRequests: View {
    let session: DroppedNeedle.LibrarySession
    let pin: Pin
    let expired: () -> Void
    let close: () -> Void

    @State private var review: MissingPlaylistReview?
    @State private var confirm: PlaylistAsk?
    @State private var retry: PlaylistAsk?
    @State private var pending: Task<Void, Never>?
    @State private var message: String?
    @FocusState private var backFocused: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 24 : 12) {
            HStack {
                Button("Back", action: back).focused($backFocused)
                Text("Missing songs").font(.headline).foregroundStyle(.tint)
                Spacer()
                if pending == nil { Button("Refresh") { run() } }
            }
            Text(pin.title).foregroundStyle(.secondary).lineLimit(2)
            if pending != nil { ProgressView() }
            if let message { Text(message) }
            if let retry { Button("Retry album request") { confirm = retry } }
            if let review { entries(review) }
            Spacer(minLength: 0)
        }
        .onAppear {
            if television { backFocused = true }
            if review == nil && message == nil { run() }
        }
        .onDisappear { pending?.cancel() }
        #if os(tvOS)
        .onExitCommand(perform: back)
        #endif
        .alert("Request from DN", isPresented: Binding(get: { confirm != nil }, set: { if !$0 { confirm = nil } }),
               presenting: confirm) { ask in
            Button("Send request") { run(ask) }
            Button("Cancel", role: .cancel) {}
        } message: { ask in
            Text(description(ask) + " Your account’s quota and approval rules apply.")
        }
    }

    private func entries(_ review: MissingPlaylistReview) -> some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: television ? 30 : 14) {
                if review.albums > 0 {
                    Button("Request missing albums (\(review.albums))") { confirm = PlaylistAsk(review) }
                }
                if review.rows.isEmpty { Text("No songs waiting for requests.") }
                ForEach(review.rows) { row in
                    VStack(alignment: .leading, spacing: 6) {
                        Text(row.entry.trackName).font(.headline)
                        Text([row.entry.artistName, row.entry.albumName, row.label].filter { !$0.isEmpty }
                            .joined(separator: " · ")).foregroundStyle(.secondary)
                        if row.canAskSong {
                            ViewThatFits(in: .horizontal) {
                                HStack { actions(review, row) }
                                VStack(alignment: .leading) { actions(review, row) }
                            }
                        }
                    }
                    #if os(tvOS)
                    .focusable(!row.canAskSong)
                    #endif
                    Divider()
                }
            }.padding(television ? 36 : 4)
        }
    }

    @ViewBuilder private func actions(_ review: MissingPlaylistReview, _ row: MissingPlaylistReview.Entry) -> some View {
        Button("Request song") { confirm = PlaylistAsk(review, row: row, song: true) }.frame(minHeight: 44)
        if row.canAskAlbum {
            Button("Request album") { confirm = PlaylistAsk(review, row: row) }.frame(minHeight: 44)
        }
    }

    private func description(_ ask: PlaylistAsk) -> String {
        guard let target = ask.row?.entry else {
            return "Request missing albums from “\(pin.title)”? DN accepts up to 200 albums at once."
        }
        return ask.song ? "Request “\(target.trackName)” by \(target.artistName)?"
            : "Request the album containing “\(target.trackName)” by \(target.artistName)?"
    }

    private func back() {
        if pending == nil { close() }
    }

    private func run(_ ask: PlaylistAsk? = nil) {
        guard pending == nil, !session.offlineOnly else { return }
        confirm = nil
        review = nil
        retry = nil
        message = nil
        pending = Task { @MainActor in
            defer { pending = nil }
            do {
                if let ask {
                    let response = try await session.requestMissing(ask)
                    try Task.checkCancellation()
                    message = response
                } else {
                    let result = try await session.reviewPlaylistRequests(pin.key)
                    try Task.checkCancellation()
                    review = result
                    if result == nil { message = "Requests aren’t available for this playlist." }
                }
            } catch {
                guard !Task.isCancelled else { return }
                if case DNError.signedOut = error { expired() }
                else if error is PlaylistChanged { message = "The playlist or request status changed. Refresh to review it again." }
                else if let ask {
                    message = "Couldn’t confirm the request. Check Requests before trying again."
                    if !ask.song { retry = ask }
                } else { message = "Couldn’t load request details." }
            }
        }
    }
}
#endif
