#if os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariHome
import OtoHariPlayback

// Keep the item nearest the viewport's top edge, independent of column count.
// Only the reference below changes during scrolling, so the player and library
// don't need to redraw for each point of movement.
final class LibraryViewport {
    var row: LibraryRowPosition?
}

struct LibraryRowPosition: Equatable {
    let shelf: String
    let key: String
    let index: Int
    let top: CGFloat
}

struct LibraryRowPreference: PreferenceKey {
    static var defaultValue: LibraryRowPosition? { nil }
    static func reduce(value: inout LibraryRowPosition?, nextValue: () -> LibraryRowPosition?) {
        guard let next = nextValue() else { return }
        if let value, (abs(value.top), value.index) <= (abs(next.top), next.index) { return }
        value = next
    }
}

extension View {
    func libraryRow(_ shelf: String, key: String, index: Int) -> some View {
        background {
            GeometryReader { geometry in
                let rect = geometry.frame(in: .named("library-viewport"))
                Color.clear.preference(key: LibraryRowPreference.self, value: rect.maxY <= 0 ? nil :
                    LibraryRowPosition(shelf: shelf, key: key, index: index, top: rect.minY))
            }
        }.id(shelf + ":" + key)
    }
}

struct LibrarySortMenu: View {
    @Environment(\.appLanguage) private var language
    let source: BrowseSource
    let serverPlaysAvailable: Bool
    let select: (LibrarySort) -> Void

    var body: some View {
        let current = source.librarySort
        let choices = source.sortChoices(serverPlaysAvailable)
        HStack {
            Button { select(current.reversed) } label: {
                Text(current.title(language)).foregroundStyle(.secondary).frame(minHeight: 44)
            }.accessibilityHint(language[.sortReverse])
            Spacer(minLength: 8)
            Menu {
                ForEach(choices, id: \.self) { field in
                    Button { select(field == current.field ? current.reversed : LibrarySort(field)) } label: {
                        if field == current.field { Label(language[field.heading], systemImage: "checkmark") }
                        else { Text(language[field.heading]) }
                    }
                }
            } label: {
                AppGlyph(name: "arrow_down_up").frame(width: 20, height: 20)
                    .frame(width: 44, height: 44).contentShape(Rectangle())
            }.accessibilityLabel(language[.sortMenu])
        }
        if current.field == .plays {
            Text("Server plays include everyone’s listens on this server.")
                .font(.caption).foregroundStyle(.secondary)
        }
    }
}

/// Page grids keep the complete loaded set. Paging and playback stay in Library.
struct PageRows<Rows: View>: View {
    let display: ShelfDisplay
    @ViewBuilder let rows: () -> Rows

    var body: some View {
        let gap: CGFloat = display.density == .compact ? 3 : 6
        let column = GridItem(.flexible(minimum: 0), spacing: gap, alignment: .top)
        LazyVGrid(columns: Array(repeating: column, count: display.width),
                  spacing: display.grid ? gap * 2 : gap) { rows() }
    }
}

private struct PageTile<Actions: View>: View {
    @Environment(\.dynamicTypeSize) private var textSize
    @Environment(\.choosingMusic) private var choosing
    @Environment(\.listeningColors) private var colors
    let session: DroppedNeedle.LibrarySession
    let display: ShelfDisplay
    let title: String
    let subtitle: String
    let artwork: String
    var group: String? = nil
    var artist: Pin?
    var cacheOnly: SavedMusic?
    var collection: Pick?
    var album: Pick?
    var downloads: SavedMusic?
    var genre = false
    var active = false
    let open: () -> Void
    @ViewBuilder let actions: () -> Actions

    private var compact: Bool { display.density == .compact }
    @ViewBuilder private func cover(_ side: CGFloat) -> some View {
        if let collection, let cacheOnly {
            CollectionCover(session: session, parts: collection.art.parts, side: side,
                            cacheOnly: cacheOnly, pin: collection.pin)
        } else {
            AlbumThumbnail(session: session, id: artwork, side: side, artist: artist, cacheOnly: cacheOnly, group: group)
                .overlay(alignment: .bottomTrailing) {
                    if cacheOnly != nil, let album, !album.tracks.isEmpty {
                        // The saved shelf contains only completed files.
                        DownloadRingBadge(status: .downloaded, size: 18).padding(2)
                    } else if let album, let downloads {
                        StoreDownloadRingOverlay(store: downloads, pin: album.pin, tracks: album.tracks, size: 18)
                            .padding(2)
                    }
                }
                .overlay(alignment: .topLeading) {
                    if display.grid, let album {
                        ViewThatFits(in: .horizontal) {
                            CodecBadgePill(tracks: album.tracks, store: downloads, pin: album.pin)
                            Color.clear.frame(width: 0, height: 0)
                        }.padding(4)
                    }
                }
        }
    }

    private var labels: some View {
        VStack(alignment: .leading, spacing: 1) {
            HStack(spacing: 3) {
                if active { Image(systemName: "waveform").foregroundStyle(colors.accent) }
                Text(title).font(compact ? .subheadline.weight(.medium) : .body.weight(.medium))
                    .foregroundStyle(active ? colors.accent : colors.text)
            }
            if !genre && !subtitle.isEmpty {
                Text(subtitle).font(compact ? .caption : .subheadline).foregroundStyle(colors.muted)
            }
        }.lineLimit(!display.grid && textSize.isAccessibilitySize ? 2 : 1).frame(maxWidth: .infinity, alignment: .leading)
    }

    var body: some View {
        if display.grid {
            VStack(alignment: .leading, spacing: 0) {
                Button(action: open) {
                    VStack(alignment: .leading, spacing: compact ? 2 : 5) {
                        Color.clear.aspectRatio(1, contentMode: .fit).overlay {
                            GeometryReader { geo in
                                cover(geo.size.width)
                            }
                        }
                        labels
                    }.contentShape(Rectangle())
                }.buttonStyle(.plain)
                    .overlay(alignment: .topTrailing) { if display.columns <= 4 { actions().opacity(choosing ? 0 : 1) } }
                if display.columns > 4 { actions().opacity(choosing ? 0 : 1) }
            }
        } else {
            HStack(spacing: compact ? 6 : 10) {
                Button(action: open) {
                    HStack(spacing: compact ? 6 : 10) {
                        if genre {
                            AppGlyph(name: "tags").foregroundStyle(colors.muted)
                                .frame(width: 20, height: 20).frame(width: compact ? 28 : 44)
                        } else {
                            cover(compact ? 38 : 50)
                        }
                        labels
                        if let album {
                            CodecBadgePill(tracks: album.tracks, store: downloads, pin: album.pin)
                        }
                        if genre && !subtitle.isEmpty {
                            Text(subtitle).font(.subheadline).foregroundStyle(colors.muted).lineLimit(1)
                        }
                    }.frame(minHeight: compact ? 44 : 50).contentShape(Rectangle())
                }.buttonStyle(.plain)
                actions().opacity(choosing ? 0 : 1)
            }
        }
    }
}

struct PhoneLibraryPicks: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    let session: DroppedNeedle.LibrarySession
    @ObservedObject var model: HomeModel
    let display: ShelfDisplay
    let picks: [Pick]
    let downloads: SavedMusic?
    let open: (Int) -> Void

    @ViewBuilder private func options(_ pick: Pick) -> some View {
        if model.canPin {
            let candidate = downloads != nil ? pick.pin.remembering(pick.tracks) : pick.pin
            Button(language[model.layout.contains(candidate) ? .unpinShort : .pinShort]) { model.toggle(candidate) }
        }
    }

    var body: some View {
        PageRows(display: display) {
            ForEach(picks.indices, id: \.self) { index in
                let pick = picks[index]
                let pin = pick.pin
                PageTile(session: session, display: display, title: pin.title, subtitle: pick.subtitle,
                         artwork: pin.key, group: pin.artworkGroup, artist: pin.kind == .artist ? pin : nil,
                         album: pin.kind == .album ? pick : nil, downloads: downloads, genre: pin.kind == .genre,
                         open: { open(index) }) {
                    if model.canPin && !(display.grid && pin.kind == .album) {
                        Menu { options(pick) } label: {
                            AppGlyph(name: "ellipsis_vertical").frame(width: 18, height: 18)
                                .foregroundStyle(colors.text).frame(width: 44, height: 44)
                                .phoneSurface(colors.raised, in: Circle(), role: .control, visible: display.grid)
                                .contentShape(Rectangle())
                        }.buttonStyle(.plain).accessibilityLabel(Text("More for " + pin.title))
                    }
                }
                .selectCollection(picks, at: index)
                .libraryRow("item:rows:" + pick.shelf, key: pin.id, index: index)
            }
        }
    }
}

struct PhoneSavedPage: View {
    let session: DroppedNeedle.LibrarySession
    let store: SavedMusic
    let display: ShelfDisplay
    let picks: [Pick]
    let open: (Int) -> Void

    var body: some View {
        PageRows(display: display) {
            ForEach(picks.indices, id: \.self) { index in
                let pick = picks[index]
                PageTile(session: session, display: display, title: pick.pin.title, subtitle: "\(pick.tracks.count) saved",
                         artwork: pick.tracks.first?.albumId ?? "", artist: pick.savedArtist, cacheOnly: store,
                         collection: pick.pin.isCollection ? pick : nil,
                         album: pick.pin.kind == .album ? pick : nil, downloads: store, genre: pick.pin.kind == .genre,
                         open: { open(index) }) { EmptyView() }
                    .selectCollection(picks, at: index, local: true)
                    .id(index)
            }
        }
    }
}

struct PhoneLibraryTracks: View {
    let session: DroppedNeedle.LibrarySession
    let display: ShelfDisplay
    let tracks: [Track]
    let current: Int?
    var cacheOnly: SavedMusic?
    let subtitle: (Track) -> String
    let play: (Int) -> Void
    let action: (Track) -> Void

    var body: some View {
        PageRows(display: display) {
            ForEach(tracks.indices, id: \.self) { index in
                let track = tracks[index]
                PageTile(session: session, display: display, title: track.title, subtitle: subtitle(track),
                         artwork: track.albumId, group: track.seed?.album, cacheOnly: cacheOnly, active: current == index, open: { play(index) }) {
                    PhoneAlbumButton(label: "More for " + track.title, icon: "ellipsis_vertical", raised: display.grid) {
                        action(track)
                    }
                }
                .selectSong(tracks, at: index, local: cacheOnly != nil)
                .libraryRow("item:tracks", key: track.id + ":" + String(index), index: index)
            }
        }
    }
}
#endif
