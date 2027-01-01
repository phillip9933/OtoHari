#if os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback
import OtoHariHome

/// Present from the sheet that owns the button. A transition between sibling
/// sheets can lose the presentation if it races dismissal of the first one.
struct PhoneFolderAction: View {
    let label: String
    let icon: String
    let sheet: PhonePlaylistFolders
    @State private var open = false

    var body: some View {
        Button { open = true } label: { Label(label, systemImage: icon) }
            .sheet(isPresented: $open) { sheet }
    }
}

enum PlaylistFolderPanel: Identifiable {
    case manage(String), create, file([Pin])

    var id: String {
        switch self {
        case .manage(let id): return "manage:" + id
        case .create: return "create"
        case .file: return "file"
        }
    }
}

extension PhonePlaylistDisplay {
    var folderPath: [PlaylistFolderScope] { folders?.browserPath(scope) ?? [] }

    func folderTitle(_ scope: PlaylistFolderScope, root: String) -> String {
        switch scope {
        case .all: return root
        case .unfiled: return root
        case .folder(let id): return folders?.folder(id)?.name ?? root
        }
    }

    mutating func replaceFolders(_ updated: PlaylistFolders?) {
        if updated?.owner != folders?.owner, folders != nil { folderAnchors.removeAll() }
        folders = updated
        if let updated, let key = folderPinKey {
            let refreshed = folderPins.reduce(into: [String: String]()) { pins, item in
                if let folder = updated.folder(item.key) { pins[folder.id] = folder.name }
            }
            if refreshed != folderPins {
                folderPins = refreshed
                UserDefaults.standard.set(refreshed, forKey: key)
            }
        }
        if folderPath.last != scope { choose(.all) }
    }

    mutating func choose(_ target: PlaylistFolderScope) {
        guard target != scope else { return }
        scope = target
        folderSort = target.folderID == nil ? ascending : nil
    }

    mutating func leaveFolder() {
        choose(folderPath.dropLast().last ?? .all)
    }

    var children: [PlaylistFolders.Folder] { folders?.children(of: scope) ?? [] }

    mutating func loadFolderPins(for owner: String?) {
        let key = owner.map { $0 + ".playlistFolderPins" }
        if folderPinKey != key {
            folderPinKey = key
            folderPins = key.flatMap { UserDefaults.standard.dictionary(forKey: $0) as? [String: String] } ?? [:]
        }
    }

    mutating func togglePin(_ id: String) {
        guard let key = folderPinKey else { return }
        if folderPins[id] != nil { folderPins.removeValue(forKey: id) }
        else if let folder = folders?.folder(id) { folderPins[id] = folder.name }
        UserDefaults.standard.set(folderPins, forKey: key)
    }

    func rows(_ picks: [Pick]) -> [Pick] {
        if let folders, scope != .all {
            return folders.browserRows(picks, scope: scope, shelf: shelf, ascending: folderSort)
        }
        return picks.orderedPlaylists(shelf: shelf, ascending: ascending)
    }
}

extension Library {
    var canOrganizePlaylists: Bool { !session.offlineOnly && player.downloads?.online != false }

    func folderSheet(_ panel: PlaylistFolderPanel, closeParent: (() -> Void)? = nil) -> PhonePlaylistFolders {
        PhonePlaylistFolders(session: session, panel: panel, display: $playlistDisplay, expired: forget,
                             closeParent: closeParent)
    }

    func refreshVisibleFolder() async {
        guard phase == .active, phonePlaylists, canOrganizePlaylists, playlistFolderPanel == nil,
              !creatingPlaylist, playlistDisplay.scope != .all, let previous = playlistDisplay.folders else { return }
        do {
            let fresh = try await session.playlistFolders()
            guard !Task.isCancelled, previous.owner == session.sessionScope, previous == playlistDisplay.folders,
                  playlistFolderPanel == nil, !creatingPlaylist, phonePlaylists else { return }
            playlistDisplay.replaceFolders(fresh)
        } catch DNError.signedOut { if !Task.isCancelled { forget() } }
        catch {
            if !Task.isCancelled, previous == playlistDisplay.folders, playlistFolderPanel == nil, !creatingPlaylist {
                playlistDisplay.replaceFolders(nil)
            }
        }
    }

    func chooseFolder(_ target: PlaylistFolderScope) {
        let row = viewport.row
        playlistDisplay.folderAnchors[playlistDisplay.scope] =
            row?.shelf == "item:rows:Playlists" && (row?.index ?? 0) > 0 ? row?.key : nil
        playlistDisplay.choose(target)
    }

    func toggleFolderView() {
        playlistDisplay.notice = nil
        if playlistDisplay.scope == .all { openingFolder = .unfiled }
        else { chooseFolder(.all) }
    }

    @MainActor func loadFolderView() async {
        guard let requested = openingFolder, phonePlaylists, canOrganizePlaylists else { return }
        defer { if !Task.isCancelled && openingFolder == requested { openingFolder = nil } }
        do {
            let snapshot = try await session.playlistFolders()
            guard !Task.isCancelled, phonePlaylists, openingFolder == requested,
                  canOrganizePlaylists, playlistFolderPanel == nil else { return }
            playlistDisplay.replaceFolders(snapshot)
            guard let snapshot else {
                playlistDisplay.notice = "Playlist folders aren’t available on this server."
                return
            }
            if let id = requested.folderID, snapshot.folder(id) == nil {
                playlistDisplay.notice = "This folder is no longer available."
                chooseFolder(.unfiled)
            } else {
                playlistDisplay.notice = nil
                chooseFolder(requested)
            }
        } catch DNError.signedOut { if !Task.isCancelled { forget() } }
        catch {
            if !Task.isCancelled { playlistDisplay.notice = "Couldn’t load folders. Your playlists are still available." }
        }
    }

    private func folderMenu(_ folder: PlaylistFolders.Folder) -> some View {
        Menu {
            if playlistDisplay.folderPinKey != nil {
                let pinned = playlistDisplay.folderPins[folder.id] != nil
                Button { playlistDisplay.togglePin(folder.id) } label: {
                    Label(language[pinned ? .unpinHome : .pinHome], systemImage: pinned ? "pin.slash" : "pin")
                }
            }
            if playlistDisplay.scope.folderID == folder.id {
                Button { playlistFolderPanel = .create } label: {
                    Label("New folder", systemImage: "folder.badge.plus")
                }
            }
            Button { playlistFolderPanel = .manage(folder.id) } label: {
                Label("Manage folder", systemImage: "folder.badge.gearshape")
            }
        } label: {
            AppGlyph(name: "ellipsis_vertical").frame(width: 18, height: 18)
                .foregroundStyle(uiColors.text).frame(width: 44, height: 44)
        }.accessibilityLabel("More for " + folder.name)
    }

    @ViewBuilder var playlistBreadcrumbs: some View {
        if let message = playlistDisplay.notice {
            HStack {
                Text(message).font(.subheadline).foregroundStyle(uiColors.muted)
                Spacer()
                Button("Close") { playlistDisplay.notice = nil }
            }
        }
        if let id = playlistDisplay.scope.folderID, let folders = playlistDisplay.folders {
            ScrollViewReader { proxy in
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        Button(language[.navPlaylists]) { chooseFolder(.unfiled) }.frame(minHeight: 44)
                        ForEach(folders.path(to: playlistDisplay.scope), id: \.self) { scope in
                            if let item = folders.folder(scope.folderID) {
                                Image(systemName: "chevron.right").font(.caption).foregroundStyle(uiColors.muted)
                                if item.id == id {
                                    Text(item.name).font(.headline).lineLimit(1).frame(maxWidth: 200)
                                    folderMenu(item).id(id)
                                } else {
                                    Button(item.name) { chooseFolder(scope) }.lineLimit(1).frame(maxWidth: 160, minHeight: 44)
                                }
                            }
                        }
                    }
                }.task(id: id) { proxy.scrollTo(id, anchor: .trailing) }
            }
        }
    }

    @ViewBuilder var playlistFolderRows: some View {
        ForEach(playlistDisplay.children) { folder in
            HStack(spacing: 6) {
                Button { chooseFolder(.folder(folder.id)) } label: {
                    HStack(spacing: 12) {
                        Image(systemName: playlistDisplay.folderPins[folder.id] == nil ? "folder" : "folder.fill")
                            .foregroundStyle(uiColors.accent).frame(width: 48, height: 48)
                            .background(uiColors.phoneRaised, in: RoundedRectangle(cornerRadius: 12))
                        Text(folder.name).font(.headline).lineLimit(2)
                        Spacer()
                        Image(systemName: "chevron.right").font(.subheadline).foregroundStyle(uiColors.muted)
                    }.frame(minHeight: 56).contentShape(Rectangle())
                }.buttonStyle(.plain)
                folderMenu(folder)
            }
        }
    }

    @ViewBuilder var pinnedPlaylistFolders: some View {
        if canOrganizePlaylists {
            ForEach(playlistDisplay.folderPins.keys.sorted(), id: \.self) { id in
                HStack {
                    Button {
                        playlistDisplay.choose(.all)
                        playlistDisplay.shelf = nil
                        playlistDisplay.searching = false
                        go(.playlists)
                        openingFolder = .folder(id)
                    } label: {
                        HStack(spacing: 12) {
                            Image(systemName: "folder").foregroundStyle(uiColors.accent).frame(width: 48, height: 48)
                                .background(uiColors.phoneRaised, in: RoundedRectangle(cornerRadius: 12))
                            VStack(alignment: .leading) {
                                Text(playlistDisplay.folderPins[id] ?? "").font(.headline).lineLimit(2)
                                Text("Playlist folder").font(.caption).foregroundStyle(uiColors.muted)
                            }
                            Spacer()
                        }.contentShape(Rectangle())
                    }.buttonStyle(.plain)
                    Menu {
                        Button(language[.unpinHome]) { playlistDisplay.togglePin(id) }
                    } label: {
                        AppGlyph(name: "ellipsis_vertical").frame(width: 18, height: 18).frame(width: 44, height: 44)
                    }.accessibilityLabel("More for " + (playlistDisplay.folderPins[id] ?? "folder"))
                }
            }
        }
    }

    // Behind an interactive Back swipe show the previous scope, with no live commands.
    func playlistFolderPreview(_ parent: PlaylistFolderScope) -> some View {
        let sourceRows = history.first?.picks ?? libraryPicks
        let rows = playlistDisplay.folders?.browserRows(sourceRows, scope: parent, shelf: playlistDisplay.shelf,
                                                ascending: parent == .all ? playlistDisplay.ascending : nil) ?? sourceRows
        let anchor = playlistDisplay.folderAnchors[parent]
        let start = rows.firstIndex { $0.pin.id == anchor } ?? 0
        let title = playlistDisplay.folderTitle(parent, root: language[.navPlaylists])
        return VStack(alignment: .leading, spacing: 14) {
            Text(title).font(.title2.bold()).foregroundStyle(uiColors.accent).needleHeading(title)
            if start == 0 {
                ForEach((playlistDisplay.folders?.children(of: parent) ?? []).prefix(8)) { folder in
                    Label(folder.name, systemImage: "folder").lineLimit(1)
                }
            }
            ForEach(rows.dropFirst(start).prefix(12), id: \.pin.id) { row in
                HStack {
                    CollectionCover(session: session, parts: row.art.parts, side: 44, pin: row.pin, memoryOnly: true, landscape: true)
                    Text(row.pin.title).lineLimit(2)
                }
            }
            Spacer(minLength: 0)
        }.accessibilityHidden(true)
    }
}

struct PhonePlaylistFolders: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.listeningColors) private var colors
    let session: DroppedNeedle.LibrarySession
    let panel: PlaylistFolderPanel
    @Binding var display: PhonePlaylistDisplay
    let expired: () -> Void
    let closeParent: (() -> Void)?

    private enum Page {
        case list, create, rename(PlaylistFolders.Folder), move(PlaylistFolders.Folder), file
        var title: String {
            switch self {
            case .list: return "Manage folder"
            case .create: return "New folder"
            case .rename: return "Rename folder"
            case .move: return "Move folder"
            case .file: return "Move to folder"
            }
        }
    }

    @State private var page = Page.list
    @State private var snapshot: PlaylistFolders?
    @State private var name = ""
    @State private var problem: String?
    @State private var loading = true
    @State private var writing: Task<Void, Never>?
    @State private var deleting: PlaylistFolders.Folder?
    @State private var revision = 0

    private var files: [Pin] {
        if case .file(let pins) = panel { return pins }
        return []
    }

    private var canGoBack: Bool {
        if case .manage = panel, case .list = page { return false }
        if case .manage = panel { return true }
        if case .file = panel, case .create = page { return true }
        return false
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                Text(page.title).font(.title2.bold()).accessibilityAddTraits(.isHeader)
                Spacer()
                Button(canGoBack ? "Back" : "Close") {
                    if canGoBack { resetPage(); problem = nil } else { dismiss() }
                }.frame(minHeight: 44).foregroundStyle(colors.accent)
            }
            if loading || writing != nil {
                ProgressView(writing == nil ? "Loading folders…" : "Saving…")
                    .frame(maxWidth: .infinity, minHeight: 80)
            } else {
                if let problem { Text(problem).font(.subheadline).foregroundStyle(colors.muted) }
                if let snapshot {
                    ScrollView {
                        VStack(alignment: .leading, spacing: 8) {
                            switch page {
                            case .list: browse(snapshot)
                            case .create: edit(nil, in: snapshot)
                            case .rename(let folder): edit(folder, in: snapshot)
                            case .file: destinations(in: snapshot)
                            case .move(let folder): destinations(folder: folder, in: snapshot)
                            }
                        }
                    }
                } else {
                    Button("Try again") { revision += 1 }.listeningSecondary()
                }
            }
            Spacer(minLength: 0)
        }
        .padding(18).listeningSheetSurface()
        .presentationDetents([.medium, .large]).presentationDragIndicator(.visible)
        .interactiveDismissDisabled(writing != nil).disabled(writing != nil)
        .task(id: revision) { await read() }
        .onDisappear { writing?.cancel() }
        .alert("Delete folder?", isPresented: Binding(get: { deleting != nil }, set: { if !$0 { deleting = nil } }),
               presenting: deleting) { folder in
            Button("Delete folder", role: .destructive) { submit(.delete(folder.id)) }
            Button("Cancel", role: .cancel) {}
        } message: { folder in
            Text("Playlists in “\(folder.name)” will be unfiled. Subfolders move up one level. No playlists or music will be deleted.")
        }
    }

    private func row(_ title: String, icon: String, selected: Bool, depth: Int = 0,
                     action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 10) {
                Image(systemName: icon).frame(width: 24)
                Text(title).multilineTextAlignment(.leading)
                Spacer(minLength: 4)
                if selected { Image(systemName: "checkmark").accessibilityHidden(true) }
            }.padding(.leading, CGFloat(min(depth, 5)) * 14).frame(minHeight: 48)
                .foregroundStyle(selected ? colors.accent : colors.text)
                .contentShape(Rectangle())
        }.buttonStyle(.plain).accessibilityAddTraits(selected ? .isSelected : [])
    }

    @ViewBuilder private func browse(_ folders: PlaylistFolders) -> some View {
        if case .manage(let id) = panel, let folder = folders.folder(id) {
            Text(folder.name).font(.headline)
            Button { name = folder.name; page = .rename(folder) } label: {
                Label("Rename folder", systemImage: "pencil").frame(minHeight: 44)
            }
            Button { page = .move(folder) } label: {
                Label("Move folder", systemImage: "folder").frame(minHeight: 44)
            }
            Button(role: .destructive) { deleting = folder } label: {
                Label("Delete folder", systemImage: "trash").frame(minHeight: 44)
            }
        } else {
            Text("This folder is no longer available.")
        }
    }

    private var newFolder: some View {
        Button { name = ""; page = .create } label: {
            Label("New folder", systemImage: "folder.badge.plus").frame(minHeight: 44)
        }.buttonStyle(.plain).foregroundStyle(colors.accent)
    }

    @ViewBuilder private func edit(_ folder: PlaylistFolders.Folder?, in folders: PlaylistFolders) -> some View {
        let parent = folders.folder(folder == nil ? display.scope.folderID : folder?.parentId)
        let value = PlaylistFolders.cleanName(name)
        Text(parent.map { "In “" + $0.name + "”" } ?? "Top level")
            .font(.subheadline).foregroundStyle(colors.muted)
        TextField("Folder name", text: $name).listeningInput().submitLabel(.done)
        if value == nil && !name.isEmpty { Text("Use 1–200 characters.").font(.caption).foregroundStyle(colors.muted) }
        Button(folder != nil ? "Rename folder" : files.isEmpty ? "Create folder" : "Create and move") {
            if let value {
                if let folder { submit(.rename(folder.id, to: value)) }
                else { submit(.create(value, parent: parent?.id)) }
            }
        }.listeningPrimary().disabled(value == nil || value == folder?.name)
    }

    @ViewBuilder private func destinations(folder: PlaylistFolders.Folder? = nil, in folders: PlaylistFolders) -> some View {
        let origins = Set(files.map { folders.placement($0) })
        let current = folder == nil ? (origins.first ?? nil) : folder?.parentId
        let choices = folder.map { folders.destinations(moving: $0.id) } ?? folders.tree
        let same = origins.count <= 1
        if let folder { Text(folder.name).font(.headline) }
        else { Text(files.count == 1 ? files[0].title : "\(files.count) playlists").font(.headline) }
        Text("Choose a destination. Only your folders change.").font(.subheadline).foregroundStyle(colors.muted)
        if folder == nil { newFolder }
        row(folder != nil ? "Top level" : "Move out of folder", icon: "tray", selected: same && current == nil) {
            move(folder: folder, to: nil)
        }.disabled(same && current == nil)
        ForEach(choices) { item in
            row(item.name, icon: "folder", selected: same && current == item.id, depth: folders.depth(item)) {
                move(folder: folder, to: item.id)
            }.disabled(same && current == item.id)
                .accessibilityHint(folders.folder(item.parentId).map { "Inside " + $0.name } ?? "Top level")
        }
    }

    private func move(folder: PlaylistFolders.Folder?, to id: String?) {
        if let folder { submit(.move(folder.id, parent: id)) }
        else if let first = files.first { submit(.file(first, into: id)) }
    }

    private func resetPage() {
        switch panel {
        case .manage: page = .list
        case .create: page = .create
        case .file: page = .file
        }
    }

    @MainActor private func read() async {
        loading = true
        defer { loading = false }
        do {
            let result = try await session.playlistFolders()
            guard !Task.isCancelled else { return }
            display.replaceFolders(result)
            snapshot = result
            problem = result == nil ? "Folders aren’t available on this server. You can still browse all playlists." : nil
            resetPage()
        } catch DNError.signedOut { if !Task.isCancelled { expired() } }
        catch {
            guard !Task.isCancelled else { return }
            snapshot = nil
            display.replaceFolders(nil)
            problem = "Couldn’t load folders. All playlists are still available."
        }
    }

    private func submit(_ change: PlaylistFolderChange) {
        guard let snapshot, writing == nil else { return }
        problem = nil
        writing = Task { @MainActor in
            defer { writing = nil }
            var created: PlaylistFolders.Folder?
            do {
                var next = snapshot
                if case .file(_, let id) = change {
                    next = try await session.filePlaylists(files, into: id, snapshot: next)
                } else {
                    next = try await session.changePlaylistFolders(next, change)
                    try Task.checkCancellation()
                    if case let .create(value, parent) = change {
                        let added = next.tree.filter { snapshot.folder($0.id) == nil &&
                            $0.name == value && $0.parentId == parent }
                        guard added.count == 1, let folder = added.first else { throw PlaylistChanged() }
                        created = folder
                        display.replaceFolders(next)
                        if !files.isEmpty {
                            next = try await session.filePlaylists(files, into: folder.id, snapshot: next)
                        }
                    }
                }
                try Task.checkCancellation()
                if case .delete(let id) = change, display.scope == .folder(id) { display.leaveFolder() }
                display.replaceFolders(next)
                if let created, files.isEmpty { display.choose(.folder(created.id)) }
                display.notice = nil
                self.snapshot = next
                dismiss()
                closeParent?()
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch {
                guard !Task.isCancelled else { return }
                let progress = error as? FolderMoveInterrupted
                let changed = error is PlaylistChanged || progress?.conflict == true
                var message = created == nil ? "" : "Folder created. "
                if let progress, progress.moved > 0 {
                    message += "Moved \(progress.moved) of \(progress.total). "
                }
                message += changed ? "Folders changed. Review them before continuing." :
                    "Couldn’t confirm the last change. Check your folders before trying again."
                await read()
                if !Task.isCancelled {
                    problem = message + (self.snapshot == nil ? " " + (problem ?? "") : "")
                }
            }
        }
    }
}
#endif
