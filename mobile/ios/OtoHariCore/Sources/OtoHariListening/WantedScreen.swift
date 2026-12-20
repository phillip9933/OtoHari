#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

struct WantedScreen: View {
    @Environment(\.scenePhase) private var scene
    @Environment(\.listeningColors) private var colors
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
        VStack(alignment: .leading, spacing: television ? 24 : 12) {
            #if os(iOS)
            HStack(spacing: 10) {
                PhoneAlbumButton(label: "Back", icon: "arrow_left", raised: false, action: close)
                Text("Wanted").font(.title3.weight(.semibold)).foregroundStyle(colors.text).lineLimit(1)
                Spacer()
                PhoneAlbumButton(label: "Refresh", icon: "refresh_cw", raised: false) { refresh += 1 }
            }
            #else
            HStack {
                Button("Back", action: close)
                Text("Wanted").font(.headline).foregroundStyle(.tint)
                Spacer()
                Button("Refresh") { refresh += 1 }
            }
            #endif
            if let notice {
                #if os(iOS)
                Text(notice).font(.subheadline).foregroundStyle(colors.accent)
                    .padding(.horizontal, 14).padding(.vertical, 10)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .phoneSurface(colors.accent.opacity(0.14), in: RoundedRectangle(cornerRadius: 12))
                #else
                Text(notice).font(.caption)
                #endif
            }
            if failed { Text("Couldn’t refresh watches. Check your connection or server version.").foregroundStyle(.secondary) }
            if let result {
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: television ? 26 : 10) {
                        Text(result.admin ? "All listeners’ watches" : "Watches").font(.headline).foregroundStyle(.tint)
                        if result.watches.isEmpty { Text("No watches yet.").foregroundStyle(.secondary) }
                        ForEach(result.watches) { row in
                            item(row)
                            #if os(tvOS)
                            Divider()
                            #endif
                        }
                        if result.canClear {
                            #if os(iOS)
                            Button("Clear finished watches") {
                                let scope = result.admin ? "for everyone on this server" : "for your account"
                                confirm(RequestDecision(label: "Clear finished watches",
                                    explanation: "Remove stopped and found watches \(scope)? Active checks will continue.") {
                                    try await session.clearFinishedWatches(result)
                                })
                            }.listeningSecondary()
                            #else
                            Button("Clear finished watches") {
                                let scope = result.admin ? "for everyone on this server" : "for your account"
                                confirm(RequestDecision(label: "Clear finished watches",
                                    explanation: "Remove stopped and found watches \(scope)? Active checks will continue.") {
                                    try await session.clearFinishedWatches(result)
                                })
                            }
                            #endif
                        }
                        if !result.retries.isEmpty {
                            Text("Scheduled retries").font(.headline).foregroundStyle(.tint)
                                .padding(.top, television ? 0 : 6)
                            ForEach(result.retries) { row in
                                item(row)
                                #if os(tvOS)
                                Divider()
                                #endif
                            }
                        }
                    }.padding(television ? 30 : 4)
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
        #if os(iOS)
        return VStack(alignment: .leading, spacing: 8) {
            Text(row.title).font(.headline).foregroundStyle(colors.text)
            if !row.detail.isEmpty { Text(row.detail).font(.subheadline).foregroundStyle(colors.muted) }
            HStack(spacing: 8) {
                Text(row.status)
                    .font(.caption.weight(.semibold)).foregroundStyle(colors.accent)
                    .padding(.horizontal, 8).padding(.vertical, 3)
                    .background(colors.accent.opacity(0.14), in: RoundedRectangle(cornerRadius: 10))
                if let due = row.due {
                    Text("Next \(due.formatted(date: .abbreviated, time: .shortened))")
                        .font(.caption).foregroundStyle(colors.muted)
                }
            }
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    CatalogDetails(session: session, player: player, item: row.album, expired: expired)
                    if !row.album.artist.isEmpty {
                        CatalogSampleButton(session: session, player: player, item: row.album)
                    }
                    ForEach(actions, id: \.self) { action in
                        Button(action.rawValue) {
                            confirm(RequestDecision(label: action.rawValue, explanation: row.title + "\n" + row.detail + "\n\n" + action.effect) {
                                try await session.changeWatch(row, action: action)
                            })
                        }.listeningSecondary()
                    }
                }.padding(.vertical, 2)
            }
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
        .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line))
        #else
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
        #endif
    }
}
#endif
