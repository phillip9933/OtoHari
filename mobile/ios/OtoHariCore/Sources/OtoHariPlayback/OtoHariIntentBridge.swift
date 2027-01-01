import Foundation
#if canImport(AVFoundation)
import AVFoundation
#endif
import OtoHariCore

/// Category hint for Siri / App Intents music search requests.
public enum OtoHariIntentMediaKind: String, Codable, CaseIterable, Sendable {
    case any
    case artist
    case album
    case playlist
}

/// Radio or Guest DJ selection for Siri / App Intents.
public enum OtoHariIntentMixMode: String, Codable, CaseIterable, Sendable {
    case trackRadio
    case twofer
    case stretch
    case deepCuts
    case artistMix
    case offlineLocal
    case off

    public var guestDJMode: GuestDJMode? {
        switch self {
        case .trackRadio: return nil
        case .twofer: return .twofer
        case .stretch: return .stretch
        case .deepCuts: return .deepCuts
        case .artistMix: return .artistMix
        case .offlineLocal: return .offlineLocal
        case .off: return .off
        }
    }
}

/// Sleep timer target for Siri / App Intents.
public enum OtoHariIntentSleepMode: String, Codable, CaseIterable, Sendable {
    case minutes
    case endOfSong
    case off
}

/// Play/pause verb for Siri / App Intents.
public enum OtoHariIntentPlaybackAction: String, Codable, CaseIterable, Sendable {
    case toggle
    case play
    case pause
}

/// Portable representation of an App Intent command routed to `LibraryPlayer`.
public enum OtoHariIntentCommand: Codable, Equatable, Sendable {
    case playPause(OtoHariIntentPlaybackAction = .toggle)
    case nextTrack
    case previousTrack
    case playMusic(query: String, kind: OtoHariIntentMediaKind = .any)
    case startRadioOrGuestDJ(mode: OtoHariIntentMixMode)
    case favoriteCurrentTrack(enabled: Bool? = nil)
    case rateCurrentTrack(stars: Int)
    case setSleepTimer(mode: OtoHariIntentSleepMode, minutes: Int? = nil)
    case setMusicPreset(name: String)

    /// Match the music picker exactly. Flat is a real preset and Off removes
    /// only the music layer, retaining output EQ and ReplayGain.
    package static var musicPresets: [String] { ["Off"] + SoundSettings.presets.map(\.name) }

    public func normalized() -> OtoHariIntentCommand {
        switch self {
        case .playPause, .nextTrack, .previousTrack, .startRadioOrGuestDJ, .favoriteCurrentTrack, .setMusicPreset:
            return self
        case .playMusic(let query, let kind):
            let trimmed = String(query.trimmingCharacters(in: .whitespacesAndNewlines).prefix(128))
            return .playMusic(query: trimmed, kind: kind)
        case .rateCurrentTrack(let stars):
            return .rateCurrentTrack(stars: min(5, max(0, stars)))
        case .setSleepTimer(let mode, let minutes):
            let clamped = minutes.map { min(240, max(1, $0)) }
            return .setSleepTimer(mode: mode, minutes: clamped)
        }
    }

    public var isValid: Bool {
        switch normalized() {
        case .setMusicPreset(let name):
            return Self.musicPresets.contains(name)
        case .playMusic(let query, _):
            return !query.isEmpty && query.rangeOfCharacter(from: .controlCharacters) == nil
        case .rateCurrentTrack(let stars):
            return (0...5).contains(stars)
        case .setSleepTimer(let mode, let minutes):
            if mode == .minutes, let minutes {
                return (1...240).contains(minutes)
            }
            return true
        default:
            return true
        }
    }

    public func encoded() throws -> Data {
        try JSONEncoder().encode(normalized())
    }

    public static func decode(from data: Data) throws -> OtoHariIntentCommand {
        try JSONDecoder().decode(OtoHariIntentCommand.self, from: data).normalized()
    }
}

/// Execution summary returned to App Intents and unit tests.
public struct OtoHariIntentOutcome: Equatable, Sendable {
    public let succeeded: Bool
    public let message: String

    public init(succeeded: Bool, message: String) {
        self.succeeded = succeeded
        self.message = message
    }
}

/// Cross-surface notification when a track's favorite or star rating changes.
public struct OtoHariTrackFeedbackEvent: Equatable, Sendable {
    public let trackID: String
    public let favorite: Bool?
    public let rating: Int?

    public init(trackID: String, favorite: Bool? = nil, rating: Int? = nil) {
        self.trackID = trackID
        self.favorite = favorite
        self.rating = rating
    }
}

@MainActor
public protocol OtoHariIntentExecutor: AnyObject {
    func executeIntentCommand(_ command: OtoHariIntentCommand) async -> OtoHariIntentOutcome
}

/// Routes App Intent commands to the active or restored `LibraryPlayer` and synchronizes feedback events.
@MainActor
public final class OtoHariIntentBridge {
    public static let shared = OtoHariIntentBridge()

    private weak var executor: (any OtoHariIntentExecutor)?
    public private(set) var pendingCommand: OtoHariIntentCommand?
    private var feedbackObservers: [(id: UUID, handler: @MainActor (OtoHariTrackFeedbackEvent) -> Void)] = []
    private var attachObservers: [(id: UUID, handler: @MainActor ((any OtoHariIntentExecutor)?) -> Void)] = []

    public init() {}

    public var isAttached: Bool { executor != nil }
    public var currentExecutor: (any OtoHariIntentExecutor)? { executor }

    public func attach(_ executor: any OtoHariIntentExecutor) {
        self.executor = executor
        let handlers = attachObservers.map(\.handler)
        for handler in handlers { handler(executor) }
    }

    public func detach(_ executor: any OtoHariIntentExecutor) {
        guard self.executor === executor else { return }
        self.executor = nil
        let handlers = attachObservers.map(\.handler)
        for handler in handlers { handler(nil) }
    }

    @discardableResult
    public func addAttachObserver(_ handler: @escaping @MainActor ((any OtoHariIntentExecutor)?) -> Void) -> UUID {
        let id = UUID()
        attachObservers.append((id, handler))
        if let executor { handler(executor) }
        return id
    }

    public func removeAttachObserver(_ id: UUID) {
        attachObservers.removeAll { $0.id == id }
    }

    public func publishFeedback(_ event: OtoHariTrackFeedbackEvent) {
        let handlers = feedbackObservers.map(\.handler)
        for handler in handlers { handler(event) }
    }

    @discardableResult
    public func addFeedbackObserver(_ handler: @escaping @MainActor (OtoHariTrackFeedbackEvent) -> Void) -> UUID {
        let id = UUID()
        feedbackObservers.append((id, handler))
        return id
    }

    public func removeFeedbackObserver(_ id: UUID) {
        feedbackObservers.removeAll { $0.id == id }
    }

    public func enqueue(_ command: OtoHariIntentCommand) {
        let normalized = command.normalized()
        guard normalized.isValid else { return }
        // A preference change must never be deferred to a later sign-in.
        if case .setMusicPreset = normalized { return }
        pendingCommand = normalized
    }

    public func clearPending() {
        pendingCommand = nil
    }

    @discardableResult
    public func drainPendingCommand() async -> OtoHariIntentOutcome? {
        guard let command = pendingCommand, let executor else { return nil }
        pendingCommand = nil
        return await executor.executeIntentCommand(command)
    }

    public func execute(_ command: OtoHariIntentCommand, waitForPlayer timeoutSeconds: Double = 2.0) async -> OtoHariIntentOutcome {
        let normalized = command.normalized()
        guard normalized.isValid else {
            return OtoHariIntentOutcome(succeeded: false, message: "That request couldn’t be understood.")
        }
        if let executor {
            return await executor.executeIntentCommand(normalized)
        }
        if timeoutSeconds > 0 {
            let steps = max(1, Int((timeoutSeconds / 0.05).rounded(.up)))
            for _ in 0..<steps {
                try? await Task.sleep(nanoseconds: 50_000_000)
                if Task.isCancelled {
                    return OtoHariIntentOutcome(succeeded: false, message: "Cancelled.")
                }
                if let executor {
                    return await executor.executeIntentCommand(normalized)
                }
            }
        }
        enqueue(normalized)
        return OtoHariIntentOutcome(succeeded: false, message: "Open OtoHari to connect your library.")
    }
}

#if canImport(AVFoundation)
@MainActor
extension LibraryPlayer: OtoHariIntentExecutor {
    public func executeIntentCommand(_ command: OtoHariIntentCommand) async -> OtoHariIntentOutcome {
        await awaitQueueRestore()
        switch command.normalized() {
        case .playPause(let action):
            return performIntentPlayPause(action)
        case .nextTrack:
            guard current != nil else {
                return OtoHariIntentOutcome(succeeded: false, message: "Nothing is currently queued in OtoHari.")
            }
            next()
            let title = current?.title ?? "next track"
            return OtoHariIntentOutcome(succeeded: true, message: "Skipped to \(title).")
        case .previousTrack:
            guard current != nil else {
                return OtoHariIntentOutcome(succeeded: false, message: "Nothing is currently queued in OtoHari.")
            }
            previous()
            let title = current?.title ?? "previous track"
            return OtoHariIntentOutcome(succeeded: true, message: "Playing \(title).")
        case .playMusic(let query, let kind):
            return await performIntentPlayMusic(query: query, kind: kind)
        case .startRadioOrGuestDJ(let mode):
            return await performIntentMix(mode: mode)
        case .favoriteCurrentTrack(let enabled):
            return await performIntentFavorite(enabled: enabled)
        case .rateCurrentTrack(let stars):
            return await performIntentRate(stars: stars)
        case .setSleepTimer(let mode, let minutes):
            return performIntentSleepTimer(mode: mode, minutes: minutes)
        case .setMusicPreset(let name):
            guard command.isValid else {
                return OtoHariIntentOutcome(succeeded: false, message: "Choose a built-in music preset or Off.")
            }
            guard !Task.isCancelled, preferences.hasListener, OtoHariIntentBridge.shared.currentExecutor === self else {
                return OtoHariIntentOutcome(succeeded: false, message: "Open OtoHari to connect your library.")
            }
            let target = name == "Off" ? nil : name
            if preferences.equalizer.music != target { setMusicPreset(target) }
            let message = usesExternalAudio
                ? "Music preset saved for local playback. \(name)."
                : (target == nil ? "Music preset turned off." : "Music preset set to \(name).")
            return OtoHariIntentOutcome(succeeded: true, message: message)
        }
    }

    private func performIntentPlayPause(_ action: OtoHariIntentPlaybackAction) -> OtoHariIntentOutcome {
        guard current != nil else {
            return OtoHariIntentOutcome(succeeded: false, message: "Nothing is currently queued in OtoHari.")
        }
        switch action {
        case .toggle: toggle()
        case .play: resume()
        case .pause: pause()
        }
        let title = current?.title ?? "your queue"
        return OtoHariIntentOutcome(succeeded: true, message: playing ? "Playing \(title)." : "Paused \(title).")
    }

    private func performIntentPlayMusic(query: String, kind: OtoHariIntentMediaKind) async -> OtoHariIntentOutcome {
        guard !query.isEmpty else {
            return OtoHariIntentOutcome(succeeded: false, message: "Tell OtoHari which artist, album, or playlist to play.")
        }
        if let session = activeSession, !session.offlineOnly, preferences.online {
            if let outcome = await playOnlineMatch(query: query, kind: kind, session: session) {
                return outcome
            }
        }
        if let store = downloads {
            await store.awaitInitialScan()
            if let outcome = await playOfflineMatch(query: query, kind: kind, store: store) {
                return outcome
            }
        }
        return OtoHariIntentOutcome(succeeded: false, message: "Couldn’t find \"\(query)\" in your library.")
    }

    private func playOnlineMatch(query: String, kind: OtoHariIntentMediaKind, session: DroppedNeedle.LibrarySession) async -> OtoHariIntentOutcome? {
        let layout = HomeLayout()
        do {
            let candidates: [Pick]
            let fallbackTracks: [Track]
            switch kind {
            case .playlist:
                let page = try await BrowseSource(.playlists, query: query).load(session, layout: layout, includeSmartPlaylists: true)
                candidates = page.picks
                fallbackTracks = []
            case .artist:
                let page = try await BrowseSource(.artists, query: query).load(session, layout: layout)
                candidates = page.picks
                fallbackTracks = []
            case .album:
                let page = try await BrowseSource(.albums, query: query).load(session, layout: layout)
                candidates = page.picks
                fallbackTracks = []
            case .any:
                async let librarySearch = BrowseSource(.all, query: query).load(session, layout: layout)
                async let playlistSearch = BrowseSource(.playlists, query: query).load(session, layout: layout, includeSmartPlaylists: true)
                let (mainPage, playlistPage) = try await (librarySearch, playlistSearch)
                candidates = mainPage.picks + playlistPage.picks
                fallbackTracks = mainPage.tracks
            }
            if let pick = Self.bestMatch(for: query, in: candidates) {
                let page = try await session.open(pick.pin)
                if !page.items.isEmpty {
                    let next = page.next.map {
                        QueueContinuation(cursor: $0, favorites: false, recent: false, source: pick.pin, extent: page.extent)
                    }
                    play(page.items, at: 0, session: session, next: next)
                    return OtoHariIntentOutcome(succeeded: true, message: "Playing \(pick.pin.title).")
                }
            }
            if !fallbackTracks.isEmpty {
                play(fallbackTracks, at: 0, session: session)
                return OtoHariIntentOutcome(succeeded: true, message: "Playing \(fallbackTracks[0].title).")
            }
        } catch {
            return nil
        }
        return nil
    }

    private func playOfflineMatch(query: String, kind: OtoHariIntentMediaKind, store: SavedMusic) async -> OtoHariIntentOutcome? {
        let library = store.downloadedLibrary
        guard let session = activeSession else { return nil }
        let block: LibraryBlock? = switch kind {
        case .any: nil
        case .artist: .artists
        case .album: .albums
        case .playlist: .playlists
        }
        guard let search = try? await DownloadSearch(library),
              let results = try? await search.results(query, scope: block) else { return nil }
        let order: [LibraryBlock] = block.map { [$0] } ?? [.artists, .albums, .playlists, .tracks]
        var picks = [Pick]()
        for group in order {
            if let content = results[group] {
                picks.append(contentsOf: content.picks)
            }
        }
        if let pick = Self.bestMatch(for: query, in: picks), !pick.tracks.isEmpty {
            play(pick.tracks, at: 0, session: session)
            return OtoHariIntentOutcome(succeeded: true, message: "Playing \(pick.pin.title).")
        }
        if kind == .any, let songs = results[.tracks]?.songs, !songs.isEmpty {
            play(songs, at: 0, session: session)
            return OtoHariIntentOutcome(succeeded: true, message: "Playing \(songs[0].title).")
        }
        return nil
    }

    private static func bestMatch(for query: String, in picks: [Pick]) -> Pick? {
        let needle = query.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if let exact = picks.first(where: { $0.pin.title.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() == needle }) {
            return exact
        }
        if let prefix = picks.first(where: { $0.pin.title.lowercased().hasPrefix(needle) }) {
            return prefix
        }
        return picks.first
    }

    private func performIntentMix(mode: OtoHariIntentMixMode) async -> OtoHariIntentOutcome {
        if let djMode = mode.guestDJMode {
            let offline = activeSession?.offlineOnly == true || !preferences.online
            if djMode.requiresNetwork && offline {
                return OtoHariIntentOutcome(
                    succeeded: false,
                    message: "Connect to your server to use \(djMode.title), or try Offline Picks."
                )
            }
            setGuestDJ(djMode)
            return OtoHariIntentOutcome(
                succeeded: true,
                message: djMode == .off ? "Queue Mix is off." : "Queue Mix is set to \(djMode.title)."
            )
        }
        guard let track = current, let pin = track.pin.libraryRadio else {
            return OtoHariIntentOutcome(succeeded: false, message: "Start playing a song first to launch Track Radio.")
        }
        guard let session = activeSession, !session.offlineOnly, preferences.online else {
            return OtoHariIntentOutcome(succeeded: false, message: "Track Radio needs an online connection.")
        }
        do {
            let tracks = try await session.openRadio(pin)
            guard !tracks.isEmpty else {
                return OtoHariIntentOutcome(succeeded: false, message: "No radio tracks were found for \(track.title).")
            }
            let combined = [track] + tracks.filter { $0.id != track.id }
            startStation(Station(radio: pin), tracks: combined, session: session, index: 0)
            return OtoHariIntentOutcome(succeeded: true, message: "Started Track Radio for \(track.title).")
        } catch {
            return OtoHariIntentOutcome(succeeded: false, message: "Couldn’t start Track Radio right now.")
        }
    }

    @discardableResult
    public func setCurrentFavorite(enabled: Bool?) async -> OtoHariIntentOutcome {
        guard let track = current else {
            return OtoHariIntentOutcome(succeeded: false, message: "No track is currently playing.")
        }
        let target: Bool
        if let enabled {
            target = enabled
        } else if let store = downloads, store.ready, let saved = store.feedback[track.id, .favorite] {
            target = saved.value != 1
        } else if let session = activeSession, !session.offlineOnly, preferences.online,
                  let status = try? await session.favoriteStatus(track) {
            target = !status
        } else {
            target = true
        }

        if let store = downloads, store.ready, store.keepsFeedback(track.id) {
            do {
                try await store.edit(track.id, .favorite, target ? 1 : 0)
                OtoHariIntentBridge.shared.publishFeedback(OtoHariTrackFeedbackEvent(trackID: track.id, favorite: target))
                return OtoHariIntentOutcome(succeeded: true, message: target ? "Favorited \(track.title)." : "Removed \(track.title) from favorites.")
            } catch {
                return OtoHariIntentOutcome(succeeded: false, message: "Couldn’t update favorite for \(track.title).")
            }
        }
        guard let session = activeSession, !session.offlineOnly, preferences.online else {
            return OtoHariIntentOutcome(succeeded: false, message: "Favoriting uncached tracks requires an online connection.")
        }
        do {
            let applied = try await session.favorite(track, enabled: target)
            OtoHariIntentBridge.shared.publishFeedback(OtoHariTrackFeedbackEvent(trackID: track.id, favorite: applied))
            return OtoHariIntentOutcome(succeeded: true, message: applied ? "Favorited \(track.title)." : "Removed \(track.title) from favorites.")
        } catch {
            return OtoHariIntentOutcome(succeeded: false, message: "Couldn’t update favorite for \(track.title).")
        }
    }

    private func performIntentFavorite(enabled: Bool?) async -> OtoHariIntentOutcome {
        await setCurrentFavorite(enabled: enabled)
    }

    @discardableResult
    public func rateCurrentTrack(stars: Int) async -> OtoHariIntentOutcome {
        guard let track = current else {
            return OtoHariIntentOutcome(succeeded: false, message: "No track is currently playing.")
        }
        let clamped = min(5, max(0, stars))
        if let store = downloads, store.ready, store.keepsFeedback(track.id) {
            do {
                try await store.edit(track.id, .rating, clamped)
                OtoHariIntentBridge.shared.publishFeedback(OtoHariTrackFeedbackEvent(trackID: track.id, rating: clamped))
                let msg = clamped == 0 ? "Cleared rating for \(track.title)." : "Rated \(track.title) \(clamped) \(clamped == 1 ? "star" : "stars")."
                return OtoHariIntentOutcome(succeeded: true, message: msg)
            } catch {
                return OtoHariIntentOutcome(succeeded: false, message: "Couldn’t save rating for \(track.title).")
            }
        }
        guard let session = activeSession, !session.offlineOnly, preferences.online else {
            return OtoHariIntentOutcome(succeeded: false, message: "Rating uncached tracks requires an online connection.")
        }
        do {
            let applied = try await session.rate(track, stars: clamped)
            OtoHariIntentBridge.shared.publishFeedback(OtoHariTrackFeedbackEvent(trackID: track.id, rating: applied))
            let msg = applied == 0 ? "Cleared rating for \(track.title)." : "Rated \(track.title) \(applied) \(applied == 1 ? "star" : "stars")."
            return OtoHariIntentOutcome(succeeded: true, message: msg)
        } catch {
            return OtoHariIntentOutcome(succeeded: false, message: "Couldn’t save rating for \(track.title).")
        }
    }

    private func performIntentRate(stars: Int) async -> OtoHariIntentOutcome {
        await rateCurrentTrack(stars: stars)
    }

    private func performIntentSleepTimer(mode: OtoHariIntentSleepMode, minutes: Int?) -> OtoHariIntentOutcome {
        switch mode {
        case .off:
            cancelSleep()
            return OtoHariIntentOutcome(succeeded: true, message: "Sleep timer cancelled.")
        case .endOfSong:
            setSleep(1, minutes: false, finish: false)
            return OtoHariIntentOutcome(succeeded: true, message: "Sleep timer set for the end of this track.")
        case .minutes:
            let count = min(240, max(1, minutes ?? 15))
            setSleep(count, minutes: true, finish: false)
            return OtoHariIntentOutcome(succeeded: true, message: "Sleep timer set for \(count) \(count == 1 ? "minute" : "minutes").")
        }
    }
}
#endif
