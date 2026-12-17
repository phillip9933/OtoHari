import Foundation

/// A read-only projection of the listener's layout onto completed files.
public struct DownloadedHomeRow: Identifiable, Sendable {
    public let id, title: String
    public let display: ShelfDisplay
    public let files: FilteredDownloads?
    public let page: LibraryContents?

    init(_ id: String, _ title: String, _ display: ShelfDisplay, files: FilteredDownloads? = nil, picks: [Pick]? = nil) {
        self.id = id
        self.title = title
        self.display = display
        self.files = files
        page = picks.map { LibraryContents(picks: $0) } ?? files?.grouped
    }

    // Play from the pin preview. Keep the expanded shelf as a browse path.
    public func playbackPin(at index: Int) -> Pick? {
        guard id == ShelfDisplay.pins, let picks = page?.picks, picks.indices.contains(index),
              !picks[index].tracks.isEmpty else { return nil }
        switch picks[index].pin.kind {
        case .radio, .customMix, .playlist, .album, .artist, .genre: return picks[index]
        default: return nil
        }
    }

    public func preview() -> [Pick] {
        if let page { return Array(page.picks.prefix(display.capacity)) }
        return files?.preview(display.capacity) ?? []
    }
}

// Keep shuffle stable during feedback edits and while returning from Now Playing.
private struct HomeShuffle: RandomNumberGenerator {
    var state: UInt64
    mutating func next() -> UInt64 {
        state &+= 0x9E3779B97F4A7C15
        var value = state
        value = (value ^ (value >> 30)) &* 0xBF58476D1CE4E5B9
        value = (value ^ (value >> 27)) &* 0x94D049BB133111EB
        return value ^ (value >> 31)
    }
}

/// Index completed files once for all recipes. The last server plan wins even
/// when only part of it is available. The fallback never changes that plan.
public struct DownloadedMixIndex: Sendable {
    private var artists = [String: [String]]()
    private var albums = [String: [String]]()
    private let shuffleSeed: UInt64

    public init(_ tracks: [Track], shuffleSeed: UInt64 = .random(in: 0 ... .max)) {
        self.shuffleSeed = shuffleSeed
        for track in tracks {
            if let id = track.seed?.artist { artists[id.lowercased(), default: []].append(track.id) }
            if let id = track.seed?.album { albums[id.lowercased(), default: []].append(track.id) }
        }
    }

    public func matches(_ mix: LibraryMix) -> [String] {
        guard mix.valid else { return [] }
        let groups = mix.mode == .artists ? artists : albums
        let ids = mix.seeds.flatMap { groups[$0.id.lowercased()] ?? [] }
        var random = HomeShuffle(state: shuffleSeed)
        return Array(ids.shuffled(using: &random).prefix(25))
    }
}

public extension DownloadedLibrary {
    func home(_ layout: HomeLayout, displays: [String: ShelfDisplay] = [:], filters: [FilteredSection] = [],
              matches: [UUID: [String]] = [:], shuffleSeed: UInt64 = .random(in: 0 ... .max)) -> [DownloadedHomeRow] {
        var rows = [DownloadedHomeRow]()
        func display(_ key: String) -> ShelfDisplay { displays[key] ?? ShelfDisplay(suggested: key) }
        func songs(_ key: String, _ title: String, _ tracks: [Track]) {
            guard !tracks.isEmpty else { return }
            let files = FilteredDownloads(name: title, ids: tracks.map(\.id), files: byID, note: "")
            rows.append(DownloadedHomeRow(key, title, display(key), files: files))
        }
        func collections(_ key: String, _ title: String, _ picks: [Pick]) {
            if !picks.isEmpty { rows.append(DownloadedHomeRow(key, title, display(key), picks: picks)) }
        }

        lazy var playlists = contents(.playlists).picks
        lazy var smart: [Pick] = {
            let device = playlists.filter { $0.pin.kind == .localSmart }
            let local = layout.smart.compactMap { list -> Pick? in
                let tracks = device.first { $0.pin.id == list.pin.id }?.tracks
                    ?? (matches[list.id] ?? []).compactMap { byID[$0] }
                return tracks.isEmpty ? nil : Pick(list.pin, HomeShelf.smart.title, tracks)
            }
            return local + playlists.filter { $0.pin.kind == .smart }
        }()
        lazy var mixIndex = DownloadedMixIndex(saved, shuffleSeed: shuffleSeed)
        lazy var mixes = layout.mixes.compactMap { mix -> Pick? in
            let previous = mix.downloaded { byID[$0] }
            let tracks = previous.isEmpty ? mixIndex.matches(mix).compactMap { byID[$0] } : previous
            return tracks.isEmpty ? nil : Pick(mix.pin, HomeShelf.savedMixes.title, tracks)
        }
        lazy var alphabetical = saved.sorted {
            let order = $0.title.localizedCaseInsensitiveCompare($1.title)
            return order == .orderedSame ? $0.id < $1.id : order == .orderedAscending
        }
        lazy var orderedTracks = saved.sorted { ordered($0, $1) }
        lazy var albums = Dictionary(grouping: orderedTracks, by: \.albumId)
        lazy var genres = Dictionary(grouping: orderedTracks) { $0.seed?.genre?.lowercased() }
        lazy var credits: [String: [Track]] = {
            var values = [String: [Track]]()
            for track in orderedTracks {
                for id in Set([track.artistId, track.albumArtistId].compactMap { $0 }) {
                    values[id, default: []].append(track)
                }
            }
            return values
        }()
        lazy var radioArtists = Dictionary(grouping: orderedTracks) { $0.seed?.artist }
        lazy var radioAlbums = Dictionary(grouping: orderedTracks) { $0.seed?.album }
        let pins = layout.pins.compactMap { pin -> Pick? in
            let tracks: [Track]?
            switch pin.kind {
            case .track: tracks = byID[pin.key].map { [$0] }
            case .album: tracks = albums[pin.key]
            case .artist:
                let members = DownloadCollection(pin).flatMap { index?.members[$0.id] }
                tracks = members?.compactMap { byID[$0] } ?? credits[pin.key]
            case .genre: tracks = genres[pin.key.lowercased()]
            case .playlist: tracks = playlists.first { $0.pin.id == pin.id }?.tracks
            case .localSmart, .smart: tracks = smart.first { $0.pin.id == pin.id }?.tracks
            case .customMix: tracks = mixes.first { $0.pin.id == pin.id }?.tracks
            case .mix, .radio:
                let saved = (pin.lastBatch ?? []).prefix(100).compactMap { byID[$0] }
                if !saved.isEmpty || pin.kind == .mix {
                    tracks = saved
                } else {
                    // A seed is a MusicBrainz ID or genre. Never match by display name or local artist ID.
                    let parts = pin.key.split(separator: ":", maxSplits: 1)
                    guard parts.count == 2 else { return nil }
                    let seed = parts[1].lowercased()
                    switch parts[0] {
                    case "genre": tracks = genres[seed]
                    case "artist": tracks = radioArtists[seed]
                    case "album": tracks = radioAlbums[seed]
                    default: return nil
                    }
                }
            case .similar: return nil
            }
            guard let tracks, !tracks.isEmpty else { return nil }
            return Pick(pin, "Pinned", tracks)
        }
        collections(ShelfDisplay.pins, "Pinned", pins)

        // Apply custom positions before removing empty or online-only rows.
        let custom = Dictionary(grouping: filters.onBoard(true)) { min($0.home?.after ?? 0, layout.shelves.count) }
        for i in 0...layout.shelves.count {
            for section in custom[i] ?? [] {
                guard let slot = section.home, let files = filtered(section), files.count > 0 else { continue }
                rows.append(DownloadedHomeRow(section.key, section.name, slot.style(section.kind, tv: false), files: files))
            }
            guard i < layout.shelves.count else { break }
            let shelf = layout.shelves[i]
            switch shelf {
            case .listens: songs(shelf.rawValue, layout.title(shelf), recentPlays)
            case .played:
                var seen = Set<String>()
                let order = recentPlays.map(\.albumId).filter { !$0.isEmpty && seen.insert($0).inserted }
                if !order.isEmpty {
                    var groups = [String: Pick]()
                    for pick in contents(.albums).picks {
                        if let id = pick.tracks.first?.albumId { groups[id] = pick }
                    }
                    collections(shelf.rawValue, layout.title(shelf), order.compactMap { groups[$0] })
                }
            case .tracks: songs(shelf.rawValue, layout.title(shelf), alphabetical)
            case .shuffle:
                var random = HomeShuffle(state: shuffleSeed)
                songs(shelf.rawValue, layout.title(shelf), saved.shuffled(using: &random))
            case .favorites: songs(shelf.rawValue, layout.title(shelf), alphabetical.filter { feedback[$0.id, .favorite]?.value == 1 })
            case .rated: songs(shelf.rawValue, layout.title(shelf), alphabetical.filter { (feedback[$0.id, .rating]?.value ?? 0) >= 4 })
            case .playlists: collections(shelf.rawValue, layout.title(shelf), playlists.filter { $0.pin.kind == .playlist })
            case .smart: collections(shelf.rawValue, layout.title(shelf), smart)
            case .savedMixes: collections(shelf.rawValue, layout.title(shelf), mixes)
            case .libraryAlbums: collections(shelf.rawValue, layout.title(shelf), contents(.albums).picks)
            case .libraryArtists: collections(shelf.rawValue, layout.title(shelf), contents(.artists).picks)
            case .genres, .libraryGenres:
                if shelf == .libraryGenres || !layout.shelves.contains(.libraryGenres) {
                    collections(shelf.rawValue, layout.title(shelf), contents(.genres).picks)
                }
            case .added: collections(shelf.rawValue, layout.title(shelf), contents(.added).picks)
            default: break
            }
        }
        if layout.recent {
            let recent = alphabetical.filter { $0.dateAdded != nil }.sorted { ($0.dateAdded ?? 0) > ($1.dateAdded ?? 0) }
            songs(ShelfDisplay.recent, "Recently added", recent)
        }
        return rows
    }
}
