#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore

enum PlaylistTool: Identifiable {
    var id: String {
        switch self {
        case .create: return "create"
        case .add(let tracks): return "add:" + tracks.map(\.id).joined(separator: ",")
        case .recording(let item): return "recording:" + item.id
        case .missing(let pin): return "missing:" + pin.id
        #if os(tvOS)
        case .manage(let pin): return "manage:" + pin.id
        #elseif os(iOS)
        case .export(let pin): return "export:" + pin.id
        case .sharing(let pin, let leave): return "sharing:" + pin.id + (leave ? ":leave" : "")
        #endif
        }
    }

    case create, add([Track]), recording(CatalogRecording), missing(Pin)
    #if os(tvOS)
    case manage(Pin)
    #elseif os(iOS)
    case export(Pin), sharing(Pin, leave: Bool)
    #endif
}

struct PlaylistTools: View {
    @Environment(\.listeningColors) private var colors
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
    @State private var warning: CopyWarning?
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
        switch tool {
        case let .missing(pin):
            PlaylistRequests(session: session, pin: pin, expired: expired) { close(false) }
        #if os(iOS)
        case let .export(pin):
            PlaylistExport(session: session, pin: pin, owner: owner, expired: expired) { close(false) }
        case let .sharing(pin, leave):
            PlaylistAccess(session: session, pin: pin, leave: leave, expired: expired) { left in
                if left { changed(pin, true) }
                close(left)
            }
        #endif
        default: editing
        }
    }

    private var editing: some View {
        VStack(alignment: .leading, spacing: television ? 24 : 12) {
            #if os(iOS)
            HStack(spacing: 10) {
                PhoneAlbumButton(label: receipt == nil ? "Back" : "Done",
                                 icon: receipt == nil ? "arrow_left" : "check",
                                 raised: false, action: back)
                VStack(alignment: .leading, spacing: 2) {
                    Text(heading).font(.title3.bold()).foregroundStyle(colors.text)
                        .lineLimit(1).accessibilityAddTraits(.isHeader)
                    Text("DroppedNeedle account").font(.caption).foregroundStyle(colors.muted)
                }
                Spacer(minLength: 0)
            }
            #else
            HStack {
                Button(receipt == nil ? "Back" : "Done", action: back)
                Text(heading).font(.headline).foregroundStyle(.tint)
            }
            Text("DroppedNeedle account").font(.caption).foregroundStyle(.secondary)
            #endif
            if pending != nil { ProgressView() }
            if let problem {
                #if os(iOS)
                VStack(alignment: .leading, spacing: 12) {
                    Text(problem).foregroundStyle(.red)
                    HStack(spacing: 10) {
                        if case .create = tool { EmptyView() } else {
                            Button("Reload", action: load).listeningPrimary()
                        }
                        if adding && !options.isEmpty {
                            Button("Change playlist") { active = nil; self.problem = nil; creating = false; name = "" }
                                .listeningSecondary()
                        }
                    }
                }
                .padding(14)
                .frame(maxWidth: .infinity, alignment: .leading)
                .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
                .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line))
                #else
                Text(problem)
                if adding && !options.isEmpty {
                    Button("Change playlist") { active = nil; self.problem = nil; creating = false; name = "" }
                }
                if case .create = tool { EmptyView() } else { Button("Reload", action: load) }
                #endif
            } else if let receipt {
                #if os(iOS)
                VStack(alignment: .leading, spacing: 14) {
                    HStack(spacing: 10) {
                        AppGlyph(name: "check").frame(width: 20, height: 20).foregroundStyle(colors.accent)
                        Text(receipt).font(.headline).foregroundStyle(colors.text)
                    }
                    Button("Done", action: back).frame(maxWidth: .infinity).listeningPrimary()
                }
                .padding(16)
                .frame(maxWidth: .infinity, alignment: .leading)
                .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
                .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line))
                #else
                Text(receipt)
                #endif
            } else {
                #if os(iOS)
                if adding {
                    HStack(spacing: 10) {
                        AppGlyph(name: "list_plus").frame(width: 20, height: 20).foregroundStyle(colors.accent)
                        VStack(alignment: .leading, spacing: 2) {
                            if let recording {
                                Text(recording.title).font(.subheadline.weight(.semibold)).foregroundStyle(colors.text).lineLimit(1)
                                Text("Adds a missing track without requesting a download.").font(.caption).foregroundStyle(colors.muted)
                            } else if let first = songs.first {
                                Text(songs.count == 1 ? first.title : "\(songs.count) loaded tracks")
                                    .font(.subheadline.weight(.semibold)).foregroundStyle(colors.text).lineLimit(1)
                                if songs.count == 1 && !first.artistName.isEmpty {
                                    Text(first.artistName).font(.caption).foregroundStyle(colors.muted).lineLimit(1)
                                }
                            }
                        }
                        Spacer(minLength: 0)
                    }
                    .padding(12)
                    .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 12))
                    .overlay(RoundedRectangle(cornerRadius: 12).stroke(colors.line))
                }
                #else
                if let recording {
                    Text(recording.title).lineLimit(1)
                    Text("Adds a missing track without requesting a download.").foregroundStyle(.secondary)
                } else if let first = songs.first {
                    Text(songs.count == 1 ? first.title : "\(songs.count) loaded tracks").lineLimit(1)
                }
                #endif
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
        .modalDialog("Confirm playlist change", isPresented: Binding(
            get: { confirm != nil }, set: { if !$0 { confirm = nil } }
        ), presenting: confirm) { change in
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
        .adaptiveSheet(item: $moving) { row in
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
            LazyVStack(alignment: .leading, spacing: television ? 30 : 12) {
                if creating {
                    #if os(iOS)
                    VStack(alignment: .leading, spacing: 12) {
                        nameField
                        Button(action: create) {
                            HStack(spacing: 6) {
                                AppGlyph(name: "plus").frame(width: 16, height: 16)
                                Text("Create playlist").font(.headline)
                            }.frame(maxWidth: .infinity)
                        }
                        .listeningPrimary()
                        .disabled(cleanName.isEmpty)
                    }
                    .padding(14)
                    .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
                    .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line))
                    #else
                    nameField
                    Button("Create playlist", action: create).disabled(cleanName.isEmpty)
                    #endif
                } else if let doc = active {
                    #if os(iOS)
                    VStack(alignment: .leading, spacing: 12) {
                        HStack(spacing: 10) {
                            AppGlyph(name: "list_music").frame(width: 22, height: 22).foregroundStyle(colors.accent)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(doc.pin.title).font(.headline).foregroundStyle(colors.text).lineLimit(2)
                                Text(doc.entries.count == 1 ? "1 entry" : "\(doc.entries.count) entries")
                                    .font(.caption).foregroundStyle(colors.muted)
                            }
                            Spacer(minLength: 0)
                        }
                        if !doc.canEdit {
                            Text("Track editing is unavailable for this playlist.").font(.subheadline).foregroundStyle(colors.muted)
                        }
                        if adding {
                            if doc.canEdit {
                                let request = recording.map(PlaylistChange.addRecording) ?? .append(songs)
                                if let warning {
                                    duplicateActions(doc, warning, request)
                                } else {
                                    Button {
                                        edit(doc, request, check: true)
                                    } label: {
                                        HStack(spacing: 6) {
                                            AppGlyph(name: "plus").frame(width: 16, height: 16)
                                            Text("Add to this playlist").font(.headline)
                                        }.frame(maxWidth: .infinity)
                                    }.listeningPrimary()
                                }
                            }
                            Button("Change playlist", action: back).frame(maxWidth: .infinity).listeningSecondary()
                        }
                    }
                    .padding(14)
                    .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
                    .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line))
                    #else
                    Text(doc.pin.title).font(.headline)
                    Text("\(doc.entries.count) entries").foregroundStyle(.secondary)
                    if !doc.canEdit { Text("Track editing is unavailable for this playlist.") }
                    if adding {
                        if doc.canEdit {
                            let request = recording.map(PlaylistChange.addRecording) ?? .append(songs)
                            if let warning {
                                duplicateActions(doc, warning, request)
                            } else {
                                Button("Add to this playlist") { edit(doc, request, check: true) }
                            }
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
                    #endif
                } else if adding {
                    #if os(iOS)
                    Button { creating = true } label: {
                        HStack(spacing: 6) {
                            AppGlyph(name: "plus").frame(width: 16, height: 16)
                            Text("New playlist").font(.subheadline.weight(.semibold))
                        }.frame(maxWidth: .infinity)
                    }.listeningSecondary()
                    if options.isEmpty {
                        Text("No editable playlists yet. Create one above.").font(.subheadline).foregroundStyle(colors.muted)
                    }
                    ForEach(options) { pin in
                        Button {
                            run { select(try await session.playlistDetail(pin.key)) }
                        } label: {
                            HStack(spacing: 12) {
                                AppGlyph(name: "list_music").frame(width: 20, height: 20).foregroundStyle(colors.accent)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(pin.title).font(.body.weight(.semibold)).foregroundStyle(colors.text).lineLimit(1)
                                    if !pin.detail.isEmpty {
                                        Text(pin.detail).font(.caption).foregroundStyle(colors.muted).lineLimit(1)
                                    }
                                }
                                Spacer(minLength: 0)
                                AppGlyph(name: "chevron_right").frame(width: 16, height: 16).foregroundStyle(colors.muted)
                            }
                            .padding(.horizontal, 14).padding(.vertical, 12)
                            .frame(maxWidth: .infinity, minHeight: 54, alignment: .leading)
                            .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 12))
                            .overlay(RoundedRectangle(cornerRadius: 12).stroke(colors.line))
                        }.buttonStyle(.plain)
                    }
                    #else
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
                    #endif
                }
            }.padding(television ? 32 : 4).padding(.bottom, 36)
        }
    }

    private var cleanName: String { name.trimmingCharacters(in: .whitespacesAndNewlines) }
    private var nameField: some View {
        TextField("Playlist name", text: $name)
            #if os(iOS)
            .listeningInput()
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
            active = nil; creating = false; name = ""; problem = nil; warning = nil
        } else { close(dirty || active != nil) }
    }

    private func select(_ doc: PlaylistDocument) {
        warning = nil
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
        #if os(iOS)
        case .export, .sharing: return
        #endif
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

    @ViewBuilder
    private func duplicateActions(_ doc: PlaylistDocument, _ warning: CopyWarning, _ request: PlaylistChange) -> some View {
        Text("Songs already here, including other copies: \(warning.indexes.count)")
        if !warning.albums.isEmpty { Text(warning.albums.prefix(3).joined(separator: " · ")) }
        let fresh = songs.enumerated().compactMap { warning.indexes.contains($0.offset) ? nil : $0.element }
        if !fresh.isEmpty { Button("Add only new songs") { edit(doc, .append(fresh)) } }
        Button("Add anyway") { edit(doc, request) }
        Button("Cancel") { self.warning = nil }
    }

    private func create() {
        run(write: true) {
            let doc = try await session.createPlaylist(cleanName)
            if !adding { receipt = "Created " + doc.pin.title }
            else { options = (options + [doc.pin]).playlistDestinations(recent: recent); select(doc) }
        }
    }

    private func edit(_ doc: PlaylistDocument, _ change: PlaylistChange, check: Bool = false) {
        run(write: true) {
            if check, let found = try await session.otherCopies(doc.pin.key, songs: songs, recording: recording) {
                warning = found
                return
            }
            warning = nil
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
            } else if case let .append(added) = change {
                receipt = "Added \(added.count)" + (added.count == 1 ? " track to " : " tracks to ") + result.pin.title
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
