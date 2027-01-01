import Foundation
import SwiftUI
#if canImport(WatchConnectivity)
import WatchConnectivity
#endif
#if canImport(OtoHariPlayback)
import OtoHariPlayback
#endif

/// Shared OtoHari Dark palette tokens for the watchOS companion.
enum WatchTheme {
    static let canvas = Color(red: 9 / 255, green: 14 / 255, blue: 11 / 255)       // #090e0b
    static let surface = Color(red: 18 / 255, green: 25 / 255, blue: 19 / 255)     // #121913
    static let raised = Color(red: 38 / 255, green: 49 / 255, blue: 40 / 255)      // #263128
    static let text = Color(red: 243 / 255, green: 245 / 255, blue: 239 / 255)     // #f3f5ef
    static let muted = Color(red: 186 / 255, green: 201 / 255, blue: 184 / 255)    // #bac9b8
    static let accent = Color(red: 184 / 255, green: 239 / 255, blue: 100 / 255)   // #b8ef64
    static let onAccent = Color(red: 18 / 255, green: 26 / 255, blue: 18 / 255)    // #121a12
    static let line = Color(red: 77 / 255, green: 96 / 255, blue: 77 / 255)        // #4d604d

    static func formatClock(_ seconds: Double) -> String {
        guard seconds.isFinite, seconds >= 0, seconds < 1e9 else { return "–:––" }
        let total = Int(seconds.rounded(.down))
        return String(format: "%d:%02d", total / 60, total % 60)
    }
}

/// Guest DJ preset descriptor rendered on the watch without requiring the full core catalog.
struct WatchGuestDJOption: Identifiable, Equatable {
    let id: String
    let title: String
    let subtitle: String
    let systemImage: String

    static let all: [WatchGuestDJOption] = [
        WatchGuestDJOption(
            id: "offlineLocal",
            title: "Offline Picks",
            subtitle: "Downloaded & cached tracks only",
            systemImage: "internaldrive"
        ),
        WatchGuestDJOption(
            id: "twofer",
            title: "Artist Pairs",
            subtitle: "Another song by this artist",
            systemImage: "repeat"
        ),
        WatchGuestDJOption(
            id: "stretch",
            title: "Similar Sounds",
            subtitle: "Songs with a similar sound",
            systemImage: "waveform"
        ),
        WatchGuestDJOption(
            id: "deepCuts",
            title: "Overlooked Tracks",
            subtitle: "Less-played or unrated songs",
            systemImage: "record.circle"
        ),
        WatchGuestDJOption(
            id: "artistMix",
            title: "Related Artists",
            subtitle: "This artist and similar artists",
            systemImage: "person.2"
        ),
        WatchGuestDJOption(
            id: "off",
            title: "Off",
            subtitle: "Play the queue as ordered",
            systemImage: "sliders.horizontal.3"
        )
    ]

    static func title(for mode: String) -> String {
        // Show a mode started on the phone without advertising unsupported remote commands.
        switch mode {
        case "bridge": return "Bridge"
        case "freeze": return "Freeze"
        case "scout": return "Scout"
        default: return all.first(where: { $0.id == mode })?.title ?? "Queue Mix"
        }
    }
}

/// Watch-side WatchConnectivity store managing synced playback state and outbound commands.
@MainActor
final class WatchSessionStore: NSObject, ObservableObject {
    @Published private(set) var snapshot: WatchPlaybackSnapshot = .empty
    @Published private(set) var isReachable = false {
        didSet { if oldValue != isReachable { refreshLibrary() } }
    }
    @Published private(set) var isActivated = false {
        didSet { if oldValue != isActivated { refreshLibrary() } }
    }
    @Published private(set) var isSyncing = false
    @Published private(set) var statusMessage: String?

    private var hasActivated = false
    @Published private(set) var library: CompanionBrowse?
    @Published private(set) var libraryMessage: String?
    @Published private(set) var libraryBusy = false
    @Published private(set) var playedSelection = UUID()
    private var visible = false
    private var generation = UUID()
    private var expiry: Task<Void, Never>?

    func showLibrary(_ visible: Bool) {
        self.visible = visible
        refreshLibrary()
    }

    private func clearLibrary(_ message: String? = nil) {
        generation = UUID()
        library = nil
        libraryMessage = message
        libraryBusy = false
        expiry?.cancel()
        expiry = nil
    }

    func refreshLibrary() {
        clearLibrary()
        guard visible, isActivated, isReachable else { return }
        requestLibrary(nil)
    }

    func playSelection(_ data: Data) {
        guard visible, !libraryBusy, let page = library, page.contains(data) else { return }
        requestLibrary(data)
    }

    /// Live interactive requests only. Never enqueue a stale play or save library rows.
    private func requestLibrary(_ selection: Data?) {
        clearLibrary()
        #if canImport(WatchConnectivity)
        guard isActivated, isReachable, WCSession.default.isReachable else { return }
        let token = generation
        let playing = selection != nil
        libraryBusy = true
        libraryMessage = playing ? "Opening on iPhone…" : "Loading library…"
        expiry = Task { @MainActor [weak self] in
            do { try await Task.sleep(for: .seconds(120)) } catch { return }
            guard self?.generation == token else { return }
            self?.clearLibrary("Refresh to see current choices.")
        }
        var message: [String: Any] = ["browse": playing ? "play" : "list"]
        if let selection { message["selection"] = selection }
        WCSession.default.sendMessage(message, replyHandler: { [weak self] reply in
            let played = reply["played"] as? Bool == true
            let data = reply["page"] as? Data
            Task { @MainActor [weak self] in
                guard let self, self.generation == token else { return }
                self.libraryBusy = false
                if playing {
                    self.clearLibrary(played ? nil : "Couldn’t play. Check OtoHari on iPhone.")
                    if played { self.playedSelection = UUID() }
                } else if let data, let page = CompanionBrowse(data) {
                    self.library = page
                    self.libraryMessage = page.items.isEmpty ? "Pin an album or playlist on iPhone." : nil
                } else {
                    self.clearLibrary("Open OtoHari on iPhone and go online.")
                }
            }
        }, errorHandler: { [weak self] _ in
            Task { @MainActor [weak self] in
                guard self?.generation == token else { return }
                self?.clearLibrary("Check the connection to your iPhone.")
            }
        })
        #endif
    }

    func activate() {
        #if canImport(WatchConnectivity)
        guard WCSession.isSupported() else {
            statusMessage = "WatchConnectivity unavailable."
            return
        }
        let session = WCSession.default
        if session.delegate !== self {
            session.delegate = self
        }
        if !hasActivated || session.activationState != .activated {
            hasActivated = true
            session.activate()
        }
        applyContext(session.receivedApplicationContext)
        isReachable = session.isReachable
        isActivated = session.activationState == .activated
        if session.isReachable {
            requestSync()
        }
        #endif
    }

    func togglePlayPause() {
        send(.playPause)
    }

    func nextTrack() {
        send(.next)
    }

    func previousTrack() {
        send(.previous)
    }

    func toggleFavorite() {
        send(.toggleFavorite)
    }

    func setRating(_ stars: Int) {
        send(.setRating(WatchPayloadCodec.clampRating(stars)))
    }

    func startTrackRadio() {
        send(.startRadio)
    }

    func setGuestDJ(_ mode: String) {
        send(.setGuestDJ(mode))
    }

    func jumpToQueueIndex(_ index: Int) {
        send(.jumpToQueueIndex(index))
    }

    func requestSync() {
        send(.requestSync)
    }

    func clearStatus() {
        statusMessage = nil
    }

    func send(_ kind: WatchCommandKind) {
        let command = WatchCommand(kind: kind)
        guard command.kind.isValid else { return }

        applyOptimisticUpdate(for: command.kind)

        #if canImport(WatchConnectivity)
        guard WCSession.isSupported() else {
            statusMessage = "iPhone connection unavailable."
            return
        }
        let session = WCSession.default
        guard session.activationState == .activated else {
            session.activate()
            statusMessage = "Connecting to iPhone…"
            return
        }

        let payload = WatchPayloadCodec.encodeCommand(command)
        isSyncing = true

        if session.isReachable {
            session.sendMessage(
                payload,
                replyHandler: { [weak self] reply in
                    let outcome = WatchPayloadCodec.decodeOutcome(from: reply)
                    Task { @MainActor [weak self] in
                        guard let self else { return }
                        self.isSyncing = false
                        if let outcome {
                            if let updated = outcome.snapshot {
                                self.snapshot = updated
                            }
                            self.statusMessage = outcome.succeeded ? nil : outcome.message
                        }
                    }
                },
                errorHandler: { [weak self] _ in
                    Task { @MainActor [weak self] in
                        guard let self else { return }
                        self.isSyncing = false
                        if case .requestSync = command.kind {
                            self.statusMessage = "Open OtoHari on iPhone to sync."
                        } else {
                            session.transferUserInfo(payload)
                            self.statusMessage = "Queued for iPhone."
                        }
                    }
                }
            )
        } else {
            isSyncing = false
            if case .requestSync = command.kind {
                applyContext(session.receivedApplicationContext)
                statusMessage = snapshot.hasTrack ? nil : "Open OtoHari on iPhone to sync."
            } else {
                session.transferUserInfo(payload)
                statusMessage = "iPhone is in standby — command queued."
            }
        }
        #else
        statusMessage = "WatchConnectivity is unavailable on this platform."
        #endif
    }

    private func applyOptimisticUpdate(for kind: WatchCommandKind) {
        let current = snapshot
        switch kind {
        case .playPause:
            guard current.hasTrack else { return }
            snapshot = WatchPlaybackSnapshot(
                trackID: current.trackID,
                title: current.title,
                artist: current.artist,
                album: current.album,
                isPlaying: !current.isPlaying,
                position: current.projectedPosition(),
                duration: current.duration,
                isFavorite: current.isFavorite,
                rating: current.rating,
                guestDJMode: current.guestDJMode,
                canPrevious: current.canPrevious,
                canNext: current.canNext,
                queue: current.queue,
                updatedAt: Date()
            )
        case .toggleFavorite:
            guard current.hasTrack else { return }
            snapshot = WatchPlaybackSnapshot(
                trackID: current.trackID,
                title: current.title,
                artist: current.artist,
                album: current.album,
                isPlaying: current.isPlaying,
                position: current.projectedPosition(),
                duration: current.duration,
                isFavorite: !current.isFavorite,
                rating: current.rating,
                guestDJMode: current.guestDJMode,
                canPrevious: current.canPrevious,
                canNext: current.canNext,
                queue: current.queue,
                updatedAt: Date()
            )
        case .setRating(let stars):
            guard current.hasTrack else { return }
            snapshot = WatchPlaybackSnapshot(
                trackID: current.trackID,
                title: current.title,
                artist: current.artist,
                album: current.album,
                isPlaying: current.isPlaying,
                position: current.projectedPosition(),
                duration: current.duration,
                isFavorite: current.isFavorite,
                rating: WatchPayloadCodec.clampRating(stars),
                guestDJMode: current.guestDJMode,
                canPrevious: current.canPrevious,
                canNext: current.canNext,
                queue: current.queue,
                updatedAt: Date()
            )
        case .setGuestDJ(let mode):
            snapshot = WatchPlaybackSnapshot(
                trackID: current.trackID,
                title: current.title,
                artist: current.artist,
                album: current.album,
                isPlaying: current.isPlaying,
                position: current.projectedPosition(),
                duration: current.duration,
                isFavorite: current.isFavorite,
                rating: current.rating,
                guestDJMode: mode,
                canPrevious: current.canPrevious,
                canNext: current.canNext,
                queue: current.queue,
                updatedAt: Date()
            )
        case .next, .previous, .startRadio, .jumpToQueueIndex, .requestSync:
            break
        }
    }

    private func applyContext(_ context: [String: Any]) {
        guard !context.isEmpty, let decoded = WatchPayloadCodec.decodeSnapshot(from: context) else { return }
        snapshot = decoded
        statusMessage = nil
    }
}

#if canImport(WatchConnectivity)
extension WatchSessionStore: WCSessionDelegate {
    nonisolated func session(
        _ session: WCSession,
        activationDidCompleteWith activationState: WCSessionActivationState,
        error: Error?
    ) {
        let contextSnapshot = WatchPayloadCodec.decodeSnapshot(from: session.receivedApplicationContext)
        let reachable = session.isReachable
        let activated = activationState == .activated
        Task { @MainActor [weak self] in
            guard let self else { return }
            self.isActivated = activated
            self.isReachable = reachable
            if let contextSnapshot {
                self.snapshot = contextSnapshot
            }
            if activated && reachable && !self.snapshot.hasTrack {
                self.requestSync()
            }
        }
    }

    nonisolated func sessionReachabilityDidChange(_ session: WCSession) {
        let reachable = session.isReachable
        Task { @MainActor [weak self] in
            guard let self else { return }
            self.isReachable = reachable
            if reachable {
                self.requestSync()
            }
        }
    }

    nonisolated func session(_ session: WCSession, didReceiveApplicationContext applicationContext: [String: Any]) {
        guard let decoded = WatchPayloadCodec.decodeSnapshot(from: applicationContext) else { return }
        Task { @MainActor [weak self] in
            self?.snapshot = decoded
            self?.statusMessage = nil
        }
    }

    nonisolated func session(_ session: WCSession, didReceiveMessage message: [String: Any]) {
        if message["browseClear"] as? Bool == true {
            Task { @MainActor [weak self] in self?.clearLibrary("Library changed. Refresh for new choices.") }
            return
        }
        guard let decoded = WatchPayloadCodec.decodeSnapshot(from: message) else { return }
        Task { @MainActor [weak self] in
            self?.snapshot = decoded
            self?.statusMessage = nil
        }
    }
}
#endif
