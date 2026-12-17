#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

struct JamLibrary {
    let layout: HomeLayout
    let saved: SavedQueues?
}

enum JamList: String {
    case playlists = "Choose a playlist"
    case saved = "Choose a saved queue"
}

struct JamStartPreview: Identifiable {
    let id = UUID()
    let source: JamStart
    let queueID: UUID?
}

#if os(iOS)
struct JamSearchField: View {
    let placeholder: String
    @Binding var query: String
    @Environment(\.listeningColors) private var colors
    @Environment(\.appLanguage) private var language

    var body: some View {
        HStack(spacing: 8) {
            AppGlyph(name: "search").frame(width: 18, height: 18).foregroundStyle(colors.muted).accessibilityHidden(true)
            TextField(placeholder, text: $query).textFieldStyle(.plain)
                .textInputAutocapitalization(.never).autocorrectionDisabled()
            if !query.isEmpty {
                PhoneAlbumButton(label: language[.clearSearch], icon: "x", raised: false) { query = "" }
            }
        }
        .padding(.leading, 12).padding(.trailing, query.isEmpty ? 12 : 0).frame(minHeight: 48)
        .phoneSurface(colors.phoneRaised, in: RoundedRectangle(cornerRadius: 12), role: .control)
    }
}

struct JamReviewSheet: View {
    let source: JamStart
    let session: DroppedNeedle.LibrarySession
    let player: LibraryPlayer
    let cancel, start: () -> Void
    @Environment(\.listeningColors) private var colors
    @Environment(\.appLanguage) private var language

    private var startingAt: String {
        let seconds = source.queue.offsetMs / 1000
        return seconds == 0 ? "First song" : "Starts at \(seconds / 60):" + String(format: "%02d", Int(seconds % 60))
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            HStack {
                PhoneAlbumButton(label: language[.cancel], icon: "x", raised: false, action: cancel)
                Text("Review Jam").font(.title2.bold()).accessibilityAddTraits(.isHeader)
            }
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(source.name).font(.headline)
                        Text(source.count == 1 ? "1 song" : "\(source.count) songs").foregroundStyle(colors.muted)
                    }
                    HStack(spacing: 12) {
                        QueueCover(track: source.first, session: session, player: player, side: 72)
                        VStack(alignment: .leading, spacing: 3) {
                            Text(startingAt).font(.caption).foregroundStyle(colors.accent)
                            Text(source.first.title).font(.body.weight(.semibold))
                            Text(source.first.artistName).font(.subheadline).foregroundStyle(colors.muted)
                        }
                    }
                    if source.unavailable > 0 {
                        Text(source.unavailable == 1 ? "Skipping 1 unavailable song." : "Skipping \(source.unavailable) unavailable songs.")
                    }
                    if source.truncated { Text("Only the first 500 playable songs fit.") }
                    Text("The Jam starts paused. Your personal queue stays separate.")
                        .font(.subheadline).foregroundStyle(colors.muted)
                }.frame(maxWidth: .infinity, alignment: .leading)
            }
            Button(action: start) { Text("Start Jam").frame(maxWidth: .infinity) }.listeningPrimary()
        }
        .padding(16).foregroundStyle(colors.text).background(colors.surface.ignoresSafeArea())
        .presentationDetents([.medium, .large]).presentationDragIndicator(.visible)
    }
}

/// Reads sources without changing playback, linking unresolved songs or loading
/// a saved queue into the personal player. JamPanel owns confirmation and writes.
struct JamSourcePicker: View {
    let list: JamList
    let library: JamLibrary
    let session: DroppedNeedle.LibrarySession
    let expired: () -> Void
    let review: (JamStart) -> Void
    @State private var playlists: [Pick] = []
    @State private var queues: [QueueName] = []
    @State private var loading = true
    @State private var incomplete = false
    @State private var retry = 0
    @State private var notice = ""
    @State private var query = ""
    @State private var reading: Task<Void, Never>?
    @Environment(\.appLanguage) private var language

    private var matchingPlaylists: [Pick] {
        query.isEmpty ? playlists : playlists.filter { $0.pin.title.localizedCaseInsensitiveContains(query) }
    }
    private var matchingQueues: [QueueName] {
        query.isEmpty ? queues : queues.filter { $0.name.localizedCaseInsensitiveContains(query) }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            if loading { ProgressView() }
            if !notice.isEmpty { Text(notice).foregroundStyle(.secondary) }
            if incomplete {
                Button(language[.refresh]) { retry += 1 }.listeningSecondary()
            }
            if !loading && (!playlists.isEmpty || !queues.isEmpty) {
                JamSearchField(placeholder: list == .playlists ? "Search playlists" : "Search saved queues", query: $query)
                if reading != nil { ProgressView("Checking songs…") }
                if matchingPlaylists.isEmpty && matchingQueues.isEmpty {
                    Text("No matches").foregroundStyle(.secondary)
                }
            }
        }
        .task(id: retry) { await load() }
        .onDisappear { reading?.cancel() }
        ScrollView {
            LazyVStack(spacing: 8) {
                ForEach(matchingPlaylists, id: \.pin.id) { pick in
                    Button {
                        prepare { try await session.jamSource(pick.pin, layout: library.layout) }
                    } label: {
                        HStack(spacing: 12) {
                            CollectionCover(session: session, parts: pick.art.parts, side: 44, pin: pick.pin)
                            VStack(alignment: .leading, spacing: 3) {
                                Text(pick.pin.title).font(.body.weight(.medium))
                                Text(pick.shelf).font(.caption).foregroundStyle(.secondary)
                            }
                            Spacer(minLength: 0)
                            AppGlyph(name: "chevron_right").frame(width: 16, height: 16).foregroundStyle(.secondary)
                        }.padding(.vertical, 4).multilineTextAlignment(.leading).contentShape(Rectangle())
                    }.buttonStyle(.plain).disabled(reading != nil)
                }
                ForEach(matchingQueues) { item in
                    DirectoryLink(label: item.name, icon: "list_video", category: true, subtitle: item.count == 1 ? "1 song" : "\(item.count) songs") {
                        if let store = library.saved { prepare { try await store.jamSource(item) } }
                    }.disabled(reading != nil)
                }
            }
        }.scrollDismissesKeyboard(.interactively)
    }

    @MainActor private func load() async {
        loading = true
        incomplete = false
        notice = ""
        defer { loading = false }
        do {
            guard !session.offlineOnly else { throw DNError.denied }
            switch list {
            case .playlists:
                let group = try await BrowseSource(.playlists).load(session, layout: library.layout, includeSmartPlaylists: true)
                try Task.checkCancellation()
                playlists = group.picks
                incomplete = group.playlistsIncomplete
                if incomplete { notice = "Some playlists couldn’t load." }
                else if playlists.isEmpty { notice = "No playlists yet." }
            case .saved:
                guard let store = library.saved else {
                    notice = "Saved queues need a remembered account on this device."
                    return
                }
                queues = try await store.list()
                if queues.isEmpty { notice = "Save a queue from Play queue to use it here." }
            }
        } catch DNError.signedOut { if !Task.isCancelled { expired() } }
        catch {
            if !Task.isCancelled { notice = "Couldn’t load this list."; incomplete = true }
        }
    }

    private func prepare(_ read: @escaping () async throws -> JamStart) {
        guard reading == nil else { return }
        if !incomplete { notice = "" }
        reading = Task { @MainActor in
            defer { reading = nil }
            do {
                let source = try await read()
                try Task.checkCancellation()
                review(source)
            } catch {
                guard !Task.isCancelled else { return }
                switch error {
                case DNError.signedOut: expired()
                case JamSourceError.empty: notice = "This playlist has no playable library songs."
                case JamSourceError.invalidQueue: notice = "Choose a complete queue with 1–500 library songs."
                default: notice = "Couldn’t read this selection. Refresh and try again."; incomplete = true
                }
            }
        }
    }
}
#endif
#endif
