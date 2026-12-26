#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore
import OtoHariHome
import OtoHariPlayback

enum MixSource { case library, downloads }

struct MixBuilder: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var uiColors
    let session: DroppedNeedle.LibrarySession
    @ObservedObject var player: LibraryPlayer
    @ObservedObject var model: HomeModel
    let expired: () -> Void
    let open: (Pin) -> Void
    let source: MixSource
    private var downloadedOnly: Bool { session.offlineOnly || source == .downloads }
    let close: () -> Void
    @State private var editing: UUID?
    @State private var name = ""
    @State private var mode = MixMode.artists
    @State private var seeds = [MixSeed]()
    @State private var query = ""
    @State private var results: MixResults?
    @State private var removal: LibraryMix?
    @State private var pending: Task<Void, Never>?
    @State private var message: String?
    private var title: String { name.trimmingCharacters(in: .whitespacesAndNewlines) }

    var body: some View {
        Group {
            #if os(iOS)
            phone
            #else
            televisionBuilder
            #endif
        }
        .onDisappear { pending?.cancel() }
        #if os(tvOS)
        .onExitCommand(perform: back)
        #endif
        .modalDialog("Remove mix?", isPresented: Binding(
            get: { removal != nil }, set: { if !$0 { removal = nil } }
        ), presenting: removal) { mix in
            Button("Remove", role: .destructive) { model.removeMix(mix) }
            Button("Cancel", role: .cancel) {}
        } message: { mix in Text("Remove \(mix.title) and its Home pin from this device?") }
    }

    #if os(tvOS)
    private var televisionBuilder: some View {
        VStack(spacing: 24) {
            HStack {
                Button(editing == nil ? "Back" : "Cancel", action: back)
                Spacer()
                if pending != nil { ProgressView() }
                else if let editing {
                    if !seeds.isEmpty {
                        let named = (1...120).contains(title.utf16.count)
                        let mix = LibraryMix(id: editing, title: named ? title : "My mix", mode: mode, seeds: seeds)
                        Button("Play mix") { play(mix) }
                        if model.canSaveMixes && named {
                            Button("Save") {
                                model.saveMix(mix)
                                if model.canSaveMixes { back() } else { message = "Couldn’t save this mix." }
                            }
                        }
                    }
                } else { Button("New mix") { edit(nil) } }
            }
            if let message { Text(message).font(.caption) }
            if !model.canEdit { Text("Reconnect to your profile to save mixes.").font(.caption) }
            else if !model.canSaveMixes { Text("Couldn’t read saved mixes. They’re still on this device.").font(.caption) }
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 30) {
                    Text(language[.savedMixBuilder]).font(.title2.bold()).foregroundStyle(.tint)
                    Text("Pick up to eight artists or albums. DroppedNeedle builds a fresh mix from songs in your library.")
                        .foregroundStyle(.secondary)
                    if editing == nil { saved } else { editor }
                }.padding(26).disabled(pending != nil)
            }.id(editing)
        }
    }
    #endif

    #if os(iOS)
    @State private var selected: UUID?
    @State private var cursor: String?
    @State private var attempts = 0
    @State private var searching = false
    private var detail: LibraryMix? { model.layout.mixes.first { $0.id == selected } }
    @State private var naming = false
    @State private var saveName = ""
    @FocusState private var finding: Bool
    private var saveTitle: String { saveName.trimmingCharacters(in: .whitespacesAndNewlines) }
    private var canSaveDraft: Bool {
        (1...120).contains(saveTitle.utf16.count) && model.canSaveMixes && !seeds.isEmpty && pending == nil
    }

    private var lookup: Lookup? {
        guard detail == nil, !downloadedOnly, seeds.count < 8 else { return nil }
        return Lookup(query: query, mode: mode, cursor: cursor, attempts: attempts)
    }

    private var phone: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 6) {
                PhoneAlbumButton(label: "Back", icon: "chevron_left", raised: false, action: leave)
                Text(language[.savedMixBuilder]).font(.headline).accessibilityAddTraits(.isHeader)
                if pending != nil { ProgressView() }
            }.frame(minHeight: 54)
            if let message { Text(message).foregroundStyle(uiColors.muted) }
            if !model.canEdit { Text("Reconnect to your profile to save mixes.").foregroundStyle(uiColors.muted) }
            else if !model.canSaveMixes { Text("Couldn’t read saved mixes. They’re still on this device.").foregroundStyle(uiColors.muted) }
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 10) {
                    if let detail { phoneDetail(detail) }
                    else { phoneEditor }
                }.padding(.vertical, 6)
            }.id([selected, editing]).scrollDismissesKeyboard(.interactively)
        }.buttonStyle(.plain)
        .modalDialog("Save mix", isPresented: $naming) {
            TextField("Mix name", text: $saveName)
            Button("Save", action: saveDraft).disabled(!canSaveDraft)
            Button("Cancel", role: .cancel) {}
        } message: { Text("Saved on this device. Use up to 120 characters.") }
        .task(id: lookup) {
            if let lookup { await lookupSeeds(lookup) }
        }
    }

    private func leave() {
        pending?.cancel()
        pending = nil
        message = nil
        if let editing {
            selected = editing
            resetPhoneEditor()
        } else if detail != nil { selected = nil }
        else { close() }
    }

    private func resetPhoneEditor() {
        editing = nil
        name = ""
        seeds = []
        mode = .artists
        query = ""
        cursor = nil
        results = nil
        searching = false
    }

    @ViewBuilder private func phoneDetail(_ mix: LibraryMix) -> some View {
        HStack(spacing: 10) {
            CollectionCover(session: session, parts: model.gallery.art(mix.pin.id).parts, side: 56,
                            cacheOnly: downloadedOnly ? player.downloads : nil)
            VStack(alignment: .leading) {
                Text(mix.title).font(.headline)
                Text(mix.seeds.map(\.title).joined(separator: " · ")).foregroundStyle(uiColors.muted)
            }
        }
        if pending == nil {
            ViewThatFits(in: .horizontal) {
                HStack { detailPlay(mix) }.fixedSize(horizontal: true, vertical: false)
                VStack(alignment: .leading) { detailPlay(mix) }
            }
            if !downloadedOnly { mixAction("View songs", icon: "list_music") { open(mix.pin) } }
            if !downloadedOnly, let store = player.downloads {
                OfflineMixButton(store: store, mix: mix) { player.play($0, at: 0, session: session); close() }
                    .foregroundStyle(uiColors.accent)
            }
            ViewThatFits(in: .horizontal) {
                HStack { detailEdit(mix) }.fixedSize(horizontal: true, vertical: false)
                VStack(alignment: .leading) { detailEdit(mix) }
            }
        }
        Button("Back to mixes", action: leave).foregroundStyle(uiColors.accent).frame(minHeight: 44)
    }

    @ViewBuilder private func detailPlay(_ mix: LibraryMix) -> some View {
        if downloadedOnly, let store = player.downloads {
            OfflineMixButton(store: store, mix: mix, primary: true) {
                player.play($0, at: 0, session: session)
                close()
            }
        } else if !downloadedOnly {
            mixAction("Play mix", icon: "play", primary: true) { play(mix) }
        }
        if model.canPin {
            mixAction(language[model.layout.contains(mix.pin) ? .unpinShort : .pinShort], icon: "pin") { model.toggle(mix.pin) }
        }
    }

    @ViewBuilder private func detailEdit(_ mix: LibraryMix) -> some View {
        mixAction("Edit mix", icon: "pencil") { selected = nil; cursor = nil; edit(mix) }
        mixAction("Delete mix", icon: "x") { removal = mix }
    }

    private func mixAction(_ text: String, icon: String? = nil, primary: Bool = false,
                           enabled: Bool = true, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 6) {
                if let icon { AppGlyph(name: icon).frame(width: 16, height: 16) }
                Text(text).font(.body.weight(.semibold))
            }.padding(.horizontal, 16).frame(minHeight: 46)
                .foregroundStyle(primary ? uiColors.onAction : uiColors.text)
                .background(primary ? uiColors.action : uiColors.raised, in: RoundedRectangle(cornerRadius: 12))
        }.disabled(!enabled).opacity(enabled ? 1 : 0.5)
    }

    @ViewBuilder private var phoneEditor: some View {
        Group {
            if editing != nil { Text("Edit " + name).font(.headline).accessibilityAddTraits(.isHeader) }
            if seeds.isEmpty && !downloadedOnly {
                Text("Choose up to eight artists or albums from your library.").foregroundStyle(uiColors.muted)
                Picker("Build from", selection: $mode) {
                    ForEach(MixMode.allCases, id: \.self) { Text($0.rawValue).tag($0) }
                }.pickerStyle(.segmented).frame(minHeight: 44).onChange(of: mode) { _ in
                    query = ""
                    cursor = nil
                    results = nil
                    message = nil
                }
            } else if !seeds.isEmpty { Text("\(mode.rawValue) · \(seeds.count)/8").foregroundStyle(uiColors.muted) }
            ForEach(seeds) { seed in
                HStack {
                    Text(label(seed))
                    Spacer()
                    PhoneAlbumButton(label: "Remove " + seed.title, icon: "x", raised: false) {
                        seeds.removeAll { $0.id == seed.id }
                    }
                }
            }
            if !seeds.isEmpty {
                ViewThatFits(in: .horizontal) {
                    HStack { draftActions }.fixedSize(horizontal: true, vertical: false)
                    VStack(alignment: .leading) { draftActions }
                }
            }
            if downloadedOnly { Text("Connect to DroppedNeedle to find more music.").foregroundStyle(uiColors.muted) }
            else if seeds.count < 8 { phoneSearch }
            if editing == nil, query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, !model.layout.mixes.isEmpty {
                Text(language[.homeMixes]).font(.headline)
                ForEach(model.layout.mixes) { mix in
                    Button {
                        message = nil
                        selected = mix.id
                    } label: {
                        HStack(spacing: 10) {
                            AppGlyph(name: "list_music").frame(width: 18, height: 18).foregroundStyle(uiColors.accent)
                            Text(mix.title).multilineTextAlignment(.leading)
                        }.frame(maxWidth: .infinity, minHeight: 44, alignment: .leading).contentShape(Rectangle())
                    }
                }
            }
        }.disabled(pending != nil)
    }

    private func phoneField(_ label: String, text: Binding<String>) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(label).accessibilityHidden(true)
            TextField("", text: text).accessibilityLabel(Text(label)).textFieldStyle(.plain)
                .padding(.horizontal, 12).frame(minHeight: 49)
                .phoneSurface(uiColors.surface, in: RoundedRectangle(cornerRadius: 12))
                .overlay(RoundedRectangle(cornerRadius: 12).strokeBorder(uiColors.muted.opacity(0.5)))
        }
    }

    @ViewBuilder private var draftActions: some View {
        if !downloadedOnly {
            Button {
                play(LibraryMix(id: editing ?? UUID(), title: name.isEmpty ? "My mix" : name, mode: mode, seeds: seeds))
            } label: {
                HStack(spacing: 6) {
                    AppGlyph(name: "play").frame(width: 18, height: 18)
                    Text("Play mix")
                }
            }.listeningPrimary()
        }
        if model.canSaveMixes {
            let save = Button("Save mix") {
                saveName = name
                naming = true
            }
            if downloadedOnly { save.listeningPrimary() }
            else { save.listeningSecondary() }
        }
    }

    private func saveDraft() {
        guard canSaveDraft else { return }
        let mix = LibraryMix(id: editing ?? UUID(), title: saveTitle, mode: mode, seeds: seeds)
        model.saveMix(mix)
        guard model.canSaveMixes, model.layout.mixes.contains(where: {
            $0.id == mix.id && $0.title == mix.title && $0.mode == mix.mode && $0.seeds == mix.seeds
        }) else {
            message = "Couldn’t save this mix."
            return
        }
        selected = mix.id
        message = nil
        resetPhoneEditor()
    }

    private struct Lookup: Equatable {
        let query: String
        let mode: MixMode
        let cursor: String?
        let attempts: Int
    }

    @ViewBuilder private var phoneSearch: some View {
        phoneField("Find " + mode.rawValue.lowercased(), text: Binding(get: { query }, set: {
            query = $0
            cursor = nil
            results = nil
            message = nil
        })).focused($finding).submitLabel(.search).onSubmit {
            if results == nil && !searching { message = nil; attempts += 1 }
        }
        if let results {
            ForEach(results.seeds) { seed in
                let added = seeds.contains { $0.id == seed.id }
                Button {
                    finding = false
                    seeds.append(seed)
                    query = ""
                    cursor = nil
                    self.results = nil
                } label: {
                    HStack(spacing: 10) {
                        AppGlyph(name: added ? "check" : "plus").frame(width: 18, height: 18).foregroundStyle(uiColors.accent)
                        Text(label(seed)).multilineTextAlignment(.leading).foregroundStyle(added ? uiColors.muted : uiColors.text)
                    }.frame(maxWidth: .infinity, minHeight: 44, alignment: .leading).contentShape(Rectangle())
                }.accessibilityLabel(Text((added ? "Added " : "Add ") + label(seed))).disabled(added)
            }
            if results.seeds.isEmpty && !searching {
                Text("No MusicBrainz-linked matches in your library.").foregroundStyle(uiColors.muted)
            }
            if let next = results.next, !searching {
                Button("More results") { message = nil; cursor = next; attempts += 1 }
                    .foregroundStyle(uiColors.accent).frame(minHeight: 44)
            }
        }
        if searching { Text("Searching…").foregroundStyle(uiColors.muted) }
    }

    @MainActor private func lookupSeeds(_ lookup: Lookup) async {
        searching = false
        guard !Task.isCancelled, !lookup.query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return }
        defer { if !Task.isCancelled { searching = false } }
        do {
            if lookup.cursor == nil { try await Task.sleep(nanoseconds: 220_000_000) }
            searching = true
            let page = try await session.mixSeeds(lookup.mode, query: lookup.query, after: lookup.cursor)
            try Task.checkCancellation()
            let prior = lookup.cursor == nil ? [] : results?.seeds ?? []
            let ids = Set(prior.map(\.id))
            results = MixResults(seeds: prior + page.seeds.filter { !ids.contains($0.id) }, next: page.next)
        } catch DNError.signedOut { if !Task.isCancelled { expired() } }
        catch { if !Task.isCancelled { message = "Couldn’t search the library. Try again." } }
    }
    #endif

    #if os(tvOS)
    @ViewBuilder private var saved: some View {
        Text("Saved on this device").font(.headline).foregroundStyle(.tint)
        if model.layout.mixes.isEmpty { Text("No saved mixes yet.") }
        ForEach(model.layout.mixes) { mix in
            VStack(alignment: .leading) {
                HStack {
                    CollectionCover(session: session, parts: model.gallery.art(mix.pin.id).parts, side: 108)
                    VStack(alignment: .leading) {
                        Text(mix.title).font(.headline)
                        Text(mix.seeds.map(\.title).joined(separator: " · ")).font(.caption).lineLimit(2)
                    }
                }
                ViewThatFits(in: .horizontal) {
                    HStack { actions(mix) }.fixedSize(horizontal: true, vertical: false)
                    VStack(alignment: .leading) { actions(mix) }
                }.font(.caption)
            }
        }
    }

    @ViewBuilder private func actions(_ mix: LibraryMix) -> some View {
        Button("Play") { play(mix) }
        Button("View songs") { open(mix.pin) }
        if let store = player.downloads {
            OfflineMixButton(store: store, mix: mix) { player.play($0, at: 0, session: session); close() }
        }
        Button("Edit") { edit(mix) }
        PinButton(mix.pin, model: model)
        Button("Remove") { removal = mix }
    }

    @ViewBuilder private var editor: some View {
        TextField("Name to save on this device", text: $name)
        if title.utf16.count > 120 { Text("Use up to 120 characters.").font(.caption) }
        if seeds.isEmpty {
            HStack {
                ForEach(MixMode.allCases, id: \.rawValue) { choice in
                    Button(choice.rawValue) {
                        if mode != choice { mode = choice; query = ""; results = nil; message = nil }
                    }.foregroundStyle(mode == choice ? uiColors.accent : .primary)
                }
            }
        } else { Text("\(mode.rawValue) · \(seeds.count)/8").foregroundStyle(.tint) }
        ForEach(seeds) { seed in
            HStack {
                Text(label(seed))
                Spacer()
                Button("Remove") { seeds.removeAll { $0.id == seed.id } }
            }
        }
        if seeds.count < 8 { search }
    }
    #endif

    private func label(_ seed: MixSeed) -> String {
        mode == .albums && !seed.artist.isEmpty ? seed.title + " · " + seed.artist : seed.title
    }

    #if os(tvOS)
    @ViewBuilder private var search: some View {
        HStack {
            TextField("Search " + mode.rawValue.lowercased(), text: $query)
                .onChange(of: query) { _ in results = nil; message = nil }
                .onSubmit { find() }
            Button("Search") { find() }.disabled(query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
        }
        if let results {
            if results.seeds.isEmpty { Text("No eligible matches on this page.") }
            ForEach(results.seeds) { seed in
                HStack {
                    Text(label(seed))
                    Spacer()
                    if seeds.contains(where: { $0.id == seed.id }) { Text("Added").foregroundStyle(.tint) }
                    else { Button("Add") { seeds.append(seed) } }
                }
            }
            if let next = results.next { Button("Load more") { find(next) } }
        }
    }

    private func back() {
        pending?.cancel()
        pending = nil
        message = nil
        if editing == nil { close() } else { editing = nil }
    }
    #endif

    private func edit(_ mix: LibraryMix?) {
        editing = mix?.id ?? UUID()
        name = mix?.title ?? ""
        mode = mix?.mode ?? .artists
        seeds = mix?.seeds ?? []
        query = ""
        results = nil
        message = nil
    }

    private func request(_ failure: String, action: @escaping @MainActor () async throws -> Void) {
        guard pending == nil else { return }
        message = nil
        pending = Task { @MainActor in
            defer { if !Task.isCancelled { pending = nil } }
            do { try await action() }
            catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch { if !Task.isCancelled { message = failure } }
        }
    }

    #if os(tvOS)
    private func find(_ after: String? = nil) {
        guard !query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return }
        request("Couldn’t search the library. Try again.") {
            let page = try await session.mixSeeds(mode, query: query, after: after)
            try Task.checkCancellation()
            let prior = after == nil ? [] : results?.seeds ?? []
            let ids = Set(prior.map(\.id))
            results = MixResults(seeds: prior + page.seeds.filter { !ids.contains($0.id) }, next: page.next)
        }
    }
    #endif

    private func play(_ mix: LibraryMix) {
        guard pending == nil else { return }
        let requestID = player.requestPlay()
        request("Couldn’t build this mix. Try again.") {
            let songs = try await session.buildMix(mix)
            try Task.checkCancellation()
            guard player.acceptPlay(requestID) else { return }
            guard !songs.isEmpty else { message = "No playable songs found."; return }
            if model.layout.mixes.contains(mix) { model.rememberArt([], detail: mix.pin, songs: songs) }
            if player.downloads != nil { model.rememberMix(mix, songs: songs) }
            player.play(songs, at: 0, session: session)
            close()
        }
    }
}

struct OfflineBatchButton: View {
    @ObservedObject var store: SavedMusic
    @ObservedObject var model: HomeModel
    let detail: Pin
    let play: ([Track]) -> Void
    private var ids: [String] { model.layout.savedBatch(detail, downloads: store.index) }
    var body: some View {
        let saved = store.downloaded(ids: ids)
        if !saved.isEmpty {
            DownloadedBatchAction(detail: detail, count: saved.count) {
                let available = store.downloaded(ids: ids)
                if !available.isEmpty { play(available) }
            }
        }
    }
}

struct DownloadedBatchAction: View {
    @Environment(\.appLanguage) private var language
    let detail: Pin
    let count: Int
    let play: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            if detail.kind == .playlist || detail.kind == .smart {
                Text("Only downloaded tracks from the last sync will play.")
                    .font(.subheadline).foregroundStyle(.secondary)
            }
            Button(action: play) {
                Label(language[.mixPlayDownloaded].replacingOccurrences(of: "{n}", with: String(count)), systemImage: "play.fill")
                    .frame(minHeight: 32)
            }.listeningPrimary()
        }
    }
}

struct OfflineMixButton: View {
    @Environment(\.appLanguage) private var language
    @ObservedObject var store: SavedMusic
    let mix: LibraryMix
    var primary = false
    let play: ([Track]) -> Void
    var body: some View {
        let tracks = store.downloaded(mix)
        if !tracks.isEmpty {
            let label = language[.mixPlayDownloaded].replacingOccurrences(of: "{n}", with: String(tracks.count))
            if primary {
                Button { play(tracks) } label: { Label(label, systemImage: "play.fill") }.listeningPrimary()
            } else { Button(label) { play(tracks) } }
        } else if primary {
            Text(language[.savedNoMatches]).foregroundStyle(.secondary)
        }
    }
}
#endif
