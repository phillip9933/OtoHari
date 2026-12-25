import CryptoKit
import MediaPlayer
import UIKit
import WidgetKit
#if os(iOS) && canImport(ActivityKit)
import ActivityKit
#endif

final class WidgetPublishing {
    private var last: PlayerWidgetSnapshot?
    private var loaded = false
    private weak var previousArt: MPMediaItemArtwork?
    private var artwork: Data?
    private func load() {
        if !loaded { last = PlayerWidgetSnapshot.read(); loaded = true }
    }
    private func digest(_ fields: [String]) -> String {
        SHA256.hash(data: (try? JSONEncoder().encode(fields)) ?? Data()).map { String(format: "%02x", $0) }.joined()
    }
    func owner(server: String, user: String?) {
        guard PlayerWidgetSnapshot.hostID != nil else { return }
        load()
        if let last, last.scope != digest([server, user ?? ""]) { clear() }
    }
    func clear() {
        if #available(iOS 16.2, *) {
            #if os(iOS) && canImport(ActivityKit)
            LiveActivityManager.shared.end()
            #endif
        }
        guard let url = PlayerWidgetSnapshot.url else { return }
        load()
        previousArt = nil; artwork = nil
        guard last != nil || FileManager.default.fileExists(atPath: url.path) else { return }
        if FileManager.default.fileExists(atPath: url.path) {
            do { try FileManager.default.removeItem(at: url) } catch { return }
        }
        last = nil; WidgetCenter.shared.reloadTimelines(ofKind: PlayerWidgetSnapshot.kind)
    }
    func publish(
        server: String,
        user: String?,
        track: [String: Any],
        index: Int,
        playing: Bool,
        canNext: Bool,
        art: MPMediaItemArtwork?,
        position: Double = 0,
        duration: Double = 0,
        miniWaveform: [Double] = []
    ) {
        guard let url = PlayerWidgetSnapshot.url, let id = track["id"] as? String, !server.isEmpty, let user, !user.isEmpty else { return }
        load()
        let owner = digest([server, user]), occurrence = digest([owner, id, String(index)])
        let same = last?.occurrence == occurrence
        if !same { previousArt = nil; artwork = nil }
        if let art, art !== previousArt {
            previousArt = art
            let size = CGSize(width: 160, height: 160)
            if let image = art.image(at: size) {
                let format = UIGraphicsImageRendererFormat()
                format.scale = 1; format.opaque = true
                let thumb = UIGraphicsImageRenderer(size: size, format: format).image { _ in image.draw(in: CGRect(origin: .zero, size: size)) }
                artwork = thumb.jpegData(compressionQuality: 0.8)
            }
        }
        let resolvedArtwork = artwork ?? (same ? last?.artwork : nil)
        let title = String((track["title"] as? String ?? "").prefix(512))
        let artist = String((track["artist"] as? String ?? "").prefix(512))
        let album = String((track["album"] as? String ?? "").prefix(256))
        // Retain the existing cover through a cold paused restore of the same track.
        let current = PlayerWidgetSnapshot(scope: owner, occurrence: occurrence, access: same ? (last?.access ?? UUID()) : UUID(),
            title: title, artist: artist,
            playing: playing, canNext: canNext, artwork: resolvedArtwork)
        if current != last {
            do {
                try JSONEncoder().encode(current).write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
                last = current
                WidgetCenter.shared.reloadTimelines(ofKind: PlayerWidgetSnapshot.kind)
            } catch { /* A developer build may run without the optional App Group provisioning. */ }
        }
        if #available(iOS 16.2, *) {
            #if os(iOS) && canImport(ActivityKit)
            LiveActivityManager.shared.publish(
                scope: owner,
                occurrence: occurrence,
                accessToken: current.access.uuidString,
                title: title,
                artist: artist,
                album: album,
                playing: playing,
                canNext: canNext,
                position: position,
                duration: duration,
                miniWaveform: miniWaveform,
                artworkData: resolvedArtwork
            )
            #endif
        }
    }
    func action(_ raw: String, server: String, user: String?, track: String?, index: Int) -> String? {
        guard let hostID = PlayerWidgetSnapshot.hostID, let user, !user.isEmpty else { return nil }
        let occurrence = track.map { digest([digest([server, user]), $0, String(index)]) }
        return PlayerWidgetSnapshot.action(raw, hostID: hostID, occurrence: occurrence, saved: PlayerWidgetSnapshot.read())
    }
}

#if os(iOS) && canImport(ActivityKit)
@available(iOS 16.2, *)
final class LiveActivityManager {
    static let shared = LiveActivityManager()

    private let queue = DispatchQueue(label: "app.otohari.live-activity")
    private var currentActivity: Activity<PlaybackActivityAttributes>?
    private var lastScope: String?
    private var lastOccurrence: String?
    private var lastState: PlaybackActivityAttributes.ContentState?
    private var lastArtworkOccurrence: String?
    private var lastArtworkPath: String?

    private init() {}

    func publish(
        scope: String,
        occurrence: String,
        accessToken: String,
        title: String,
        artist: String,
        album: String,
        playing: Bool,
        canNext: Bool,
        position: Double,
        duration: Double,
        miniWaveform: [Double],
        artworkData: Data?
    ) {
        queue.async { [weak self] in
            self?.performPublish(
                scope: scope,
                occurrence: occurrence,
                accessToken: accessToken,
                title: title,
                artist: artist,
                album: album,
                playing: playing,
                canNext: canNext,
                position: position,
                duration: duration,
                miniWaveform: miniWaveform,
                artworkData: artworkData
            )
        }
    }

    func end() {
        queue.async { [weak self] in
            self?.performEnd()
        }
    }

    private func performPublish(
        scope: String,
        occurrence: String,
        accessToken: String,
        title: String,
        artist: String,
        album: String,
        playing: Bool,
        canNext: Bool,
        position: Double,
        duration: Double,
        miniWaveform: [Double],
        artworkData: Data?
    ) {
        guard ActivityAuthorizationInfo().areActivitiesEnabled else { return }
        if currentActivity == nil {
            currentActivity = Activity<PlaybackActivityAttributes>.activities.first
            lastScope = currentActivity?.attributes.scope
        }
        if let existing = currentActivity, lastScope != scope {
            Task { await existing.end(nil, dismissalPolicy: .immediate) }
            currentActivity = nil
            lastState = nil
        }

        // Only start a new Live Activity when actively playing; update an existing one when paused.
        if currentActivity == nil && !playing { return }

        let artworkPath = persistArtworkIfNeeded(occurrence: occurrence, data: artworkData)
        let clampedDuration = duration.isFinite ? max(0, duration) : 0
        let clampedPosition = position.isFinite ? max(0, min(clampedDuration > 0 ? clampedDuration : position, position)) : 0
        let state = PlaybackActivityAttributes.ContentState(
            title: String(title.prefix(200)),
            artist: String(artist.prefix(200)),
            album: String(album.prefix(200)),
            playing: playing,
            canNext: canNext,
            position: clampedPosition,
            duration: clampedDuration,
            updatedAt: Date(),
            miniWaveform: Array(miniWaveform.prefix(16)),
            artworkPath: artworkPath,
            accessToken: accessToken
        )

        if let lastState,
           lastOccurrence == occurrence,
           lastState.title == state.title,
           lastState.artist == state.artist,
           lastState.album == state.album,
           lastState.playing == state.playing,
           lastState.canNext == state.canNext,
           lastState.duration == state.duration,
           abs(lastState.position - state.position) < 0.75,
           lastState.miniWaveform == state.miniWaveform,
           lastState.artworkPath == state.artworkPath,
           lastState.accessToken == state.accessToken {
            return
        }

        let staleDate: Date? = (playing && clampedDuration > clampedPosition)
            ? Date().addingTimeInterval(max(5, clampedDuration - clampedPosition + 5))
            : nil
        let content = ActivityContent(state: state, staleDate: staleDate)

        if let activity = currentActivity {
            lastState = state
            lastOccurrence = occurrence
            Task { await activity.update(content) }
        } else {
            do {
                let activity = try Activity.request(
                    attributes: PlaybackActivityAttributes(scope: scope),
                    content: content,
                    pushType: nil
                )
                currentActivity = activity
                lastScope = scope
                lastOccurrence = occurrence
                lastState = state
            } catch {
                // Ignore Live Activity request errors (e.g. background start restriction).
            }
        }
    }

    private func performEnd() {
        let active = currentActivity ?? Activity<PlaybackActivityAttributes>.activities.first
        currentActivity = nil
        lastScope = nil
        lastOccurrence = nil
        lastState = nil
        lastArtworkOccurrence = nil
        lastArtworkPath = nil
        cleanupArtworkDirectory(keeping: nil)
        for activity in Activity<PlaybackActivityAttributes>.activities {
            Task { await activity.end(nil, dismissalPolicy: .immediate) }
        }
        if let active {
            Task { await active.end(nil, dismissalPolicy: .immediate) }
        }
    }

    private func persistArtworkIfNeeded(occurrence: String, data: Data?) -> String? {
        guard let data, let targetURL = PlayerWidgetSnapshot.liveActivityArtworkURL(occurrence: occurrence),
              let dir = PlayerWidgetSnapshot.liveActivityArtworkDirectory else {
            if lastArtworkOccurrence != occurrence {
                lastArtworkOccurrence = occurrence
                lastArtworkPath = nil
            }
            return nil
        }
        if lastArtworkOccurrence == occurrence, let existing = lastArtworkPath,
           FileManager.default.fileExists(atPath: existing) {
            return existing
        }
        do {
            try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            try data.write(to: targetURL, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
            cleanupArtworkDirectory(keeping: targetURL.lastPathComponent)
            lastArtworkOccurrence = occurrence
            lastArtworkPath = targetURL.path
            return targetURL.path
        } catch {
            return nil
        }
    }

    private func cleanupArtworkDirectory(keeping currentFile: String?) {
        guard let dir = PlayerWidgetSnapshot.liveActivityArtworkDirectory,
              let files = try? FileManager.default.contentsOfDirectory(atPath: dir.path) else { return }
        for file in files where file != currentFile {
            try? FileManager.default.removeItem(at: dir.appendingPathComponent(file))
        }
    }
}
#endif
