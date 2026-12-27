#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore

private func love(_ artist: CatalogArtist, on session: DroppedNeedle.LibrarySession, language: AppLanguage) -> RequestDecision {
    let name = [artist.name, artist.detail].filter { !$0.isEmpty }.joined(separator: "\n")
    return RequestDecision(label: language[.discoverLove], explanation: name +
        "\n\n" + language[.discoverLoveEffect]) {
        try await session.loveArtist(artist)
    }
}

private extension View {
    func confirmChoice(_ decision: Binding<RequestDecision?>, language: AppLanguage, send: @escaping (RequestDecision) -> Void) -> some View {
        confirmationDialog(decision.wrappedValue?.label ?? "", isPresented: Binding(
            get: { decision.wrappedValue != nil }, set: { if !$0 { decision.wrappedValue = nil } }
        ), titleVisibility: .visible, presenting: decision.wrappedValue) { action in
            Button(action.label) { send(action) }
            Button(language[.cancel], role: .cancel) {}
        } message: { Text($0.explanation) }
    }
}

@MainActor
private func save(_ decision: RequestDecision, language: AppLanguage, expired: () -> Void) async -> String {
    do {
        try await decision.send()
        return language[.discoverSaved]
    } catch DNError.signedOut { expired(); return "" }
    catch is AnswerChanged { return language[.discoverChanged] }
    catch { return language[.discoverUncertain] }
}

struct LovedArtistButton: View {
    @Environment(\.appLanguage) private var language
    let session: DroppedNeedle.LibrarySession
    let artist: CatalogArtist
    let expired: () -> Void
    var compact = false
    @ViewBuilder private func loveButton(_ selected: Bool, action: @escaping () -> Void) -> some View {
        let title = selected ? language[.discoverLoved] : language[.discoverLove]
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
                        decision = RequestDecision(label: language[.discoverRemove], explanation: previous.name +
                            "\n\n" + language[.discoverRemoveQuestion]) {
                            try await session.removeLovedArtist(previous)
                        }
                    }
                } else if !list.full {
                    loveButton(false) { decision = love(artist, on: session, language: language) }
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
        .confirmChoice($decision, language: language) { action in
            guard pending == nil else { return }
            list = nil
            message = ""
            pending = Task {
                message = await save(action, language: language, expired: expired)
                pending = nil
                revision += 1
            }
        }
        .onDisappear { pending?.cancel() }
    }
}

struct DiscoverChoicesScreen: View {
    @Environment(\.appLanguage) private var language
    let session: DroppedNeedle.LibrarySession
    let initial: String
    let expired: () -> Void
    var artistsOnly = false
    let close: () -> Void
    @Environment(\.listeningColors) private var colors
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
            #if os(iOS)
            HStack(spacing: 10) {
                PhoneAlbumButton(label: language[.back], icon: "arrow_left", raised: false, action: back)
                    .disabled(pending != nil)
                Text(artistsOnly || searching ? "Artists you love" : HomeShelf.told.title)
                    .font(.title3.weight(.semibold)).foregroundStyle(colors.text).fixedSize(horizontal: false, vertical: true).accessibilityAddTraits(.isHeader)
                Spacer()
                if !searching && !loading && pending == nil {
                    PhoneAlbumButton(label: language[.refresh], icon: "refresh_cw", raised: false) { message = ""; revision += 1 }
                }
            }
            #else
            HStack {
                Button(language[.back], action: back).disabled(pending != nil)
                Text(artistsOnly || searching ? "Artists you love" : HomeShelf.told.title).font(.headline).foregroundStyle(.tint)
                Spacer()
                if !searching && !loading && pending == nil {
                    Button(language[.refresh]) { message = ""; revision += 1 }
                }
            }.font(.caption)
            #endif
            if !message.isEmpty {
                #if os(iOS)
                Text(message).font(.subheadline).foregroundStyle(colors.accent)
                    .padding(.horizontal, 14).padding(.vertical, 10)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .phoneSurface(colors.accent.opacity(0.14), in: RoundedRectangle(cornerRadius: 12))
                #else
                Text(message).font(.caption).foregroundStyle(.tint)
                #endif
            }
            if pending != nil || loading { ProgressView() }
            else if let page {
                if artistsOnly || searching, let loved = page.loved {
                    if loved.full { Text("Artists you love is full · \(loved.limit)").foregroundStyle(.secondary) }
                    else { LoveSearch(session: session, loved: loved, expired: expired) { decision = love($0, on: session, language: language) } }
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
        .confirmChoice($decision, language: language) { action in
            guard !loading, pending == nil else { return }
            searching = false
            page = nil
            pending = Task {
                message = await save(action, language: language, expired: expired)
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
            LazyVStack(alignment: .leading, spacing: television ? 30 : 8) {
                Text(television ? "Suggestions reflect these choices on your DroppedNeedle account." : language[.discoverScope])
                    .font(television ? .body : .subheadline)
                    .foregroundStyle(.secondary)
                if !page.note.isEmpty { Text(page.note).foregroundStyle(.secondary) }
                if let loved = page.loved {
                    #if os(iOS)
                    HStack(spacing: 12) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Artists you love").font(.headline).foregroundStyle(colors.text).accessibilityAddTraits(.isHeader)
                            Text("\(loved.items.count) / \(loved.limit)").font(.caption).foregroundStyle(colors.muted)
                        }
                        Spacer()
                        if !loved.full {
                            Button("Add artist") { searching = true }.listeningPrimary()
                        }
                    }
                    .padding(.top, 12)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    #else
                    Text("Artists you love · \(loved.items.count) / \(loved.limit)")
                    if !loved.full { Button("Add artist") { searching = true } }
                    #endif
                }
                if rows.isEmpty { Text("No saved preferences here yet.").foregroundStyle(.secondary) }
                ForEach(rows.indices, id: \.self) { index in
                    let row = rows[index]
                    let needsHeading = index > 0 ? rows[index - 1].section != row.section
                        : television || page.loved == nil || !row.key.hasPrefix("love:")
                    if needsHeading {
                        Text(row.section).font(.headline).foregroundStyle(.tint)
                            .padding(.top, television ? 0 : 12).accessibilityAddTraits(.isHeader)
                    }
                    #if os(iOS)
                    HStack(spacing: 12) {
                        if let tile = row.tile {
                            AlbumThumbnail(session: session, id: "", side: 48, tile: tile)
                                .background(colors.surface)
                                .clipShape(RoundedRectangle(cornerRadius: tile.hasPrefix("artist:") ? 24 : 8))
                                .accessibilityHidden(true)
                        }
                        VStack(alignment: .leading, spacing: 3) {
                            Text(row.title).font(.body.weight(.semibold)).foregroundStyle(colors.text)
                            if !row.subtitle.isEmpty { Text(row.subtitle).font(.caption).foregroundStyle(colors.muted) }
                        }
                        Spacer(minLength: 8)
                        if row.editable {
                            Button {
                                decision = RequestDecision(label: row.action, explanation:
                                    row.title + "\n" + row.subtitle + "\n\n" + row.explanation) {
                                    try await session.undoChoice(row)
                                }
                            } label: {
                                Text(row.action).font(.subheadline.weight(.semibold)).foregroundStyle(colors.accent)
                                    .frame(minWidth: 44, minHeight: 44)
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel(row.action + " · " + row.title)
                        }
                    }
                    .frame(maxWidth: .infinity, minHeight: 48, alignment: .leading)
                    if index + 1 < rows.count && rows[index + 1].section == row.section { Divider() }
                    #else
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
                    .focusable(!row.editable)
                    Divider()
                    #endif
                }
            }.padding(television ? 26 : 4)
        }
    }
}

private struct LoveSearch: View {
    @Environment(\.appLanguage) private var language
    let session: DroppedNeedle.LibrarySession
    let loved: LovedArtists
    let expired: () -> Void
    let select: (CatalogArtist) -> Void
    @Environment(\.listeningColors) private var colors
    @State private var query = ""
    @State private var matches: CatalogMatches?
    @State private var failed = false
    @State private var pending: Task<Void, Never>?

    private var canSearch: Bool {
        pending == nil && query.trimmingCharacters(in: .whitespacesAndNewlines).utf16.count >= 2
    }

    private func search() {
        guard canSearch else { return }
        failed = false
        matches = nil
        pending = Task {
            defer { pending = nil }
            do { matches = try await session.suggestLovedArtists(query) }
            catch DNError.signedOut { expired() }
            catch { failed = true }
        }
    }

    #if os(iOS)
    private func match(_ artist: CatalogArtist, included: Bool) -> some View {
        HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 3) {
                Text(artist.name).font(.body.weight(.semibold)).foregroundStyle(colors.text)
                if !artist.detail.isEmpty { Text(artist.detail).font(.caption).foregroundStyle(colors.muted) }
                Text(language[included ? .discoverAlreadyLoved : .discoverLove])
                    .font(.subheadline.weight(.semibold)).foregroundStyle(included ? colors.muted : colors.accent)
            }
            Spacer(minLength: 8)
            Image(systemName: included ? "heart.fill" : "heart")
                .font(.title3).foregroundStyle(colors.accent).accessibilityHidden(true)
        }
        .padding(.vertical, 12)
        .frame(maxWidth: .infinity, minHeight: 48, alignment: .leading)
        .contentShape(Rectangle())
    }
    #endif
    var body: some View {
        Text("DroppedNeedle may send your search to MusicBrainz.")
            .font(television ? .body : .subheadline)
            .foregroundStyle(.secondary)
        HStack(spacing: 10) {
            #if os(iOS)
            TextField("Artist name · 2 or more characters", text: $query).disabled(pending != nil)
                .onChange(of: query) { _ in matches = nil; failed = false }
                .listeningInput()
                .submitLabel(.search)
                .onSubmit(search)
            Button(action: search) {
                Image(systemName: "magnifyingglass").frame(minWidth: 24, minHeight: 24)
            }
            .accessibilityLabel(language[.search])
            .listeningPrimary()
            .disabled(!canSearch)
            #else
            TextField("Artist name · 2 or more characters", text: $query).disabled(pending != nil)
                .onChange(of: query) { _ in matches = nil; failed = false }
            Button("Search", action: search).disabled(!canSearch)
            #endif
        }.onDisappear { pending?.cancel() }
        if pending != nil { ProgressView() }
        if failed { Text("Search unavailable. Try again.") }
        if let matches {
            let artists = matches.artists
            if matches.incomplete { Text("Some results are unavailable.").foregroundStyle(.secondary) }
            if artists.isEmpty { Text("No matching artists.").foregroundStyle(.secondary) }
            ScrollView {
                LazyVStack(alignment: .leading, spacing: television ? 30 : 0) {
                    ForEach(artists) { artist in
                        #if os(iOS)
                        if loved[artist.id] != nil {
                            match(artist, included: true).accessibilityElement(children: .combine)
                        } else {
                            Button { select(artist) } label: { match(artist, included: false) }
                                .buttonStyle(.plain)
                        }
                        if artist.id != artists.last?.id { Divider() }
                        #else
                        VStack(alignment: .leading) {
                            Text(artist.name)
                            if !artist.detail.isEmpty { Text(artist.detail).foregroundStyle(.secondary) }
                            if loved[artist.id] != nil { Text(language[.discoverAlreadyLoved]).foregroundStyle(.tint) }
                            else { Button(language[.discoverLove]) { select(artist) } }
                        }
                        .focusable(loved[artist.id] != nil)
                        Divider()
                        #endif
                    }
                }.padding(television ? 26 : 4)
            }
        }
    }
}

struct RecommendationFeedback: View {
    @Environment(\.appLanguage) private var language
    let session: DroppedNeedle.LibrarySession
    let pick: Recommendation
    let expired: () -> Void
    let close: (Bool) -> Void
    @Environment(\.listeningColors) private var colors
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
        VStack(alignment: .leading, spacing: television ? 16 : 12) {
            #if os(iOS)
            HStack(spacing: 10) {
                let done = visitedTaste || !message.isEmpty
                PhoneAlbumButton(label: done ? language[.discoverDone] : language[.back],
                                 icon: done ? "check" : "arrow_left", raised: false, action: back)
                    .disabled(pending != nil)
                Text(language[.discoverFeedback]).font(.title3.weight(.semibold)).foregroundStyle(colors.text).fixedSize(horizontal: false, vertical: true).accessibilityAddTraits(.isHeader)
                Spacer()
            }
            #else
            HStack {
                Button(message.isEmpty ? language[.back] : language[.discoverDone], action: back).disabled(pending != nil)
                Text(language[.discoverFeedback]).font(.headline).foregroundStyle(.tint)
            }
            #endif
            ScrollView {
                VStack(alignment: .leading, spacing: television ? 30 : 6) {
                    #if os(iOS)
                    HStack(spacing: 12) {
                        AlbumThumbnail(session: session, id: "", side: 76, tile: pick.coverTile)
                            .background(colors.surface)
                            .clipShape(RoundedRectangle(cornerRadius: 10))
                            .accessibilityHidden(true)
                        VStack(alignment: .leading, spacing: 4) {
                            Text(pick.title).font(.title3.weight(.semibold)).foregroundStyle(colors.text)
                            Text(pick.artist).font(.subheadline).foregroundStyle(colors.muted)
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.bottom, 6)
                    if !message.isEmpty {
                        Text(message).font(.subheadline).foregroundStyle(colors.accent)
                            .padding(.horizontal, 14).padding(.vertical, 10)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .phoneSurface(colors.accent.opacity(0.14), in: RoundedRectangle(cornerRadius: 12))
                    }
                    #else
                    Text(pick.title).font(.title2)
                    Text(pick.artist).foregroundStyle(.secondary)
                    if !message.isEmpty { Text(message).foregroundStyle(.tint) }
                    #endif
                    if loading || pending != nil { ProgressView() }
                    else if let review { options(review) }
                    else {
                        Text(language[.pickReviewFailed])
                        #if os(iOS)
                        Button(language[.retry]) { revision += 1 }.listeningSecondary()
                        #else
                        Button(language[.retry]) { revision += 1 }
                        #endif
                    }
                }.frame(maxWidth: .infinity, alignment: .leading).padding(television ? 36 : 4)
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
        .confirmChoice($decision, language: language) { action in
            guard !loading, pending == nil else { return }
            review = nil
            pending = Task {
                message = await save(action, language: language, expired: expired)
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
            #if os(iOS)
            VStack(alignment: .leading, spacing: 10) {
                if let reason {
                    Text(reason.text).font(.subheadline).foregroundStyle(colors.muted)
                    if !reason.seeds.isEmpty {
                        Button(language[.tuneArtists]) { tune = reason.seeds }.listeningSecondary()
                    }
                } else if explaining {
                    ProgressView()
                } else {
                    if noDetails { Text(language[.pickNoDetails]).font(.subheadline).foregroundStyle(colors.muted) }
                    Button { explaining = true } label: {
                        Label(noDetails ? language[.pickRetryDetails] : language[.whyAlbum], systemImage: "info.circle")
                            .font(.subheadline.weight(.medium)).foregroundStyle(colors.accent)
                            .frame(minHeight: 44)
                    }.buttonStyle(.plain)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            Divider()
            #else
            if let reason {
                Text(reason.text).foregroundStyle(.secondary)
                if !reason.seeds.isEmpty { Button(language[.tuneArtists]) { tune = reason.seeds } }
            } else if explaining { ProgressView() }
            else {
                if noDetails { Text(language[.pickNoDetails]).foregroundStyle(.secondary) }
                Button(noDetails ? language[.pickRetryDetails] : language[.whyAlbum]) { explaining = true }
            }
            #endif
        }
        if !current.previous.isEmpty {
            ForEach(current.previous.indices, id: \.self) { index in
                let answer = current.previous[index]
                #if os(iOS)
                HStack(spacing: 12) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(answer.title).font(.body.weight(.semibold)).foregroundStyle(colors.text)
                        Text(answer.label(language) ?? language[.managedByDN]).font(.caption).foregroundStyle(colors.muted)
                    }
                    Spacer(minLength: 8)
                    if answer.label(language) != nil {
                        Button {
                            decision = RequestDecision(label: language[.undoAnswer], explanation:
                                language[.removePickQuestion] + "\n\n" + answer.title) {
                                try await session.undoAnswer(answer)
                            }
                        } label: {
                            Text(language[.undoAnswer]).font(.subheadline.weight(.semibold)).foregroundStyle(colors.accent)
                                .frame(minHeight: 44)
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel(language[.undoAnswer] + " · " + answer.title)
                    }
                }
                .padding(.vertical, 8)
                .frame(maxWidth: .infinity, alignment: .leading)
                #else
                Text(answer.title + " · " + (answer.label(language) ?? language[.managedByDN]))
                if answer.label(language) != nil {
                    Button(language[.undoAnswer]) {
                        decision = RequestDecision(label: language[.undoAnswer], explanation:
                            language[.removePickQuestion] + "\n\n" + answer.title) {
                            try await session.undoAnswer(answer)
                        }
                    }
                }
                #endif
            }
        } else if current.actions.isEmpty {
            Text(language[.hideNeedsArtist])
        } else {
            Text(language[.discoverScope])
                .font(television ? .body : .subheadline)
                .foregroundStyle(.secondary)
            ForEach(current.actions, id: \.rawValue) { action in
                #if os(iOS)
                Button {
                    let target = action == .artist ? pick.artist : pick.title + " · " + pick.artist
                    decision = RequestDecision(label: language[action.title], explanation:
                        target + "\n\n" + language[.savePickQuestion]) {
                        _ = try await session.answerRecommendation(current, action: action)
                    }
                } label: {
                    HStack(spacing: 12) {
                        Image(systemName: feedbackIcon(action))
                            .frame(width: 22).foregroundStyle(colors.muted).accessibilityHidden(true)
                        Text(language[action.title]).font(.body.weight(.medium)).foregroundStyle(colors.text)
                    }
                    .padding(.vertical, 8)
                    .frame(maxWidth: .infinity, minHeight: 48, alignment: .leading)
                    .contentShape(Rectangle())
                }.buttonStyle(.plain)
                #else
                Button(language[action.title]) {
                    let target = action == .artist ? pick.artist : pick.title + " · " + pick.artist
                    decision = RequestDecision(label: language[action.title], explanation:
                        target + "\n\n" + language[.savePickQuestion]) {
                        _ = try await session.answerRecommendation(current, action: action)
                    }
                }
                #endif
            }
        }
    }
}
#endif
