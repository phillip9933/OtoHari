#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore

private func love(_ artist: CatalogArtist, on session: DroppedNeedle.LibrarySession) -> RequestDecision {
    let name = [artist.name, artist.detail].filter { !$0.isEmpty }.joined(separator: "\n")
    return RequestDecision(label: "Love for Discover", explanation: name +
        "\n\nUse this artist for recommendations on your DroppedNeedle account. Follows and downloads stay unchanged.") {
        try await session.loveArtist(artist)
    }
}

private extension View {
    func confirmChoice(_ decision: Binding<RequestDecision?>, send: @escaping (RequestDecision) -> Void) -> some View {
        confirmationDialog(decision.wrappedValue?.label ?? "", isPresented: Binding(
            get: { decision.wrappedValue != nil }, set: { if !$0 { decision.wrappedValue = nil } }
        ), titleVisibility: .visible, presenting: decision.wrappedValue) { action in
            Button(action.label) { send(action) }
            Button("Cancel", role: .cancel) {}
        } message: { Text($0.explanation) }
    }
}

@MainActor
private func save(_ decision: RequestDecision, expired: () -> Void) async -> String {
    do {
        try await decision.send()
        return "Saved to your DroppedNeedle account."
    } catch DNError.signedOut { expired(); return "" }
    catch is AnswerChanged { return "Discover changed elsewhere. Review the latest list before trying again." }
    catch { return "Couldn’t confirm this change. Check DroppedNeedle before trying again." }
}

struct LovedArtistButton: View {
    let session: DroppedNeedle.LibrarySession
    let artist: CatalogArtist
    let expired: () -> Void
    var compact = false
    @ViewBuilder private func loveButton(_ selected: Bool, action: @escaping () -> Void) -> some View {
        let title = selected ? "♥ Loved for Discover" : "Love for Discover"
        #if os(iOS)
        if compact {
            PhoneAlbumButton(label: title, icon: selected ? "heart_filled" : "heart", active: selected, action: action)
                .accessibilityAddTraits(selected ? .isSelected : [])
        } else { Button(title, action: action) }
        #else
        Button(title, action: action)
        #endif
    }
    @State private var list: LovedArtists?
    @State private var decision: RequestDecision?
    @State private var pending: Task<Void, Never>?
    @State private var message = ""
    @State private var revision = 0

    var body: some View {
        VStack(alignment: .leading) {
            if pending != nil { ProgressView() }
            else if let list {
                if let previous = list[artist.id] {
                    loveButton(true) {
                        decision = RequestDecision(label: "Remove", explanation: previous.name +
                            "\n\nRemove from Artists you love on your DN account?") {
                            try await session.removeLovedArtist(previous)
                        }
                    }
                } else if !list.full {
                    loveButton(false) { decision = love(artist, on: session) }
                } else { Text("Artists you love is full · \(list.limit)").foregroundStyle(.secondary) }
            }
            if !message.isEmpty { Text(message).foregroundStyle(.secondary) }
        }
        .font(.caption)
        .task(id: revision) {
            guard artist.canLove else { return }
            do {
                let value = try await session.lovedArtists()
                if !Task.isCancelled { list = value }
            } catch DNError.signedOut { expired() }
            catch { list = nil }
        }
        .confirmChoice($decision) { action in
            guard pending == nil else { return }
            list = nil
            message = ""
            pending = Task {
                message = await save(action, expired: expired)
                pending = nil
                revision += 1
            }
        }
        .onDisappear { pending?.cancel() }
    }
}

struct DiscoverChoicesScreen: View {
    let session: DroppedNeedle.LibrarySession
    let initial: String
    let expired: () -> Void
    var artistsOnly = false
    let close: () -> Void
    @State private var page: DiscoverChoices?
    @State private var decision: RequestDecision?
    @State private var pending: Task<Void, Never>?
    @State private var message = ""
    @State private var searching = false
    @State private var loading = true
    @State private var revision = 0

    private func back() {
        guard pending == nil else { return }
        if searching { searching = false } else { close() }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 24 : 12) {
            HStack {
                Button("Back", action: back).disabled(pending != nil)
                Text(artistsOnly || searching ? "Artists you love" : HomeShelf.told.title).font(.headline).foregroundStyle(.tint)
                Spacer()
                if !searching && !loading && pending == nil {
                    Button("Refresh") { message = ""; revision += 1 }
                }
            }.font(.caption)
            if !message.isEmpty { Text(message).font(.caption).foregroundStyle(.tint) }
            if pending != nil || loading { ProgressView() }
            else if let page {
                if artistsOnly || searching, let loved = page.loved {
                    if loved.full { Text("Artists you love is full · \(loved.limit)").foregroundStyle(.secondary) }
                    else { LoveSearch(session: session, loved: loved, expired: expired) { decision = love($0, on: session) } }
                } else { preferences(page) }
            } else { Text("Couldn’t load Discover preferences. Check your connection or server version.") }
        }
        .task(id: revision) {
            loading = true
            defer { loading = false }
            do {
                let result = try await session.discoverChoices(artistsOnly: artistsOnly)
                if !Task.isCancelled { page = result }
            } catch DNError.signedOut { expired() }
            catch { page = nil }
        }
        .confirmChoice($decision) { action in
            guard !loading, pending == nil else { return }
            searching = false
            page = nil
            pending = Task {
                message = await save(action, expired: expired)
                pending = nil
                revision += 1
            }
        }
        .onDisappear { pending?.cancel() }
        #if os(tvOS)
        .onExitCommand(perform: back)
        #endif
    }

    private func preferences(_ page: DiscoverChoices) -> some View {
        let rows = page.ordered(first: initial)
        return ScrollView {
            LazyVStack(alignment: .leading, spacing: television ? 30 : 16) {
                Text("Suggestions reflect these choices on your DroppedNeedle account.").foregroundStyle(.secondary)
                if !page.note.isEmpty { Text(page.note).foregroundStyle(.secondary) }
                if let loved = page.loved {
                    Text("Artists you love · \(loved.items.count) / \(loved.limit)")
                    if !loved.full { Button("Add artist") { searching = true } }
                }
                if rows.isEmpty { Text("No saved preferences here yet.") }
                ForEach(rows.indices, id: \.self) { index in
                    let row = rows[index]
                    if index == 0 || rows[index - 1].section != row.section {
                        Text(row.section).font(.headline).foregroundStyle(.tint)
                    }
                    VStack(alignment: .leading) {
                        Text(row.title)
                        if !row.subtitle.isEmpty { Text(row.subtitle).foregroundStyle(.secondary) }
                        if row.editable {
                            Button(row.action) {
                                decision = RequestDecision(label: row.action, explanation:
                                    row.title + "\n" + row.subtitle + "\n\n" + row.explanation) {
                                    try await session.undoChoice(row)
                                }
                            }
                        }
                    }
                    #if os(tvOS)
                    .focusable(!row.editable)
                    #endif
                    Divider()
                }
            }.padding(television ? 26 : 4)
        }
    }
}

private struct LoveSearch: View {
    let session: DroppedNeedle.LibrarySession
    let loved: LovedArtists
    let expired: () -> Void
    let select: (CatalogArtist) -> Void
    @State private var query = ""
    @State private var matches: CatalogMatches?
    @State private var failed = false
    @State private var pending: Task<Void, Never>?

    var body: some View {
        Text("DroppedNeedle may send your search to MusicBrainz.").foregroundStyle(.secondary)
        HStack {
            TextField("Artist name · 2 or more characters", text: $query).disabled(pending != nil)
                .onChange(of: query) { _ in matches = nil; failed = false }
            Button("Search") {
                failed = false
                matches = nil
                pending = Task {
                    defer { pending = nil }
                    do { matches = try await session.suggestLovedArtists(query) }
                    catch DNError.signedOut { expired() }
                    catch { failed = true }
                }
            }.disabled(pending != nil || query.trimmingCharacters(in: .whitespacesAndNewlines).utf16.count < 2)
        }.onDisappear { pending?.cancel() }
        if pending != nil { ProgressView() }
        if failed { Text("Search unavailable. Try again.") }
        if let matches {
            let artists = matches.artists
            if matches.incomplete { Text("Some results are unavailable.") }
            if artists.isEmpty { Text("No matching artists.") }
            ScrollView {
                LazyVStack(alignment: .leading, spacing: television ? 30 : 16) {
                    ForEach(artists) { artist in
                        VStack(alignment: .leading) {
                            Text(artist.name)
                            if !artist.detail.isEmpty { Text(artist.detail).foregroundStyle(.secondary) }
                            if loved[artist.id] != nil { Text("Already loved").foregroundStyle(.tint) }
                            else { Button("Love for Discover") { select(artist) } }
                        }
                        #if os(tvOS)
                        .focusable(loved[artist.id] != nil)
                        #endif
                        Divider()
                    }
                }.padding(television ? 26 : 4)
            }
        }
    }
}

struct RecommendationFeedback: View {
    let session: DroppedNeedle.LibrarySession
    let pick: Recommendation
    let expired: () -> Void
    let close: (Bool) -> Void
    @State private var review: RecommendationReview?
    @State private var reason: PickReason?
    @State private var explaining = false
    @State private var noDetails = false
    @State private var tune: [TasteArtist]?
    @State private var visitedTaste = false
    @State private var decision: RequestDecision?
    @State private var pending: Task<Void, Never>?
    @State private var revision = 0
    @State private var loading = true
    @State private var message = ""

    private func back() {
        if pending == nil { close(visitedTaste || !message.isEmpty) }
    }

    var body: some View {
        if let tune {
            TasteView(session: session, seeds: tune, expired: expired) {
                visitedTaste = true
                self.tune = nil
            }
        } else { feedback }
    }

    private var feedback: some View {
        VStack(alignment: .leading) {
            HStack {
                Button(message.isEmpty ? "Back" : "Done", action: back).disabled(pending != nil)
                Text("Discover feedback").font(.headline).foregroundStyle(.tint)
            }
            ScrollView {
                VStack(alignment: .leading, spacing: television ? 30 : 16) {
                    Text(pick.title).font(.title2)
                    Text(pick.artist).foregroundStyle(.secondary)
                    if !message.isEmpty { Text(message).foregroundStyle(.tint) }
                    if loading || pending != nil { ProgressView() }
                    else if let review { options(review) }
                    else {
                        Text("Couldn’t check your Discover answers on this server.")
                        Button("Retry") { revision += 1 }
                    }
                }.frame(maxWidth: .infinity, alignment: .leading).padding(television ? 36 : 6)
            }
        }
        .task(id: revision) {
            loading = true
            defer { loading = false }
            do {
                let latest = try await session.reviewRecommendation(pick)
                if !Task.isCancelled { review = latest }
            } catch DNError.signedOut { expired() }
            catch { review = nil }
        }
        .task(id: explaining) {
            guard explaining else { return }
            defer { explaining = false }
            do {
                let value = try await session.pickReason(pick)
                if !Task.isCancelled { reason = value }
            } catch DNError.signedOut { expired() }
            catch { if !Task.isCancelled { noDetails = true } }
        }
        .confirmChoice($decision) { action in
            guard !loading, pending == nil else { return }
            review = nil
            pending = Task {
                message = await save(action, expired: expired)
                loading = true
                pending = nil
                revision += 1
            }
        }
        .onDisappear { pending?.cancel() }
        #if os(tvOS)
        .onExitCommand(perform: back)
        #endif
    }

    @ViewBuilder private func options(_ current: RecommendationReview) -> some View {
        if !current.legacy {
            if let reason {
                Text(reason.text).foregroundStyle(.secondary)
                if !reason.seeds.isEmpty { Button("Tune artists") { tune = reason.seeds } }
            } else if explaining { ProgressView() }
            else {
                if noDetails { Text("No more details available.").foregroundStyle(.secondary) }
                Button(noDetails ? "Retry details" : "Why this album?") { explaining = true }
            }
        }
        if !current.previous.isEmpty {
            ForEach(current.previous.indices, id: \.self) { index in
                let answer = current.previous[index]
                Text(answer.title + " · " + (answer.label ?? "Managed in DroppedNeedle"))
                if answer.label != nil {
                    Button("Undo") {
                        decision = RequestDecision(label: "Undo", explanation:
                            "Remove this answer from your DroppedNeedle account?\n\n" + answer.title) {
                            try await session.undoAnswer(answer)
                        }
                    }
                }
            }
        } else if current.actions.isEmpty {
            Text("This server needs an artist ID to hide an album.")
        } else {
            Text("These choices affect Discover on your DroppedNeedle account.").foregroundStyle(.secondary)
            ForEach(current.actions, id: \.rawValue) { action in
                Button(action.label) {
                    let target = action == .artist ? pick.artist : pick.title + " · " + pick.artist
                    decision = RequestDecision(label: action.label, explanation:
                        target + "\n\nSave this answer to your DroppedNeedle account?") {
                        _ = try await session.answerRecommendation(current, action: action)
                    }
                }
            }
        }
    }
}
#endif
