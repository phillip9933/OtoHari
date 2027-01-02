#if DN_PLAYER_WIDGET
import ActivityKit
import Combine
import Foundation
import MediaPlayer
import OtoHariCore
import OtoHariPlayback

/// Reuse the shipping snapshot and renderer. The native profile key already includes
/// both the server and the listener, so no server URL or login is needed here.
@MainActor
final class NativeWidget: WidgetSink {
    private let publisher = WidgetPublishing()
    private let namespace = "otohari.native.v1"
    private var previous: WidgetSong?
    private weak var player: LibraryPlayer?
    private var companion: CompanionState?
    private var reading: Task<Void, Never>?
    private var savedChanges: AnyCancellable?
    private var observer: UUID?
    private var edits = [CompanionState.Field: UUID]()

    var activitiesAllowed: Bool {
        if #available(iOS 17.0, *) { return ActivityAuthorizationInfo().areActivitiesEnabled }
        return false
    }

    func setPlaybackCardEnabled(_ enabled: Bool) {
        publisher.setPlaybackCardEnabled(enabled)
        if !enabled { resetCompanion() }
    }

    static func recognizes(_ url: URL) -> Bool {
        guard let host = PlayerWidgetSnapshot.hostID, url.scheme == host + ".widgets" else { return false }
        let saved = PlayerWidgetSnapshot.read()
        // Reject malformed or expired links before attempting a cold start. The
        // active profile and queue occurrence are checked again after restoration.
        return PlayerWidgetSnapshot.action(url.absoluteString, hostID: host,
                                           occurrence: saved?.occurrence, saved: saved) != nil
    }

    func select(owner: String, player: LibraryPlayer) {
        resetCompanion()
        self.player = player
        previous = nil
        publisher.owner(server: namespace, user: owner)
    }

    func publish(owner: String, song: WidgetSong, artwork: MPMediaItemArtwork?) {
        if song.replaces(previous) { publisher.clear() }
        if previous?.occurrence != song.occurrence { resetCompanion() }
        previous = song
        if publisher.playbackCardEnabled, activitiesAllowed, let player {
            if companion == nil { startCompanion(song, player: player) }
            updateQueue(player)
        } else if companion != nil { resetCompanion() }
        publisher.publish(server: namespace, user: owner,
                          track: ["id": song.id, "title": song.title, "artist": song.artist, "album": song.album],
                          index: song.index, playing: song.playing, canNext: song.canNext, art: artwork,
                          position: song.position, duration: song.duration, rate: song.rate, miniWaveform: song.miniWaveform,
                          companion: companion)
    }

    private func updateQueue(_ player: LibraryPlayer) {
        let queue = player.widgetQueue
        companion?.shuffled = queue.shuffled
        companion?.repeatMode = queue.repeatMode
        companion?.upNext = queue.next
    }

    private func startCompanion(_ song: WidgetSong, player: LibraryPlayer) {
        companion = CompanionState()
        observer = OtoHariIntentBridge.shared.addFeedbackObserver { [weak self] event in
            guard let self, event.trackID == self.previous?.id else { return }
            // Other surfaces can finish saving after a profile change. Their
            // events only identify a track, so read back from the active account.
            if self.edits[event.favorite != nil ? .favorite : .rating] == nil {
                self.refreshFeedback()
                return
            }
            if let favorite = event.favorite { self.companion?.favorite = favorite }
            if let rating = event.rating { self.companion?.rating = rating }
            self.companion?.failed = false
            self.player?.refreshWidget()
        }
        // Observe just this song. An unrelated download or sync must not cause server reads.
        if let store = player.downloads {
            savedChanges = store.$feedback.combineLatest(store.$ready)
                .removeDuplicates { old, new in
                    old.1 == new.1 && old.0[song.id, .favorite] == new.0[song.id, .favorite] &&
                        old.0[song.id, .rating] == new.0[song.id, .rating]
                }
                .dropFirst().receive(on: DispatchQueue.main)
                .sink { [weak self] _ in self?.refreshFeedback() }
        }
        refreshFeedback()
    }

    func refreshFeedback() {
        guard let player, let previous, let before = companion else { return }
        reading?.cancel()
        reading = Task { [weak self, weak player] in
            guard let player, !Task.isCancelled else { return }
            let marks = await player.widgetFeedback()
            guard let self, !Task.isCancelled, self.previous?.occurrence == previous.occurrence,
                  player.current?.id == previous.id else { return }
            if self.companion?.favorite == before.favorite { self.companion?.favorite = marks.favorite }
            if self.companion?.rating == before.rating { self.companion?.rating = marks.rating }
            self.reading = nil
            player.refreshWidget()
        }
    }

    /// Only successful feedback edits require a library refresh. Queue changes
    /// publish their own updates and never cause the app to navigate.
    func apply(_ change: CompanionState.Change, access: UUID, player: LibraryPlayer) async -> Bool {
        guard player === self.player, let song = previous, companion != nil else { return false }
        if change.field == .favorite || change.field == .rating { await reading?.value }
        guard !Task.isCancelled, player.isCurrentWidgetEntry(song, sink: self),
              player === self.player, publisher.playbackCardEnabled, activitiesAllowed else { return false }
        updateQueue(player)
        guard publisher.cardAccess == access,
              companion?.accepts(change, access: access, saved: PlayerWidgetSnapshot.read()) == true,
              edits[change.field] == nil else { return false }
        let ticket = UUID()
        edits[change.field] = ticket
        defer { if edits[change.field] == ticket { edits[change.field] = nil } }
        let result: OtoHariIntentOutcome
        switch change.field {
        case .favorite: result = await player.setCurrentFavorite(enabled: change.to == 1)
        case .rating: result = await player.rateCurrentTrack(stars: change.to)
        case .shuffle: player.toggleShuffle(); return false
        case .repeatMode: player.repeatMode = change.to; return false
        }
        if !result.succeeded, edits[change.field] == ticket {
            companion?.failed = true
            player.refreshWidget()
        }
        return result.succeeded
    }

    private func resetCompanion() {
        reading?.cancel()
        reading = nil
        savedChanges = nil
        if let observer { OtoHariIntentBridge.shared.removeFeedbackObserver(observer) }
        observer = nil
        companion = nil
        edits.removeAll()
    }

    func action(_ url: URL, owner: String, song: WidgetSong) -> String? {
        guard previous?.occurrence == song.occurrence else { return nil }
        return publisher.action(url.absoluteString, server: namespace, user: owner, track: song.id, index: song.index)
    }

    func clear() {
        resetCompanion()
        previous = nil
        publisher.clear()
    }
}
#endif
