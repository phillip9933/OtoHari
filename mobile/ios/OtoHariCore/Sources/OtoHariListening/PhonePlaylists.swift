#if os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariHome
import OtoHariPlayback

/// Match the Android jacket color for a playlist that has no cover or album art.
struct PlaylistLandscape: View {
    let key: String

    var body: some View {
        // Stable across launches, including IDs with multi-unit characters.
        let hash = key.utf16.reduce(UInt32.zero) { ($0 &* 31) &+ UInt32($1) }
        let degrees = Double(hash % 360)
        let hue = degrees / 360
        let end = (degrees + 55).truncatingRemainder(dividingBy: 360) / 360
        return Canvas { context, size in
            let side = size.width
            let gradient = Gradient(colors: [Color(hue: hue, saturation: 0.56, brightness: 0.42),
                                             Color(hue: end, saturation: 0.55, brightness: 0.96)])
            context.fill(Path(CGRect(origin: .zero, size: size)),
                         with: .linearGradient(gradient, startPoint: .zero, endPoint: CGPoint(x: 0, y: side)))
            let sun = CGRect(x: 0.18 * side, y: 0.20 * side, width: 0.34 * side, height: 0.34 * side)
            context.fill(Path(ellipseIn: sun), with: .color(Color(red: 1, green: 0.875, blue: 0.64)))
            for layer in 0..<5 {
                let y = (0.54 + 0.09 * CGFloat(layer)) * side
                var wave = Path()
                wave.move(to: CGPoint(x: 0, y: y))
                wave.addCurve(to: CGPoint(x: 0.62 * side, y: y - 0.04 * side),
                              control1: CGPoint(x: 0.25 * side, y: y),
                              control2: CGPoint(x: 0.22 * side, y: y - 0.32 * side))
                wave.addCurve(to: CGPoint(x: side, y: y - 0.12 * side),
                              control1: CGPoint(x: 0.81 * side, y: y + 0.10 * side),
                              control2: CGPoint(x: 0.84 * side, y: y - 0.08 * side))
                wave.addLine(to: CGPoint(x: side, y: side))
                wave.addLine(to: CGPoint(x: 0, y: side))
                wave.closeSubpath()
                context.fill(wave, with: .color(Color(hue: hue, saturation: 0.50, brightness: 0.51 - Double(layer) * 0.097)))
            }
        }.accessibilityHidden(true)
    }
}

struct PhonePlaylistDisplay {
    var ascending = true
    var searching = false
    var shelf: String?
    var folders: PlaylistFolders?
    var scope: PlaylistFolderScope = .all
    var folderSort: Bool?
    var notice: String?
    var folderPins: [String: String] = [:]
    var folderPinKey: String?
    var folderAnchors = [PlaylistFolderScope: String]()

    func filterLabel(_ name: String) -> String {
        name == "Playlists" ? "Regular playlists" : name
    }
}

struct PhonePlaylistToolbar<Options: View>: View {
    @Environment(\.listeningColors) private var colors
    @Binding var display: PhonePlaylistDisplay
    let grid: Bool
    let toggleGrid: () -> Void
    let picks: [Pick]
    let importFile: (() -> Void)?
    let create: () -> Void
    let folders: (() -> Void)?
    let loadingFolders: Bool
    let hasQuery: Bool
    let clear: () -> Void
    let options: Options

    private func icon(_ name: String, active: Bool = false) -> some View {
        SubpageIconBadge(icon: name, active: active, glyphSize: 18)
    }

    private func prominent(_ label: String, _ glyph: String, _ action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 5) {
                AppGlyph(name: glyph).frame(width: 18, height: 18)
                Text(label).font(.subheadline.bold())
            }.foregroundStyle(colors.onAction).padding(.horizontal, 13).frame(minHeight: 44)
                .phoneSurface(colors.action, in: Capsule(), role: .action)
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack(spacing: 8) {
                prominent("New playlist", "plus", create)
                Spacer(minLength: 0)
                if let importFile {
                    Button(action: importFile) {
                        ViewThatFits(in: .horizontal) {
                            HStack(spacing: 6) {
                                AppGlyph(name: "upload").frame(width: 18, height: 18)
                                Text("Import").font(.subheadline.bold())
                            }.fixedSize().padding(.horizontal, 12)
                                .frame(minHeight: 44)
                                .foregroundStyle(colors.text)
                                .phoneSurface(colors.phoneRaised, in: Capsule(), role: .control)
                                .overlay(Capsule().strokeBorder((colors.controlEdge ?? colors.line).opacity(0.48), lineWidth: 1))
                            icon("upload")
                        }
                    }.accessibilityLabel("Import playlist")
                }
                Menu {
                    Section("Playlists") {
                        Button(action: toggleGrid) {
                            Label(grid ? "List view" : "Grid view", systemImage: grid ? "list.bullet" : "square.grid.2x2")
                        }
                        options
                    }
                } label: { icon("ellipsis_vertical") }.accessibilityLabel("More playlist options")
            }.padding(.vertical, 8)
            Rectangle().fill(colors.line).frame(height: 1)
            HStack(spacing: 8) {
                if display.scope.folderID != nil {
                    Menu {
                        Picker("Playlist order", selection: $display.folderSort) {
                            Text("Folder order").tag(Bool?.none)
                            Text("Title ↑").tag(Optional(true))
                            Text("Title ↓").tag(Optional(false))
                        }
                    } label: {
                        Text(display.folderSort.map { $0 ? "Title ↑" : "Title ↓" } ?? "Folder order")
                            .subpagePill(active: display.folderSort != nil)
                    }
                } else {
                    Button {
                        display.ascending.toggle()
                        display.folderSort = display.ascending
                    } label: {
                        Text(display.ascending ? "Title ↑" : "Title ↓")
                            .subpagePill(active: !display.ascending)
                    }.accessibilityHint("Reverse sort order")
                }
                Spacer(minLength: 0)
                if let folders {
                    Button(action: folders) {
                        if loadingFolders { ProgressView().frame(width: 44, height: 44) }
                        else { icon("folder", active: display.scope != .all) }
                    }
                    .accessibilityLabel("Playlist folders")
                    .accessibilityValue(display.scope == .all ? "Off" : "On")
                    .disabled(loadingFolders)
                }
                Menu {
                    Picker("Filter playlists", selection: $display.shelf) {
                        Text("All playlists").tag(String?.none)
                        ForEach(Set(picks.map(\.shelf)).sorted(), id: \.self) { name in
                            Text(display.filterLabel(name)).tag(Optional(name))
                        }
                    }
                } label: { icon("filter", active: display.shelf != nil) }
                    .accessibilityLabel("Filter playlists")
                let searching = display.searching || hasQuery
                Button {
                    display.searching = !searching
                    if searching { clear() }
                } label: { icon(searching ? "x" : "search", active: searching) }
                    .accessibilityLabel(searching ? "Close search" : "Search playlists")
            }
            if let shelf = display.shelf {
                Button { display.shelf = nil } label: {
                    Label(display.filterLabel(shelf), systemImage: "xmark.circle")
                        .subpagePill(active: true)
                }
            }
        }.buttonStyle(.plain)
    }
}

struct PhonePlaylistGrid: View {
    @Environment(\.musicSelection) private var selection
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    let session: DroppedNeedle.LibrarySession
    @ObservedObject var model: HomeModel
    let picks: [Pick]
    let display: PhonePlaylistDisplay
    let remember: Bool
    let open: (Pick, [Pick]) -> Void
    let editSmart: (Pin) -> Void
    let file: ((Pin) -> Void)?
    let player: LibraryPlayer
    let expired: () -> Void
    private struct PlayRequest {
        let pin: Pin
        let shuffle: Bool
        let token: UUID
    }
    @State private var pending: PlayRequest?
    @State private var problem: String?

    @MainActor private func start() async {
        guard let request = pending else { return }
        defer { if pending?.token == request.token { pending = nil } }
        do {
            guard let selection = CollectionSelection([Pick(request.pin, "")], start: request.pin) else { return }
            let songs = try await selection.review(session, layout: model.layout).selected()
            guard !Task.isCancelled, pending?.token == request.token, player.acceptPlay(request.token) else { return }
            if request.shuffle { player.playShuffled(songs, session: session) }
            else { player.play(songs, at: 0, session: session) }
        } catch DNError.signedOut { if !Task.isCancelled { expired() } }
        catch {
            if !Task.isCancelled, pending?.token == request.token, player.acceptPlay(request.token) {
                problem = "Couldn’t play “" + request.pin.title + "”. Open the playlist to check its tracks."
            }
        }
    }


    let page: ShelfDisplay
    private var grid: Bool { page.grid }
    private var compact: Bool { page.density == .compact }

    private func tile(_ pick: Pick, rows: [Pick], at index: Int) -> some View {
        let pin = pick.pin
        let art = pick.art.parts.isEmpty ? model.gallery.art(pin.id).parts : pick.art.parts
        let candidate = remember ? pin.remembering(pick.tracks) : pin
        let pinned = model.layout.contains(candidate)
        let subtitle: String
        switch pin.kind {
        case .smart: subtitle = language[.smartList] + " · DN"
        case .localSmart: subtitle = language[.pinDeviceList]
        default:
            let detail = pick.playlistTrackCount.map { $0 == 1 ? "1 track" : "\($0) tracks" } ?? pick.subtitle
            subtitle = pick.shelf == "Generated playlists" ? "Generated · " + detail : detail
        }
        let caption = VStack(alignment: .leading, spacing: 2) {
            Text(pin.title).font(.body.weight(.medium)).foregroundStyle(colors.text).lineLimit(2)
            Text(subtitle).font(.subheadline).foregroundStyle(colors.muted).lineLimit(1)
        }.frame(maxWidth: .infinity, alignment: .leading).multilineTextAlignment(.leading)
        let smart = pin.kind == .smart || pin.kind == .localSmart
        let playable = pin.selectableCollection && !session.offlineOnly && player.downloads?.online != false
        let canFile = pin.kind == .playlist && file != nil
        let hasActions = smart || model.canPin || playable || canFile
        let actions = Menu {
            if playable {
                Button { pending = PlayRequest(pin: pin, shuffle: false, token: player.requestPlay()) } label: {
                    Label("Play", systemImage: "play.fill")
                }
                Button { pending = PlayRequest(pin: pin, shuffle: true, token: player.requestPlay()) } label: {
                    Label("Shuffle", systemImage: "shuffle")
                }
            }
            if canFile, let file {
                Button { file(pin) } label: { Label("Move to folder", systemImage: "folder") }
            }
            if smart { Button { editSmart(pin) } label: { Label("Edit smart playlist", systemImage: "pencil") } }
            if model.canPin {
                Button { model.toggle(candidate) } label: {
                    Label(language[pinned ? .unpinShort : .pinShort], systemImage: pinned ? "pin.slash" : "pin")
                }
            }
        } label: {
            AppGlyph(name: "ellipsis_vertical").frame(width: 19, height: 19)
                .foregroundStyle(colors.text).frame(width: 44, height: 44)
                .phoneSurface(colors.raised, in: Circle(), role: .control)
        }.accessibilityLabel("More for " + pin.title)
        return HStack(spacing: 0) {
            VStack(alignment: .leading, spacing: 0) {
                Button {
                    // A stationary hold may still send the button action on touch up.
                    guard selection?.isSelecting != true else { return }
                    open(pick, rows)
                } label: {
                    if grid {
                        VStack(alignment: .leading, spacing: 6) {
                            RoundedRectangle(cornerRadius: 12).fill(colors.surface).aspectRatio(1, contentMode: .fit)
                                .overlay {
                                    GeometryReader { geo in
                                        CollectionCover(session: session, parts: art, side: geo.size.width, pin: pin, landscape: true)
                                    }
                                }
                            caption
                        }.contentShape(Rectangle())
                    } else {
                        HStack {
                            CollectionCover(session: session, parts: art, side: compact ? 44 : 56, pin: pin, landscape: true)
                            caption
                        }.contentShape(Rectangle())
                    }
                }.buttonStyle(.plain)
                    .simultaneousGesture(LongPressGesture(minimumDuration: 0.55, maximumDistance: 8)
                        .onEnded { _ in selection?.holdPlaylist(rows, at: index) })
                    .overlay(alignment: .topTrailing) {
                        if hasActions && grid && page.columns <= 4 {
                            GeometryReader { geo in
                                actions.position(x: max(geo.size.width / 2, geo.size.width - 25), y: max(geo.size.width / 2, geo.size.width - 25))
                            }
                        }
                    }
                if hasActions && grid && page.columns > 4 { actions }
            }
            if hasActions && !grid { actions }
        }
    }

    var body: some View {
        // A long playlist list recycles the count label. Keep the request with the grid.
        let rows = display.rows(picks)
        LazyVStack(alignment: .leading, spacing: 10) { sections(rows) }
            // Batch actions use the original visible indexes. Filtering, sorting and
            // refreshed folder placements can change those indexes without a new route.
            .onChange(of: rows.map(\.pin.id)) { _ in
                if let selection, selection.isSelecting { selection.close() }
            }
            .task(id: pending?.token) { await start() }
            .alert("Playlist playback", isPresented: Binding(get: { problem != nil }, set: { if !$0 { problem = nil } })) {
                Button("Close", role: .cancel) {}
            } message: { Text(problem ?? "") }
    }

    @ViewBuilder private func sections(_ rows: [Pick]) -> some View {
        if rows.isEmpty && display.children.isEmpty {
            Text(display.scope == .all || display.shelf != nil ? "No playlists match this filter." : "This folder is empty.")
                .foregroundStyle(colors.muted)
        } else if !rows.isEmpty && display.scope == .all {
            Text(rows.count == 1 ? "1 item" : "\(rows.count) items").font(.subheadline)
                .foregroundStyle(colors.muted).frame(maxWidth: .infinity, alignment: .leading)
        }
        LazyVGrid(columns: Array(repeating: GridItem(.flexible(minimum: 0), spacing: compact ? 4 : 8, alignment: .top),
                                 count: grid ? page.columns : 1), spacing: compact ? 5 : 14) {
            ForEach(Array(rows.enumerated()), id: \.element.pin.id) { index, pick in
                tile(pick, rows: rows, at: index).selectCollection(rows, at: index)
                    .libraryRow("item:rows:Playlists", key: pick.pin.id, index: index)
            }
        }
    }
}

struct PhoneCreatePlaylist: View {
    @Environment(\.listeningColors) private var colors
    @Environment(\.appLanguage) private var language
    @Environment(\.dismiss) private var dismiss
    let session: DroppedNeedle.LibrarySession
    @ObservedObject var model: HomeModel
    @ObservedObject var player: LibraryPlayer
    let expired: () -> Void
    let created: () -> Void
    @State private var smart = false
    @State private var name = ""
    @State private var editingRules = false
    @State private var pending: Task<Void, Never>?
    @State private var failed = false
    @State private var detent = PresentationDetent.height(392)

    private var title: String { name.trimmingCharacters(in: .whitespacesAndNewlines) }
    private var valid: Bool {
        !title.isEmpty && title.rangeOfCharacter(from: .controlCharacters) == nil && (!smart || title.utf8.count <= 200)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            if editingRules {
                SmartPlaylists(session: session, model: model, player: player, initial: SmartRules(), newTitle: title,
                    expired: expired, select: { _ in }, open: { _ in }, target: nil,
                    changed: { _, _ in created() }, close: { dismiss() })
            } else {
                HStack {
                    Text("New playlist").font(.title2.bold()).accessibilityAddTraits(.isHeader)
                    Spacer()
                    Button(language[.cancel]) { dismiss() }.foregroundStyle(colors.accent).frame(minHeight: 44)
                }
                ScrollView {
                    VStack(alignment: .leading, spacing: 12) {
                        Picker("Playlist type", selection: $smart) {
                            Text("Regular").tag(false)
                            Text("Smart").tag(true)
                        }.pickerStyle(.segmented).frame(minHeight: 44)
                        Text(smart ? "Choose rules to keep matching songs up to date." : "Add songs yourself. Saves to DroppedNeedle.")
                            .font(.subheadline).foregroundStyle(colors.muted)
                        TextField(language[.smartName], text: $name).listeningInput()
                            .accessibilityLabel(language[.smartName]).submitLabel(.done)
                        if smart && title.utf8.count > 200 {
                            Text("Shorten the playlist name.").foregroundStyle(colors.muted)
                        }
                        if failed {
                            Text("Couldn’t confirm creation. Check DroppedNeedle before trying again.").foregroundStyle(colors.muted)
                        }
                        Button(action: submit) {
                            if pending != nil { ProgressView().accessibilityLabel(language[.savingPlaylist]) }
                            else { Text(smart ? "Set rules" : "Create playlist").frame(maxWidth: .infinity) }
                        }.listeningPrimary().disabled(!valid)
                    }
                }
            }
        }
        .padding(.horizontal, 16).padding(.top, 18).padding(.bottom, 8)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .listeningSheetSurface()
        .presentationDetents([.height(392), .large], selection: $detent)
        .presentationDragIndicator(.visible)
        .disabled(pending != nil)
        .interactiveDismissDisabled(pending != nil || editingRules)
        .onChange(of: smart) { _ in failed = false }
        .onDisappear { pending?.cancel() }
    }

    private func submit() {
        guard valid, pending == nil else { return }
        if smart {
            detent = .large
            editingRules = true
            return
        }
        // Start the write only on an explicit action, never on view re-appearance.
        failed = false
        pending = Task { @MainActor in
            defer { pending = nil }
            do {
                _ = try await session.createPlaylist(title)
                try Task.checkCancellation()
                created()
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch {
                guard !Task.isCancelled else { return }
                failed = true
                detent = .large
            }
        }
    }
}

struct PhonePlaylistTitle: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    let session: DroppedNeedle.LibrarySession
    let pin: Pin
    let parts: [String]
    let backTitle: String
    let back: () -> Void
    var pinModel: HomeModel? = nil
    var rename: ((String) -> Void)? = nil
    var artworkTracks: [Track]? = nil
    var expired: () -> Void = {}
    var changed: (Pick) -> Void = { _ in }
    @State private var renaming = false
    @State private var name = ""
    private var cleanName: String { name.trimmingCharacters(in: .whitespacesAndNewlines) }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            SubpageHeader(title: pin.title, eyebrow: pin.label(language),
                          subtitle: pin.kind == .radio ? pin.caption(language) : nil,
                          backLabel: backTitle, back: back) {
                if let rename {
                    SubpageIconButton(label: "Rename playlist", icon: "pencil") {
                        name = pin.title
                        renaming = true
                    }
                    .alert("Rename playlist", isPresented: $renaming) {
                        TextField("Playlist name", text: $name)
                        Button("Cancel", role: .cancel) {}
                        Button("Rename") { rename(cleanName) }
                            .disabled(cleanName.isEmpty || cleanName == pin.title ||
                                      cleanName.rangeOfCharacter(from: .controlCharacters) != nil)
                    }
                }
                if let pinModel, pinModel.canPin {
                    let pinned = pinModel.layout.contains(pin)
                    let pinLabel: InterfaceLabel = pin.kind == .radio
                        ? (pinned ? .unpinStation : .pinStation)
                        : (pinned ? .unpinHome : .pinHome)
                    SubpageIconButton(label: language[pinLabel], icon: "pin", active: pinned) {
                        pinModel.toggle(pin)
                    }
                }
            }
            HStack(spacing: 12) {
                CollectionCover(session: session, parts: parts, side: artworkTracks == nil ? 64 : 76, pin: pin, landscape: pin.kind != .radio)
                    .overlay(alignment: .bottomTrailing) {
                        if let artworkTracks {
                            PlaylistCoverButton(session: session, pin: pin, tracks: artworkTracks,
                                                expired: expired, pencil: true, changed: changed).buttonStyle(.plain)
                        }
                    }
                if !pin.detail.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, pin.kind != .radio {
                    Text(pin.caption(language))
                        .font(.subheadline)
                        .foregroundStyle(colors.muted)
                        .lineLimit(2)
                }
            }
        }.frame(maxWidth: .infinity, alignment: .leading)
    }
}

enum SmartDeletion {
    case local(DeviceList)
    case account(AccountList)
}

struct SmartDeleteAction: View {
    let pin: Pin
    let session: DroppedNeedle.LibrarySession
    @ObservedObject var model: HomeModel
    let online: Bool
    let expired: () -> Void
    let delete: (SmartDeletion) -> Void
    @State private var remote: AccountList?

    var body: some View {
        if pin.kind == .localSmart, model.canSaveSmart, let list = model.layout.smart.first(where: { $0.pin.id == pin.id }) {
            Divider()
            DeletePlaylistButton(name: list.title, local: true) { delete(.local(list)) }
        } else if pin.kind == .smart && online && !session.offlineOnly {
            Group {
                if let remote, remote.pin.id == pin.id, remote.editable {
                    Divider()
                    DeletePlaylistButton(name: remote.title) { delete(.account(remote)) }
                } else { Color.clear.frame(height: 0) }
            }.task(id: pin.id) {
                do {
                    let lists = try await session.accountLists()
                    try Task.checkCancellation()
                    remote = lists?.first { $0.pin.id == pin.id }
                } catch DNError.signedOut { if !Task.isCancelled { expired() } }
                catch { if !Task.isCancelled { remote = nil } }
            }
        }
    }
}

struct DeletePlaylistButton: View {
    let name: String
    var local = false
    let delete: () -> Void
    @State private var asking = false

    var body: some View {
        Button(role: .destructive) { asking = true } label: {
            Label("Delete playlist", systemImage: "trash")
        }
        .modalDialog(local ? "Delete “\(name)” from this device?" : "Delete “\(name)” from DroppedNeedle?", isPresented: $asking) {
            Button("Delete playlist", role: .destructive, action: delete)
            Button("Cancel", role: .cancel) {}
        } message: { Text("This won’t delete the songs from your library.") }
    }
}

/// DN positions include unplayable entries. Filtering or using file IDs here would move the wrong occurrence.
struct PhonePlaylistEditRows: View {
    let document: PlaylistDocument
    let order: [PlaylistSlot]?
    let done: () -> Void
    let edit: (PlaylistChange) -> Void
    @Environment(\.listeningColors) private var colors
    @State private var scope = UUID()
    @State private var moving: PlaylistEntry?
    @State private var removing: PlaylistEntry?

    var body: some View {
        HStack {
            VStack(alignment: .leading, spacing: 3) {
                Text("Edit tracks").font(.headline)
                Text("Drag a handle or tap it to choose a position. Changes save immediately.")
                    .font(.caption).foregroundStyle(colors.muted)
            }
            Spacer()
            Button("Done", action: done).listeningPrimary()
        }
        LazyVStack(spacing: 0) {
            ForEach(document.entries) { row in
                if document.entries.count > 1 {
                    MoveRow(scope: $scope, index: row.position, editable: document.entries.indices,
                            title: row.trackName, trailingGrip: true, exact: { moving = row }, move: { from, to in
                        move(document.entries[from], to: to)
                    }) { entry(row) }
                } else {
                    entry(row)
                }
            }
        }
        .onChange(of: document) { _ in scope = UUID(); moving = nil; removing = nil }
        .modalDialog("Remove track?", isPresented: Binding(
            get: { removing != nil }, set: { if !$0 { removing = nil } }
        ), presenting: removing) { row in
            Button("Remove track", role: .destructive) { edit(.remove(row.id)) }
            Button("Cancel", role: .cancel) {}
        } message: { row in
            Text("Remove track \(row.position + 1), “\(row.trackName)”, from “\(document.pin.title)”?")
        }
        .sheet(item: $moving) { row in
            if let choices = document.moves(row) {
                MoveDialog(title: row.trackName, scope: document.pin.title, range: choices,
                           entry: { document.entries[$0].trackName + " · " + document.entries[$0].artistName },
                           cancel: { moving = nil }) { destination in
                    moving = nil
                    move(row, to: destination)
                }
            }
        }
    }

    private func move(_ row: PlaylistEntry, to: Int) {
        guard document.moves(row) != nil, document.entries.indices.contains(to), to != row.position else { return }
        scope = UUID()
        edit(.move(row.id, to: to))
    }

    private func entry(_ row: PlaylistEntry) -> some View {
        HStack(spacing: 8) {
            Button(role: .destructive) { removing = row } label: {
                Image(systemName: "minus.circle.fill").font(.title3).foregroundStyle(.red)
                    .frame(width: 44, height: 44).contentShape(Rectangle())
            }.buttonStyle(.plain).accessibilityLabel("Remove track \(row.position + 1), " + row.trackName)
            Text(String(row.position + 1)).font(.caption.monospacedDigit()).foregroundStyle(colors.muted)
            VStack(alignment: .leading, spacing: 3) {
                Text(row.trackName.isEmpty ? "Untitled track" : row.trackName)
                    .font(.body.weight(.medium)).foregroundStyle(colors.text).lineLimit(2)
                if !row.artistName.isEmpty { Text(row.artistName).font(.subheadline).foregroundStyle(colors.muted).lineLimit(1) }
                if let order, order.indices.contains(row.position), case .missing = order[row.position] {
                    Text("Unavailable in library").font(.caption).foregroundStyle(colors.muted)
                }
            }.frame(maxWidth: .infinity, alignment: .leading)
        }.padding(.vertical, 6).frame(minHeight: 60)
            .overlay(alignment: .bottom) { Rectangle().fill(colors.line).frame(height: 1) }
    }
}

struct PlaylistPlayButton: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 5) {
                AppGlyph(name: "play").frame(width: 18, height: 18)
                Text(language[.play])
            }.font(.body.bold()).padding(.horizontal, 12).frame(minHeight: 44)
                .foregroundStyle(colors.onAction).phoneSurface(colors.action, in: Capsule(), role: .action)
        }.buttonStyle(.plain)
    }
}

struct PhonePlaylistQueueActions: View {
    enum Action { case select, next, upNext, end, playlist }
    let online: Bool
    let choose: (Action) -> Void

    var body: some View {
        Button { choose(.select) } label: { Label("Select tracks", systemImage: "checklist") }
        Button { choose(.next) } label: { Label("Play next", systemImage: "forward.end") }
        Button { choose(.upNext) } label: { Label("Add to Up Next", systemImage: "text.insert") }
        Button { choose(.end) } label: { Label("Add to queue", systemImage: "text.append") }
        if online {
            Button { choose(.playlist) } label: { Label("Add to playlist", systemImage: "music.note.list") }
        }
    }
}

private struct PlaylistMenuButton: ButtonStyle {
    @Environment(\.listeningColors) private var colors

    func makeBody(configuration: Configuration) -> some View {
        configuration.label.frame(maxWidth: .infinity, minHeight: 48, alignment: .leading)
            .foregroundStyle(configuration.role == .destructive ? Color.red : colors.text).contentShape(Rectangle())
            .background(configuration.isPressed ? colors.raised : Color.clear)
    }
}

private struct PlaylistSongButton: View {
    @Environment(\.listeningColors) private var colors
    let song: Track
    let position: Int
    let session: DroppedNeedle.LibrarySession
    let player: LibraryPlayer
    let active: Bool
    let saved: Bool?
    var cacheOnly = false
    let play: () -> Void

    var body: some View {
        Button(action: play) {
            HStack(spacing: 8) {
                Text(String(position + 1)).font(.caption.monospacedDigit()).frame(minWidth: 25)
                QueueCover(track: song, session: session, player: player, side: 44, cacheOnly: cacheOnly)
                VStack(alignment: .leading, spacing: 3) {
                    Text(song.title).font(.headline).foregroundStyle(active ? colors.accent : colors.text).lineLimit(2)
                    Text(song.artistName).font(.subheadline).lineLimit(1)
                    if let saved {
                        Label(saved ? "Available offline" : "Online only", systemImage: saved ? "arrow.down.circle" : "cloud")
                            .font(.caption)
                    }
                }.multilineTextAlignment(.leading).frame(maxWidth: .infinity, alignment: .leading)
                if let value = song.durationSeconds, (0...604800).contains(value) {
                    Text(String(format: "%d:%02d", Int(value) / 60, Int(value) % 60)).font(.caption.monospacedDigit())
                }
                if active { AppGlyph(name: "audio_lines").frame(width: 15, height: 15) }
            }.foregroundStyle(colors.muted).frame(minHeight: 52).contentShape(Rectangle())
        }.buttonStyle(.plain)
            .accessibilityAddTraits(active ? .isSelected : [])
    }
}

/// A partial download has no DN entry positions or edit permissions. Keep it
/// separate from the live playlist and address repeated songs by occurrence.
struct PhoneDownloadedPlaylist: View {
    @Environment(\.listeningColors) private var colors
    @ObservedObject var store: SavedMusic
    let layout: HomeLayout
    let pin: Pin
    let session: DroppedNeedle.LibrarySession
    @ObservedObject var player: LibraryPlayer
    let showRows: Bool
    let play: (QuickSelection) -> Void

    var body: some View {
        let saved = store.downloaded(ids: layout.savedBatch(pin, downloads: store.index))
        if !saved.isEmpty {
            DownloadedBatchAction(detail: pin, count: saved.count) {
                if let choice = store.selection(saved, at: nil) { play(choice) }
            }
            if showRows {
                let current = saved.playingRow(in: player.queue, at: player.index)
                LazyVStack(spacing: 0) {
                    ForEach(saved.indices, id: \.self) { index in
                        PlaylistSongButton(song: saved[index], position: index, session: session, player: player,
                                           active: current == index, saved: true, cacheOnly: true) {
                            if let choice = store.selection(saved, at: index) { play(choice) }
                        }
                        .padding(.vertical, 6)
                        .overlay(alignment: .bottom) { Rectangle().fill(colors.line).frame(height: 1) }
                    }
                }
            }
        }
    }
}

struct PhonePlaylistSongs<Actions: View, Shuffle: View>: View {
    @Environment(\.appLanguage) private var language
    let session: DroppedNeedle.LibrarySession
    let player: LibraryPlayer
    let order: [PlaylistSlot]?
    let unavailable: (MissingPlaylistTrack, Int) -> UnavailablePlaylistRow
    @Environment(\.listeningColors) private var colors
    let tracks: [Track]
    let paged: Bool
    let downloads: SavedMusic?
    let queue: [Track]
    let playingIndex: Int
    let refresh: (() -> Void)?
    let refreshing: Bool
    let play: ([Track], Int, Bool) -> Void
    let more: (Track) -> Void
    let actions: ([Track], Binding<Bool>, Binding<Bool>) -> Actions
    let smartEditor: (Binding<Bool>) -> SmartPlaylists
    @State private var editingSmart = false
    let shuffle: ([Track]) -> Shuffle
    @State private var expanded = false
    @State private var offline = Set<String>()
    @State private var ready = false
    private var canFilter: Bool { downloads != nil && ready }
    private var natural: Bool { !canFilter || availability == .all }
    @State private var availability = Availability.all
    @Environment(\.musicSelection) private var selection

    private enum Availability: String, CaseIterable {
        case all = "All tracks", offline = "Available offline", online = "Online only"
    }

    private func row(_ song: Track, index: Int, position: Int, in songs: [Track], active: Bool) -> some View {
        let saved = offline.contains(song.id)
        return HStack(spacing: 2) {
            PlaylistSongButton(song: song, position: position, session: session, player: player,
                               active: active, saved: canFilter ? saved : nil) {
                play(songs, index, natural)
            }
            PhoneAlbumButton(label: "More for " + song.title, icon: "ellipsis_vertical", raised: false) { more(song) }
        }.selectSong(songs, at: index)
            .padding(.vertical, 6).overlay(alignment: .bottom) { Rectangle().fill(colors.line).frame(height: 1) }
    }

    var body: some View {
        let songs = natural ? tracks :
            tracks.filter { offline.contains($0.id) == (availability == .offline) }
        VStack(alignment: .leading, spacing: 10) {
            if !tracks.isEmpty {
                let total = paged
                    ? (tracks.count == 1 ? "1 track loaded" : "\(tracks.count) tracks loaded")
                    : (tracks.count == 1 ? "1 playable track in DN" : "\(tracks.count) playable tracks in DN")
                let saved = tracks.lazy.filter { offline.contains($0.id) }.count
                Text(canFilter ? total + " · \(saved) available offline" : total)
                    .font(.subheadline).foregroundStyle(colors.muted)
                if canFilter {
                    HStack {
                        Text("Track availability").foregroundStyle(colors.muted)
                        Spacer()
                        Picker("Track availability", selection: $availability) {
                            ForEach(Availability.allCases, id: \.self) { Text($0.rawValue).tag($0) }
                        }.labelsHidden().pickerStyle(.menu).frame(minHeight: 44)
                            .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 12))
                            .overlay(RoundedRectangle(cornerRadius: 12).strokeBorder(colors.line))
                    }.font(.subheadline)
                }
            }
            HStack(spacing: 8) {
                if !tracks.isEmpty {
                    PlaylistPlayButton { play(songs, 0, natural) }.disabled(songs.isEmpty)
                    shuffle(songs).disabled(songs.isEmpty)
                }
                if let refresh {
                    SubpageIconButton(label: language[refreshing ? .discoverRefresh : .homeRefreshMatches], icon: "refresh_cw") {
                        refresh()
                    }
                    .disabled(refreshing)
                }
                Spacer(minLength: 0)
                SubpageIconButton(label: "Playlist actions", icon: "ellipsis_vertical") { expanded = true }
            }
            .sheet(isPresented: $expanded, onDismiss: { editingSmart = false }) {
                // Switch within the current sheet instead of competing with a dismissal.
                if editingSmart {
                    smartEditor($expanded).editorSheet()
                } else {
                    VStack(alignment: .leading, spacing: 0) {
                        Text("Playlist actions").font(.headline).foregroundStyle(colors.text)
                            .accessibilityAddTraits(.isHeader).padding(.vertical, 14)
                        ScrollView {
                            VStack(alignment: .leading, spacing: 0) { actions(songs, $expanded, $editingSmart) }
                                .buttonStyle(PlaylistMenuButton()).frame(maxWidth: .infinity, alignment: .leading)
                        }
                        Divider()
                        HStack {
                            Spacer()
                            Button("Close") { expanded = false }.listeningSecondary().frame(minHeight: 48)
                        }.padding(.vertical, 6)
                    }.padding(.horizontal, 16).padding(.top, 12).background(colors.surface)
                        .presentationDetents([.height(530), .large]).presentationDragIndicator(.visible)
                }
            }
            if songs.isEmpty && !tracks.isEmpty { Text("No tracks match this filter.").foregroundStyle(colors.muted) }
        }
        .onChange(of: availability) { _ in selection?.close() }
        .onChange(of: offline) { _ in if !natural { selection?.close() } }
        .background {
            if let downloads {
                Color.clear
                    .onReceive(downloads.$songs) { saved in offline = Set(saved.map { $0.track.id }) }
                    .onReceive(downloads.$ready) { ready = $0 }
            }
        }
        LazyVStack(spacing: 0) {
            let current = songs.playingRow(in: queue, at: playingIndex)
            if natural, let order {
                ForEach(order.indices, id: \.self) { position in
                    switch order[position] {
                    case .missing(let entry):
                        unavailable(entry, position)
                    case .playable(let index):
                        if songs.indices.contains(index) {
                            row(songs[index], index: index, position: position, in: songs, active: current == index)
                        }
                    }
                }
            } else {
                ForEach(songs.indices, id: \.self) { index in
                    row(songs[index], index: index, position: index, in: songs, active: current == index)
                }
            }
        }
    }
}
#endif
