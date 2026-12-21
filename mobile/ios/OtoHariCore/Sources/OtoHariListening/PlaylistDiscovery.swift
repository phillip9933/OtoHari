#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore

struct PlaylistDiscovery: View {
    let session: DroppedNeedle.LibrarySession
    let last: String?
    @Binding var choices: [PlaylistSeed]?
    let expired: () -> Void
    let select: (String, DiscoverGuide) -> Void
    let close: () -> Void
    @Environment(\.listeningColors) private var colors
    @State private var retry = 0
    @State private var refreshing = false
    @State private var pending: PlaylistSeed?
    @State private var error = ""
    @FocusState private var focused: String?

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 22 : 12) {
            #if os(iOS)
            HStack(spacing: 10) {
                PhoneAlbumButton(label: "Back", icon: "arrow_left", raised: false, action: close)
                Text("For a playlist").font(.title3.weight(.semibold)).foregroundStyle(colors.text).lineLimit(1)
                Spacer()
                if pending == nil && !refreshing && (choices != nil || !error.isEmpty) {
                    PhoneAlbumButton(label: "Refresh", icon: "refresh_cw", raised: false) {
                        error = ""; retry += 1
                    }
                }
            }
            #else
            HStack {
                Button("Back", action: close)
                Text("For a playlist").font(.headline)
                Spacer()
                if pending == nil && !refreshing && (choices != nil || !error.isEmpty) {
                    Button("Refresh") { error = ""; retry += 1 }
                }
            }
            #endif
            Text("Choose a playlist you own. Suggestions won’t change it.")
                .font(television ? .body : .subheadline)
                .foregroundStyle(.secondary)
            if !error.isEmpty { Text(error) }
            if pending != nil || refreshing { ProgressView() }
            if let choices {
                if choices.isEmpty { Text("No playlists of your own yet.").foregroundStyle(.secondary) }
                ScrollViewReader { proxy in
                    ScrollView {
                        LazyVStack(spacing: television ? 24 : 10) {
                            ForEach(choices) { seed in
                                Button {
                                    guard !refreshing, pending == nil else { return }
                                    error = ""
                                    pending = seed
                                } label: {
                                    #if os(iOS)
                                    HStack(spacing: 12) {
                                        AppGlyph(name: "list_music").frame(width: 20, height: 20).foregroundStyle(colors.accent)
                                        VStack(alignment: .leading, spacing: 2) {
                                            Text(seed.title).font(.body.weight(.semibold)).foregroundStyle(colors.text).lineLimit(2)
                                            Text(pending?.id == seed.id ? "Finding suggestions…" : seed.category)
                                                .font(.caption).foregroundStyle(pending?.id == seed.id ? colors.accent : colors.muted)
                                        }
                                        Spacer(minLength: 8)
                                        AppGlyph(name: "chevron_right").frame(width: 16, height: 16).foregroundStyle(colors.muted)
                                    }
                                    .padding(.horizontal, 14).padding(.vertical, 12)
                                    .frame(maxWidth: .infinity, minHeight: 54, alignment: .leading)
                                    .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
                                    .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line))
                                    #else
                                    VStack(alignment: .leading) {
                                        Text(seed.title).lineLimit(2)
                                        Text(pending?.id == seed.id ? "Finding suggestions…" : seed.category).font(.caption)
                                    }.frame(maxWidth: .infinity, alignment: .leading)
                                    #endif
                                }
                                #if os(iOS)
                                .buttonStyle(.plain)
                                #endif
                                .focused($focused, equals: seed.id).id(seed.id)
                            }
                        }.padding(television ? 36 : 4)
                    }
                    .task {
                        guard let target = choices.first(where: { $0.id == last }) ?? (television ? choices.first : nil) else { return }
                        proxy.scrollTo(target.id, anchor: .center)
                        await Task.yield()
                        if television && !Task.isCancelled { focused = target.id }
                    }
                }
            }
            Spacer(minLength: 0)
        }
        .task(id: retry) {
            guard retry > 0 || choices == nil else { return }
            refreshing = true
            defer { if !Task.isCancelled { refreshing = false } }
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
