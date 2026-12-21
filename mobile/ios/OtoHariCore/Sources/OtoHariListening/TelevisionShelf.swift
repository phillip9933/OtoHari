#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariHome
import OtoHariPlayback

@MainActor @ViewBuilder
func televisionPlacements(_ language: AppLanguage, add: @escaping (QueuePlacement) -> Void) -> some View {
    Button(language[.albumNext]) { add(.next) }
    Button(language[.addToUpNext]) { add(.upNext) }
    Button(language[.albumQueueEnd]) { add(.end) }
}

struct ShelfSongActions {
    let player: LibraryPlayer
    let options: (Track) -> Void
}

/// Present in place to keep the remote on the selected song after a queue edit.
struct ShelfSongMenu: View {
    @Environment(\.appLanguage) private var language
    let actions: ShelfSongActions
    let track: Track
    var compact = false
    @State private var origin: UUID?
    @State private var stale = false
    @State private var queued = false

    var body: some View {
        let open = Binding(get: { origin != nil }, set: { if !$0 { origin = nil } })
        Button(language[queued ? .songQueued : (compact ? .morePick : .more)]) {
            queued = false
            if let queue = actions.player.manualQueueID { origin = queue }
            else { actions.options(track) }
        }.font(.caption).accessibilityLabel(language[.more] + " · " + track.title)
            .task(id: queued) {
                guard queued else { return }
                try? await Task.sleep(nanoseconds: 2_200_000_000)
                if !Task.isCancelled { queued = false }
            }
            .confirmationDialog(track.title, isPresented: open, titleVisibility: .visible, presenting: origin) { queue in
                televisionPlacements(language) { add(queue, $0) }
                Button(language[.songOptions]) { actions.options(track) }
                Button(language[.close], role: .cancel) {}
            } message: { _ in Text(track.artistName) }
            .alert(language[.queueUnavailable], isPresented: $stale) {
                Button(language[.close], role: .cancel) {}
            }
    }

    private func add(_ queue: UUID, _ placement: QueuePlacement) {
        queued = actions.player.enqueueQuick(origin: queue, song: track, placement: placement)
        stale = !queued
    }
}

/// The full menu may remain on screen while another source replaces the queue.
struct TelevisionQueueActions: View {
    @Environment(\.appLanguage) private var language
    let player: LibraryPlayer
    let tracks: [Track]
    let close: () -> Void
    @State private var origin: UUID?
    @State private var stale = false

    init(player: LibraryPlayer, tracks: [Track], close: @escaping () -> Void) {
        self.player = player
        self.tracks = tracks
        self.close = close
        _origin = State(initialValue: player.manualQueueID)
    }

    var body: some View {
        if let origin {
            VStack(spacing: 24) {
                televisionPlacements(language) { add(origin, $0) }
            }
            .alert(language[.queueUnavailable], isPresented: $stale) {
                Button(language[.close], role: .cancel) { close() }
            }
        }
    }

    private func add(_ queue: UUID, _ placement: QueuePlacement) {
        if player.enqueueQuick(origin: queue, tracks: tracks, placement: placement) { close() }
        else { stale = true }
    }
}

struct TelevisionShelf: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var uiColors
    let session: DroppedNeedle.LibrarySession
    let picks: [Pick]
    @ObservedObject var model: HomeModel
    var showPin = true
    var songActions: ShelfSongActions?
    var playMix: (([Track]) -> Void)?
    var restoreID: String?
    var restored: () -> Void = {}
    var manage: ((Pin) -> Void)?
    let select: (Int, Pin) -> Void
    @FocusState private var focused: Int?

    var body: some View {
        ScrollViewReader { proxy in
            cards.task(id: restoreID) {
                guard let restoreID else { return }
                guard let index = picks.firstIndex(where: { $0.pin.id == restoreID }) else { restored(); return }
                proxy.scrollTo(index, anchor: .center)
            }
        }
    }

    private var cards: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            LazyHStack(alignment: .top, spacing: 38) {
                ForEach(picks.indices, id: \.self) { index in
                    let pick = picks[index]
                    let pin = pick.pin
                    VStack(alignment: .leading, spacing: 24) {
                        Button { select(index, pin) } label: {
                            VStack(alignment: .leading, spacing: 10) {
                                artwork(pick).accessibilityHidden(true)
                                Text(pin.title).font(.headline)
                                let caption = pick.serverPlays == nil ? pin.caption(language) : pick.subtitle
                                Text(pick.mix?.summary(language) ?? (pick.tracks.isEmpty ? caption : language.trackCount(pick.tracks.count)))
                                    .font(.caption).opacity(0.8)
                            }.frame(width: 260, alignment: .leading).lineLimit(1)
                        }.focused($focused, equals: index)
                            .task(id: restoreID) {
                                // Wait for the actual card. A scroll request can precede its lazy creation.
                                guard restoreID == pin.id, picks.firstIndex(where: { $0.pin.id == pin.id }) == index else { return }
                                await Task.yield()
                                guard !Task.isCancelled else { return }
                                focused = index
                                restored()
                            }
                        if let song = pin.directTrack, let songActions {
                            ShelfSongMenu(actions: songActions, track: song).id(song.id)
                        }
                        if showPin {
                            HStack {
                                if let playMix, !pick.tracks.isEmpty {
                                    Button("Play") { playMix(pick.tracks) }
                                }
                                PinButton(pin, model: model)
                            }.font(.caption)
                            if let manage, pin.hasCoverEditor {
                                Button("Manage") { manage(pin) }.font(.caption).accessibilityLabel("Manage " + pin.title)
                            }
                        }
                    }.id(index)
                }
            }.padding(28)
        }
    }

    @ViewBuilder private func artwork(_ pick: Pick) -> some View {
        let pin = pick.pin
        let id = pin.kind == .album ? pin.key : pin.directTrack?.albumId ?? pick.tracks.first(where: { !$0.albumId.isEmpty })?.albumId
        let parts = pick.art.parts.isEmpty ? model.gallery.art(pin.id).parts : pick.art.parts
        if let tile = pin.catalogTile {
            AlbumThumbnail(session: session, id: "", side: 260, tile: tile)
        } else if pin.isCollection && (!parts.isEmpty || pin.hasCoverEditor || id?.isEmpty != false) {
            CollectionCover(session: session, parts: parts, side: 260, pin: pin)
        } else if pin.kind == .artist {
            AlbumThumbnail(session: session, id: pin.key, side: 260, artist: pin)
        } else if let id, !id.isEmpty {
            AlbumThumbnail(session: session, id: id, side: 260)
        } else {
            let palette: [Color] = [.teal, .indigo, .orange, .blue]
            let color = palette[Int(pin.id.utf8.last ?? 0) % palette.count]
            ZStack {
                LinearGradient(colors: [color.opacity(0.76), uiColors.canvas], startPoint: .topLeading, endPoint: .bottomTrailing)
                Text(String(pin.title.prefix(1)).uppercased()).font(.system(size: 108, weight: .black)).foregroundStyle(uiColors.text)
                Text(pin.label(language).uppercased()).font(.caption).foregroundStyle(.tint)
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomLeading).padding(18)
            }.frame(width: 260, height: 260).clipShape(RoundedRectangle(cornerRadius: 12))
        }
    }
}
#endif
