import Foundation

/// Local grouping keys are only for navigating the index of completed downloads.
public struct DownloadedLibrary: Sendable {
    let saved: [Track]
    let byID: [String: Track]
    let index: DownloadIndex?
    let feedback: FeedbackLedger
    let recentPlays: [Track]

    public init(_ tracks: [Track], index: DownloadIndex?, feedback: FeedbackLedger, played: [String] = []) {
        var seen = Set<String>()
        saved = tracks.filter { seen.insert($0.id).inserted }
        byID = Dictionary(uniqueKeysWithValues: saved.map { ($0.id, $0) })
        seen.removeAll()
        let files = byID
        recentPlays = played.compactMap { seen.insert($0).inserted ? files[$0] : nil }
        self.index = index
        self.feedback = feedback
    }

    func ordered(_ a: Track, _ b: Track) -> Bool {
        if a.albumTitle != b.albumTitle { return a.albumTitle.localizedCaseInsensitiveCompare(b.albumTitle) == .orderedAscending }
        if a.albumId != b.albumId { return a.albumId < b.albumId }
        if (a.discNumber ?? 1) != (b.discNumber ?? 1) { return (a.discNumber ?? 1) < (b.discNumber ?? 1) }
        if a.trackNumber != b.trackNumber { return (a.trackNumber ?? Int.max) < (b.trackNumber ?? Int.max) }
        return a.title.localizedCaseInsensitiveCompare(b.title) == .orderedAscending
    }

    public func filtered(_ section: FilteredSection) -> FilteredDownloads? {
        guard section.valid else { return nil }
        let members: [String]? = DownloadCollection(section).flatMap { source in
            guard let index, index.policy.sources.contains(where: { $0.id == source.id }) else { return nil }
            return index.members[source.id]
        }
        if section.kind == .songs && section.rules.canEvaluateSaved {
            var missing = false
            lazy var confirmed = Set(members ?? [])
            let ids = section.savedIDs(saved, ledger: feedback) { id in
                missing = true
                return confirmed.contains(id) && index?.excluded.contains(id) != true
            }
            let note: String
            if missing && members != nil { note = "Using the last DN sync for songs with missing details." }
            else if missing { note = "Some songs lack details. Use Refresh song details or Keep offline while connected." }
            else { note = ids.isEmpty ? "No matches in downloaded music." : "" }
            return FilteredDownloads(name: section.name, ids: ids, files: byID, note: note)
        }
        // Use DN's last confirmed membership for credits, play stats and other server-only rules.
        guard let source = DownloadCollection(section), let index, let members else {
            return FilteredDownloads(name: section.name, ids: [], files: byID,
                                     note: "Choose Keep offline while connected to save these matches.")
        }
        var seen = Set<String>()
        let ids = members.filter { byID[$0] != nil && !index.excluded.contains($0) && seen.insert($0).inserted }
        var result = FilteredDownloads(name: section.name, ids: ids, files: byID,
            note: ids.isEmpty ? "No downloaded tracks from the last sync." : "Downloaded tracks from the last DN sync.")
        if !ids.isEmpty, let groups = index.groups?[source.id] {
            result.grouped = grouped(section, members, Set(ids), groups)
        }
        return result
    }

    // Keep old indexes playable as songs. The actual contributor may differ from both printed credits.
    private func grouped(_ section: FilteredSection, _ members: [String], _ allowed: Set<String>,
                         _ groups: [DownloadGroup]) -> LibraryContents? {
        guard groups.count <= 100, section.kind != .songs else { return nil }
        let album = section.kind == .albums
        var parents = Set<String>(), covered = Set<String>(), picks = [Pick]()
        var count = 0
        for group in groups {
            let parent = group.parent
            count += group.positions.count
            guard count <= 10000, parent.valid, parent.kind == (album ? .album : .artist),
                  parents.insert(parent.key).inserted, Set(group.positions).count == group.positions.count else { return nil }
            var tracks = [Track]()
            for offset in group.positions {
                guard members.indices.contains(offset) else { return nil }
                let id = members[offset]
                guard allowed.contains(id), let track = byID[id] else { continue }
                if album && track.albumId != parent.key { return nil }
                tracks.append(track)
                covered.insert(id)
            }
            guard !tracks.isEmpty else { continue }
            picks.append(Pick(Pin(album ? .album : .artist, parent.key, parent.name), section.name, tracks))
        }
        return covered == allowed ? LibraryContents(picks: picks) : nil
    }

    public func contents(_ block: LibraryBlock) -> LibraryContents {
        if block == .played {
            return LibraryContents(picks: recentPlays.map { Pick($0.pin, block.title) }, songs: recentPlays,
                                   note: recentPlays.isEmpty ? "Save recent plays in Downloads while connected." : "")
        }
        if block == .tracks || block == .favorites {
            let list = saved.filter { block == .tracks || feedback[$0.id, .favorite]?.value == 1 }
                .sorted { $0.title.localizedCaseInsensitiveCompare($1.title) == .orderedAscending }
            return LibraryContents(picks: list.map { Pick($0.pin, block.title) }, songs: list)
        }
        if block == .playlists {
            let lists = (index?.policy.sources ?? []).compactMap { collection -> Pick? in
                let kind: Pin.Kind
                switch collection.kind {
                case .playlist: kind = .playlist
                case .smart: kind = .smart
                case .device: kind = .localSmart
                default: return nil
                }
                let tracks = (index?.members[collection.id] ?? []).filter { index?.excluded.contains($0) != true }.compactMap { byID[$0] }
                guard !tracks.isEmpty else { return nil }
                return Pick(Pin(kind, collection.key, collection.name), block.title, tracks)
            }.sorted { $0.pin.title.localizedCaseInsensitiveCompare($1.pin.title) == .orderedAscending }
            return LibraryContents(picks: lists, note: lists.isEmpty ? "Use Keep offline on a playlist to see its saved songs here." : "")
        }
        let album = block == .albums || block == .added
        let groups = Dictionary(grouping: saved) { track -> String in
            let artist = track.albumArtistName ?? track.artistName
            if album { return track.albumId.isEmpty ? "name:\(artist.utf8.count):\(artist)\(track.albumTitle)" : "id:" + track.albumId }
            if block == .artists {
                let id = track.albumArtistId ?? (artist == track.artistName ? track.artistId : nil)
                return id.map { "id:" + $0 } ?? "name:" + artist
            }
            return track.seed?.genre?.lowercased() ?? ""
        }
        var lists = [(pick: Pick, added: Double)]()
        for (id, tracks) in groups {
            guard let first = tracks.first else { continue }
            let artist = first.albumArtistName ?? first.artistName
            let name = artist.isEmpty ? "Unknown artist" : artist
            let pin: Pin
            if album { pin = Pin(.album, id, first.albumTitle.isEmpty ? "Unknown album" : first.albumTitle, name) }
            else if block == .artists { pin = Pin(.artist, id, name) }
            else { pin = Pin(.genre, id, first.seed?.genre ?? "Missing genre") }
            let added = tracks.compactMap(\.dateAdded).max()
            if block == .added && added == nil { continue }
            lists.append((Pick(pin, block.title, tracks.sorted(by: ordered)), added ?? 0))
        }
        lists.sort {
            if block == .added && $0.added != $1.added { return $0.added > $1.added }
            let order = $0.pick.pin.title.localizedCaseInsensitiveCompare($1.pick.pin.title)
            return order == .orderedSame ? $0.pick.pin.id < $1.pick.pin.id : order == .orderedAscending
        }
        return LibraryContents(picks: lists.map(\.pick), note: block == .added && lists.isEmpty
            ? "No saved albums have a known library addition date." : "")
    }
}
