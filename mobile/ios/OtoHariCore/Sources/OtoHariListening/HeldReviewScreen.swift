#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

private struct HeldPrompt {
    let title, effect: String
    let names: [String]
    var destructive = false
    let send: () async throws -> String
}

struct HeldReviewScreen: View {
    let session: DroppedNeedle.LibrarySession
    let player: LibraryPlayer
    let taskID: String?
    let expired: () -> Void
    let close: () -> Void

    @State private var review: HeldReview?
    @State private var current: HeldEntry?
    @State private var selected = Set<Int>()
    @State private var prompt: HeldPrompt?
    @State private var actions = false
    @State private var checking = false
    @State private var matching = false
    @State private var revision = 0
    @State private var failed = false
    @State private var saving: Task<Void, Never>?
    @State private var receipt = ""
    @FocusState private var confirmationBack: Bool

    var body: some View {
        PreviewHost(player: player, expired: expired, back: back) {
            VStack(alignment: .leading, spacing: television ? 24 : 12) {
                if saving != nil { ProgressView("Updating held files…") }
                else {
                    HStack {
                        if prompt == nil { PageAction(label: "Back", icon: "arrow_left", action: back) }
                        else { Button("Cancel", action: back).focused($confirmationBack) }
                        Text(prompt?.title ?? (checking ? "Check album edition" : matching ? "Match to album" : "Held files"))
                            .font(!television && prompt == nil && !checking && !matching ? .largeTitle.bold() : .headline)
                            .foregroundStyle(.tint)
                        Spacer()
                        if prompt == nil && !matching && !checking && !actions {
                            PageAction(label: "Refresh", icon: "refresh_cw") { receipt = ""; revision += 1 }
                        }
                    }
                    if let prompt { confirmation(prompt) }
                    else {
                        if !receipt.isEmpty { Text(receipt).font(.caption).foregroundStyle(.tint) }
                        if failed { Text("Couldn’t load held files. Check your connection and DN version.") }
                        else if let review {
                            if let entry = current {
                                if checking {
                                    HeldEditionScreen(session: session, entry: entry, expired: expired) { plan, override in
                                        let targets = entry.editionFiles(selected)
                                        let warning = override ? " No library files match this edition." : ""
                                        prompt = HeldPrompt(title: plan.button, effect: plan.label + "\n" + plan.summary + warning,
                                                            names: targets.map(\.name)) {
                                            try await session.applyHeldPlan(review, plan: plan, ids: Set(targets.map(\.id)), useAnyway: override)
                                        }
                                    }
                                } else if matching {
                                    HeldMatch(session: session, entry: entry, expired: expired) {
                                        choose(review, entry, .match, album: $0)
                                    }
                                } else {
                                    #if os(tvOS)
                                    if entry.state == "held" && !selected.isEmpty {
                                        Button(actions ? "Review selection" : "Actions (\(selected.count))") { actions.toggle() }
                                    }
                                    #endif
                                    if actions { choices(review, entry) }
                                    else {
                                        files(entry)
                                        #if os(iOS)
                                        if entry.state == "held" {
                                            Button { actions = true } label: {
                                                Text(selected.isEmpty ? "Select files" : "Actions (\(selected.count))")
                                                    .frame(maxWidth: .infinity, minHeight: 36)
                                            }.listeningPrimary().disabled(selected.isEmpty)
                                        }
                                        #endif
                                    }
                                }
                            } else { groups(review) }
                        } else { ProgressView() }
                    }
                }
                Spacer(minLength: 0)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        }
        .onDisappear { saving?.cancel() }
        .task(id: revision) {
            review = nil
            actions = false
            current = nil
            failed = false
            do {
                let response = try await session.heldReview(task: taskID)
                try Task.checkCancellation()
                review = response
                if taskID != nil, response.entries.count == 1, let entry = response.entries.first { open(entry) }
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch { if !Task.isCancelled { failed = true } }
        }
    }

    private func open(_ entry: HeldEntry) {
        current = entry
        selected = Set(entry.files.map(\.id))
    }

    private func back() {
        guard saving == nil else { return }
        if prompt != nil { prompt = nil }
        else if checking { checking = false }
        else if matching { matching = false }
        else if actions { actions = false }
        else if current != nil && (taskID == nil || review?.entries.count != 1) { current = nil }
        else { close() }
    }

    private func confirmation(_ pending: HeldPrompt) -> some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: television ? 28 : 14) {
                Text(pending.effect)
                ForEach(pending.names.indices, id: \.self) { index in
                    Text(pending.names[index]).font(.body)
                        #if os(tvOS)
                        .focusable()
                        #endif
                }
                Button("Confirm " + pending.title.lowercased(), role: pending.destructive ? .destructive : nil) { submit(pending) }
            }.padding(television ? 28 : 6)
        }.onAppear { confirmationBack = true }
    }

    private func submit(_ pending: HeldPrompt) {
        guard saving == nil else { return }
        saving = Task {
            do { receipt = try await pending.send() }
            catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch is RequestChanged { receipt = "Files or permissions changed. Check the latest list." }
            catch { receipt = "Couldn’t confirm the change. Check DN before trying again." }
            guard !Task.isCancelled else { return }
            prompt = nil
            matching = false
            checking = false
            saving = nil
            revision += 1
        }
    }

    private func groups(_ page: HeldReview) -> some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: television ? 28 : 14) {
                Text(page.scope).font(.headline).foregroundStyle(.tint)
                if page.entries.isEmpty { Text("No held files to review.") }
                else {
                    Text("DN paused these imports. Check why each file was held before choosing what to do.")
                        .foregroundStyle(.secondary)
                }
                if !page.rechecks.isEmpty {
                    Button("Recheck fingerprints") {
                        prompt = HeldPrompt(title: "Recheck", effect: "DN can import files it identifies in these entries.",
                                            names: page.rechecks.map(\.title)) { try await session.recheckHeld(page) }
                    }
                }
                ForEach(page.entries) { row in
                    VStack(alignment: .leading, spacing: 10) {
                        Text(row.title).font(.headline)
                        let count = row.files.count == 1 ? "1 file" : "\(row.files.count) files"
                        Text([row.artist, row.source, count].filter { !$0.isEmpty }.joined(separator: " · "))
                            .foregroundStyle(.secondary)
                        if let file = row.files.first(where: { !$0.reason.isEmpty }) { Text(file.reason).font(.subheadline) }
                        if let date = row.expires { Text("Expires " + date.formatted(date: .abbreviated, time: .shortened)).font(.caption) }
                        #if os(iOS)
                        Button("Review files") { open(row) }.listeningSecondary().frame(minHeight: 44)
                        #else
                        Button("Review") { open(row) }
                        #endif
                    }
                    Divider()
                }
            }.padding(television ? 28 : 6)
        }
    }

    private func choose(_ page: HeldReview, _ entry: HeldEntry, _ action: HeldAction, album: HeldAlbum? = nil) {
        let targets = entry.eligible(selected, action)
        let text = [entry.title, album?.label, entry.effect(action)].compactMap { $0 }.joined(separator: "\n")
        prompt = HeldPrompt(title: action.label, effect: text, names: targets.map(\.name), destructive: action == .discard) {
            try await session.applyHeld(page, entry: entry, ids: Set(targets.map(\.id)), action: action, album: album)
        }
    }

    private func files(_ entry: HeldEntry) -> some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: television ? 26 : 12) {
                Text(entry.title).font(.title2.bold())
                Text([entry.artist, entry.source, review?.scope ?? ""].filter { !$0.isEmpty }.joined(separator: " · ")).foregroundStyle(.secondary)
                if entry.state != "held" { Text("DN is already handling these files.") }
                else {
                    Button(selected.count == entry.files.count ? "Deselect all" : "Select all") {
                        selected = selected.count == entry.files.count ? [] : Set(entry.files.map(\.id))
                    }
                }
                ForEach(entry.files) { file in
                    VStack(alignment: .leading, spacing: television ? 18 : 8) {
                        Text(file.title).font(.headline)
                        if file.title != file.name { Text(file.name).foregroundStyle(.secondary) }
                        if !file.reason.isEmpty { Text(file.reason) }
                        if !file.detail.isEmpty { Text(file.detail).foregroundStyle(.secondary) }
                        HStack(spacing: television ? 28 : 12) {
                            if entry.state == "held" {
                                #if os(iOS)
                                let checked = selected.contains(file.id)
                                Button {
                                    if !selected.insert(file.id).inserted { selected.remove(file.id) }
                                } label: {
                                    Label(checked ? "Selected" : "Select", systemImage: checked ? "checkmark.square.fill" : "square")
                                        .frame(minHeight: 44)
                                }.buttonStyle(.plain).accessibilityLabel(file.title).accessibilityAddTraits(checked ? .isSelected : [])
                                Spacer(minLength: 0)
                                #else
                                Button(selected.contains(file.id) ? "✓ Selected" : "Select") {
                                    if !selected.insert(file.id).inserted { selected.remove(file.id) }
                                }
                                #endif
                            }
                            CatalogSampleButton(session: session, player: player, item: file.sample(artist: entry.artist))
                        }.listeningSecondary()
                    }
                    Divider()
                }
                if television && entry.state == "held" && !selected.isEmpty && entry.files.count > 3 {
                    Button("Actions (\(selected.count))") { actions = true }
                }
            }.padding(television ? 28 : 6)
        }
    }

    private func choices(_ page: HeldReview, _ entry: HeldEntry) -> some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: television ? 26 : 12) {
                Text(entry.title).font(.title2.bold())
                Text("Each action applies only to the eligible files in your selection.").font(.caption)
                Group {
                    let check = entry.editionFiles(selected)
                    if !check.isEmpty { Button("Check album edition (\(check.count))") { checking = true } }
                    ForEach(HeldAction.allCases, id: \.self) { action in
                        let count = entry.eligible(selected, action).count
                        if count > 0 {
                            Button(role: action == .discard ? .destructive : nil) {
                                if action == .match { matching = true }
                                else { choose(page, entry, action) }
                            } label: {
                                VStack(alignment: .leading, spacing: 4) {
                                    Text(action.label + " (\(count))").font(.headline)
                                    #if os(iOS)
                                    Text(entry.effect(action)).font(.subheadline).foregroundStyle(.secondary)
                                    #endif
                                }.multilineTextAlignment(.leading)
                                    .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                            }
                        }
                    }
                }
            }.padding(television ? 28 : 6)
        }
    }
}

private struct HeldMatch: View {
    let session: DroppedNeedle.LibrarySession
    let entry: HeldEntry
    let expired: () -> Void
    let choose: (HeldAlbum) -> Void
    @State private var term = ""
    @State private var query: String?
    @State private var message = ""
    @State private var hits: [HeldAlbum] = []

    var body: some View {
        TextField("Album or artist", text: $term)
            .disabled(query != nil)
            .onAppear { term = String(entry.title.prefix(256)) }
            .onChange(of: term) { _ in hits = []; message = "" }
        Button("Search albums") { hits = []; message = ""; query = term }
            .disabled(query != nil || term.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            .task(id: query) {
                guard let value = query else { return }
                do {
                    let result = try await session.heldAlbums(query: value)
                    try Task.checkCancellation()
                    hits = result
                    if result.isEmpty { message = "No matching albums." }
                } catch DNError.signedOut { if !Task.isCancelled { expired() } }
                catch { if !Task.isCancelled { message = "Couldn’t search albums." } }
                if !Task.isCancelled { query = nil }
            }
        if query != nil { ProgressView() }
        if !message.isEmpty { Text(message) }
        ScrollView {
            LazyVStack(alignment: .leading, spacing: television ? 26 : 12) {
                ForEach(hits) { album in Button(album.label) { choose(album) } }
            }.padding(television ? 24 : 6)
        }
    }
}
#endif
