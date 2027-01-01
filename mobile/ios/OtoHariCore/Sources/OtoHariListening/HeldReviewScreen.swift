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
    @Environment(\.listeningColors) private var colors

    @Environment(\.appLanguage) private var language
    @State private var review: HeldReview?
    @State private var current: HeldEntry?
    @State private var selected = Set<Int>()
    @State private var prompt: HeldPrompt?
    @State private var actions = false
    @State private var checking = false
    @State private var matching = false
    @State private var revision = 0
    @State private var loadingMore = false
    @State private var failed = false
    @State private var saving: Task<Void, Never>?
    @State private var receipt = ""
    @FocusState private var confirmationBack: Bool

    var body: some View {
        PreviewHost(player: player, expired: expired, back: back) {
            VStack(alignment: .leading, spacing: television ? 24 : 12) {
                if saving != nil { ProgressView("Updating held files…") }
                else {
                    HStack(spacing: television ? 12 : 10) {
                        if prompt == nil { PageAction(label: "Back", icon: "arrow_left", action: back) }
                        else {
                            #if os(iOS)
                            PhoneAlbumButton(label: "Cancel", icon: "arrow_left", raised: false, action: back)
                            #else
                            Button("Cancel", action: back).focused($confirmationBack)
                            #endif
                        }
                        #if os(iOS)
                        Text(prompt?.title ?? (checking ? "Check album edition" : matching ? "Match to album" : "Held files"))
                            .font(prompt == nil && !checking && !matching ? .largeTitle.bold() : .title3.weight(.semibold))
                            .foregroundStyle(prompt == nil && !checking && !matching ? colors.accent : colors.text)
                            .lineLimit(1)
                        #else
                        Text(prompt?.title ?? (checking ? "Check album edition" : matching ? "Match to album" : "Held files"))
                            .font(.headline)
                            .foregroundStyle(.tint)
                        #endif
                        Spacer()
                        if prompt == nil && !matching && !checking && !actions {
                            PageAction(label: "Refresh", icon: "refresh_cw") { receipt = ""; loadingMore = false; revision += 1 }
                        }
                    }
                    if let prompt { confirmation(prompt) }
                    else {
                        if !receipt.isEmpty {
                            #if os(iOS)
                            Text(receipt).font(.subheadline).foregroundStyle(colors.accent)
                                .padding(.horizontal, 14).padding(.vertical, 10)
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .phoneSurface(colors.accent.opacity(0.14), in: RoundedRectangle(cornerRadius: 12))
                            #else
                            Text(receipt).font(.caption).foregroundStyle(.tint)
                            #endif
                        }
                        if failed { Text("Couldn’t load held files. Check your connection and DN version.") }
                        if let review {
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
                        } else if !failed { ProgressView() }
                    }
                }
                Spacer(minLength: 0)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        }
        .onDisappear { saving?.cancel() }
        .task(id: revision) {
            let prior = loadingMore ? review : nil
            if prior == nil {
                review = nil
                actions = false
                current = nil
            }
            failed = false
            defer { if !Task.isCancelled { loadingMore = false } }
            do {
                let response: HeldReview
                if let prior { response = try await session.moreHeld(prior) }
                else { response = try await session.heldReview(task: taskID) }
                try Task.checkCancellation()
                review = response
                if prior == nil, taskID != nil, !response.hasMore, response.entries.count == 1,
                   let entry = response.entries.first { open(entry) }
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
        else if current != nil && (taskID == nil || review?.entries.count != 1 || review?.hasMore == true) { current = nil }
        else { close() }
    }

    private func confirmation(_ pending: HeldPrompt) -> some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: television ? 28 : 12) {
                #if os(iOS)
                Text(pending.effect)
                    .font(.subheadline).foregroundStyle(colors.text)
                    .padding(14)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
                    .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line))
                ForEach(pending.names.indices, id: \.self) { index in
                    Text(pending.names[index]).font(.subheadline).foregroundStyle(colors.text)
                        .padding(.horizontal, 14).padding(.vertical, 10)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 12))
                        .overlay(RoundedRectangle(cornerRadius: 12).stroke(colors.line))
                }
                if pending.destructive {
                    Button(role: .destructive) { submit(pending) } label: {
                        Text("Confirm " + pending.title.lowercased())
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(.white)
                            .frame(maxWidth: .infinity, minHeight: 48)
                            .background(Color.red, in: RoundedRectangle(cornerRadius: 14))
                    }.buttonStyle(.plain)
                } else {
                    Button("Confirm " + pending.title.lowercased()) { submit(pending) }
                        .listeningPrimary()
                }
                #else
                Text(pending.effect)
                ForEach(pending.names.indices, id: \.self) { index in
                    Text(pending.names[index]).font(.body).focusable()
                }
                Button("Confirm " + pending.title.lowercased(), role: pending.destructive ? .destructive : nil) { submit(pending) }
                #endif
            }.padding(television ? 28 : 4)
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
            loadingMore = false
            revision += 1
        }
    }

    private func groups(_ page: HeldReview) -> some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: television ? 28 : 10) {
                Text(page.scope).font(.headline).foregroundStyle(.tint)
                if page.entries.isEmpty && !page.hasMore { Text("No held files to review.").foregroundStyle(.secondary) }
                else {
                    Text("DN paused these imports. Check why each file was held before choosing what to do.")
                        .font(television ? .body : .subheadline)
                        .foregroundStyle(.secondary)
                }
                if !page.rechecks.isEmpty {
                    #if os(iOS)
                    Button("Recheck fingerprints") {
                        prompt = HeldPrompt(title: "Recheck", effect: "DN can import files it identifies in these entries.",
                                            names: page.rechecks.map(\.title)) { try await session.recheckHeld(page) }
                    }.listeningSecondary()
                    #else
                    Button("Recheck fingerprints") {
                        prompt = HeldPrompt(title: "Recheck", effect: "DN can import files it identifies in these entries.",
                                            names: page.rechecks.map(\.title)) { try await session.recheckHeld(page) }
                    }
                    #endif
                }
                ForEach(page.entries) { row in
                    let count = row.files.count == 1 ? "1 file" : "\(row.files.count) files"
                    let meta = [row.artist, row.source, row.ownerName, count].filter { !$0.isEmpty }.joined(separator: " · ")
                    #if os(iOS)
                    VStack(alignment: .leading, spacing: 8) {
                        Text(row.title).font(.headline).foregroundStyle(colors.text)
                        Text(meta).font(.caption).foregroundStyle(colors.muted)
                        if let file = row.files.first(where: { !$0.reason.isEmpty }) {
                            Text(file.reason).font(.subheadline).foregroundStyle(colors.text)
                        }
                        if let date = row.expires {
                            Text("Expires " + date.formatted(date: .abbreviated, time: .shortened))
                                .font(.caption).foregroundStyle(colors.muted)
                        }
                        Button("Review files") { open(row) }.listeningSecondary().frame(minHeight: 44)
                    }
                    .padding(14)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
                    .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line))
                    #else
                    VStack(alignment: .leading, spacing: 10) {
                        Text(row.title).font(.headline)
                        Text(meta).foregroundStyle(.secondary)
                        if let file = row.files.first(where: { !$0.reason.isEmpty }) { Text(file.reason).font(.subheadline) }
                        if let date = row.expires { Text("Expires " + date.formatted(date: .abbreviated, time: .shortened)).font(.caption) }
                        Button("Review") { open(row) }
                    }
                    Divider()
                    #endif
                }
                if page.hasMore {
                    if loadingMore { ProgressView() }
                    else {
                        let count = page.total.map { $0 > page.entries.count ? " · \(page.entries.count) / \($0)" : "" } ?? ""
                        Button(language[.loadMore] + count) { loadingMore = true; revision += 1 }
                        #if os(iOS)
                            .listeningSecondary()
                        #endif
                    }
                }
            }.padding(television ? 28 : 4)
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
            LazyVStack(alignment: .leading, spacing: television ? 26 : 10) {
                Text(entry.title).font(.title2.bold())
                Text([entry.artist, entry.source, entry.ownerName, review?.scope ?? ""].filter { !$0.isEmpty }.joined(separator: " · "))
                    .font(television ? .body : .subheadline).foregroundStyle(.secondary)
                if entry.state != "held" { Text("DN is already handling these files.").foregroundStyle(.secondary) }
                else {
                    #if os(iOS)
                    Button(selected.count == entry.files.count ? "Deselect all" : "Select all") {
                        selected = selected.count == entry.files.count ? [] : Set(entry.files.map(\.id))
                    }.listeningSecondary()
                    #else
                    Button(selected.count == entry.files.count ? "Deselect all" : "Select all") {
                        selected = selected.count == entry.files.count ? [] : Set(entry.files.map(\.id))
                    }
                    #endif
                }
                ForEach(entry.files) { file in
                    #if os(iOS)
                    let checked = selected.contains(file.id)
                    VStack(alignment: .leading, spacing: 8) {
                        Text(file.title).font(.headline).foregroundStyle(colors.text)
                        if file.title != file.name { Text(file.name).font(.caption).foregroundStyle(colors.muted) }
                        if !file.reason.isEmpty { Text(file.reason).font(.subheadline).foregroundStyle(colors.text) }
                        if !file.detail.isEmpty { Text(file.detail).font(.caption).foregroundStyle(colors.muted) }
                        HStack(spacing: 12) {
                            if entry.state == "held" {
                                Button {
                                    if !selected.insert(file.id).inserted { selected.remove(file.id) }
                                } label: {
                                    Label(checked ? "Selected" : "Select", systemImage: checked ? "checkmark.square.fill" : "square")
                                        .foregroundStyle(checked ? colors.accent : colors.text)
                                        .frame(minHeight: 44)
                                }.buttonStyle(.plain).accessibilityLabel(file.title).accessibilityAddTraits(checked ? .isSelected : [])
                                Spacer(minLength: 0)
                            }
                            CatalogSampleButton(session: session, player: player, item: file.sample(artist: entry.artist))
                        }.listeningSecondary()
                    }
                    .padding(14)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .phoneSurface(entry.state == "held" && checked ? colors.accent.opacity(0.08) : colors.surface,
                                  in: RoundedRectangle(cornerRadius: 14))
                    .overlay(RoundedRectangle(cornerRadius: 14).stroke(entry.state == "held" && checked ? colors.accent : colors.line))
                    #else
                    VStack(alignment: .leading, spacing: television ? 18 : 8) {
                        Text(file.title).font(.headline)
                        if file.title != file.name { Text(file.name).foregroundStyle(.secondary) }
                        if !file.reason.isEmpty { Text(file.reason) }
                        if !file.detail.isEmpty { Text(file.detail).foregroundStyle(.secondary) }
                        HStack(spacing: television ? 28 : 12) {
                            if entry.state == "held" {
                                Button(selected.contains(file.id) ? "✓ Selected" : "Select") {
                                    if !selected.insert(file.id).inserted { selected.remove(file.id) }
                                }
                            }
                            CatalogSampleButton(session: session, player: player, item: file.sample(artist: entry.artist))
                        }.listeningSecondary()
                    }
                    Divider()
                    #endif
                }
                if television && entry.state == "held" && !selected.isEmpty && entry.files.count > 3 {
                    Button("Actions (\(selected.count))") { actions = true }
                }
            }.padding(television ? 28 : 4)
        }
    }

    private func choices(_ page: HeldReview, _ entry: HeldEntry) -> some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: television ? 26 : 10) {
                Text(entry.title).font(.title2.bold())
                Text("Each action applies only to the eligible files in your selection.")
                    .font(television ? .caption : .subheadline).foregroundStyle(.secondary)
                Group {
                    let check = entry.editionFiles(selected)
                    if !check.isEmpty {
                        #if os(iOS)
                        Button("Check album edition (\(check.count))") { checking = true }.listeningSecondary()
                        #else
                        Button("Check album edition (\(check.count))") { checking = true }
                        #endif
                    }
                    ForEach(HeldAction.allCases, id: \.self) { action in
                        let count = entry.eligible(selected, action).count
                        if count > 0 {
                            #if os(iOS)
                            Button(role: action == .discard ? .destructive : nil) {
                                if action == .match { matching = true }
                                else { choose(page, entry, action) }
                            } label: {
                                VStack(alignment: .leading, spacing: 4) {
                                    Text(action.label + " (\(count))")
                                        .font(.headline)
                                        .foregroundStyle(action == .discard ? Color.red : colors.accent)
                                    Text(entry.effect(action)).font(.subheadline).foregroundStyle(colors.muted)
                                }
                                .multilineTextAlignment(.leading)
                                .padding(14)
                                .frame(maxWidth: .infinity, minHeight: 54, alignment: .leading)
                                .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
                                .overlay(RoundedRectangle(cornerRadius: 14)
                                    .stroke(action == .discard ? Color.red.opacity(0.45) : colors.line))
                            }.buttonStyle(.plain)
                            #else
                            Button(role: action == .discard ? .destructive : nil) {
                                if action == .match { matching = true }
                                else { choose(page, entry, action) }
                            } label: {
                                VStack(alignment: .leading, spacing: 4) {
                                    Text(action.label + " (\(count))").font(.headline)
                                }.multilineTextAlignment(.leading)
                                    .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                            }
                            #endif
                        }
                    }
                }
            }.padding(television ? 28 : 4)
        }
    }
}

private struct HeldMatch: View {
    let session: DroppedNeedle.LibrarySession
    let entry: HeldEntry
    let expired: () -> Void
    let choose: (HeldAlbum) -> Void
    @Environment(\.listeningColors) private var colors
    @State private var term = ""
    @State private var query: String?
    @State private var message = ""
    @State private var hits: [HeldAlbum] = []

    var body: some View {
        #if os(iOS)
        TextField("Album or artist", text: $term)
            .disabled(query != nil)
            .onAppear { term = String(entry.title.prefix(256)) }
            .onChange(of: term) { _ in hits = []; message = "" }
            .listeningInput()
        Button("Search albums") { hits = []; message = ""; query = term }
            .listeningPrimary()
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
        #else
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
        #endif
        if query != nil { ProgressView() }
        if !message.isEmpty { Text(message).foregroundStyle(.secondary) }
        ScrollView {
            LazyVStack(alignment: .leading, spacing: television ? 26 : 10) {
                ForEach(hits) { album in
                    #if os(iOS)
                    Button { choose(album) } label: {
                        HStack(spacing: 10) {
                            Text(album.label).font(.body.weight(.medium)).foregroundStyle(colors.text)
                                .multilineTextAlignment(.leading)
                            Spacer(minLength: 8)
                            AppGlyph(name: "chevron_right").frame(width: 16, height: 16).foregroundStyle(colors.muted)
                        }
                        .padding(.horizontal, 14).padding(.vertical, 14)
                        .frame(maxWidth: .infinity, minHeight: 48, alignment: .leading)
                        .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
                        .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line))
                    }.buttonStyle(.plain)
                    #else
                    Button(album.label) { choose(album) }
                    #endif
                }
            }.padding(television ? 24 : 4)
        }
    }
}
#endif
