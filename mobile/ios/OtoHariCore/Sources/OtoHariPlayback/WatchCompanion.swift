import Foundation

/// Compact queue entry synced to the Apple Watch companion over WatchConnectivity.
public struct WatchQueueItem: Identifiable, Codable, Equatable, Sendable {
    public let id: String
    public let index: Int
    public let title: String
    public let artist: String
    public let isCurrent: Bool

    public init(
        id: String,
        index: Int,
        title: String,
        artist: String,
        isCurrent: Bool = false
    ) {
        self.id = String(id.prefix(128))
        self.index = max(0, index)
        self.title = String(title.prefix(200))
        self.artist = String(artist.prefix(200))
        self.isCurrent = isCurrent
    }
}

/// Portable playback & queue snapshot synced between iPhone and Apple Watch.
public struct WatchPlaybackSnapshot: Codable, Equatable, Sendable {
    public static let maxQueueItems = 25

    public let trackID: String
    public let title: String
    public let artist: String
    public let album: String
    public let isPlaying: Bool
    public let position: Double
    public let duration: Double
    public let isFavorite: Bool
    public let rating: Int
    public let guestDJMode: String
    public let canPrevious: Bool
    public let canNext: Bool
    public let queue: [WatchQueueItem]
    public let updatedAt: Date

    public static let empty = WatchPlaybackSnapshot()

    private enum CodingKeys: String, CodingKey {
        case trackID, title, artist, album, isPlaying, position, duration
        case isFavorite, rating, guestDJMode, canPrevious, canNext, queue, updatedAt
    }

    public init(
        trackID: String = "",
        title: String = "",
        artist: String = "",
        album: String = "",
        isPlaying: Bool = false,
        position: Double = 0,
        duration: Double = 0,
        isFavorite: Bool = false,
        rating: Int = 0,
        guestDJMode: String = "off",
        canPrevious: Bool = false,
        canNext: Bool = false,
        queue: [WatchQueueItem] = [],
        updatedAt: Date = Date()
    ) {
        self.trackID = String(trackID.prefix(128))
        self.title = String(title.prefix(200))
        self.artist = String(artist.prefix(200))
        self.album = String(album.prefix(200))
        self.isPlaying = isPlaying
        self.position = position.isFinite ? max(0, position) : 0
        self.duration = duration.isFinite ? max(0, duration) : 0
        self.isFavorite = isFavorite
        self.rating = Self.clampRating(rating)
        let trimmedDJ = guestDJMode.trimmingCharacters(in: .whitespacesAndNewlines)
        self.guestDJMode = trimmedDJ.isEmpty ? "off" : String(trimmedDJ.prefix(32))
        self.canPrevious = canPrevious
        self.canNext = canNext
        self.queue = Self.truncateQueue(queue)
        self.updatedAt = updatedAt
    }

    public init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        let trackID = try container.decodeIfPresent(String.self, forKey: .trackID) ?? ""
        let title = try container.decodeIfPresent(String.self, forKey: .title) ?? ""
        let artist = try container.decodeIfPresent(String.self, forKey: .artist) ?? ""
        let album = try container.decodeIfPresent(String.self, forKey: .album) ?? ""
        let isPlaying = try container.decodeIfPresent(Bool.self, forKey: .isPlaying) ?? false
        let position = try container.decodeIfPresent(Double.self, forKey: .position) ?? 0
        let duration = try container.decodeIfPresent(Double.self, forKey: .duration) ?? 0
        let isFavorite = try container.decodeIfPresent(Bool.self, forKey: .isFavorite) ?? false
        let rating = try container.decodeIfPresent(Int.self, forKey: .rating) ?? 0
        let guestDJMode = try container.decodeIfPresent(String.self, forKey: .guestDJMode) ?? "off"
        let canPrevious = try container.decodeIfPresent(Bool.self, forKey: .canPrevious) ?? false
        let canNext = try container.decodeIfPresent(Bool.self, forKey: .canNext) ?? false
        let queue = try container.decodeIfPresent([WatchQueueItem].self, forKey: .queue) ?? []
        let updatedAt = try container.decodeIfPresent(Date.self, forKey: .updatedAt) ?? Date()

        self.init(
            trackID: trackID,
            title: title,
            artist: artist,
            album: album,
            isPlaying: isPlaying,
            position: position,
            duration: duration,
            isFavorite: isFavorite,
            rating: rating,
            guestDJMode: guestDJMode,
            canPrevious: canPrevious,
            canNext: canNext,
            queue: queue,
            updatedAt: updatedAt
        )
    }

    public var hasTrack: Bool {
        !trackID.isEmpty || !title.isEmpty
    }

    public static func clampRating(_ rating: Int) -> Int {
        min(5, max(0, rating))
    }

    public static func truncateQueue(_ items: [WatchQueueItem], maxCount: Int = maxQueueItems) -> [WatchQueueItem] {
        guard maxCount > 0 else { return [] }
        if items.count <= maxCount { return items }
        return Array(items.prefix(maxCount))
    }

    public func projectedPosition(at date: Date = Date()) -> Double {
        let base = duration > 0 ? min(position, duration) : position
        guard isPlaying else { return max(0, base) }
        let elapsed = max(0, date.timeIntervalSince(updatedAt))
        let advanced = base + elapsed
        return duration > 0 ? min(duration, advanced) : advanced
    }

    public func progress(at date: Date = Date()) -> Double {
        guard duration > 0 else { return 0 }
        return min(1, max(0, projectedPosition(at: date) / duration))
    }

    /// Compares playback/queue state while ignoring `updatedAt` timestamps and sub-second jitter.
    func isEquivalentState(to other: WatchPlaybackSnapshot) -> Bool {
        trackID == other.trackID
            && title == other.title
            && artist == other.artist
            && album == other.album
            && isPlaying == other.isPlaying
            && isFavorite == other.isFavorite
            && rating == other.rating
            && guestDJMode == other.guestDJMode
            && canPrevious == other.canPrevious
            && canNext == other.canNext
            && queue == other.queue
            && Int(duration.rounded()) == Int(other.duration.rounded())
    }
}

/// Command kind sent from the Apple Watch companion to the iPhone player.
public enum WatchCommandKind: Codable, Equatable, Sendable {
    case playPause
    case next
    case previous
    case toggleFavorite
    case setRating(Int)
    case startRadio
    case setGuestDJ(String)
    case jumpToQueueIndex(Int)
    case requestSync

    public func normalized() -> WatchCommandKind {
        switch self {
        case .playPause, .next, .previous, .toggleFavorite, .startRadio, .requestSync:
            return self
        case .setRating(let stars):
            return .setRating(WatchPlaybackSnapshot.clampRating(stars))
        case .setGuestDJ(let mode):
            let trimmed = String(mode.trimmingCharacters(in: .whitespacesAndNewlines).prefix(32))
            return .setGuestDJ(trimmed)
        case .jumpToQueueIndex:
            return self
        }
    }

    public var isValid: Bool {
        switch normalized() {
        case .setRating(let stars):
            return (0...5).contains(stars)
        case .setGuestDJ(let mode):
            return !mode.isEmpty && mode.rangeOfCharacter(from: .controlCharacters) == nil
        case .jumpToQueueIndex(let index):
            return index >= 0
        default:
            return true
        }
    }
}

/// Timestamped watch control message routed through WatchConnectivity.
public struct WatchCommand: Identifiable, Codable, Equatable, Sendable {
    public let id: UUID
    public let kind: WatchCommandKind
    public let issuedAt: Date

    public init(id: UUID = UUID(), kind: WatchCommandKind, issuedAt: Date = Date()) {
        self.id = id
        self.kind = kind.normalized()
        self.issuedAt = issuedAt
    }

    public func normalized() -> WatchCommand {
        WatchCommand(id: id, kind: kind.normalized(), issuedAt: issuedAt)
    }
}

/// Execution result returned to the Watch companion (or reply handler).
public struct WatchCommandOutcome: Codable, Equatable, Sendable {
    public let succeeded: Bool
    public let message: String
    public let snapshot: WatchPlaybackSnapshot?

    public init(succeeded: Bool, message: String, snapshot: WatchPlaybackSnapshot? = nil) {
        self.succeeded = succeeded
        self.message = message
        self.snapshot = snapshot
    }
}

/// Property-list-safe `[String: Any]` codec for WatchConnectivity messages & application contexts.
public enum WatchPayloadCodec: Sendable {
    public static let maxQueueItems = WatchPlaybackSnapshot.maxQueueItems
    private static let schemaVersion = 1

    private enum Key {
        static let type = "type"
        static let version = "version"
        static let trackID = "trackID"
        static let title = "title"
        static let artist = "artist"
        static let album = "album"
        static let isPlaying = "isPlaying"
        static let position = "position"
        static let duration = "duration"
        static let isFavorite = "isFavorite"
        static let rating = "rating"
        static let guestDJMode = "guestDJMode"
        static let canPrevious = "canPrevious"
        static let canNext = "canNext"
        static let queue = "queue"
        static let updatedAt = "updatedAt"
        static let id = "id"
        static let index = "index"
        static let isCurrent = "isCurrent"
        static let issuedAt = "issuedAt"
        static let command = "command"
        static let queueIndex = "queueIndex"
        static let succeeded = "succeeded"
        static let message = "message"
        static let snapshot = "snapshot"
    }

    private enum MessageType {
        static let snapshot = "snapshot"
        static let command = "command"
        static let outcome = "outcome"
    }

    private enum CommandName {
        static let playPause = "playPause"
        static let next = "next"
        static let previous = "previous"
        static let toggleFavorite = "toggleFavorite"
        static let setRating = "setRating"
        static let startRadio = "startRadio"
        static let setGuestDJ = "setGuestDJ"
        static let jumpToQueueIndex = "jumpToQueueIndex"
        static let requestSync = "requestSync"
    }

    public static func clampRating(_ rating: Int) -> Int {
        WatchPlaybackSnapshot.clampRating(rating)
    }

    public static func truncateQueue(_ queue: [WatchQueueItem], maxCount: Int = maxQueueItems) -> [WatchQueueItem] {
        WatchPlaybackSnapshot.truncateQueue(queue, maxCount: maxCount)
    }

    public static func encodeSnapshot(_ snapshot: WatchPlaybackSnapshot) -> [String: Any] {
        let clampedRating = clampRating(snapshot.rating)
        let boundedQueue = truncateQueue(snapshot.queue)
        let queuePayload: [[String: Any]] = boundedQueue.map { item in
            [
                Key.id: item.id,
                Key.index: item.index,
                Key.title: item.title,
                Key.artist: item.artist,
                Key.isCurrent: item.isCurrent
            ]
        }

        return [
            Key.type: MessageType.snapshot,
            Key.version: schemaVersion,
            Key.trackID: snapshot.trackID,
            Key.title: snapshot.title,
            Key.artist: snapshot.artist,
            Key.album: snapshot.album,
            Key.isPlaying: snapshot.isPlaying,
            Key.position: snapshot.position,
            Key.duration: snapshot.duration,
            Key.isFavorite: snapshot.isFavorite,
            Key.rating: clampedRating,
            Key.guestDJMode: snapshot.guestDJMode,
            Key.canPrevious: snapshot.canPrevious,
            Key.canNext: snapshot.canNext,
            Key.queue: queuePayload,
            Key.updatedAt: snapshot.updatedAt.timeIntervalSince1970
        ]
    }

    public static func decodeSnapshot(from dictionary: [String: Any]) -> WatchPlaybackSnapshot? {
        if let type = dictionary[Key.type] as? String, type != MessageType.snapshot {
            return nil
        }
        guard dictionary[Key.trackID] != nil || dictionary[Key.title] != nil || dictionary[Key.type] as? String == MessageType.snapshot else {
            return nil
        }

        let trackID = dictionary[Key.trackID] as? String ?? ""
        let title = dictionary[Key.title] as? String ?? ""
        let artist = dictionary[Key.artist] as? String ?? ""
        let album = dictionary[Key.album] as? String ?? ""
        let isPlaying = boolValue(dictionary[Key.isPlaying]) ?? false
        let position = doubleValue(dictionary[Key.position]) ?? 0
        let duration = doubleValue(dictionary[Key.duration]) ?? 0
        let isFavorite = boolValue(dictionary[Key.isFavorite]) ?? false
        let rating = clampRating(intValue(dictionary[Key.rating]) ?? 0)
        let guestDJMode = dictionary[Key.guestDJMode] as? String ?? "off"
        let canPrevious = boolValue(dictionary[Key.canPrevious]) ?? false
        let canNext = boolValue(dictionary[Key.canNext]) ?? false
        let updatedAt = dateValue(dictionary[Key.updatedAt]) ?? Date()

        let rawQueue = dictionary[Key.queue] as? [[String: Any]] ?? []
        let decodedQueue: [WatchQueueItem] = rawQueue.compactMap { entry in
            guard let id = entry[Key.id] as? String,
                  let index = intValue(entry[Key.index]),
                  let itemTitle = entry[Key.title] as? String else { return nil }
            let itemArtist = entry[Key.artist] as? String ?? ""
            let isCurrent = boolValue(entry[Key.isCurrent]) ?? false
            return WatchQueueItem(
                id: id,
                index: index,
                title: itemTitle,
                artist: itemArtist,
                isCurrent: isCurrent
            )
        }

        return WatchPlaybackSnapshot(
            trackID: trackID,
            title: title,
            artist: artist,
            album: album,
            isPlaying: isPlaying,
            position: position,
            duration: duration,
            isFavorite: isFavorite,
            rating: rating,
            guestDJMode: guestDJMode,
            canPrevious: canPrevious,
            canNext: canNext,
            queue: truncateQueue(decodedQueue),
            updatedAt: updatedAt
        )
    }

    public static func encodeCommand(_ command: WatchCommand) -> [String: Any] {
        let normalized = command.normalized()
        var dict: [String: Any] = [
            Key.type: MessageType.command,
            Key.version: schemaVersion,
            Key.id: normalized.id.uuidString,
            Key.issuedAt: normalized.issuedAt.timeIntervalSince1970
        ]

        switch normalized.kind {
        case .playPause:
            dict[Key.command] = CommandName.playPause
        case .next:
            dict[Key.command] = CommandName.next
        case .previous:
            dict[Key.command] = CommandName.previous
        case .toggleFavorite:
            dict[Key.command] = CommandName.toggleFavorite
        case .setRating(let stars):
            dict[Key.command] = CommandName.setRating
            dict[Key.rating] = clampRating(stars)
        case .startRadio:
            dict[Key.command] = CommandName.startRadio
        case .setGuestDJ(let mode):
            dict[Key.command] = CommandName.setGuestDJ
            dict[Key.guestDJMode] = mode
        case .jumpToQueueIndex(let index):
            dict[Key.command] = CommandName.jumpToQueueIndex
            dict[Key.queueIndex] = index
        case .requestSync:
            dict[Key.command] = CommandName.requestSync
        }
        return dict
    }

    public static func decodeCommand(from dictionary: [String: Any]) -> WatchCommand? {
        if let type = dictionary[Key.type] as? String, type != MessageType.command {
            return nil
        }
        guard let commandName = dictionary[Key.command] as? String else { return nil }

        let kind: WatchCommandKind
        switch commandName {
        case CommandName.playPause:
            kind = .playPause
        case CommandName.next:
            kind = .next
        case CommandName.previous:
            kind = .previous
        case CommandName.toggleFavorite:
            kind = .toggleFavorite
        case CommandName.setRating:
            guard let rawStars = intValue(dictionary[Key.rating]) else { return nil }
            kind = .setRating(clampRating(rawStars))
        case CommandName.startRadio:
            kind = .startRadio
        case CommandName.setGuestDJ:
            guard let mode = dictionary[Key.guestDJMode] as? String else { return nil }
            kind = .setGuestDJ(mode)
        case CommandName.jumpToQueueIndex:
            guard let idx = intValue(dictionary[Key.queueIndex]) else { return nil }
            kind = .jumpToQueueIndex(idx)
        case CommandName.requestSync:
            kind = .requestSync
        default:
            return nil
        }

        let id = (dictionary[Key.id] as? String).flatMap(UUID.init(uuidString:)) ?? UUID()
        let issuedAt = dateValue(dictionary[Key.issuedAt]) ?? Date()
        return WatchCommand(id: id, kind: kind, issuedAt: issuedAt)
    }

    public static func encodeOutcome(_ outcome: WatchCommandOutcome) -> [String: Any] {
        var dict: [String: Any] = [
            Key.type: MessageType.outcome,
            Key.version: schemaVersion,
            Key.succeeded: outcome.succeeded,
            Key.message: outcome.message
        ]
        if let snapshot = outcome.snapshot {
            dict[Key.snapshot] = encodeSnapshot(snapshot)
        }
        return dict
    }

    public static func decodeOutcome(from dictionary: [String: Any]) -> WatchCommandOutcome? {
        if let type = dictionary[Key.type] as? String, type != MessageType.outcome {
            return nil
        }
        guard let succeeded = boolValue(dictionary[Key.succeeded]),
              let message = dictionary[Key.message] as? String else {
            return nil
        }
        let snapshot = (dictionary[Key.snapshot] as? [String: Any]).flatMap(decodeSnapshot(from:))
        return WatchCommandOutcome(succeeded: succeeded, message: message, snapshot: snapshot)
    }

    private static func boolValue(_ raw: Any?) -> Bool? {
        if let value = raw as? Bool { return value }
        return nil
    }

    private static func intValue(_ raw: Any?) -> Int? {
        if let value = raw as? Int { return value }
        if let value = raw as? Int64 { return Int(value) }
        if let value = raw as? Double, value.isFinite { return Int(value) }
        return nil
    }

    private static func doubleValue(_ raw: Any?) -> Double? {
        if let value = raw as? Double, value.isFinite { return value }
        if let value = raw as? Float, value.isFinite { return Double(value) }
        if let value = raw as? Int { return Double(value) }
        return nil
    }

    private static func dateValue(_ raw: Any?) -> Date? {
        if let date = raw as? Date { return date }
        if let epoch = doubleValue(raw) { return Date(timeIntervalSince1970: epoch) }
        return nil
    }
}

/// Platform-independent executor implemented by `PhoneWatchSessionBridge` or test mocks.
@MainActor
public protocol WatchCommandExecutor: AnyObject {
    func currentWatchSnapshot() -> WatchPlaybackSnapshot
    func executeWatchCommand(_ command: WatchCommand) async -> WatchCommandOutcome
}

/// Portable dispatcher that validates, routes, and executes Watch companion commands.
@MainActor
public final class WatchCommandDispatcher {
    private weak var executor: (any WatchCommandExecutor)?

    public init(executor: (any WatchCommandExecutor)? = nil) {
        self.executor = executor
    }

    public var isAttached: Bool { executor != nil }

    public func attach(_ executor: any WatchCommandExecutor) {
        self.executor = executor
    }

    public func detach(_ executor: any WatchCommandExecutor) {
        if self.executor === executor {
            self.executor = nil
        }
    }

    public func currentSnapshot() -> WatchPlaybackSnapshot? {
        executor?.currentWatchSnapshot()
    }

    @discardableResult
    public func dispatch(_ command: WatchCommand) async -> WatchCommandOutcome {
        let normalized = command.normalized()
        guard normalized.kind.isValid else {
            return WatchCommandOutcome(succeeded: false, message: "Invalid watch command.")
        }
        guard let executor else {
            return WatchCommandOutcome(succeeded: false, message: "Player is not connected.")
        }
        return await executor.executeWatchCommand(normalized)
    }

    @discardableResult
    public func dispatchPayload(_ dictionary: [String: Any]) async -> WatchCommandOutcome {
        guard let command = WatchPayloadCodec.decodeCommand(from: dictionary) else {
            return WatchCommandOutcome(succeeded: false, message: "Malformed watch payload.")
        }
        return await dispatch(command)
    }
}

#if os(iOS) && canImport(WatchConnectivity) && canImport(AVFoundation)
import AVFoundation
import Combine
import OtoHariCore
import WatchConnectivity

/// Bridges `LibraryPlayer` playback/queue/feedback state to the Apple Watch companion over `WCSession`.
@MainActor
public final class PhoneWatchSessionBridge: NSObject, WatchCommandExecutor {
    public static let shared = PhoneWatchSessionBridge()

    private let dispatcher = WatchCommandDispatcher()
    private let library = WatchLibrary()
    private weak var player: LibraryPlayer?
    private var attachObserverID: UUID?
    private var feedbackObserverID: UUID?
    private var playerCancellables = Set<AnyCancellable>()
    private var feedbackTask: Task<Void, Never>?
    private var pushTask: Task<Void, Never>?
    private var activeTrackID: String?
    private var currentFavorite = false
    private var currentRating = 0
    private var lastPushedSnapshot: WatchPlaybackSnapshot?
    private var lastPushDate: Date = .distantPast
    private var started = false

    private let positionThrottleSeconds: TimeInterval = 5.0

    private final class ReplyBox: @unchecked Sendable {
        let handler: ([String: Any]) -> Void
        init(_ handler: @escaping ([String: Any]) -> Void) { self.handler = handler }
    }

    public override init() {
        super.init()
        dispatcher.attach(self)
        attachObserverID = OtoHariIntentBridge.shared.addAttachObserver { [weak self] executor in
            self?.bind(player: executor as? LibraryPlayer)
        }
        feedbackObserverID = OtoHariIntentBridge.shared.addFeedbackObserver { [weak self] event in
            guard let self, self.activeTrackID == event.trackID else { return }
            if let fav = event.favorite { self.currentFavorite = fav }
            if let stars = event.rating { self.currentRating = WatchPayloadCodec.clampRating(stars) }
            self.schedulePush(force: true)
        }
    }

    public func start() {
        if player == nil, let existing = OtoHariIntentBridge.shared.currentExecutor as? LibraryPlayer {
            bind(player: existing)
        }
        guard WCSession.isSupported() else { return }
        let session = WCSession.default
        if session.delegate !== self {
            session.delegate = self
        }
        if !started || session.activationState != .activated {
            started = true
            session.activate()
        }
        schedulePush(force: true)
    }

    deinit {
        let bridge = OtoHariIntentBridge.shared
        let attachID = attachObserverID
        let feedbackID = feedbackObserverID
        Task { @MainActor in
            if let attachID { bridge.removeAttachObserver(attachID) }
            if let feedbackID { bridge.removeFeedbackObserver(feedbackID) }
        }
    }

    private func bind(player next: LibraryPlayer?) {
        guard player !== next else { return }
        if let player { library.detach(player) }
        playerCancellables.removeAll()
        player = next
        activeTrackID = nil
        currentFavorite = false
        currentRating = 0

        guard let next else {
            schedulePush(force: true)
            return
        }

        Publishers.Merge4(
            next.$queue.map { _ in () },
            next.$index.map { _ in () },
            next.$playing.map { _ in () },
            next.$occurrence.map { _ in () }
        )
        .receive(on: DispatchQueue.main)
        .sink { [weak self] _ in self?.schedulePush(force: true) }
        .store(in: &playerCancellables)

        Publishers.Merge4(
            next.$duration.map { _ in () },
            next.$repeatMode.map { _ in () },
            next.$guestDJ.map { _ in () },
            next.$stationStatus.map { _ in () }
        )
        .receive(on: DispatchQueue.main)
        .sink { [weak self] _ in self?.schedulePush(force: true) }
        .store(in: &playerCancellables)

        next.$position
            .receive(on: DispatchQueue.main)
            .sink { [weak self] _ in self?.schedulePush(force: false) }
            .store(in: &playerCancellables)

        next.$current
            .receive(on: DispatchQueue.main)
            .sink { [weak self] track in
                self?.loadFeedback(for: track)
                self?.schedulePush(force: true)
            }
            .store(in: &playerCancellables)

        loadFeedback(for: next.current)
        schedulePush(force: true)
    }

    package func attachLibrary(_ owner: LibraryPlayer, session: DroppedNeedle.LibrarySession,
                               layout: @escaping @MainActor () -> HomeLayout?) {
        guard owner === player else { return }
        library.attach(owner, session: session, layout: layout)
    }

    package func updateLibrary(_ player: LibraryPlayer, albums: [Pin]? = nil, playlists: [Pin]? = nil) {
        library.update(player, albums: albums, playlists: playlists)
    }

    package func detachLibrary(_ player: LibraryPlayer) { library.detach(player) }

    private func loadFeedback(for track: Track?) {
        feedbackTask?.cancel()
        activeTrackID = track?.id
        guard let track, let player else {
            currentFavorite = false
            currentRating = 0
            return
        }
        if let store = player.downloads, store.ready {
            currentFavorite = store.feedback[track.id, .favorite]?.value == 1
            currentRating = WatchPayloadCodec.clampRating(store.feedback[track.id, .rating]?.value ?? 0)
        } else {
            currentFavorite = false
            currentRating = 0
        }
        guard let session = player.activeSession, !session.offlineOnly, player.preferences.online else { return }
        feedbackTask = Task { [weak self, weak player] in
            async let fav = (try? await session.favoriteStatus(track)) ?? nil
            async let stars = try? await session.rating(track)
            let (resolvedFav, resolvedStars) = await (fav, stars)
            guard !Task.isCancelled, let self, self.player === player, self.activeTrackID == track.id else { return }
            if let resolvedFav { self.currentFavorite = resolvedFav }
            if let resolvedStars { self.currentRating = WatchPayloadCodec.clampRating(resolvedStars) }
            self.schedulePush(force: true)
        }
    }

    public func currentWatchSnapshot() -> WatchPlaybackSnapshot {
        guard let player, let track = player.current else {
            return WatchPlaybackSnapshot(
                guestDJMode: player?.guestDJ.rawValue ?? "off",
                updatedAt: Date()
            )
        }

        let trackDuration = player.duration > 0 ? player.duration : (track.durationSeconds ?? 0)
        let canPrev = (player.canSeek && trackDuration > 0)
            || PlaybackSource.skip(index: player.index, count: player.queue.count, repeatMode: player.repeatMode, forward: false) != nil
        let canSkipNext = player.canPageForward
            || player.canAutoplayNext
            || player.canRequestStationNext
            || PlaybackSource.skip(index: player.index, count: player.queue.count, repeatMode: player.repeatMode, forward: true) != nil

        let queueItems: [WatchQueueItem]
        if player.queue.indices.contains(player.index) {
            queueItems = player.queue.indices
                .dropFirst(player.index)
                .prefix(WatchPlaybackSnapshot.maxQueueItems)
                .map { idx in
                    let song = player.queue[idx]
                    return WatchQueueItem(
                        id: "\(idx):\(song.id)",
                        index: idx,
                        title: song.title,
                        artist: song.artistName,
                        isCurrent: idx == player.index
                    )
                }
        } else {
            queueItems = []
        }

        return WatchPlaybackSnapshot(
            trackID: track.id,
            title: track.title,
            artist: track.artistName,
            album: track.albumTitle,
            isPlaying: player.playing,
            position: player.lyricPosition,
            duration: trackDuration,
            isFavorite: currentFavorite,
            rating: currentRating,
            guestDJMode: player.guestDJ.rawValue,
            canPrevious: canPrev,
            canNext: canSkipNext,
            queue: queueItems,
            updatedAt: Date()
        )
    }

    public func executeWatchCommand(_ command: WatchCommand) async -> WatchCommandOutcome {
        guard let player else {
            return WatchCommandOutcome(
                succeeded: false,
                message: "Open OtoHari on iPhone to connect your library.",
                snapshot: currentWatchSnapshot()
            )
        }

        await player.awaitQueueRestore()

        let outcome: WatchCommandOutcome
        switch command.kind.normalized() {
        case .playPause:
            guard player.current != nil else {
                outcome = WatchCommandOutcome(succeeded: false, message: "Nothing is currently queued.", snapshot: currentWatchSnapshot())
                break
            }
            player.toggle()
            let title = player.current?.title ?? "playback"
            outcome = WatchCommandOutcome(
                succeeded: true,
                message: player.playing ? "Playing \(title)." : "Paused \(title).",
                snapshot: currentWatchSnapshot()
            )

        case .next:
            guard player.current != nil else {
                outcome = WatchCommandOutcome(succeeded: false, message: "Nothing is currently queued.", snapshot: currentWatchSnapshot())
                break
            }
            player.next()
            outcome = WatchCommandOutcome(succeeded: true, message: "Skipped to next track.", snapshot: currentWatchSnapshot())

        case .previous:
            guard player.current != nil else {
                outcome = WatchCommandOutcome(succeeded: false, message: "Nothing is currently queued.", snapshot: currentWatchSnapshot())
                break
            }
            player.previous()
            outcome = WatchCommandOutcome(succeeded: true, message: "Previous track.", snapshot: currentWatchSnapshot())

        case .toggleFavorite:
            guard let track = player.current else {
                outcome = WatchCommandOutcome(succeeded: false, message: "No track is currently playing.", snapshot: currentWatchSnapshot())
                break
            }
            let target = !currentFavorite
            currentFavorite = target
            let intentOutcome = await player.setCurrentFavorite(enabled: target)
            if !intentOutcome.succeeded && activeTrackID == track.id {
                currentFavorite = !target
            }
            outcome = WatchCommandOutcome(
                succeeded: intentOutcome.succeeded,
                message: intentOutcome.message,
                snapshot: currentWatchSnapshot()
            )

        case .setRating(let stars):
            guard let track = player.current else {
                outcome = WatchCommandOutcome(succeeded: false, message: "No track is currently playing.", snapshot: currentWatchSnapshot())
                break
            }
            let clamped = WatchPayloadCodec.clampRating(stars)
            let previous = currentRating
            currentRating = clamped
            let intentOutcome = await player.rateCurrentTrack(stars: clamped)
            if !intentOutcome.succeeded && activeTrackID == track.id {
                currentRating = previous
            }
            outcome = WatchCommandOutcome(
                succeeded: intentOutcome.succeeded,
                message: intentOutcome.message,
                snapshot: currentWatchSnapshot()
            )

        case .startRadio:
            let intentOutcome = await player.executeIntentCommand(.startRadioOrGuestDJ(mode: .trackRadio))
            outcome = WatchCommandOutcome(
                succeeded: intentOutcome.succeeded,
                message: intentOutcome.message,
                snapshot: currentWatchSnapshot()
            )

        case .setGuestDJ(let rawMode):
            guard let mode = GuestDJMode(rawValue: rawMode), let intentMix = Self.intentMixMode(for: mode) else {
                outcome = WatchCommandOutcome(succeeded: false, message: "This Queue Mix option is unavailable.", snapshot: currentWatchSnapshot())
                break
            }
            let intentOutcome = await player.executeIntentCommand(.startRadioOrGuestDJ(mode: intentMix))
            outcome = WatchCommandOutcome(
                succeeded: intentOutcome.succeeded,
                message: intentOutcome.message,
                snapshot: currentWatchSnapshot()
            )

        case .jumpToQueueIndex(let index):
            guard player.queue.indices.contains(index) else {
                outcome = WatchCommandOutcome(succeeded: false, message: "Queue item is no longer available.", snapshot: currentWatchSnapshot())
                break
            }
            player.jump(to: index)
            let title = player.current?.title ?? "selected track"
            outcome = WatchCommandOutcome(succeeded: true, message: "Playing \(title).", snapshot: currentWatchSnapshot())

        case .requestSync:
            outcome = WatchCommandOutcome(succeeded: true, message: "Synced.", snapshot: currentWatchSnapshot())
        }

        pushSnapshot(force: true)
        return outcome
    }

    private static func intentMixMode(for mode: GuestDJMode) -> OtoHariIntentMixMode? {
        switch mode {
        case .off: return .off
        case .twofer: return .twofer
        case .stretch: return .stretch
        case .deepCuts: return .deepCuts
        case .artistMix: return .artistMix
        case .offlineLocal: return .offlineLocal
        case .bridge, .freeze, .scout: return nil
        }
    }

    private func schedulePush(force: Bool) {
        if !force {
            let now = Date()
            if let previous = lastPushedSnapshot {
                let current = currentWatchSnapshot()
                let jumped = abs(current.position - previous.projectedPosition(at: now)) > 2.5
                if current.isEquivalentState(to: previous) && !jumped && now.timeIntervalSince(lastPushDate) < positionThrottleSeconds {
                    return
                }
            }
        }
        pushTask?.cancel()
        pushTask = Task { @MainActor [weak self] in
            await Task.yield()
            guard !Task.isCancelled else { return }
            self?.pushSnapshot(force: force)
        }
    }

    private func pushSnapshot(force: Bool) {
        guard WCSession.isSupported() else { return }
        let session = WCSession.default
        guard session.activationState == .activated else { return }

        let snapshot = currentWatchSnapshot()
        let now = Date()
        if !force, let previous = lastPushedSnapshot,
           snapshot.isEquivalentState(to: previous),
           abs(snapshot.position - previous.projectedPosition(at: now)) <= 2.5,
           now.timeIntervalSince(lastPushDate) < positionThrottleSeconds {
            return
        }

        lastPushedSnapshot = snapshot
        lastPushDate = now
        let payload = WatchPayloadCodec.encodeSnapshot(snapshot)
        try? session.updateApplicationContext(payload)
        if session.isReachable {
            session.sendMessage(payload, replyHandler: nil, errorHandler: nil)
        }
    }
}

extension PhoneWatchSessionBridge: WCSessionDelegate {
    nonisolated public func session(
        _ session: WCSession,
        activationDidCompleteWith activationState: WCSessionActivationState,
        error: Error?
    ) {
        guard activationState == .activated else { return }
        Task { @MainActor [weak self] in
            self?.pushSnapshot(force: true)
        }
    }

    nonisolated public func sessionDidBecomeInactive(_ session: WCSession) {
        Task { @MainActor [weak self] in self?.library.invalidate() }
    }

    nonisolated public func sessionDidDeactivate(_ session: WCSession) {
        session.activate()
    }

    nonisolated public func sessionReachabilityDidChange(_ session: WCSession) {
        let reachable = session.isReachable
        Task { @MainActor [weak self] in
            guard reachable else { self?.library.invalidate(); return }
            self?.pushSnapshot(force: true)
        }
    }

    nonisolated public func sessionWatchStateDidChange(_ session: WCSession) {
        let installed = session.isPaired && session.isWatchAppInstalled
        Task { @MainActor [weak self] in
            self?.library.invalidate()
            guard installed else { return }
            self?.pushSnapshot(force: true)
        }
    }

    nonisolated public func session(_ session: WCSession, didReceiveMessage message: [String: Any]) {
        guard let command = WatchPayloadCodec.decodeCommand(from: message) else { return }
        Task { @MainActor [weak self] in
            _ = await self?.dispatcher.dispatch(command)
        }
    }

    nonisolated public func session(
        _ session: WCSession,
        didReceiveMessage message: [String: Any],
        replyHandler: @escaping ([String: Any]) -> Void
    ) {
        let box = ReplyBox(replyHandler)
        if let operation = message["browse"] as? String {
            let selection = message["selection"] as? Data
            Task { @MainActor [weak self] in
                let result = await self?.library.respond(operation, command: selection)
                box.handler(result ?? [:])
            }
            return
        }
        guard let command = WatchPayloadCodec.decodeCommand(from: message) else {
            box.handler(WatchPayloadCodec.encodeOutcome(WatchCommandOutcome(succeeded: false, message: "Malformed watch command.")))
            return
        }
        Task { @MainActor [weak self] in
            guard let self else {
                box.handler(WatchPayloadCodec.encodeOutcome(WatchCommandOutcome(succeeded: false, message: "Bridge unavailable.")))
                return
            }
            let outcome = await self.dispatcher.dispatch(command)
            box.handler(WatchPayloadCodec.encodeOutcome(outcome))
        }
    }

    nonisolated public func session(_ session: WCSession, didReceiveUserInfo userInfo: [String: Any] = [:]) {
        guard let command = WatchPayloadCodec.decodeCommand(from: userInfo) else { return }
        Task { @MainActor [weak self] in
            _ = await self?.dispatcher.dispatch(command)
        }
    }
}
#endif
