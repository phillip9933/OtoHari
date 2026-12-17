#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore

struct PlaylistDiscovery: View {
    let session: DroppedNeedle.LibrarySession
    let last: String?
    let expired: () -> Void
    let select: (String, DiscoverGuide) -> Void
    let close: () -> Void
    @State private var retry = 0
    @State private var choices: [PlaylistSeed]?
    @State private var pending: PlaylistSeed?
    @State private var error = ""
    @FocusState private var focused: String?

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 22 : 12) {
            HStack {
                Button("Back", action: close)
                Text("For a playlist").font(.headline)
                Spacer()
                if pending == nil && (choices != nil || !error.isEmpty) {
                    Button("Refresh") { choices = nil; error = ""; retry += 1 }
                }
            }
            Text("Choose a playlist you own. Suggestions won’t change it.").foregroundStyle(.secondary)
            if !error.isEmpty { Text(error) }
            if pending != nil || choices == nil && error.isEmpty { ProgressView() }
            if let choices {
                if choices.isEmpty { Text("No playlists of your own yet.") }
                ScrollViewReader { proxy in
                    ScrollView {
                        LazyVStack(spacing: television ? 24 : 10) {
                            ForEach(choices) { seed in
                                Button {
                                    guard pending == nil else { return }
                                    error = ""
                                    pending = seed
                                } label: {
                                    VStack(alignment: .leading) {
                                        Text(seed.title).lineLimit(2)
                                        Text(pending?.id == seed.id ? "Finding suggestions…" : seed.category).font(.caption)
                                    }.frame(maxWidth: .infinity, alignment: .leading)
                                }.focused($focused, equals: seed.id).id(seed.id)
                            }
                        }.padding(television ? 36 : 6)
                    }
                    .task {
                        guard television, let target = choices.first(where: { $0.id == last }) ?? choices.first else { return }
                        proxy.scrollTo(target.id, anchor: .center)
                        await Task.yield()
                        if !Task.isCancelled { focused = target.id }
                    }
                }
            }
            Spacer(minLength: 0)
        }
        .task(id: retry) {
            do {
                let result = try await session.playlistSeeds()
                if !Task.isCancelled { choices = result }
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch { if !Task.isCancelled { self.error = "Couldn’t load playlists." } }
        }
        .task(id: pending?.id) {
            guard let pending else { return }
            defer { if !Task.isCancelled { self.pending = nil } }
            do {
                let guide = try await session.suggestions(for: pending)
                if !Task.isCancelled { select(pending.id, guide) }
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch { if !Task.isCancelled { self.error = "Suggestions unavailable for this playlist. Try again or choose another." } }
        }
    }
}
#endif
