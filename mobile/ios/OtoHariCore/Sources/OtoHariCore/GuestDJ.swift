import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// Queue Mix choices. The raw values remain stable for existing queues, Shortcuts and watch commands.
public enum GuestDJMode: String, CaseIterable, Codable, Identifiable, Sendable {
    case off
    case twofer
    case stretch
    case deepCuts
    case artistMix
    case offlineLocal
    case bridge
    case freeze
    case scout

    public var serverOnly: Bool { self == .bridge || self == .freeze || self == .scout }

    public var serverMode: String? {
        switch self {
        case .deepCuts: return "deep_cut"
        case .artistMix: return "lineage"
        case .bridge, .freeze, .scout: return rawValue
        default: return nil
        }
    }

    public func allowsBoundary(_ current: Track, next: Track?, shuffled: Bool = false) -> Bool {
        if let next, current.continuesAlbum(next, shuffled: shuffled) { return false }
        guard serverMode != nil else { return true }
        guard let next, !current.albumId.isEmpty, !next.albumId.isEmpty else { return self != .bridge }
        return current.albumId != next.albumId
    }

    public var id: String { rawValue }

    public var title: String { title(in: .en) }
    public var shortLabel: String { title }
    public var subtitle: String { subtitle(in: .en) }

    public func title(in language: AppLanguage) -> String {
        switch self {
        case .off: return language[.queueMixOff]
        case .twofer: return language[.queueMixPairs]
        case .stretch: return language[.queueMixSounds]
        case .deepCuts: return language[.queueMixRare]
        case .artistMix: return language[.queueMixRelated]
        case .offlineLocal: return language[.queueMixDownloads]
        case .bridge: return language[.queueMixBridge]
        case .freeze: return language[.queueMixFreeze]
        case .scout: return language[.queueMixScout]
        }
    }

    public func subtitle(in language: AppLanguage) -> String {
        switch self {
        case .off: return language[.queueMixOffHint]
        case .twofer: return language[.queueMixPairsHint]
        case .stretch: return language[.queueMixSoundsHint]
        case .deepCuts: return language[.queueMixRareHint]
        case .artistMix: return language[.queueMixRelatedHint]
        case .offlineLocal: return language[.queueMixDownloadsHint]
        case .bridge: return language[.queueMixBridgeHint]
        case .freeze: return language[.queueMixFreezeHint]
        case .scout: return language[.queueMixScoutHint]
        }
    }

    public var glyph: String {
        switch self {
        case .off: return "sliders_horizontal"
        case .twofer: return "repeat"
        case .stretch: return "audio_lines"
        case .deepCuts: return "disc_3"
        case .artistMix: return "users_round"
        case .offlineLocal: return "hard_drive"
        case .bridge: return "list_music"
        case .freeze: return "pin"
        case .scout: return "radio"
        }
    }

    public var isActive: Bool { self != .off }
    public var requiresNetwork: Bool { self != .off && self != .offlineLocal }
}

/// Capture before reading candidates and compare again before inserting. A seek can
/// revisit the same song, and a queue edit need not change the playing occurrence.
package struct GuestDJBoundary: Equatable, Sendable {
    let mode: GuestDJMode
    let queueID, occurrence: UUID
    let index, repeatMode: Int
    let current: String
    let next: String?
    let shuffled: Bool
    package let offlineOnly: Bool

    package init?(mode: GuestDJMode, queueID: UUID, occurrence: UUID, queue: [Track],
                  index: Int, order: UpcomingOrder, injected: Set<String>, repeatMode: Int,
                  canPageForward: Bool, offlineOnly: Bool) {
        guard mode.isActive, repeatMode != 1, queue.count < QueueSnapshot.restoreLimit,
              order.allowsMix(after: index, size: queue.count) else { return nil }
        let song = queue[index]
        let following = queue.indices.contains(index + 1) ? queue[index + 1] : nil
        guard !injected.contains(song.id), following != nil || !canPageForward else { return nil }
        if let following, injected.contains(following.id) || following.id == song.id ||
            song.continuesAlbum(following, shuffled: order.shuffled) { return nil }
        self.mode = mode
        self.queueID = queueID
        self.occurrence = occurrence
        self.index = index
        self.repeatMode = repeatMode
        current = song.id
        next = following?.id
        shuffled = order.shuffled
        self.offlineOnly = offlineOnly
    }

    // Pages and edits can add the same recording under a different file ID.
    package func available(_ planned: [Track], in queue: [Track]) -> [Track] {
        Array(QueueSuggestions(planned).available(in: queue).prefix(max(0, QueueSnapshot.restoreLimit - queue.count)))
    }
}

/// Candidate tracks and metadata supplied to `GuestDJPlanner`.
public struct GuestDJCandidates: Sendable {
    public var sameArtist: [Track]
    public var similar: [Track]
    public var deepCuts: [Track]
    public var relatedArtists: [Track]
    public var playCounts: [String: Int]
    public var ratings: [String: Int]
    public var favorites: Set<String>
    public var recentlyPlayedIDs: Set<String>
    public var localLibrary: DownloadedLibrary?

    public init(
        sameArtist: [Track] = [],
        similar: [Track] = [],
        deepCuts: [Track] = [],
        relatedArtists: [Track] = [],
        playCounts: [String: Int] = [:],
        ratings: [String: Int] = [:],
        favorites: Set<String> = [],
        recentlyPlayedIDs: Set<String> = [],
        localLibrary: DownloadedLibrary? = nil
    ) {
        self.sameArtist = sameArtist
        self.similar = similar
        self.deepCuts = deepCuts
        self.relatedArtists = relatedArtists
        self.playCounts = playCounts
        self.ratings = ratings
        self.favorites = favorites
        self.recentlyPlayedIDs = recentlyPlayedIDs
        self.localLibrary = localLibrary
    }
}

/// Immutable playback snapshot used by `GuestDJPlanner` to choose Up Next tracks.
public struct GuestDJContext: Sendable {
    public let mode: GuestDJMode
    public let current: Track
    public let upcoming: [Track]
    public let historyIDs: Set<String>
    public let injectedIDs: Set<String>
    public let offlineOnly: Bool

    public init(
        mode: GuestDJMode,
        current: Track,
        upcoming: [Track] = [],
        historyIDs: Set<String> = [],
        injectedIDs: Set<String> = [],
        offlineOnly: Bool = false
    ) {
        self.mode = mode
        self.current = current
        self.upcoming = upcoming
        self.historyIDs = historyIDs
        self.injectedIDs = injectedIDs
        self.offlineOnly = offlineOnly
    }
}

/// Pure, deterministic planner that decides which track(s) a Guest DJ inserts Up Next.
public enum GuestDJPlanner: Sendable {
    public static func plan(_ context: GuestDJContext, candidates: GuestDJCandidates) -> [Track] {
        guard context.mode != .off else { return [] }
        // Never chain Guest DJ injections recursively on top of a track the DJ just injected.
        guard !context.injectedIDs.contains(context.current.id) else { return [] }

        var seenIDs = Set<String>()
        seenIDs.insert(context.current.id)
        seenIDs.formUnion(context.upcoming.map(\.id))
        seenIDs.formUnion(context.historyIDs)
        seenIDs.formUnion(context.injectedIDs)

        var seenRecordings = Set<String>()
        if let rec = context.current.seed?.recording { seenRecordings.insert(rec) }
        for track in context.upcoming {
            if let rec = track.seed?.recording { seenRecordings.insert(rec) }
        }

        func takeUnique(from pool: [Track]) -> [Track] {
            var unique = [Track]()
            for track in pool {
                guard seenIDs.insert(track.id).inserted else { continue }
                if let rec = track.seed?.recording, !seenRecordings.insert(rec).inserted {
                    continue
                }
                unique.append(track)
            }
            return unique
        }

        let localTracks = candidates.localLibrary?.saved ?? []
        let localRecentIDs = Set((candidates.localLibrary?.recentPlays ?? []).map(\.id))
        let allRecentIDs = candidates.recentlyPlayedIDs.union(localRecentIDs)

        if context.mode == .offlineLocal {
            return planOfflineLocal(
                current: context.current,
                localTracks: takeUnique(from: localTracks),
                recentIDs: allRecentIDs
            )
        }

        if context.offlineOnly {
            return planOfflineFallback(
                mode: context.mode,
                current: context.current,
                upcoming: context.upcoming,
                localTracks: takeUnique(from: localTracks),
                candidates: candidates,
                recentIDs: allRecentIDs
            )
        }

        switch context.mode {
        case .off, .offlineLocal, .bridge, .freeze, .scout:
            return []

        case .twofer:
            if let next = context.upcoming.first, sameArtist(next, context.current) {
                return []
            }
            let pool = candidates.sameArtist.isEmpty ? localTracks : candidates.sameArtist
            let matching = takeUnique(from: pool).filter { sameArtist($0, context.current) }
            return Array(matching.prefix(1))

        case .stretch:
            let pool = candidates.similar.isEmpty ? localTracks : candidates.similar
            let picks = takeUnique(from: pool)
            return Array(picks.prefix(2))

        case .deepCuts:
            let combined = candidates.deepCuts + candidates.sameArtist
            let source = combined.isEmpty ? localTracks : combined
            let eligible = takeUnique(from: source).filter {
                sameArtist($0, context.current) || sameGenre($0, context.current)
            }
            let ranked = rankDeepCuts(
                eligible,
                current: context.current,
                candidates: candidates,
                recentIDs: allRecentIDs
            )
            return Array(ranked.prefix(1))

        case .artistMix:
            let artistPool = takeUnique(from: candidates.sameArtist).filter { sameArtist($0, context.current) }
            let relatedPool = takeUnique(from: candidates.relatedArtists).filter { !sameArtist($0, context.current) }
            if let related = relatedPool.first, let artist = artistPool.first {
                return [related, artist]
            }
            if let related = relatedPool.first {
                return [related]
            }
            if let artist = artistPool.first {
                return [artist]
            }
            let fallback = takeUnique(from: localTracks).filter {
                sameArtist($0, context.current) || sameGenre($0, context.current)
            }
            return Array(fallback.prefix(1))
        }
    }

    private static func planOfflineLocal(
        current: Track,
        localTracks: [Track],
        recentIDs: Set<String>
    ) -> [Track] {
        guard !localTracks.isEmpty else { return [] }
        let ranked = localTracks.enumerated().sorted { lhs, rhs in
            let a = offlineScore(lhs.element, current: current, recentIDs: recentIDs)
            let b = offlineScore(rhs.element, current: current, recentIDs: recentIDs)
            if a != b { return a < b }
            return lhs.offset < rhs.offset
        }
        return Array(ranked.prefix(1).map(\.element))
    }

    private static func planOfflineFallback(
        mode: GuestDJMode,
        current: Track,
        upcoming: [Track],
        localTracks: [Track],
        candidates: GuestDJCandidates,
        recentIDs: Set<String>
    ) -> [Track] {
        guard !localTracks.isEmpty else { return [] }
        switch mode {
        case .off, .bridge, .freeze, .scout:
            return []
        case .twofer:
            if let next = upcoming.first, sameArtist(next, current) { return [] }
            let matches = localTracks.filter { sameArtist($0, current) }
            return Array(matches.prefix(1))
        case .stretch:
            let ranked = localTracks.enumerated().sorted { lhs, rhs in
                let a = stretchOfflineScore(lhs.element, current: current, recentIDs: recentIDs)
                let b = stretchOfflineScore(rhs.element, current: current, recentIDs: recentIDs)
                if a != b { return a < b }
                return lhs.offset < rhs.offset
            }
            return Array(ranked.prefix(2).map(\.element))
        case .deepCuts:
            let eligible = localTracks.filter { sameArtist($0, current) || sameGenre($0, current) }
            let pool = eligible.isEmpty ? localTracks : eligible
            let ranked = rankDeepCuts(pool, current: current, candidates: candidates, recentIDs: recentIDs)
            return Array(ranked.prefix(1))
        case .artistMix:
            let same = localTracks.filter { sameArtist($0, current) }
            let related = localTracks.filter { !sameArtist($0, current) && sameGenre($0, current) }
            if let r = related.first, let s = same.first { return [r, s] }
            if let r = related.first { return [r] }
            if let s = same.first { return [s] }
            return Array(localTracks.prefix(1))
        case .offlineLocal:
            return planOfflineLocal(current: current, localTracks: localTracks, recentIDs: recentIDs)
        }
    }

    private static func rankDeepCuts(
        _ tracks: [Track],
        current: Track,
        candidates: GuestDJCandidates,
        recentIDs: Set<String>
    ) -> [Track] {
        let feedback = candidates.localLibrary?.feedback
        return tracks.enumerated().sorted { lhs, rhs in
            let a = deepCutScore(lhs.element, current: current, candidates: candidates, feedback: feedback, recentIDs: recentIDs)
            let b = deepCutScore(rhs.element, current: current, candidates: candidates, feedback: feedback, recentIDs: recentIDs)
            if a != b { return a < b }
            return lhs.offset < rhs.offset
        }.map(\.element)
    }

    private static func deepCutScore(
        _ track: Track,
        current: Track,
        candidates: GuestDJCandidates,
        feedback: FeedbackLedger?,
        recentIDs: Set<String>
    ) -> (Int, Int, Int, Int, Int) {
        let recent = recentIDs.contains(track.id) ? 1 : 0
        let rating = candidates.ratings[track.id] ?? feedback?[track.id, .rating]?.value ?? 0
        let rated = rating > 0 ? 1 : 0
        let favorited = (candidates.favorites.contains(track.id) || feedback?[track.id, .favorite]?.value == 1) ? 1 : 0
        let plays = candidates.playCounts[track.id] ?? 0
        let artistBias = sameArtist(track, current) ? 0 : 1
        return (recent, rated, favorited, plays, artistBias)
    }

    private static func offlineScore(_ track: Track, current: Track, recentIDs: Set<String>) -> (Int, Int, Int) {
        let recent = recentIDs.contains(track.id) ? 1 : 0
        let affinity: Int
        if sameArtist(track, current) { affinity = 0 }
        else if sameGenre(track, current) { affinity = 1 }
        else { affinity = 2 }
        let sameAlbum = (!track.albumId.isEmpty && track.albumId == current.albumId) ? 1 : 0
        return (recent, affinity, sameAlbum)
    }

    private static func stretchOfflineScore(_ track: Track, current: Track, recentIDs: Set<String>) -> (Int, Int, Int) {
        let recent = recentIDs.contains(track.id) ? 1 : 0
        let affinity: Int
        if sameGenre(track, current) && !sameArtist(track, current) { affinity = 0 }
        else if sameGenre(track, current) { affinity = 1 }
        else if sameArtist(track, current) { affinity = 2 }
        else { affinity = 3 }
        let sameAlbum = (!track.albumId.isEmpty && track.albumId == current.albumId) ? 1 : 0
        return (recent, affinity, sameAlbum)
    }

    private static func normalize(_ value: String) -> String {
        value.trimmingCharacters(in: .whitespacesAndNewlines)
            .precomposedStringWithCompatibilityMapping
            .split(whereSeparator: { $0.isWhitespace })
            .joined(separator: " ")
            .lowercased()
    }

    private static func sameArtist(_ lhs: Track, _ rhs: Track) -> Bool {
        if let a = lhs.artistId, let b = rhs.artistId, !a.isEmpty, !b.isEmpty {
            return a == b
        }
        if let a = lhs.seed?.artist, let b = rhs.seed?.artist, !a.isEmpty, !b.isEmpty {
            return a == b
        }
        let left = normalize(lhs.artistName)
        let right = normalize(rhs.artistName)
        return !left.isEmpty && left == right
    }

    private static func sameGenre(_ lhs: Track, _ rhs: Track) -> Bool {
        guard let a = lhs.seed?.genre, let b = rhs.seed?.genre else { return false }
        let left = normalize(a)
        let right = normalize(b)
        return !left.isEmpty && left == right
    }
}

public extension DroppedNeedle.LibrarySession {
    /// Nil permits legacy ranking. A successful empty selection honors DN's private skips.
    func guestDJServerPicks(mode: GuestDJMode, current: Track, next: Track?, anchor: String?,
                            excluded: [String]) async throws -> [Track]? {
        guard let wire = mode.serverMode else { return nil }
        guard !offlineOnly, mode.allowsBoundary(current, next: next), validID(current.id) else { return [] }
        let scout = mode == .scout
        guard !scout || libraryAccess?.restricted == false else { return [] }
        let limit = mode == .bridge ? 3 : 1
        var seen = Set<String>()
        let excludes = Array(excluded.filter { seen.insert($0).inserted }.prefix(200))
        var body: Row = ["mode": wire, "current_track_id": current.id, "view": scout ? "server" : "mine",
                         "include_previews": false, "limit": limit, "exclude_track_ids": excludes]
        if mode == .freeze {
            guard validID(anchor ?? current.id) else { return [] }
            body["anchor_track_id"] = anchor ?? current.id
        }
        if mode == .bridge {
            guard let next, validID(next.id) else { return [] }
            body["next_track_id"] = next.id
        }
        var call = request("sound/dj/picks")
        call.httpMethod = "POST"
        call.setValue("application/json", forHTTPHeaderField: "Content-Type")
        call.httpBody = try JSONSerialization.data(withJSONObject: body)
        try Task.checkCancellation()
        let reply = try await client.fetch(call, 8_388_608)
        try Task.checkCancellation()
        if reply.status == 404 || reply.status == 405 { return nil }
        guard reply.status == 200, !offlineOnly,
              let result = try JSONSerialization.jsonObject(with: reply.data) as? Row,
              result.text("mode") == wire else { return [] }
        seen.insert(current.id)
        if let next { seen.insert(next.id) }
        if let anchor { seen.insert(anchor) }
        var picks = [Track]()
        for pick in result.rows("picks") {
            let row = pick.row("track")
            if scout {
                guard pick.text("kind") == "server_track", row.text("place") == "on_server",
                      libraryAccess?.restricted == false else { continue }
            } else {
                guard pick.text("kind") == "local", row.text("place") == "yours" else { continue }
            }
            guard let track = playableSoundTrack(row), seen.insert(track.id).inserted else { continue }
            picks.append(track)
            if picks.count == limit { break }
        }
        return picks
    }

    /// Resolves candidate tracks for an online Guest DJ mode using existing DN endpoints.
    /// Returns empty candidates with zero network calls when offline or `.offlineLocal`.
    func guestDJCandidates(for current: Track, mode: GuestDJMode) async throws -> GuestDJCandidates {
        guard mode.requiresNetwork, !offlineOnly else {
            return GuestDJCandidates()
        }

        let artistID = current.artistId ?? current.albumArtistId
        let artistPin: Pin? = artistID.flatMap { validID($0) ? Pin(.artist, $0, current.artistName, radioID: current.seed?.artist) : nil }

        switch mode {
        case .off, .offlineLocal, .bridge, .freeze, .scout:
            return GuestDJCandidates()

        case .twofer:
            let page = try await fetchArtistTracks(artistPin: artistPin, artistName: current.artistName, includeStats: false, limit: 30)
            return GuestDJCandidates(sameArtist: page.items)

        case .stretch:
            let matches = try await similar(current.id, limit: 25, allowMissing: true)
            return GuestDJCandidates(similar: matches)

        case .deepCuts:
            var pool = [Track]()
            var playCounts = [String: Int]()
            var recentIDs = Set<String>()
            let recentThreshold = Date().timeIntervalSince1970 - 7 * 24 * 60 * 60

            func absorb(_ page: TrackPage) {
                pool += page.items
                if let stats = page.playStats {
                    for (id, stat) in stats {
                        playCounts[id] = max(playCounts[id] ?? 0, stat.playCount)
                        if let last = stat.lastPlayed, last >= recentThreshold {
                            recentIDs.insert(id)
                        }
                    }
                }
            }

            if let artistPage = try? await fetchArtistTracks(artistPin: artistPin, artistName: current.artistName, includeStats: true, limit: 40) {
                absorb(artistPage)
            }
            if let genre = current.seed?.genre, !genre.isEmpty,
               let genrePage = try? await tracks(favorites: false, source: Pin(.genre, genre, genre), shuffle: true, limit: 40, includePlayStats: true) {
                absorb(genrePage)
            }
            try Task.checkCancellation()
            var seen = Set<String>()
            let unique = pool.filter { seen.insert($0.id).inserted }
            let lookupIDs = Array(unique.prefix(100))
            let ratingMap = (try? await ratings(lookupIDs)) ?? [:]
            return GuestDJCandidates(
                deepCuts: unique,
                playCounts: playCounts,
                ratings: ratingMap,
                recentlyPlayedIDs: recentIDs
            )

        case .artistMix:
            let artistPage = try? await fetchArtistTracks(artistPin: artistPin, artistName: current.artistName, includeStats: false, limit: 30)
            var relatedTracks = [Track]()
            if let artistPin,
               let related = try? await artistCollections(artistPin, section: .related, cursor: nil) {
                for pick in related.picks.prefix(3) {
                    try Task.checkCancellation()
                    if let page = try? await tracks(favorites: false, source: pick.pin, shuffle: true, limit: 15) {
                        relatedTracks += page.items
                    }
                }
            }
            if relatedTracks.isEmpty,
               let fallbackSimilar = try? await similar(current.id, limit: 25, allowMissing: true) {
                relatedTracks = fallbackSimilar
            }
            return GuestDJCandidates(
                sameArtist: artistPage?.items ?? [],
                relatedArtists: relatedTracks
            )
        }
    }

    private func fetchArtistTracks(artistPin: Pin?, artistName: String, includeStats: Bool, limit: Int) async throws -> TrackPage {
        if let artistPin {
            return try await tracks(favorites: false, source: artistPin, shuffle: true, limit: limit, includePlayStats: includeStats)
        }
        let trimmed = artistName.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return TrackPage(items: [], next: nil) }
        return try await tracks(favorites: false, term: trimmed, shuffle: true, limit: limit, includePlayStats: includeStats)
    }
}
