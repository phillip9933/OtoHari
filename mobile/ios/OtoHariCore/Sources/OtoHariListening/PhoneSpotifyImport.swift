#if os(iOS)
import SwiftUI
import OtoHariCore

struct PhoneSpotifyImport: View {
    @Environment(\.listeningColors) private var colors
    let session: DroppedNeedle.LibrarySession
    @Binding var work: Task<Void, Never>?
    @Binding var queued: SpotifyPlaylistChoice?
    let expired: () -> Void
    @State private var loading = false
    @State private var choices = [SpotifyPlaylistChoice]()
    @State private var selection: SpotifyPlaylistChoice?
    @State private var problem: String?

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            if let problem { Text(problem).foregroundStyle(colors.muted) }
            if loading {
                ProgressView("Loading playlists…").frame(maxWidth: .infinity, minHeight: 60)
            } else if choices.isEmpty {
                Text("Use the Spotify account already linked in your DroppedNeedle profile. DN will ask Spotify for your playlists and Liked Songs.")
                    .font(.subheadline).foregroundStyle(colors.muted)
                Button(problem == nil ? "Show playlists" : "Reload playlists") { loading = true }.listeningPrimary()
            } else if work == nil {
                Text("Choose a playlist to review the import. Your Spotify account won’t change.")
                    .font(.subheadline).foregroundStyle(colors.muted)
                LazyVStack(alignment: .leading, spacing: 0) {
                    ForEach(choices) { choice in
                        sourceRow(choice)
                        Divider()
                    }
                }
            }
        }
        .task(id: loading) { if loading { await load() } }
        .alert(selection?.prompt ?? "Import playlist?", isPresented: Binding(
            get: { selection != nil }, set: { if !$0 { selection = nil } }
        ), presenting: selection) { choice in
            Button(choice.action, role: choice.operation == .replace ? .destructive : nil) { submit(choice) }
            Button("Cancel", role: .cancel) {}
        } message: { choice in
            Text(choice.notice)
        }
    }

    private func sourceRow(_ choice: SpotifyPlaylistChoice) -> some View {
        let allowed = choice.operation != .reconnect
        return Button { selection = choice } label: {
            HStack(spacing: 12) {
                Image(systemName: choice.liked ? "heart" : "music.note.list")
                    .frame(width: 24).foregroundStyle(colors.accent)
                VStack(alignment: .leading, spacing: 3) {
                    Text(choice.title).font(.body.weight(.medium)).foregroundStyle(colors.text)
                    Text(choice.summary).font(.subheadline).foregroundStyle(colors.muted)
                }.multilineTextAlignment(.leading)
                Spacer(minLength: 0)
                if allowed { Image(systemName: "chevron.right").font(.caption).foregroundStyle(colors.muted) }
            }.padding(.vertical, 10).frame(minHeight: 52).contentShape(Rectangle())
        }.buttonStyle(.plain).disabled(!allowed)
    }

    @MainActor private func load() async {
        defer { loading = false }
        problem = nil
        do {
            let result = try await session.spotifyPlaylistChoices()
            if !Task.isCancelled { choices = result }
        } catch DNError.signedOut { if !Task.isCancelled { expired() } }
        catch {
            if !Task.isCancelled { problem = (error as? SpotifyImportProblem)?.message ?? "Couldn’t load Spotify playlists." }
        }
    }

    private func submit(_ choice: SpotifyPlaylistChoice) {
        guard work == nil, queued == nil, choice.operation != .reconnect else { return }
        work = Task { @MainActor in
            defer { work = nil }
            do {
                try await session.queueSpotifyImport(choice)
                if !Task.isCancelled { queued = choice }
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch {
                guard !Task.isCancelled else { return }
                choices.removeAll()
                problem = ((error as? SpotifyImportProblem) ?? .unconfirmed).message
            }
        }
    }
}

private extension SpotifyPlaylistChoice {
    var summary: String {
        if operation == .reconnect { return "Reconnect Spotify in your DN profile to import Liked Songs." }
        var text = [String]()
        if let owner, !owner.isEmpty { text.append(owner) }
        if let trackCount { text.append(trackCount == 1 ? "1 song" : "\(trackCount) songs") }
        switch operation {
        case .create: text.append("New playlist")
        case .sync: text.append("Synced")
        case .replace: text.append("Already imported")
        case .reconnect: break
        }
        return text.joined(separator: " · ")
    }

    var prompt: String {
        switch operation {
        case .replace: return "Replace songs in “\(title)”?"
        case .sync: return "Sync “\(title)”?"
        default: return "Import “\(title)”?"
        }
    }

    var action: String {
        switch operation {
        case .replace: return "Replace songs"
        case .sync: return "Sync now"
        default: return "Import"
        }
    }

    var notice: String {
        switch operation {
        case .replace: return "DN will replace the songs in your existing playlist. Manual edits to the track list may be lost."
        case .sync: return "DN will run the existing sync and add new songs. Your current songs stay in the playlist."
        default: return "DN will create a playlist and match the songs to your library. This won’t start automatic sync."
        }
    }
}

private extension SpotifyImportProblem {
    var message: String {
        switch self {
        case .notLinked: return "Connect Spotify in your DroppedNeedle profile first."
        case .unavailable: return "Spotify import isn’t available for this server or account. You can still import a file."
        case .busy: return "Spotify or your server is busy. Try again later."
        case .changed: return "The playlist changed. Reload it and review the import again."
        case .reconnect: return "Reconnect Spotify in your DN profile to import Liked Songs."
        case .unconfirmed: return "Couldn’t confirm the import. Check your DN playlists before trying again."
        }
    }
}
#endif
