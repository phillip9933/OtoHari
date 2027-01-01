#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore

struct PlaylistRequests: View {
    let session: DroppedNeedle.LibrarySession
    let pin: Pin
    let expired: () -> Void
    let close: () -> Void
    @Environment(\.listeningColors) private var colors

    @State private var review: MissingPlaylistReview?
    @State private var confirm: PlaylistAsk?
    @State private var retry: PlaylistAsk?
    @State private var pending: Task<Void, Never>?
    @State private var message: String?
    @FocusState private var backFocused: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 24 : 12) {
            #if os(iOS)
            HStack(spacing: 10) {
                PhoneAlbumButton(label: "Back", icon: "arrow_left", raised: false, action: back)
                VStack(alignment: .leading, spacing: 2) {
                    Text("Missing songs").font(.title3.weight(.semibold)).foregroundStyle(colors.text).lineLimit(1)
                    Text(pin.title).font(.caption).foregroundStyle(colors.muted).lineLimit(1)
                }
                Spacer()
                if pending == nil {
                    PhoneAlbumButton(label: "Refresh", icon: "refresh_cw", raised: false) { run() }
                }
            }
            #else
            HStack {
                Button("Back", action: back).focused($backFocused)
                Text("Missing songs").font(.headline).foregroundStyle(.tint)
                Spacer()
                if pending == nil { Button("Refresh") { run() } }
            }
            Text(pin.title).foregroundStyle(.secondary).lineLimit(2)
            #endif
            if pending != nil { ProgressView() }
            if let message {
                #if os(iOS)
                Text(message).font(.subheadline).foregroundStyle(colors.accent)
                    .padding(.horizontal, 14).padding(.vertical, 10)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .phoneSurface(colors.accent.opacity(0.14), in: RoundedRectangle(cornerRadius: 12))
                #else
                Text(message)
                #endif
            }
            if let retry {
                let label = retry.bulkSongs ? "Retry song requests" : "Retry album request"
                #if os(iOS)
                Button(label) { confirm = retry }.listeningSecondary()
                #else
                Button(label) { confirm = retry }
                #endif
            }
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
            LazyVStack(alignment: .leading, spacing: television ? 30 : 12) {
                if let notice = review.songNotice { Text(notice).foregroundStyle(.secondary) }
                if !review.checkingSongs && review.songs > 0 {
                    Button("Request missing songs (\(review.songs))") { confirm = PlaylistAsk(review, song: true) }
                        #if os(iOS)
                        .listeningSecondary()
                        #endif
                }
                if !review.checkingSongs && review.albums > 0 {
                    #if os(iOS)
                    Button("Request missing albums (\(review.albums))") { confirm = PlaylistAsk(review) }
                        .listeningPrimary()
                    #else
                    Button("Request missing albums (\(review.albums))") { confirm = PlaylistAsk(review) }
                    #endif
                }
                if review.rows.isEmpty { Text("No songs waiting for requests.").foregroundStyle(.secondary) }
                ForEach(review.rows) { row in
                    let actionable = !review.checkingSongs && row.canAskSong
                    #if os(iOS)
                    VStack(alignment: .leading, spacing: 8) {
                        Text(row.entry.trackName).font(.body.weight(.semibold)).foregroundStyle(colors.text)
                        Text([row.entry.artistName, row.entry.albumName, row.label].filter { !$0.isEmpty }
                            .joined(separator: " · "))
                            .font(.caption).foregroundStyle(colors.muted)
                        if actionable {
                            ViewThatFits(in: .horizontal) {
                                HStack(spacing: 8) { actions(review, row) }
                                VStack(alignment: .leading, spacing: 8) { actions(review, row) }
                            }
                        }
                    }
                    .padding(14)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
                    .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line))
                    #else
                    VStack(alignment: .leading, spacing: 6) {
                        Text(row.entry.trackName).font(.headline)
                        Text([row.entry.artistName, row.entry.albumName, row.label].filter { !$0.isEmpty }
                            .joined(separator: " · ")).foregroundStyle(.secondary)
                        if actionable {
                            ViewThatFits(in: .horizontal) {
                                HStack { actions(review, row) }
                                VStack(alignment: .leading) { actions(review, row) }
                            }
                        }
                    }
                    .focusable(!actionable)
                    Divider()
                    #endif
                }
            }.padding(television ? 36 : 4)
        }
    }

    @ViewBuilder private func actions(_ review: MissingPlaylistReview, _ row: MissingPlaylistReview.Entry) -> some View {
        #if os(iOS)
        Button("Request song") { confirm = PlaylistAsk(review, row: row, song: true) }.listeningSecondary()
        if row.canAskAlbum {
            Button("Request album") { confirm = PlaylistAsk(review, row: row) }.listeningSecondary()
        }
        #else
        Button("Request song") { confirm = PlaylistAsk(review, row: row, song: true) }.frame(minHeight: 44)
        if row.canAskAlbum {
            Button("Request album") { confirm = PlaylistAsk(review, row: row) }.frame(minHeight: 44)
        }
        #endif
    }

    private func description(_ ask: PlaylistAsk) -> String {
        if ask.bulkSongs {
            return "Request missing songs (\(ask.songCount)) from “\(pin.title)”? DN requests up to 200 individual songs, including those missing from albums you own."
        }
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
                    if !ask.song || ask.bulkSongs { retry = ask }
                } else { message = "Couldn’t load request details." }
            }
        }
    }
}
#endif
