#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

struct WantedScreen: View {
    @Environment(\.scenePhase) private var scene
    let session: DroppedNeedle.LibrarySession
    let player: LibraryPlayer
    let suspended: Bool
    let notice: String?
    let expired: () -> Void
    let confirm: (RequestDecision) -> Void
    let close: () -> Void

    @State private var result: WantedList?
    @State private var failed = false
    @State private var refresh = 0

    var body: some View {
        PreviewHost(player: player, expired: expired, back: close) { watches }
    }

    private var watches: some View {
        VStack(alignment: .leading, spacing: television ? 24 : 14) {
            HStack {
                Button("Back", action: close)
                Text("Wanted").font(.headline).foregroundStyle(.tint)
                Spacer()
                Button("Refresh") { refresh += 1 }
            }
            if let notice { Text(notice).font(.caption) }
            if failed { Text("Couldn’t refresh watches. Check your connection or server version.") }
            if let result {
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: television ? 26 : 12) {
                        Text(result.admin ? "All listeners’ watches" : "Watches").font(.headline).foregroundStyle(.tint)
                        if result.watches.isEmpty { Text("No watches yet.") }
                        ForEach(result.watches) { row in
                            item(row)
                            Divider()
                        }
                        if result.canClear {
                            Button("Clear finished watches") {
                                let scope = result.admin ? "for everyone on this server" : "for your account"
                                confirm(RequestDecision(label: "Clear finished watches",
                                    explanation: "Remove stopped and found watches \(scope)? Active checks will continue.") {
                                    try await session.clearFinishedWatches(result)
                                })
                            }
                        }
                        if !result.retries.isEmpty {
                            Text("Scheduled retries").font(.headline).foregroundStyle(.tint)
                            ForEach(result.retries) { row in
                                item(row)
                                Divider()
                            }
                        }
                    }.padding(television ? 30 : 6)
                }
            } else if !failed { ProgressView() }
            Spacer(minLength: 0)
        }
        .task(id: scene == .active && !suspended ? refresh : nil) {
            guard scene == .active, !suspended else { return }
            failed = false
            do {
                while !Task.isCancelled {
                    let response = try await session.wanted()
                    try Task.checkCancellation()
                    result = response
                    try await Task.sleep(nanoseconds: 30_000_000_000)
                }
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch { if !Task.isCancelled { failed = true } }
        }
    }

    private func item(_ row: WantedRow) -> some View {
        let actions = row.actions
        return VStack(alignment: .leading, spacing: 8) {
            Text(row.title).font(.headline)
            Text(row.detail).foregroundStyle(.secondary)
            Text(row.status).foregroundStyle(.tint)
            if let due = row.due { Text("Next \(due.formatted(date: .abbreviated, time: .shortened))").foregroundStyle(.secondary) }
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: television ? 24 : 12) {
                    CatalogDetails(session: session, player: player, item: row.album, expired: expired)
                    if !row.album.artist.isEmpty {
                        CatalogSampleButton(session: session, player: player, item: row.album)
                    }
                    ForEach(actions, id: \.self) { action in
                        Button(action.rawValue) {
                            confirm(RequestDecision(label: action.rawValue, explanation: row.title + "\n" + row.detail + "\n\n" + action.effect) {
                                try await session.changeWatch(row, action: action)
                            })
                        }
                    }
                }.padding(television ? 22 : 4)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}
#endif
