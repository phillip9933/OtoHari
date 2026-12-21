#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariHome
import OtoHariPlayback
import OtoHariCore

struct PinBatchActions: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    let title: String
    let browse: () -> Void
    let close: () -> Void

    var body: some View {
        #if os(iOS)
        HStack(spacing: 8) {
            Button(action: browse) {
                HStack(spacing: 6) {
                    AppGlyph(name: "list_music").frame(width: 20, height: 20)
                    Text(language[.pinViewTracks]).fontWeight(.semibold)
                }
                .foregroundStyle(colors.accent).frame(minHeight: 44).contentShape(Rectangle())
            }
            .layoutPriority(1)
            Text(title).foregroundStyle(colors.muted).lineLimit(1)
                .frame(maxWidth: .infinity, alignment: .leading)
            Button(action: close) {
                AppGlyph(name: "x").frame(width: 20, height: 20).foregroundStyle(colors.muted)
                    .frame(width: 44, height: 44).contentShape(Rectangle())
            }.accessibilityLabel(Text(language[.close]))
        }
        .buttonStyle(.plain).font(.subheadline).padding(.leading, 12)
        .background(colors.surface, in: RoundedRectangle(cornerRadius: 14))
        #else
        HStack(spacing: 24) {
            Button(language[.pinViewTracks], action: browse)
            Button(language[.close], action: close)
            Text(title).foregroundStyle(.secondary).lineLimit(1)
        }.font(.subheadline)
        #endif
    }
}

extension ShelfDisplay {
    static func discovery(television: Bool) -> Self {
        var display = Self(suggested: HomeShelf.week.rawValue)
        display.resize(television ? 5 : 2)
        display.setRows(television ? 1 : 2)
        return display
    }
}

/// Only presentation is bounded. The host keeps the original order for playback and paging.
struct ShelfPreview: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var uiColors
    let session: DroppedNeedle.LibrarySession
    let model: HomeModel
    let display: ShelfDisplay
    let picks: [Pick]
    var guides = [DiscoverGuide]()
    var restoreID: String?
    var restored: () -> Void = {}
    var listens = [RecentListen]()
    var listenMenu: ListenSelection?
    var cards = [DiscoveryCard]()
    var refreshingCards = false
    var discovery: (player: LibraryPlayer, expired: () -> Void, canPreview: Bool)?
    var local: SavedMusic?
    var songActions: ShelfSongActions?
    let select: (Int) -> Void
    @FocusState private var focused: Int?

    private var gap: CGFloat {
        switch display.density {
        case .compact: return television ? 14 : 4
        case .normal: return television ? 24 : 9
        case .spacious: return television ? 34 : 16
        }
    }

    var body: some View {
        let count = min(display.capacity, max(picks.count, guides.count, listens.count, cards.count))
        if count > 0 {
            let columns = Array(repeating: GridItem(.flexible(minimum: 0), spacing: television || display.grid ? gap : min(gap, 7),
                                                   alignment: .top), count: display.width)
            LazyVGrid(columns: columns, alignment: .leading, spacing: gap) {
                ForEach(0..<count, id: \.self) { index in
                    let pick = picks.indices.contains(index) ? picks[index] : nil
                    let listen = listens.indices.contains(index) ? listens[index] : nil
                    let guide = guides.indices.contains(index) ? guides[index] : nil
                    let card = cards.indices.contains(index) ? cards[index] : nil
                    let tile = Button { select(index) } label: {
                        cell(pick, guide, listen, card, active: focused == index)
                    }
                    .buttonStyle(.plain)
                    .focused($focused, equals: index)
                    .discoverPick(card?.weekly)
                    if let discovery, discovery.canPreview, television || display.width <= 3,
                       let sample = card?.sampleItem {
                        VStack(alignment: .leading, spacing: television ? 12 : 0) {
                            tile
                            MixSampleButton(session: session, player: discovery.player, sample: sample,
                                            expired: discovery.expired, weekly: card?.weekly, onCard: true)
                                .buttonStyle(.plain)
                        }
                    } else if let listen, listen.canShowActions, let listenMenu,
                              television || display.width <= 3 {
                        if display.width == 1 && !display.grid {
                            HStack {
                                tile
                                ListenOptions(event: listen, listen: listenMenu)
                            }
                        } else {
                            VStack(alignment: .trailing, spacing: television ? 12 : 0) {
                                tile
                                ListenOptions(event: listen, listen: listenMenu)
                            }
                        }
                    } else if television, guide == nil, listen == nil, card == nil,
                              let song = pick?.pin.directTrack, let songActions {
                        VStack(alignment: .leading, spacing: 12) {
                            tile
                            ShelfSongMenu(actions: songActions, track: song).id(song.id)
                        }
                    } else { tile }
                }
            }
            .onChange(of: focused) { value in
                if refreshingCards, let restoreID, let target = cards.returnIndex(restoreID, capacity: count),
                   value != target { restored() }
            }
            .task(id: restoreID.map { $0 + (refreshingCards ? ":loading" : ":ready") }) {
                guard let restoreID else { return }
                let target: Int?
                if !listens.isEmpty { target = listens.prefix(count).firstIndex { $0.albumKey == restoreID } }
                else if !cards.isEmpty { target = cards.returnIndex(restoreID, capacity: count) }
                else { target = picks.prefix(count).firstIndex { $0.pin.id == restoreID } }
                if television, let index = target {
                    await Task.yield()
                    guard !Task.isCancelled else { return }
                    focused = index
                }
                if !refreshingCards { restored() }
            }
        }
    }

    private func cell(_ pick: Pick?, _ guide: DiscoverGuide?, _ listen: RecentListen?, _ card: DiscoveryCard?, active: Bool) -> some View {
        let compact = display.width > 3 && !television
        let artworkGrid = display.grid && !television && !compact
        let historyRow = !display.grid && !television && display.width == 1 && listen != nil
        let title = card?.title ?? listen?.title ?? guide?.title ?? pick?.pin.title ?? ""
        return VStack(alignment: .leading, spacing: 4) {
            if display.grid {
                Color.clear.aspectRatio(1, contentMode: .fit)
                    .overlay(GeometryReader { proxy in
                        artwork(pick, guide, listen, card, side: proxy.size.width)
                    })
                    .accessibilityHidden(true)
                    .frame(maxWidth: television ? 480 : 320)
                    .frame(maxWidth: .infinity)
            }
            HStack(spacing: 10) {
                if !display.grid && !television && display.width == 1 && (pick?.pin.directTrack != nil || card != nil) {
                    artwork(pick, guide, listen, card, side: 44).accessibilityHidden(true)
                } else if historyRow, let listen, listen.albumID != nil || listen.tile != nil {
                    artwork(pick, guide, listen, card, side: 44).accessibilityHidden(true)
                }
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).font(compact ? .caption.bold() : .headline).lineLimit(compact ? 2 : 1)
                    if !compact {
                        Text(card?.subtitle ?? listen?.detail ?? subtitle(pick, guide))
                            .font(discovery == nil ? .caption : .subheadline).lineLimit(1).opacity(0.8)
                        if discovery != nil, let detail = card?.recommendationDetail, !detail.isEmpty {
                            Text(detail).font(.subheadline).lineLimit(1).opacity(0.8)
                        }
                        if let time = listen?.playedAt { ListenTime(instant: time) }
                    }
                }.frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                    .padding(.vertical, gap / 3)
            }
        }.padding(artworkGrid || historyRow ? 0 : (compact ? 2 : 6))
            .foregroundStyle(active ? uiColors.canvas : uiColors.text)
            .background(active ? uiColors.accent : (artworkGrid || historyRow ? uiColors.canvas : uiColors.surface), in: RoundedRectangle(cornerRadius: 10))
            .contentShape(Rectangle())
    }

    private func subtitle(_ pick: Pick?, _ guide: DiscoverGuide?) -> String {
        if let guide { return "\(guide.items.count) picks" }
        guard let pick else { return "" }
        if pick.pin.kind == .track { return pick.pin.detail }
        if let mix = pick.mix { return mix.summary(language) }
        if !pick.tracks.isEmpty { return language.trackCount(pick.tracks.count) }
        return pick.pin.caption(language)
    }

    @ViewBuilder private func artwork(_ pick: Pick?, _ guide: DiscoverGuide?, _ listen: RecentListen?, _ card: DiscoveryCard?, side: CGFloat) -> some View {
        let pin = pick?.pin
        let parts = pick.map { $0.art.parts.isEmpty ? model.gallery.art($0.pin.id).parts : $0.art.parts } ?? []
        if let local, let pick, pick.pin.isCollection {
            CollectionCover(session: session, parts: pick.art.parts, side: side, cacheOnly: local, pin: pick.pin)
        } else if let local {
            let album = pick?.tracks.first?.albumId ?? pin?.directTrack?.albumId ?? ""
            AlbumThumbnail(session: session, id: album, side: side, artist: pick?.savedArtist, cacheOnly: local)
        } else if let album = listen?.albumID {
            AlbumThumbnail(session: session, id: album, side: side)
        } else if let tile = listen?.tile ?? card?.tile ?? guide?.items.first(where: { $0.tile != nil })?.tile {
            AlbumThumbnail(session: session, id: "", side: side, tile: tile)
        } else if let tile = pin?.catalogTile {
            AlbumThumbnail(session: session, id: "", side: side, tile: tile)
        } else if let pin, pin.kind == .artist || pin.kind == .album {
            AlbumThumbnail(session: session, id: pin.key, side: side, artist: pin.kind == .artist ? pin : nil)
        } else if let song = pin?.directTrack {
            AlbumThumbnail(session: session, id: song.albumId, side: side)
        } else if !parts.isEmpty || pin?.isCollection == true {
            CollectionCover(session: session, parts: parts, side: side, pin: pin)
        } else {
            Text(String((card?.title ?? listen?.title ?? guide?.title ?? pin?.title ?? "").prefix(1)).uppercased())
                .font(.system(size: max(12, side * 0.4), weight: .black)).foregroundStyle(.tint)
                .frame(width: side, height: side).background(uiColors.canvas, in: RoundedRectangle(cornerRadius: 8))
        }
    }
}
#endif
