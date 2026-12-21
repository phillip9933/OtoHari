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
        return albumOrder(a, b)
    }

    func albumOrder(_ a: Track, _ b: Track) -> Bool {
        if (a.discNumber ?? 1) != (b.discNumber ?? 1) { return (a.discNumber ?? 1) < (b.discNumber ?? 1) }
        if a.trackNumber != b.trackNumber { return (a.trackNumber ?? Int.max) < (b.trackNumber ?? Int.max) }
        return a.title.localizedCaseInsensitiveCompare(b.title) == .orderedAscending
    }

    public func filtered(_ section: FilteredSection) -> FilteredDownloads? {
        var parents = [ArtistScope?: [Pick]]()
        return filtered(section, parents: &parents)
    }

    // Each board reuses the completed-file groups across its saved searches.
    public func filteredSections(_ sections: [FilteredSection]) -> [String: FilteredDownloads] {
        var parents = [ArtistScope?: [Pick]]()
        var files = [String: FilteredDownloads]()
        for section in sections {
            if Task.isCancelled { break }
            files[section.key] = filtered(section, parents: &parents)
        }
        return files
    }

    private func filtered(_ section: FilteredSection, parents: inout [ArtistScope?: [Pick]]) -> FilteredDownloads? {
        guard section.valid else { return nil }
        let synced = DownloadCollection(section).flatMap { source in
            index?.policy.sources.first(where: { $0.id == source.id })
        }
        let members = synced.flatMap { index?.members[$0.id] }
        // Names and printed credits can be searched locally. Song feedback
        // must never stand in for an album or artist rating or favorite.
        if synced == nil, section.kind != .songs, section.rules.count == 0 {
            let scope: ArtistScope? = section.kind == .albums ? nil : section.scope
            let rows = parents[scope] ?? contents(scope == nil ? .albums : .artists, scope: scope ?? .albums).picks
            parents[scope] = rows
            return section.localParents(rows, files: byID)
        }
        if section.kind == .songs && section.rules.canEvaluateSaved {
            var missing = false
            lazy var confirmed = Set(members ?? [])
            let ids = section.savedIDs(saved, ledger: feedback) { id in
                missing = true
                return confirmed.contains(id) && index?.excluded.contains(id) != true
            }
            let note: InterfaceLabel?
            if missing && members != nil { note = .savedSyncDetails }
            else if missing { note = .savedMissingDetails }
            else { note = ids.isEmpty ? .savedNoMatches : nil }
            return FilteredDownloads(name: section.name, ids: ids, files: byID, note: note)
        }
        // Use DN's last confirmed membership for credits, play stats and other server-only rules.
        guard let source = synced, let index, let members else {
            return FilteredDownloads(name: section.name, ids: [], files: byID,
                                     note: .savedKeepMatches)
        }
        var seen = Set<String>()
        let ids = members.filter { byID[$0] != nil && !index.excluded.contains($0) && seen.insert($0).inserted }
        var result = FilteredDownloads(name: section.name, ids: ids, files: byID,
            note: ids.isEmpty ? .savedSyncEmpty : .savedSyncTracks)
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

    /// Cached matches come from OfflineLibrary after verifying list identity and rules.
    public func deviceSongs(_ list: DeviceList, cached: [String] = []) -> [Track] {
        guard list.valid, !saved.isEmpty, !Task.isCancelled else { return [] }
        let rules = list.rules
        let excluded = index?.excluded ?? []
        let ids: [String]
        if let index, let key = DownloadCollection(list.pin)?.id,
           index.policy.sources.contains(where: { $0.id == key }),
           index.deviceRules?[key].map({ $0 == rules }) ?? true, let members = index.members[key] {
            // Even an empty sync is authoritative. Older indexes have no rules snapshot.
            ids = members
        } else if rules.canEvaluateSaved {
            lazy var confirmed = Set(cached)
            ids = rules.savedIDs(saved, ledger: feedback, query: rules.scope?.query ?? "",
                                 favoritesOnly: rules.scope?.favorites == true, device: true,
                                 excluded: excluded) { confirmed.contains($0) }
        } else {
            // Play counts/history and their ordering cannot be inferred from local tags.
            ids = cached
        }
        let files = byID
        return Array(ids.lazy.filter { !excluded.contains($0) }.compactMap { files[$0] }.prefix(rules.limit ?? ids.count))
    }

    public func playlists(_ lists: [DeviceList], matches: [UUID: [String]] = [:]) -> LibraryContents {
        let title = LibraryBlock.playlists.title
        var rows = (index?.policy.sources ?? []).compactMap { collection -> Pick? in
            guard collection.kind == .playlist || collection.kind == .smart else { return nil }
            let kind: Pin.Kind = collection.kind == .playlist ? .playlist : .smart
            let tracks = (index?.members[collection.id] ?? []).filter { index?.excluded.contains($0) != true }.compactMap { byID[$0] }
            guard !tracks.isEmpty else { return nil }
            return Pick(Pin(kind, collection.key, collection.name), title, tracks)
        }
        for list in lists {
            if Task.isCancelled { break }
            let tracks = deviceSongs(list, cached: matches[list.id] ?? [])
            if !tracks.isEmpty { rows.append(Pick(list.pin, title, tracks)) }
        }
        return LibraryContents(picks: rows.orderedPlaylists(shelf: nil, ascending: true),
                               note: rows.isEmpty ? .savedPlaylistHint : nil)
    }

    public func artistPage(_ scope: ArtistScope) -> LibraryContents {
        contents(.artists, scope: scope)
    }

    public func contents(_ block: LibraryBlock) -> LibraryContents {
        contents(block, scope: .albums)
    }

    private func contents(_ block: LibraryBlock, scope: ArtistScope) -> LibraryContents {
        if block == .played {
            return LibraryContents(picks: recentPlays.map { Pick($0.pin, block.title) }, songs: recentPlays,
                                   note: recentPlays.isEmpty ? .savedHistoryHint : nil)
        }
        if block == .tracks || block == .favorites {
            let list = saved.filter { block == .tracks || feedback[$0.id, .favorite]?.value == 1 }
                .sorted { $0.title.localizedCaseInsensitiveCompare($1.title) == .orderedAscending }
            return LibraryContents(picks: list.map { Pick($0.pin, block.title) }, songs: list)
        }
        if block == .playlists { return playlists([]) }
        let album = block == .albums || block == .added
        var groups = [String: [Track]]()
        var credits = [String: String]()
        for track in saved {
            let artist = track.albumArtistName.flatMap { $0.isEmpty ? nil : $0 } ?? track.artistName
            if album {
                let key = track.albumId.isEmpty ? "name:\(artist.utf8.count):\(artist)\(track.albumTitle)" : "id:" + track.albumId
                groups[key, default: []].append(track)
            } else if block == .artists {
                let albumID = track.albumArtistId ?? (artist == track.artistName ? track.artistId : nil)
                let albumKey = albumID.map { "id:" + $0 } ?? "name:" + artist
                if scope != .contributors {
                    credits[albumKey] = artist
                    groups[albumKey, default: []].append(track)
                }
                if scope != .albums, !track.artistName.isEmpty {
                    let distinct: Bool
                    if let artistID = track.artistId, let albumID { distinct = artistID != albumID }
                    else { distinct = track.artistName.caseInsensitiveCompare(artist) != .orderedSame }
                    if distinct {
                        let key = track.artistId.map { "id:" + $0 } ?? "name:" + track.artistName
                        if credits[key] == nil { credits[key] = track.artistName }
                        groups[key, default: []].append(track)
                    }
                }
            } else {
                groups[track.seed?.genre?.lowercased() ?? "", default: []].append(track)
            }
        }
        var lists = [(pick: Pick, added: Double)]()
        for (id, tracks) in groups {
            guard let first = tracks.first else { continue }
            let artist = credits[id] ?? first.albumArtistName ?? first.artistName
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
            ? .savedUnknownDate : nil)
    }
}
