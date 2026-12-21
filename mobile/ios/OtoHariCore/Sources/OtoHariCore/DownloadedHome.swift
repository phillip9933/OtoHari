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
        case .radio, .customMix, .playlist, .album, .artist, .catalogAlbum, .catalogArtist, .genre: return picks[index]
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

private extension HomeLayout {
    // A catalog ID may supply a missing local ID, never override one.
    // Conflicting pins or downloaded editions rule out the fallback.
    func catalogOwners(_ kind: Pin.Kind, songs: [Track]) -> [String: String] {
        var owners: [String: String] = [:]
        for pin in pins where pin.kind == kind {
            guard let catalog = pin.radioID, let id = UUID(uuidString: catalog)?.uuidString.lowercased() else { continue }
            owners[id] = owners[id] == nil || owners[id] == pin.key ? pin.key : ""
        }
        guard !owners.isEmpty else { return [:] }
        for song in songs {
            let local = kind == .album ? song.albumId : song.artistId
            guard let local, !local.isEmpty,
                  let id = (kind == .album ? song.seed?.album : song.seed?.artist)?.lowercased() else { continue }
            if owners[id] != local { owners[id] = nil }
        }
        return owners.filter { !$0.value.isEmpty }
    }
}

public extension DownloadedLibrary {
    func home(_ layout: HomeLayout, displays: [String: ShelfDisplay] = [:], filters: [FilteredSection] = [],
              matches: [UUID: [String]] = [:], shuffleSeed: UInt64 = .random(in: 0 ... .max),
              language: AppLanguage = .en, tv: Bool = false) -> [DownloadedHomeRow] {
        var rows = [DownloadedHomeRow]()
        func display(_ key: String) -> ShelfDisplay { displays[key] ?? ShelfDisplay(suggested: key) }
        func songs(_ key: String, _ title: String, _ tracks: [Track]) {
            guard !tracks.isEmpty else { return }
            let files = FilteredDownloads(name: title, ids: tracks.map(\.id), files: byID, note: nil)
            rows.append(DownloadedHomeRow(key, title, display(key), files: files))
        }
        func collections(_ key: String, _ title: String, _ picks: [Pick]) {
            if !picks.isEmpty { rows.append(DownloadedHomeRow(key, title, display(key), picks: picks)) }
        }

        lazy var playlists = contents(.playlists).picks
        lazy var smart: [Pick] = {
            let local = layout.smart.compactMap { list -> Pick? in
                let tracks = deviceSongs(list, cached: matches[list.id] ?? [])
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
        lazy var albums: [String: [Track]] = {
            let owners = layout.catalogOwners(.album, songs: orderedTracks)
            return Dictionary(grouping: orderedTracks) { track in
                guard track.albumId.isEmpty, let id = track.seed?.album else { return track.albumId }
                return owners[id.lowercased()] ?? ""
            }
        }()
        lazy var genres = Dictionary(grouping: orderedTracks) { $0.seed?.genre?.lowercased() }
        lazy var credits: [String: [Track]] = {
            var values = [String: [Track]]()
            let owners = layout.catalogOwners(.artist, songs: orderedTracks)
            for track in orderedTracks {
                let artist = track.artistId ?? track.seed?.artist.flatMap { owners[$0.lowercased()] }
                for id in Set([artist, track.albumArtistId].compactMap { $0 }) {
                    values[id, default: []].append(track)
                }
            }
            return values
        }()
        lazy var radioArtists = Dictionary(grouping: orderedTracks) { $0.seed?.artist?.lowercased() }
        lazy var radioAlbums = Dictionary(grouping: orderedTracks) { $0.seed?.album?.lowercased() }
        let pins = layout.pins.compactMap { pin -> Pick? in
            let tracks: [Track]?
            switch pin.kind {
            case .track: tracks = byID[pin.key].map { [$0] }
            case .album: tracks = albums[pin.key]?.sorted(by: albumOrder)
            case .catalogAlbum: tracks = radioAlbums[pin.key]?.sorted(by: albumOrder)
            case .catalogArtist: tracks = radioArtists[pin.key]
            case .artist:
                let members = DownloadCollection(pin).flatMap { index?.members[$0.id] }
                tracks = members?.filter { index?.excluded.contains($0) != true }.compactMap { byID[$0] } ?? credits[pin.key]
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
        collections(ShelfDisplay.pins, language[.homePinned], pins)

        // Apply custom positions before removing empty or online-only rows.
        let onHome = filters.onBoard(true)
        let sections = filteredSections(onHome)
        let custom = Dictionary(grouping: onHome) { min($0.home?.after ?? 0, layout.shelves.count) }
        for i in 0...layout.shelves.count {
            for section in custom[i] ?? [] {
                guard let slot = section.home, let files = sections[section.key], files.count > 0 else { continue }
                rows.append(DownloadedHomeRow(section.key, section.name, slot.style(section.kind, tv: tv), files: files))
            }
            guard i < layout.shelves.count else { break }
            let shelf = layout.shelves[i]
            let title = layout.title(shelf, language)
            switch shelf {
            case .listens: songs(shelf.rawValue, title, recentPlays)
            case .played:
                var seen = Set<String>()
                let order = recentPlays.map(\.albumId).filter { !$0.isEmpty && seen.insert($0).inserted }
                if !order.isEmpty {
                    var groups = [String: Pick]()
                    for pick in contents(.albums).picks {
                        if let id = pick.tracks.first?.albumId { groups[id] = pick }
                    }
                    collections(shelf.rawValue, title, order.compactMap { groups[$0] })
                }
            case .tracks: songs(shelf.rawValue, title, alphabetical)
            case .shuffle:
                var random = HomeShuffle(state: shuffleSeed)
                songs(shelf.rawValue, title, saved.shuffled(using: &random))
            case .favorites: songs(shelf.rawValue, title, alphabetical.filter { feedback[$0.id, .favorite]?.value == 1 })
            case .rated: songs(shelf.rawValue, title, alphabetical.filter { (feedback[$0.id, .rating]?.value ?? 0) >= 4 })
            case .playlists: collections(shelf.rawValue, title, playlists.filter { $0.pin.kind == .playlist })
            case .smart: collections(shelf.rawValue, title, smart)
            case .savedMixes: collections(shelf.rawValue, title, mixes)
            case .libraryAlbums: collections(shelf.rawValue, title, contents(.albums).picks)
            case .libraryArtists: collections(shelf.rawValue, title, contents(.artists).picks)
            case .genres, .libraryGenres:
                if shelf == .libraryGenres || !layout.shelves.contains(.libraryGenres) {
                    collections(shelf.rawValue, title, contents(.genres).picks)
                }
            case .added: collections(shelf.rawValue, title, contents(.added).picks)
            default: break
            }
        }
        if layout.recent {
            let recent = alphabetical.filter { $0.dateAdded != nil }.sorted { ($0.dateAdded ?? 0) > ($1.dateAdded ?? 0) }
            songs(ShelfDisplay.recent, language[.savedAdded], recent)
        }
        return rows
    }
}
