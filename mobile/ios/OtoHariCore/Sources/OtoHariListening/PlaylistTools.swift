#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore

enum PlaylistTool {
    case create, add([Track]), recording(CatalogRecording), missing(Pin)
    #if os(tvOS)
    case manage(Pin)
    #endif
}

struct PlaylistTools: View {
    let session: DroppedNeedle.LibrarySession
    let tool: PlaylistTool
    let owner: String?
    private var recentKey: String? { owner.map { "playlistDestination." + $0 } }
    private var recent: String? { recentKey.flatMap { UserDefaults.standard.string(forKey: $0) } }
    let expired: () -> Void
    let changed: (Pin, Bool) -> Void
    let close: (Bool) -> Void
    @State private var options = [Pin]()
    @State private var creating = false
    @State private var name = ""
    @State private var active: PlaylistDocument?
    @State private var confirm: PlaylistChange?
    @State private var moving: PlaylistEntry?
    @State private var movedID: String?
    @State private var pending: Task<Void, Never>?
    @State private var dirty = false
    @State private var receipt: String?
    @State private var problem: String?

    private var recording: CatalogRecording? {
        if case let .recording(song) = tool { return song }
        return nil
    }
    private var adding: Bool { recording != nil || !songs.isEmpty }
    private var songs: [Track] {
        if case let .add(value) = tool { return value }
        return []
    }
    private var heading: String {
        if receipt != nil { return "Playlist updated" }
        if creating { return "New playlist" }
        return !adding ? "Playlist details" : "Add to playlist"
    }

    var body: some View {
        if case let .missing(pin) = tool {
            PlaylistRequests(session: session, pin: pin, expired: expired) { close(false) }
        } else { editing }
    }

    private var editing: some View {
        VStack(alignment: .leading, spacing: television ? 24 : 12) {
            HStack {
                Button(receipt == nil ? "Back" : "Done", action: back)
                Text(heading).font(.headline).foregroundStyle(.tint)
            }
            Text("DroppedNeedle account").font(.caption).foregroundStyle(.secondary)
            if pending != nil { ProgressView() }
            if let problem {
                Text(problem)
                if adding && !options.isEmpty {
                    Button("Change playlist") { active = nil; self.problem = nil; creating = false; name = "" }
                }
                if case .create = tool { EmptyView() } else { Button("Reload", action: load) }
            } else if let receipt {
                Text(receipt)
            } else {
                if let recording {
                    Text(recording.title).lineLimit(1)
                    Text("Adds a missing track without requesting a download.").foregroundStyle(.secondary)
                } else if let first = songs.first {
                    Text(songs.count == 1 ? first.title : "\(songs.count) loaded tracks").lineLimit(1)
                }
                ScrollViewReader { proxy in
                    content.onChange(of: movedID) { row in
                        guard let row else { return }
                        proxy.scrollTo(row, anchor: .center)
                        movedID = nil
                    }
                }
            }
            Spacer(minLength: 0)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .disabled(pending != nil)
        .confirmationDialog("Confirm playlist change", isPresented: Binding(
            get: { confirm != nil }, set: { if !$0 { confirm = nil } }
        ), titleVisibility: .visible, presenting: confirm) { change in
            if let doc = active {
                switch change {
                case .delete:
                    Button("Delete playlist", role: .destructive) { edit(doc, change) }
                case .remove:
                    Button("Remove track", role: .destructive) { edit(doc, change) }
                default: EmptyView()
                }
            }
            Button("Cancel", role: .cancel) {}
        } message: { change in
            if let doc = active {
                if case let .remove(id) = change, let row = doc.entries.first(where: { $0.id == id }) {
                    Text("Remove “\(row.trackName)” from “\(doc.pin.title)”?")
                } else { Text("Delete “\(doc.pin.title)” from DroppedNeedle?") }
            }
        }
        .fullScreenCover(item: $moving) { row in
            if let doc = active, let choices = doc.moves(row) {
                MoveDialog(title: row.trackName, scope: "DN playlist", range: choices,
                           entry: { doc.entries[$0].trackName + " · " + doc.entries[$0].artistName },
                           cancel: { moving = nil }) { destination in
                    moving = nil
                    edit(doc, .move(row.id, to: destination))
                }
            }
        }
        .onAppear { if active == nil && !creating && receipt == nil { load() } }
        .onDisappear { pending?.cancel() }
        #if os(tvOS)
        .onExitCommand(perform: back)
        #endif
    }

    private var content: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: television ? 30 : 18) {
                if creating {
                    nameField
                    Button("Create playlist", action: create).disabled(cleanName.isEmpty)
                } else if let doc = active {
                    Text(doc.pin.title).font(.headline)
                    Text("\(doc.entries.count) entries").foregroundStyle(.secondary)
                    if !doc.canEdit { Text("Track editing is unavailable for this playlist.") }
                    if adding {
                        if doc.canEdit {
                            Button("Add to this playlist") { edit(doc, recording.map(PlaylistChange.addRecording) ?? .append(songs)) }
                        }
                        Button("Change playlist", action: back)
                    }
                    #if os(tvOS)
                    if !adding {
                        if doc.canRename {
                            nameField
                            Button("Save name") { edit(doc, .rename(cleanName)) }
                                .disabled(cleanName.isEmpty || cleanName == doc.pin.title)
                        }
                        if doc.canDelete {
                            Button("Delete playlist", role: .destructive) { confirm = .delete }
                        }
                        ForEach(doc.entries) { row in entry(row, in: doc).id(row.id) }
                    }
                    #endif
                } else if adding {
                    Button("New playlist") { creating = true }
                    ForEach(options) { pin in
                        Button {
                            run { select(try await session.playlistDetail(pin.key)) }
                        } label: {
                            VStack(alignment: .leading) {
                                Text(pin.title).lineLimit(2)
                                if !pin.detail.isEmpty { Text(pin.detail).font(.caption) }
                            }
                        }
                    }
                }
            }.padding(television ? 32 : 6).padding(.bottom, 36)
        }
    }

    private var cleanName: String { name.trimmingCharacters(in: .whitespacesAndNewlines) }
    private var nameField: some View {
        TextField("Playlist name", text: $name)
            #if os(iOS)
            .textFieldStyle(.roundedBorder)
            #endif
    }

    #if os(tvOS)
    private func entry(_ row: PlaylistEntry, in doc: PlaylistDocument) -> some View {
        VStack(alignment: .leading, spacing: television ? 18 : 6) {
            Text("\(row.position + 1). " + row.trackName).lineLimit(2)
            Text([row.artistName, row.albumName, row.sourceType].filter { !$0.isEmpty }.joined(separator: " · "))
                .lineLimit(1).font(.caption).foregroundStyle(.secondary)
            if doc.canEdit {
                HStack {
                    if row.position > 0 {
                        Button("Up") { edit(doc, .move(row.id, to: row.position - 1)) }
                    }
                    if row.position + 1 < doc.entries.count {
                        Button("Down") { edit(doc, .move(row.id, to: row.position + 1)) }
                    }
                    if doc.entries.count > 1 { Button("Move to…") { moving = row } }
                    Button("Remove", role: .destructive) { confirm = .remove(row.id) }
                }.font(.caption)
            }
        }
    }

    #endif

    private func back() {
        guard pending == nil else { return }
        if adding && receipt == nil && (active != nil || creating) {
            active = nil; creating = false; name = ""; problem = nil
        } else { close(dirty || active != nil) }
    }

    private func select(_ doc: PlaylistDocument) {
        active = doc
        name = doc.pin.title
        creating = false
        #if os(tvOS)
        if case .manage = tool { changed(doc.pin, false) }
        #endif
    }

    private func load() {
        switch tool {
        case .missing: return
        case .create: creating = true
        #if os(tvOS)
        case let .manage(pin): run { select(try await session.playlistDetail(pin.key)) }
        #endif
        case .add, .recording:
            creating = false
            active = nil
            name = ""
            run {
                let last = recent
                let lists = try await session.editablePlaylists()
                options = lists.playlistDestinations(recent: last)
                if let first = options.first, first.key == last {
                    select(try await session.playlistDetail(first.key))
                }
            }
        }
    }

    private func create() {
        run(write: true) {
            let doc = try await session.createPlaylist(cleanName)
            if !adding { receipt = "Created " + doc.pin.title }
            else { options = (options + [doc.pin]).playlistDestinations(recent: recent); select(doc) }
        }
    }

    private func edit(_ doc: PlaylistDocument, _ change: PlaylistChange) {
        run(write: true) {
            guard let result = try await session.changePlaylist(doc, change: change) else {
                if let recentKey, recent == doc.pin.key { UserDefaults.standard.removeObject(forKey: recentKey) }
                changed(doc.pin, true)
                close(true)
                return
            }
            // Only promote a destination after DN confirms the new entries.
            switch change {
            case .addRecording, .append:
                if let recentKey { UserDefaults.standard.set(result.pin.key, forKey: recentKey) }
            default: break
            }
            if case let .addRecording(song) = change {
                receipt = "Added “" + song.title + "” to " + result.pin.title
            } else if case .append = change {
                receipt = "Added \(songs.count)" + (songs.count == 1 ? " track to " : " tracks to ") + result.pin.title
            } else {
                select(result)
                if case let .move(row, _) = change { movedID = row }
            }
        }
    }

    private func run(write: Bool = false, _ work: @escaping @MainActor () async throws -> Void) {
        guard pending == nil else { return }
        if write { dirty = true }
        problem = nil
        pending = Task { @MainActor in
            defer { pending = nil }
            do { try await work() }
            catch DNError.signedOut { expired() }
            catch is PlaylistChanged { problem = "This playlist changed. Reload to check the latest version." }
            catch {
                if !Task.isCancelled {
                    problem = write ? "Couldn’t confirm the change. Check DroppedNeedle before trying again."
                        : "Couldn’t load this playlist. Check your connection and permissions."
                }
            }
        }
    }
}
#endif
