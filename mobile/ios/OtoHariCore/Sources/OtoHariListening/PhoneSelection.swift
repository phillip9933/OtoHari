#if os(iOS)
import SwiftUI
import UIKit
import UIKit.UIGestureRecognizerSubclass
import OtoHariCore
import OtoHariPlayback

/// Index the actual visible order, including repeated songs. No collection request
/// is made until the listener chooses an action.
private struct MusicRows {
    var picks = [Pick]()
    var songs = [Track]()
    var local = false

    var count: Int { picks.count + songs.count }
    func id(_ index: Int) -> String {
        if index < picks.count { return picks[index].pin.id }
        let position = index - picks.count
        return "track:\(position):" + songs[position].id
    }

    func tracks(_ order: [Int], session: DroppedNeedle.LibrarySession, layout: HomeLayout) async throws -> [Track] {
        guard order.allSatisfy({ (0..<count).contains($0) }) else { throw DNError.invalidResponse }
        if picks.isEmpty {
            guard order.count <= 10_000 else { throw CollectionIssue.limit }
            return order.map { songs[$0] }
        }
        if !local {
            guard !session.offlineOnly, var set = CollectionSelection(order.map { picks[$0] }) else { throw DNError.denied }
            set.all()
            return try await set.review(session, layout: layout).selected()
        }
        var result = [Track]()
        for index in order {
            let pick = picks[index]
            guard !pick.tracks.isEmpty else { throw CollectionIssue.empty(pick.pin.title) }
            guard pick.tracks.count <= 10_000 - result.count else { throw CollectionIssue.limit }
            result += pick.tracks
        }
        return result
    }
}

@MainActor
final class PhoneSelection: ObservableObject {
    @Published var range = HoldSelection()
    @Published fileprivate var rows: MusicRows?
    @Published var notice = ""
    @Published var pending: Task<Void, Never>?
    private var last: Int?
    var busy: Bool { pending != nil }
    var isSelecting: Bool { rows != nil }

    func activate(_ songs: [Track], local: Bool = false) {
        guard !songs.isEmpty, !busy else { return }
        close()
        rows = MusicRows(songs: songs, local: local)
    }

    func holdSong(_ songs: [Track], at index: Int) {
        guard !busy, !isSelecting, songs.indices.contains(index) else { return }
        begin(MusicRows(songs: songs, local: false), at: index)
        range.end()
    }

    func holdPlaylist(_ picks: [Pick], at index: Int) {
        // The scroll view can already be tracking a range. Never toggle its first row twice.
        guard !busy, !isSelecting, picks.indices.contains(index), picks[index].pin.selectableCollection else { return }
        begin(MusicRows(picks: picks), at: index)
        range.end()
    }

    fileprivate func begin(_ rows: MusicRows, at index: Int) {
        guard !busy, (0..<rows.count).contains(index) else { return }
        if let old = self.rows, old.local != rows.local || old.picks.isEmpty != rows.picks.isEmpty || old.count > rows.count ||
            !range.order.allSatisfy({ (0..<old.count).contains($0) && old.id($0) == rows.id($0) }) {
            range = HoldSelection()
        }
        if !rows.picks.isEmpty { range.useCollections(rows.picks) }
        self.rows = rows
        last = index
        notice = ""
        range.begin(index)
    }

    fileprivate func visit(_ row: ChoiceMarker) {
        guard let rows, !busy, row.selection === self, let key = row.choice, last != key.index, (0..<rows.count).contains(key.index),
              rows.id(key.index) == key.id else { return }
        last = key.index
        range.extend(to: key.index)
    }

    func close() {
        pending?.cancel()
        pending = nil
        rows = nil
        notice = ""
        range = HoldSelection()
    }
}

private struct Choice {
    let index: Int
    let id: String
    let title: String
    let rows: MusicRows
}

/// Put the recognizer on the scroll view, never on the originating lazy cell.
/// This keeps an edge drag alive when that cell is recycled.
@MainActor
private final class ChoiceMarker: UIView {
    weak var selection: PhoneSelection?
    var choice: Choice?

    override func didMoveToWindow() {
        super.didMoveToWindow()
        guard window != nil else { return }
        var parent = superview
        while let view = parent {
            if let scroll = view as? UIScrollView {
                let gesture = scroll.gestureRecognizers?.compactMap { $0 as? RangePress }.first ?? RangePress(duration: 0.48)
                if gesture.view == nil { scroll.addGestureRecognizer(gesture) }
                gesture.markers.add(self)
                return
            }
            parent = view.superview
        }
    }
}

@MainActor
private final class RangePress: UILongPressGestureRecognizer {
    let markers = NSHashTable<ChoiceMarker>.weakObjects()
    private weak var selection: PhoneSelection?
    private var link: CADisplayLink?
    private var start = CGPoint.zero
    private var edgeSince: CFTimeInterval = 0
    private var direction: CGFloat = 0

    init(duration: TimeInterval) {
        super.init(target: nil, action: nil)
        addTarget(self, action: #selector(updateRange))
        minimumPressDuration = duration
        allowableMovement = 8
        cancelsTouchesInView = true
    }

    private func marker(at point: CGPoint) -> ChoiceMarker? {
        markers.allObjects.first {
            $0.window != nil && $0.bounds.contains($0.convert(point, from: view))
        }
    }

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent) {
        guard touches.count == 1, let touch = touches.first, let marker = marker(at: touch.location(in: view)),
              marker.choice != nil, marker.selection?.busy == false else { state = .failed; return }
        super.touchesBegan(touches, with: event)
    }

    @objc private func updateRange() {
        switch state {
        case .began:
            guard let cell = marker(at: location(in: view)), let key = cell.choice, let model = cell.selection else { return }
            selection = model
            start = location(in: nil)
            model.begin(key.rows, at: key.index)
            UISelectionFeedbackGenerator().selectionChanged()
        case .changed:
            let position = location(in: nil)
            if link == nil && hypot(position.x - start.x, position.y - start.y) > 8 {
                let ticker = CADisplayLink(target: self, selector: #selector(tick))
                ticker.add(to: .main, forMode: .common)
                link = ticker
            }
        case .ended:
            if link != nil { tick() }
            finish()
        case .cancelled, .failed: finish()
        default: break
        }
    }

    @objc private func tick() {
        guard let scroll = view as? UIScrollView, scroll.window != nil, let selection, selection.rows != nil else {
            finish()
            return
        }
        let frame = scroll.bounds.inset(by: scroll.adjustedContentInset)
        let point = location(in: scroll)
        let zone = min(56, frame.height / 4)
        guard zone > 0 else { return }
        let velocity = min(1, max(-1, point.y < frame.midY ?
            min(0, (point.y - frame.minY - zone) / zone) :
            max(0, (point.y - frame.maxY + zone) / zone)))
        let sign: CGFloat = velocity == 0 ? 0 : velocity < 0 ? -1 : 1
        let now = CACurrentMediaTime()
        if sign != direction { direction = sign; edgeSince = now }
        if velocity != 0 {
            let speed = 700 + 1400 * min(1, max(0, now - edgeSince - 0.45) / 1.8)
            let dy = CGFloat(speed * (link?.duration ?? 1/60)) * velocity
            let bottom = scroll.contentSize.height + scroll.adjustedContentInset.bottom - scroll.bounds.height
            scroll.contentOffset.y = max(-scroll.adjustedContentInset.top, min(bottom, scroll.contentOffset.y + dy))
        }
        let bounds = scroll.bounds.inset(by: scroll.adjustedContentInset)
        let current = location(in: scroll)
        let hit = CGPoint(x: min(bounds.maxX - 2, max(bounds.minX + 2, current.x)),
                          y: min(bounds.maxY - 2, max(bounds.minY + 2, current.y)))
        if let row = marker(at: hit) { selection.visit(row) }
    }

    private func finish() {
        link?.invalidate()
        link = nil
        direction = 0
        selection?.range.end()
        selection = nil
    }

    override func reset() {
        finish()
        super.reset()
    }
}

private struct RowAnchor: UIViewRepresentable {
    let model: PhoneSelection
    let choice: Choice
    func makeUIView(context: Context) -> ChoiceMarker {
        let marker = ChoiceMarker()
        marker.isUserInteractionEnabled = false
        return marker
    }
    func updateUIView(_ view: ChoiceMarker, context: Context) {
        view.choice = choice
        view.selection = model
    }
}

private struct ChoosingMusicKey: EnvironmentKey {
    static let defaultValue = false
}
extension EnvironmentValues {
    var choosingMusic: Bool {
        get { self[ChoosingMusicKey.self] }
        set { self[ChoosingMusicKey.self] = newValue }
    }
}

private struct MusicSelectionKey: EnvironmentKey {
    static let defaultValue: PhoneSelection? = nil
}
extension EnvironmentValues {
    var musicSelection: PhoneSelection? {
        get { self[MusicSelectionKey.self] }
        set { self[MusicSelectionKey.self] = newValue }
    }
}

private struct Selectable: ViewModifier {
    @Environment(\.musicSelection) private var model
    let choice: Choice
    func body(content: Content) -> some View {
        if let model {
            SelectableContent(model: model, choice: choice, row: content)
        } else { content }
    }
}

private struct SelectableContent<Row: View>: View {
    @ObservedObject var model: PhoneSelection
    @Environment(\.listeningColors) private var colors
    let choice: Choice
    let row: Row

    private func toggle() {
        model.begin(choice.rows, at: choice.index)
        model.range.end()
    }

    var body: some View {
        let active = model.rows != nil
        let picked = model.range.contains(choice.index) && model.rows?.id(choice.index) == choice.id
        row.environment(\.choosingMusic, active).allowsHitTesting(!active).accessibilityHidden(active)
            .accessibilityAction(named: "Select", toggle)
            .background(RowAnchor(model: model, choice: choice))
            .overlay {
                if active {
                    Button(action: toggle) {
                        RoundedRectangle(cornerRadius: 10)
                            .fill(colors.accent.opacity(picked ? 0.16 : 0))
                            .overlay { RoundedRectangle(cornerRadius: 10).strokeBorder(colors.accent, lineWidth: picked ? 2 : 0) }
                            .overlay(alignment: .topTrailing) {
                                Image(systemName: picked ? "checkmark.circle.fill" : "circle")
                                    .foregroundStyle(picked ? colors.accent : colors.text)
                                    .background(colors.surface, in: Circle()).padding(8)
                            }.contentShape(Rectangle())
                    }.buttonStyle(.plain).accessibilityLabel(Text(choice.title))
                        .accessibilityAddTraits(picked ? .isSelected : []).disabled(model.busy)
                        .preserveHorizontalScroll()
                }
            }
    }
}

extension View {
    @ViewBuilder func selectOfflineResult(_ page: LibraryContents, at index: Int, song: Bool) -> some View {
        if song { selectSong(page.songs, at: index, local: true) }
        else { selectCollection(page.picks, at: index, local: true) }
    }

    @ViewBuilder func selectCollection(_ picks: [Pick], pin: Pin) -> some View {
        if let index = picks.firstIndex(where: { $0.pin.id == pin.id }) { selectCollection(picks, at: index) }
        else { self }
    }

    @ViewBuilder func selectSong(_ tracks: [Track], at index: Int, local: Bool = false) -> some View {
        if tracks.indices.contains(index) {
            let rows = MusicRows(songs: tracks, local: local)
            modifier(Selectable(choice: Choice(index: index, id: rows.id(index), title: tracks[index].title, rows: rows)))
        } else { self }
    }

    @ViewBuilder func selectCollection(_ picks: [Pick], at index: Int, local: Bool = false, enabled: Bool = true) -> some View {
        let rows = MusicRows(picks: picks, local: local)
        if enabled && picks.indices.contains(index) && picks[index].pin.selectableCollection {
            modifier(Selectable(choice: Choice(index: index, id: rows.id(index), title: picks[index].pin.title, rows: rows)))
        } else { self }
    }
}

struct PlaylistRemoval {
    let document: PlaylistDocument
    let tracks: [Track]
    let order: [PlaylistSlot]?
    let submit: (PlaylistChange) -> Void
}

struct PhoneSelectionScope: ViewModifier {
    let session: DroppedNeedle.LibrarySession
    let player: LibraryPlayer
    let layout: HomeLayout
    let route: [String]
    let expired: () -> Void
    let add: ([Track]) -> Void
    @ObservedObject var model: PhoneSelection
    var removal: PlaylistRemoval? = nil
    var compactSelection = false
    var manageDownloads = false
    var libraryChanged: (() -> Void)? = nil
    var filePlaylists: (([Pin]) -> Void)? = nil
    @Environment(\.scrollingDockInset) private var dockInset
    @State private var reviewedAlbums = [Pin]()
    @State private var removingCopies: SavedCopyBatch?
    private struct PendingRemoval {
        let document: PlaylistDocument
        let entries: [String]
    }
    @State private var removing: PendingRemoval?

    func body(content: Content) -> some View {
        content.environment(\.musicSelection, model)
            // End the scroll viewport above the selection bar while it is present.
            .environment(\.scrollingDockInset, model.isSelecting ? 0 : dockInset)
            .safeAreaInset(edge: .bottom, spacing: 4) {
                if let rows = model.rows { bar(rows) }
            }
            .sheet(isPresented: Binding(
                get: { !reviewedAlbums.isEmpty }, set: { if !$0 { reviewedAlbums = [] } }
            )) {
                AlbumBatchReview(session: session, pins: reviewedAlbums, expired: expired) { refresh in
                    reviewedAlbums = []
                    if refresh { model.close(); libraryChanged?() }
                }
            }
            .onChange(of: route) { _ in model.close(); removing = nil; removingCopies = nil; reviewedAlbums = [] }
            .onChange(of: model.isSelecting) { active in if !active { removingCopies = nil } }
            .modalDialog("Remove from playlist?", isPresented: Binding(
                get: { removing != nil }, set: { if !$0 { removing = nil } }
            ), presenting: removing) { request in
                Button("Remove", role: .destructive) {
                    guard let removal, request.document == removal.document, model.isSelecting else {
                        model.notice = "Playlist changed. Reload before removing tracks."
                        return
                    }
                    model.close()
                    removal.submit(.removeRows(request.entries))
                }
                Button("Cancel", role: .cancel) {}
            } message: { request in
                let count = request.entries.count == 1 ? "1 track" : "\(request.entries.count) tracks"
                Text("Remove \(count) from “\(request.document.pin.title)”? Your music will stay in the library.")
            }
            .modalDialog("Remove offline music?", isPresented: Binding(
                get: { removingCopies != nil }, set: { if !$0 { removingCopies = nil } }
            ), presenting: removingCopies) { batch in
                Button("Remove", role: .destructive) { editCopies(batch, keep: false) }
                Button("Keep music", role: .cancel) {}
            } message: { batch in
                let count = batch.files.count == 1 ? "1 offline copy" : "\(batch.files.count) offline copies"
                Text("Remove \(count) from this device? Your library won’t change. These songs will be excluded from automatic downloads until you save them again.")
            }
            .onDisappear { model.close() }
    }

    private func selectedCopies(_ rows: MusicRows) -> SavedCopyBatch? {
        guard manageDownloads, rows.local, rows.picks.isEmpty, !model.range.order.isEmpty,
              model.range.order.allSatisfy({ rows.songs.indices.contains($0) }) else { return nil }
        return player.downloads?.selectedCopies(model.range.order.map { rows.songs[$0] }, for: session)
    }

    private func editCopies(_ batch: SavedCopyBatch, keep: Bool) {
        guard !model.busy, let rows = model.rows, selectedCopies(rows) == batch,
              player.downloads?.editCopies(batch, keep: keep) == true else {
            model.notice = "Downloads changed or are busy. Check the selection and try again."
            return
        }
        model.close()
    }

    private enum Action { case play, shuffle, next, upNext, queue, playlist, save }

    private func bar(_ rows: MusicRows) -> some View {
        PhoneSelectionBar(count: model.range.order.count, busy: model.busy, notice: model.notice,
            cancel: { model.close() }, compact: compactSelection,
            all: {
                model.notice = ""
                model.range.selectLoaded(rows.count)
            }, clear: {
                model.range = HoldSelection()
                if !rows.picks.isEmpty { model.range.useCollections(rows.picks) }
                model.notice = ""
            }, play: { perform(.play, rows) }, shuffle: { perform(.shuffle, rows) },
            next: { perform(.next, rows) }, upNext: { perform(.upNext, rows) }, queue: { perform(.queue, rows) }) {
            if let copies = selectedCopies(rows) {
                if copies.canKeep {
                    Button { editCopies(copies, keep: true) } label: { Label("Keep downloads", systemImage: "arrow.down.circle") }
                }
                Button(role: .destructive) { removingCopies = copies } label: { Label("Remove selected", systemImage: "trash") }
            }
            if !session.offlineOnly && !rows.local {
                if let filePlaylists, !model.range.order.isEmpty,
                   model.range.order.allSatisfy({ rows.picks.indices.contains($0) }) {
                    let pins = model.range.order.map { rows.picks[$0].pin }
                    let supported = pins.allSatisfy { $0.kind == .playlist }
                    Button { model.close(); filePlaylists(pins) } label: {
                        Label(supported ? "Move to folder" : "Folders require regular playlists", systemImage: "folder")
                    }.disabled(!supported || model.busy)
                }
                if libraryChanged != nil, session.libraryAccess != nil, !model.range.order.isEmpty,
                   model.range.order.allSatisfy({ rows.picks.indices.contains($0) && rows.picks[$0].pin.kind == .album }) {
                    let selection = model.range.order.map { rows.picks[$0].pin }
                    Button { reviewedAlbums = selection } label: {
                        Label("Edit my library", systemImage: "books.vertical")
                    }
                }
                Button { perform(.playlist, rows) } label: { Label("Add to playlist", systemImage: "music.note.list") }
                if player.downloads != nil {
                    Button { perform(.save, rows) } label: { Label("Save offline", systemImage: "arrow.down.circle") }
                }
                if let removal, rows.picks.isEmpty {
                    Button(role: .destructive) {
                        guard let entries = removal.document.visibleEntries(order: removal.order, tracks: removal.tracks, visible: rows.songs),
                              model.range.order.allSatisfy({ entries.indices.contains($0) }) else {
                            model.notice = "Playlist changed. Reload before removing tracks."
                            return
                        }
                        removing = PendingRemoval(document: removal.document, entries: model.range.order.map { entries[$0] })
                    } label: { Label("Remove from playlist", systemImage: "minus.circle") }
                }
            }
        }
    }

    private func perform(_ type: Action, _ rows: MusicRows) {
        guard !model.busy else { return }
        let order = model.range.order
        model.notice = ""
        model.pending = Task { @MainActor in
            defer { if !Task.isCancelled { model.pending = nil } }
            do {
                var songs = try await rows.tracks(order, session: session, layout: layout)
                try Task.checkCancellation()
                if rows.local || session.offlineOnly {
                    guard let saved = player.downloads?.selection(songs, at: nil), saved.tracks.count == songs.count else {
                        model.notice = "Some songs are no longer downloaded."
                        return
                    }
                    songs = saved.tracks
                }
                guard !songs.isEmpty else { return }
                switch type {
                case .play: player.play(songs, at: 0, session: session)
                case .shuffle: player.playShuffled(songs, session: session)
                case .next: player.enqueue(songs, placement: .next, session: session)
                case .upNext: player.enqueue(songs, placement: .upNext, session: session)
                case .queue: player.enqueue(songs, placement: .end, session: session)
                case .playlist: add(songs)
                case .save:
                    guard let store = player.downloads, store.ready, !store.busy else {
                        model.notice = "Downloads are busy. Try again shortly."
                        return
                    }
                    store.save(songs)
                }
                model.pending = nil
                model.close()
            } catch {
                guard !Task.isCancelled else { return }
                switch error {
                case DNError.signedOut: expired()
                case CollectionIssue.empty(let title): model.notice = "No playable tracks in “\(title)”."
                case CollectionIssue.limit, is SmartLimit: model.notice = "Too much music. Choose fewer items."
                default: model.notice = "Couldn’t load the selection. Try again."
                }
            }
        }
    }
}

/// Library and Discover share command order and presentation. Each source owns its selection.
struct PhoneSelectionBar<Tools: View>: View {
    let count: Int
    let busy: Bool
    let notice: String
    let cancel: (() -> Void)?
    var compact = false
    let all, clear, play, shuffle, next, upNext, queue: () -> Void
    @ViewBuilder let tools: () -> Tools
    @Environment(\.listeningColors) private var colors

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 8) {
                if let cancel {
                    PhoneAlbumButton(label: "Cancel selection", icon: "x", active: true, raised: false, action: cancel)
                }
                Text("\(count) selected").font(.subheadline.bold())
                    .frame(maxWidth: .infinity, alignment: .leading)
                Button(action: all) {
                    ViewThatFits(in: .horizontal) {
                        if !compact { Text("Select loaded").fixedSize() }
                        AppGlyph(name: "list_checks").frame(width: 20, height: 20)
                    }.frame(minWidth: 44, minHeight: 44)
                }.accessibilityLabel("Select loaded").disabled(busy)
                if compact {
                    batchActions
                } else {
                    Button("Clear", action: clear).frame(minWidth: 44, minHeight: 44).disabled(busy || count == 0)
                }
            }.padding(.leading, cancel == nil ? 12 : 0).padding(.trailing, 10).foregroundStyle(colors.accent)
            if !compact { batchActions }
            if !notice.isEmpty { Text(notice).padding(.top, 6) }
        }.font(.footnote.weight(.medium)).buttonStyle(.plain)
            .foregroundStyle(colors.text).padding(.bottom, 8)
            .phoneSurface(colors.raised, in: RoundedRectangle(cornerRadius: 14))
            .overlay(RoundedRectangle(cornerRadius: 14).strokeBorder(colors.line))
    }

    @ViewBuilder private var batchActions: some View {
        if busy {
            if compact { ProgressView().accessibilityLabel("Preparing selected music…") }
            else { ProgressView("Preparing selected music…").frame(minHeight: 44) }
        } else {
            commands.disabled(count == 0)
                .opacity(count == 0 ? 0.45 : 1)
        }
    }

    private var commands: some View {
        HStack(spacing: 8) {
            Button { play() } label: {
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 6) {
                        AppGlyph(name: "play_filled").frame(width: 18, height: 18)
                        Text("Play")
                    }.fixedSize()
                    AppGlyph(name: "play_filled").frame(width: 18, height: 18)
                }.frame(minWidth: 44, maxWidth: .infinity, minHeight: 44)
                    .foregroundStyle(colors.onAction)
                    .phoneSurface(colors.action, in: Capsule(), role: .action)
                    .contentShape(Capsule())
            }.accessibilityLabel("Play")
            if !compact {
                PhoneAlbumButton(label: "Shuffle", icon: "shuffle", raised: false) { shuffle() }
                PhoneAlbumButton(label: "Play next", icon: "list_start", raised: false) { next() }
            }
            Menu {
                Section("\(count) selected") {
                    if compact {
                        Button("Clear", action: clear)
                        Button(action: shuffle) { Label("Shuffle", systemImage: "shuffle") }
                        Button(action: next) { Label("Play next", systemImage: "text.insert") }
                    }
                    Button { upNext() } label: { Label("Add to Up Next", systemImage: "text.line.first.and.arrowtriangle.forward") }
                    Button { queue() } label: { Label("Add to queue", systemImage: "text.append") }
                    tools()
                }
            } label: {
                AppGlyph(name: "ellipsis_vertical").frame(width: 20, height: 20)
                    .foregroundStyle(colors.accent).frame(width: 44, height: 44).contentShape(Rectangle())
            }.accessibilityLabel("More selection actions")
        }.padding(.horizontal, 8)
    }
}
#endif
