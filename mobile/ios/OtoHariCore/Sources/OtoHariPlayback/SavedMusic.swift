#if canImport(Combine) && canImport(CryptoKit)
import AVFoundation
import Combine
import Foundation
import OtoHariCore

@MainActor
public final class SavedMusic: ObservableObject {
    @Published public private(set) var songs: [SavedTrack] = []
    @Published public private(set) var ready = false
    @Published public private(set) var played: [String]?
    @Published public private(set) var current: Track?
    private var manualFailures = ManualDownloadFailures()
    @Published public private(set) var retryable = [Track]()
    public private(set) var lastManualFailures: Int?
    @Published public private(set) var remaining = 0
    @Published public private(set) var manual = false
    @Published public private(set) var earlierReview: EarlierDownloads?
    public let hasEarlierDownloads: Bool
    private var importing = false
    @Published public private(set) var unfinished = [Track]()
    @Published public private(set) var recoveryError = false
    @Published public private(set) var progress: Double = 0
    @Published public private(set) var message: String?
    @Published public private(set) var expired = false
    @Published public private(set) var index: DownloadIndex?
    @Published public private(set) var busy = false
    @Published public private(set) var feedback = FeedbackLedger()
    @Published public private(set) var feedbackUnreadable = false
    @Published public private(set) var feedbackUnauthorized = false
    @Published public private(set) var feedbackOffline = false
    @Published public private(set) var syncingFeedback = false
    @Published public private(set) var appliedFeedback = 0
    private var feedbackWorker: Task<Void, Never>?
    private var retryAfter = Date.distantPast
    private var closed = false
    public var online: Bool { network.online }
    public var offlineOnly: Bool { session.offlineOnly }
    private let network: PlaybackPreferences
    private let queued: () -> Set<String>
    private let inUse: () -> Set<String>
    private let cacheWriter: PlaybackCacheWriter
    private let ahead = QueueReadAhead()
    private var pauseUntil = Date.distantPast
    private var pauseKey: String { "downloadPause." + session.offlineScope }
    private var backgroundPolicy: ((Bool) -> Bool)?
    @Published public private(set) var scheduleUnavailable = false

    public func observeBackgroundPolicy(_ changed: @escaping (Bool) -> Bool) {
        backgroundPolicy = changed
        if ready { schedule() }
    }

    public func schedule() {
        guard !closed, let backgroundPolicy else { return }
        let enabled = !offlineOnly && index?.policy.scheduled == true
        scheduleUnavailable = !backgroundPolicy(enabled) && enabled
    }

    public func canRefreshInBackground() -> Bool {
        !closed && ready && !busy && !expired && !feedbackUnreadable && !offlineOnly &&
            index?.backgroundDue(now: Date().timeIntervalSince1970, pauseUntil: pauseUntil.timeIntervalSince1970,
                                 online: network.online, unmetered: !network.metered) == true
    }

    public func awaitInitialScan() async {
        if !ready { await pending?.value }
    }

    public func refreshInBackground(_ lists: [DeviceList], filters: [FilteredSection]) async {
        guard !Task.isCancelled, canRefreshInBackground() else { return }
        update(lists, filters: filters)
        guard let started = pending else { return }
        await withTaskCancellationHandler {
            await started.value
        } onCancel: {
            // Expiration cancels only the transfer owned by this task.
            started.cancel()
        }
    }
    private var pending: Task<Void, Never>?
    private var usesNetwork = false
    private var mixIndex: DownloadedMixIndex?
    private var coverIDs: [String: [String]]?
    private var local = [String: SavedTrack]() {
        didSet { mixIndex = nil; coverIDs = nil }
    }
    private let disk: OfflineLibrary
    private let session: DroppedNeedle.LibrarySession

    init?(session: DroppedNeedle.LibrarySession, network: PlaybackPreferences,
          inUse: @escaping () -> Set<String>, queued: @escaping () -> Set<String>) {
        self.inUse = inUse
        self.network = network
        self.queued = queued
        guard let root = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first else { return nil }
        self.session = session
        hasEarlierDownloads = FileManager.default.fileExists(atPath: root.appendingPathComponent("DNOffline").path)
        disk = OfflineLibrary(directory: root.appendingPathComponent("music-" + session.offlineScope))
        cacheWriter = PlaybackCacheWriter(disk: disk, session: session)
        pauseUntil = UserDefaults.standard.object(forKey: pauseKey) as? Date ?? .distantPast
        pending = Task {
            await disk.discardPartial()
            do { feedback = try await disk.loadFeedback() }
            catch { feedbackUnreadable = true }
            index = try? await disk.loadIndex()
            if index == nil { message = "Automatic download settings couldn’t be read." }
            await refresh()
            schedule()
        }
    }

    func capture(_ song: Track) -> PlaybackCapture? {
        guard let policy = index?.policy else { return nil }
        return cacheWriter.capture(song, policy: policy, allowed: { [weak self] in
            guard let self, let index, !closed, ready, !busy, !expired, !feedbackUnreadable, !recoveryError, local[song.id] == nil,
                  !index.excluded.contains(song.id), !unfinished.contains(where: { $0.id == song.id }) else { return false }
            return index.policy.cachePlayback && allowed(index.policy)
        }, protected: { [weak self] in
            self?.protectedCacheIDs ?? []
        }, update: { [weak self] saved in
            self?.publishCache(saved)
        })
    }

    private func publishCache(_ saved: [SavedTrack]) {
        guard !closed else { return }
        local = Dictionary(uniqueKeysWithValues: saved.map { ($0.track.id, $0) })
        songs = saved
        played?.removeAll { self.local[$0] == nil }
    }

    func stopAhead() { ahead.stop() }

    func willReadAhead(_ song: Track) -> Bool {
        guard let index, index.policy.readsAhead, let profile = network.aheadProfile(index.policy) else { return false }
        return (aheadRoom(song, nearer: [], profile: profile) ?? 0) > 0
    }

    private func aheadRoom(_ song: Track, nearer: Set<String>, profile: AheadProfile) -> Int64? {
        guard let index, ready, !busy, !expired, !closed, !feedbackUnreadable, !recoveryError,
              network.aheadProfile(index.policy) == profile, !session.offlineOnly, song.hasDownloadID,
              local[song.id] == nil, !index.excluded.contains(song.id),
              !unfinished.contains(where: { $0.id == song.id }) else { return nil }
        return protectedCacheIDs.union(nearer).reduce(index.policy.cacheBytes) { bytes, id in
            guard let row = local[id], row.cached else { return bytes }
            return bytes - row.bytes
        }
    }

    func followQueue(_ queue: [Track], current: Int, repeatMode: Int, sleepTracks: Int) {
        guard !closed, !busy, let index, let profile = network.aheadProfile(index.policy) else {
            ahead.stop()
            return
        }
        ahead.follow(queue, index: current, repeatMode: repeatMode, sleepTracks: sleepTracks, profile: profile,
                     room: { [weak self] song, nearer in
            self?.aheadRoom(song, nearer: nearer, profile: profile)
        }, fetch: { [disk, session] song, room in
            try await disk.upcomingAudio(session: session, track: song, profile: profile, room: room,
                opusSupported: AVURLAsset.isPlayableExtendedMIMEType("audio/ogg; codecs=\"opus\""))
        }, save: { [weak self] song, audio, nearer in
            guard let self else { return }
            await self.cacheWriter.installAhead(audio, song: song, profile: profile,
                protected: self.protectedCacheIDs.union(nearer), allowed: { [weak self] in
                    (self?.aheadRoom(song, nearer: nearer, profile: profile) ?? 0) >= audio.bytes
                }, update: { [weak self] in self?.publishCache($0) })
        })
    }

    func touchCached(_ id: String) {
        guard let song = local[id], song.cached else { return }
        Task { [disk] in try? await disk.touchCache(song) }
    }

    private var protectedCacheIDs: Set<String> {
        inUse().union(feedback.outstanding.map { $0.id })
    }

    public func clearPlaybackCache() {
        guard !busy else { return }
        ahead.clear()
        cacheWriter.invalidate()
        runBatch(network: false) { [self] in
            let cleared = try await disk.trimCache(limit: 0, protected: protectedCacheIDs)
            return cleared ? "Playback cache cleared." : "Kept songs in use or waiting to sync edits."
        }
    }

    public func keepsFeedback(_ id: String) -> Bool {
        local[id] != nil || [FeedbackField.favorite, .rating].contains { field in
            guard let edit = feedback[id, field] else { return false }
            return edit.state != .confirmed
        }
    }

    private func update(_ transform: @Sendable (FeedbackLedger) throws -> FeedbackLedger) async throws {
        guard !closed else { throw CancellationError() }
        let next = try await disk.updateFeedback(transform)
        if !closed, next.generation > feedback.generation { feedback = next }
    }

    public func observe(_ id: String, _ field: FeedbackField, _ value: Int, before: SongEdit?) async throws {
        if local[id] != nil { try await update { try $0.observed(id, field, value, before: before) } }
    }

    public func edit(_ id: String, _ field: FeedbackField, _ value: Int) async throws {
        guard keepsFeedback(id) else { throw DNError.invalidResponse }
        try await update { try $0.editing(id, field, value) }
        syncFeedback()
    }

    public func syncFeedback(manual: Bool = false, only: String? = nil) {
        guard !closed, ready, feedbackWorker == nil else { return }
        guard online else {
            if manual { feedbackOffline = true }
            return
        }
        if feedbackOffline { feedbackOffline = false }
        guard manual || (!feedbackUnauthorized && Date() >= retryAfter) else { return }
        let batch = feedback.batch(manual: manual).filter { only == nil || $0.id == only }
        guard !batch.isEmpty else { return }
        syncingFeedback = true
        feedbackUnauthorized = false
        feedbackWorker = Task {
            var changed = false
            defer {
                feedbackWorker = nil
                syncingFeedback = false
                if changed { appliedFeedback += 1 }
            }
            do {
                for edit in batch {
                    try Task.checkCancellation()
                    guard online else { break }
                    guard feedback[edit.id, edit.field] == edit else { continue }
                    let accepted = try await session.sendEdit(edit)
                    try Task.checkCancellation()
                    try await update { try $0.settled(edit, accepted: accepted) }
                    if accepted, feedback[edit.id, edit.field]?.revision == edit.revision { changed = true }
                }
                retryAfter = .distantPast
            } catch DNError.signedOut { feedbackUnauthorized = true }
            catch { retryAfter = Date().addingTimeInterval(60) }
        }
    }

    private func refresh() async {
        songs = await disk.scan()
        do { played = try await disk.loadPlayed(songs) }
        catch { played = [] }
        local = Dictionary(uniqueKeysWithValues: songs.map { ($0.track.id, $0) })
        do {
            unfinished = try await disk.manualQueue(completed: Set(local.keys))
            retryable = manualFailures.remaining(unfinished)
            recoveryError = false
        } catch {
            unfinished = []
            retryable = []
            recoveryError = true
        }
        manual = false
        ready = true
        current = nil
        remaining = 0
        pending = nil
        busy = false
    }

    @Published public private(set) var matchRevision = 0

    public func rememberMatches(_ list: DeviceList, songs: [Track]) async {
        do {
            try await disk.rememberMatches(list, songs: songs)
            matchRevision += 1
        } catch { /* A failed snapshot does not invalidate the previous results. */ }
    }

    public func matches(_ list: DeviceList) async -> [String] { await disk.matches(list) }
    public func selection(_ rows: [Track], at: Int?) -> QuickSelection? {
        QuickSelection.fromDownloads(rows, at: at) { local[$0]?.track }
    }

    public func downloaded(ids: [String]) -> [Track] { ids.compactMap { local[$0]?.track } }

    public func downloaded(_ mix: LibraryMix) -> [Track] {
        let previous = mix.downloaded(from: { local[$0]?.track })
        if !previous.isEmpty { return previous }
        if mixIndex == nil { mixIndex = DownloadedMixIndex(local.values.map { $0.track }) }
        return downloaded(ids: mixIndex?.matches(mix) ?? [])
    }

    func playable(_ id: String) -> SavedTrack? {
        guard let song = local[id], FileManager.default.fileExists(atPath: song.file.path) else { return nil }
        return song
    }

    // Observe completed downloads only. The player cancels this task on track change.
    func upcomingWaveformFile(_ id: String) async -> URL? {
        if let file = playable(id)?.file { return file }
        for await saved in $songs.values {
            guard !Task.isCancelled, !closed else { break }
            if let song = saved.first(where: { $0.track.id == id }),
               FileManager.default.fileExists(atPath: song.file.path) { return song.file }
        }
        return nil
    }

    func waveform(_ id: String, file: URL) async -> [Float]? {
        guard let song = local[id], song.file == file else { return nil }
        return await disk.savedWaveform(song)
    }

    private func prepareWaveform(_ song: SavedTrack) async throws {
        guard index?.policy.waveforms == true, song.bytes <= 128 * 1024 * 1024,
              let duration = song.track.durationSeconds, duration > 0, duration <= 3600 else { return }
        try Task.checkCancellation()
        let peaks = await EdgeReader().waveform(AVURLAsset(url: song.file), duration: duration)
        try Task.checkCancellation()
        if !peaks.isEmpty { try? await disk.saveWaveform(peaks, for: song) }
    }

    public func refreshLyrics(_ track: Track) async throws -> [LyricLine] {
        guard !offlineOnly, !closed else { throw DNError.invalidResponse }
        let saved = local[track.id]
        let lines = try await session.lyrics(track, refresh: true)
        try Task.checkCancellation()
        if let saved, !closed, local[track.id]?.file == saved.file {
            if lines.isEmpty { try? await disk.removeLyrics(saved) }
            else { try? await disk.saveLyrics(lines, for: saved) }
        }
        return lines
    }

    public func lyrics(_ track: Track) async -> [LyricLine]? {
        guard let song = local[track.id] else { return nil }
        return await disk.savedLyrics(song)
    }

    public func cover(_ track: Track) async -> Data? {
        guard !Task.isCancelled, !closed else { return nil }
        if let saved = local[track.id], let data = await disk.savedCover(saved),
           !closed, local[track.id] == saved { return data }
        return await cover(track.albumId)
    }

    public func cover(_ albumId: String) async -> Data? {
        guard !albumId.isEmpty, !Task.isCancelled, !closed else { return nil }
        // Index once per download revision, rather than scanning every file per queue row.
        if coverIDs == nil { coverIDs = Dictionary(grouping: local.keys) { local[$0]?.track.albumId ?? "" } }
        for id in coverIDs?[albumId] ?? [] {
            guard !Task.isCancelled, !closed else { return nil }
            guard let song = local[id], song.track.albumId == albumId else { continue }
            if let data = await disk.savedCover(song), !closed, local[id] == song { return data }
        }
        return nil
    }

    private func companions(_ song: SavedTrack) async throws {
        var linked = false
        if !song.track.albumId.isEmpty {
            for other in local.values where other != song && other.track.artworkKey == song.track.artworkKey {
                if await disk.shareCover(from: other, to: song) { linked = true; break }
            }
        }
        if !linked {
            try Task.checkCancellation()
            do {
                if let data = try await session.cover(song.track, cache: false) { try? await disk.saveCover(data, for: song) }
            } catch DNError.signedOut { throw DNError.signedOut }
            catch { /* Missing artwork does not invalidate the saved audio. */ }
        }
        try Task.checkCancellation()
        do {
            let lines = try await session.lyrics(song.track, cache: false)
            if !lines.isEmpty { try? await disk.saveLyrics(lines, for: song) }
        } catch DNError.signedOut { throw DNError.signedOut }
        catch { /* The track may have no lyrics. */ }
    }

    private func persist(_ value: DownloadIndex) async throws {
        try await disk.saveIndex(value)
        let previous = index?.policy
        index = value
        if previous != value.policy { schedule() }
    }

    private func runBatch(network: Bool = true, _ action: @escaping @MainActor () async throws -> String?) {
        guard !closed, ready, pending == nil else { return }
        message = nil
        ahead.stop()
        busy = true
        usesNetwork = network
        pending = Task {
            await cacheWriter.settle()
            do {
                try Task.checkCancellation()
                message = try await action()
            }
            catch DNError.signedOut { expired = true }
            catch DNError.denied { message = "Downloads aren’t allowed for this account." }
            catch is SmartLimit { message = "Collection too large. Choose fewer songs." }
            catch { message = "Couldn’t update downloads. Check storage, collections and connection." }
            if Task.isCancelled { message = manual ? "Paused. Resume from Downloads." : "Download cancelled." }
            await refresh()
        }
    }

    private enum Transfer {
        case done, full, failed
        var message: String? {
            switch self {
            case .done: return nil
            case .full: return "Automatic download limit reached."
            case .failed: return "Some songs couldn’t be saved. Check storage and connection, then retry."
            }
        }
    }

    private func transfer(_ batch: [Track], budget: Int64? = nil) async throws -> Transfer {
        var left = budget
        var failures = 0
        for (offset, song) in batch.enumerated() {
            try Task.checkCancellation()
            if let left, left <= 0 { return .full }
            remaining = batch.count - offset
            progress = 0
            current = song
            do {
                let saved = try await disk.download(session: session, track: song, automaticBudget: left,
                                                    unmetered: left != nil && index?.policy.unmetered == true,
                                                    quality: index?.policy.quality ?? StreamQuality(),
                                                    opusSupported: AVURLAsset.isPlayableExtendedMIMEType("audio/ogg; codecs=\"opus\"")) { [weak self] fraction in
                    Task { @MainActor in
                        if self?.current?.id == song.id { self?.progress = fraction }
                    }
                }
                if let budget = left { left = budget - saved.bytes }
                local[song.id] = saved
                songs.append(saved)
                if index?.policy.completeDownloads != false {
                    try await companions(saved)
                    try await prepareWaveform(saved)
                }
            } catch DNError.signedOut { throw DNError.signedOut }
            catch DNError.denied { throw DNError.denied }
            catch is DownloadLimit { return .full }
            catch {
                try Task.checkCancellation()
                failures += 1
                if budget == nil {
                    manualFailures.record(song)
                    lastManualFailures = failures
                }
                if failures >= 3 { break }
            }
        }
        return failures == 0 ? .done : .failed
    }

    public func refreshPlayed() {
        runBatch { [self] in
            let saved = local
            let groups = LibraryDetails.batches(songs.map(\.track))
            var times = [String: Double]()
            do {
                for (i, group) in groups.enumerated() {
                    message = "Checking recent plays · \(i + 1) of \(groups.count)"
                    times.merge(try await group.played(session)) { first, _ in first }
                }
            } catch is HistoryUnavailable {
                return "DN didn’t return complete play history. Saved order unchanged."
            }
            let count = try await disk.savePlayed(saved, times: times)
            return count == 0 ? "No recent plays for these downloads." : "Saved recent plays for \(count) songs."
        }
    }

    public func clearPlayed() {
        runBatch(network: false) { [self] in
            try await disk.clearPlayed()
            return "Cleared recent plays on this device."
        }
    }

    public func refreshDetails() {
        runBatch { [self] in
            let saved = local
            var checked = 0, matched = 0, changed = 0
            for group in LibraryDetails.batches(songs.map(\.track)) {
                message = "Refreshing song details · \(checked) of \(saved.count)"
                let updates = try await group.resolve(session)
                for (id, track) in updates {
                    try Task.checkCancellation()
                    guard let song = saved[id], song.track != track else { continue }
                    try await disk.refreshDetails(song, updated: track)
                    changed += 1
                }
                matched += updates.count
                checked += group.tracks.count
            }
            return "Song details updated for \(changed) of \(checked)." +
                (checked > matched ? " No exact match for \(checked - matched)." : "")
        }
    }

    public func refreshMarks() {
        runBatch { [self] in
            let before = feedback
            let tracks = songs.map { $0.track }
            let favorites = try await session.favoriteIDs()
            let ratings = try await session.ratings(tracks)
            try Task.checkCancellation()
            try await update { try $0.refreshed(before: before, ratings: ratings, favorites: favorites) }
            return "Favorites and ratings updated."
        }
    }

    public func discardUnfinished() {
        runBatch(network: false) { [self] in
            try await disk.discardManualQueue()
            return "Unfinished list cleared. Saved songs were kept."
        }
    }

    public func earlierRules(_ filters: [FilteredSection]) async throws -> EarlierDownloadRules? {
        guard !closed, online, !offlineOnly else { throw DNError.invalidResponse }
        let owner = try await session.earlierDownloadScope()
        return try await disk.earlierRules(owner: owner, filters: filters)
    }

    public func cancelReview() { earlierReview = nil }

    public func checkEarlier(_ confirmed: EarlierDownloads? = nil, includePending: Bool = false) {
        runBatch { [self] in
            importing = true
            defer { importing = false }
            earlierReview = nil
            guard let index else { return "Check automatic download settings first." }
            let owner = try await session.earlierDownloadScope()
            let plan = try await disk.inspectEarlier(owner: owner, excluded: index.excluded.union(local.keys),
                                                     queued: Set(unfinished.map { $0.id }))
            try Task.checkCancellation()
            if plan.count == 0 && plan.pending == 0 {
                if plan.queueUnavailable { return "Couldn’t read earlier unfinished downloads. The earlier queue is unchanged." }
                return plan.skipped == 0 ? "No earlier downloads to import for this listener."
                    : "No new downloads. Couldn’t read \(plan.skipped) earlier files."
            }
            guard plan == confirmed else {
                earlierReview = plan
                return confirmed == nil ? nil : "Downloads changed. Review the new selection."
            }
            try await disk.importEarlier(plan, includePending: includePending) { [weak self] track, left in
                Task { @MainActor in
                    guard let self, self.importing else { return }
                    self.current = track
                    self.remaining = left
                    self.progress = Double(plan.count - left) / Double(plan.count)
                }
            }
            let summary = plan.count == 1 ? "Imported 1 download." : "Imported \(plan.count) downloads."
            if includePending && plan.pending > 0 {
                let added = plan.pending == 1 ? "1 paused download" : "\(plan.pending) paused downloads"
                let imported = plan.count > 0 ? summary + " " : ""
                return "\(imported)Added \(added). Choose Resume in Downloads to start."
            }
            return "\(summary) Earlier copies were kept."
        }
    }

    public func savePagedAlbum(_ album: Pin, loaded: [Track]) {
        runBatch { [self] in
            guard !offlineOnly else { return "Turn off offline mode to download." }
            message = "Checking all album tracks…"
            let songs: [Track]
            do { songs = try await session.albumDownloadTracks(album, loaded: loaded) }
            catch is PlaylistChanged { return "This album changed. Reopen it before downloading." }
            try Task.checkCancellation()
            message = nil
            return try await saveManual(songs)
        }
    }

    public func save(_ tracks: [Track]) {
        let network = tracks.contains { local[$0.id] == nil }
        runBatch(network: network) { [self] in try await saveManual(tracks) }
    }

    private func saveManual(_ tracks: [Track]) async throws -> String? {
        let requested = Set(tracks.map(\.id))
        let available = requested.isSubset(of: local.keys)
        guard available || !offlineOnly else { return "Turn off offline mode to download." }
        for row in songs where row.cached && requested.contains(row.track.id) {
            try Task.checkCancellation()
            try await disk.makeManual(row)
        }
        if available { return "Available offline." }
        var seen = Set(local.keys)
        let batch = tracks.filter { seen.insert($0.id).inserted }
        // Older paused requests join the recovery list, never this network operation.
        manual = (try? await disk.manualQueue(completed: Set(local.keys), adding: batch)) != nil
        try Task.checkCancellation()
        manualFailures.begin()
        lastManualFailures = 0
        let result = try await transfer(batch)
        if var latest = index, !latest.excluded.isDisjoint(with: local.keys) {
            latest.excluded.subtract(local.keys)
            try await persist(latest)
        }
        if result == .failed && manual { return "Some songs couldn’t be saved. Resume from Downloads." }
        return result.message
    }

    public func selectedCopies(_ tracks: [Track], for owner: DroppedNeedle.LibrarySession) -> SavedCopyBatch? {
        guard !closed, session.offlineScope == owner.offlineScope else { return nil }
        return SavedCopyBatch(tracks, local: local)
    }

    // Acquire the worker once. Recheck all files after any in-flight cache writes finish.
    public func editCopies(_ batch: SavedCopyBatch, keep: Bool) -> Bool {
        guard !closed, ready, pending == nil, !busy, batch.current(in: local),
              keep ? batch.canKeep : index != nil else { return false }
        runBatch(network: false) { [self] in
            guard batch.current(in: local) else { return "Downloads changed. Select the songs again." }
            if !keep {
                guard var latest = index else { throw DNError.invalidResponse }
                latest.excluded.formUnion(batch.files.map { $0.track.id })
                try await persist(latest)
            }
            for song in batch.files {
                try Task.checkCancellation()
                if !keep { try await disk.remove(song) }
                else if song.automatic || song.cached { try await disk.makeManual(song) }
            }
            return keep ? "Saved as manual downloads." : "Removed from this device."
        }
        return true
    }

    public func keep(_ song: SavedTrack) {
        runBatch(network: false) { [self] in
            guard local[song.track.id] == song else { throw DNError.invalidResponse }
            try await disk.makeManual(song)
            return "Saved as a manual download."
        }
    }

    public func remove(_ song: SavedTrack) {
        runBatch(network: false) { [self] in
            guard local[song.track.id] == song else { throw DNError.invalidResponse }
            if var latest = index {
                latest.excluded.insert(song.track.id)
                try await persist(latest)
            }
            try await disk.remove(song)
            return nil
        }
    }

    private func allowed(_ policy: DownloadPolicy) -> Bool {
        network.online && (!policy.unmetered || !network.metered)
    }

    public func syncIfDue(_ lists: [DeviceList], filters: [FilteredSection]) {
        guard !session.offlineOnly, let index,
              index.due(now: Date().timeIntervalSince1970, pauseUntil: pauseUntil.timeIntervalSince1970) else { return }
        if index.policy.sources.isEmpty {
            if !songs.contains(where: \.automatic) { return }
        } else if !allowed(index.policy) { return }
        update(lists, filters: filters)
    }

    // Playback-only changes must leave the collection membership and refresh time intact.
    public func changePlaybackCache(_ change: @escaping @MainActor (inout DownloadPolicy) -> Void) {
        runBatch(network: false) { [self] in
            guard var updated = index else { throw DNError.invalidResponse }
            let previous = updated.policy
            var changed = previous
            change(&changed)
            updated.policy.cacheMiB = changed.cacheMiB
            updated.policy.cachePlayback = changed.cachePlayback
            updated.policy.aheadWifi = changed.aheadWifi
            updated.policy.aheadCellular = changed.aheadCellular
            guard updated.policy.valid else { throw DNError.invalidResponse }
            if updated.policy != previous { try await persistPolicy(updated, previous: previous) }
            return nil
        }
    }

    private func persistPolicy(_ old: DownloadIndex, previous: DownloadPolicy) async throws {
        cacheWriter.invalidate()
        try await persist(old)
        if old.policy.cacheBytes < previous.cacheBytes {
            try await disk.trimCache(limit: old.policy.cacheBytes, protected: protectedCacheIDs)
            songs = await disk.scan()
            local = Dictionary(uniqueKeysWithValues: songs.map { ($0.track.id, $0) })
        }
    }

    public func update(_ lists: [DeviceList], filters: [FilteredSection], next: DownloadPolicy? = nil,
                       earlier: EarlierDownloadRules? = nil) {
        runBatch { [self] in
            guard let original = index else { throw DNError.invalidResponse }
            var old = next.map { original.editing($0) } ?? original
            if let earlier {
                guard next != nil, try await earlierRules(filters) == earlier else {
                    return "Earlier settings changed. Review them again before saving."
                }
                old = earlier.applying(old, downloaded: Set(local.keys))
            }
            try Task.checkCancellation()
            if next != nil { try await persistPolicy(old, previous: original.policy) }
            try Task.checkCancellation()
            UserDefaults.standard.removeObject(forKey: pauseKey)
            pauseUntil = Date().addingTimeInterval(300)
            if !old.policy.sources.isEmpty && !allowed(old.policy) {
                return old.policy.unmetered ? "Waiting for an unmetered connection." : "Waiting for a connection."
            }
            let plan = try await session.downloadPlan(old, lists: lists, filters: filters)
            try Task.checkCancellation()
            let protected = queued().union(feedback.outstanding.map { $0.id })
            let batch = DownloadBatch(plan, saved: songs, queued: protected)
            try await persist(plan.index)
            var available = batch.remaining
            for song in batch.obsolete {
                try Task.checkCancellation()
                if queued().contains(song.track.id) || feedback.outstanding.contains(where: { $0.id == song.track.id }) {
                    available = max(0, available - song.bytes)
                    continue
                }
                try await disk.removeAutomatic(song)
                local.removeValue(forKey: song.track.id)
            }
            for song in batch.promotions {
                try Task.checkCancellation()
                try await disk.promoteCache(song)
            }
            let result = try await transfer(batch.missing, budget: available)
            try Task.checkCancellation()
            if result != .failed {
                var latest = plan.index
                latest.refreshed = Date().timeIntervalSince1970
                try await persist(latest)
            }
            if let message = result.message { return message }
            if plan.incomplete { return "Some sources are unavailable. Existing downloads were kept." }
            if batch.limited { return Transfer.full.message }
            if old.policy.sources.isEmpty { return "Automatic downloads off. Queued songs are kept until a later update." }
            return "Automatic downloads updated."
        }
    }

    func networkPolicyChanged() {
        if ready { schedule() }
        if session.offlineOnly {
            ahead.stop()
            cacheWriter.invalidate()
            if busy && usesNetwork { pending?.cancel() }
        } else {
            retryAfter = .distantPast
            syncFeedback()
        }
    }

    public func cancel() {
        if manual || importing { pending?.cancel(); return }
        pauseUntil = Date().addingTimeInterval(DownloadIndex.refreshInterval)
        UserDefaults.standard.set(pauseUntil, forKey: pauseKey)
        pending?.cancel()
    }

    func close(forget: Bool) {
        if forget {
            _ = backgroundPolicy?(false)
            UserDefaults.standard.removeObject(forKey: pauseKey)
        }
        backgroundPolicy = nil
        closed = true
        ahead.stop()
        cacheWriter.invalidate()
        feedbackWorker?.cancel()
        pending?.cancel()
        if forget { Task { [disk] in try? await disk.clear() } }
    }
}
#endif
