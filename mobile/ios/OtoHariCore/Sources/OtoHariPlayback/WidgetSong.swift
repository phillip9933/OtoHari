import Foundation
import OtoHariCore

/// The app receives a queue entry, never a preview or a streaming request.
public struct WidgetSong: Equatable, Sendable {
    public let id, title, artist, album: String
    public let occurrence: UUID
    public let index: Int
    public let playing, canNext: Bool
    public let position, duration: Double
    public let miniWaveform: [Double]

    init?(track: Track?, occurrence: UUID, index: Int, count: Int, repeatMode: Int,
          playing: Bool, preview: Bool, more: Bool = false, autoplay: Bool = false,
          position: Double = 0, duration: Double = 0, miniWaveform: [Double] = []) {
        guard let track, !preview, index >= 0, index < count else { return nil }
        id = track.id
        title = track.title
        artist = track.artistName
        album = track.albumTitle
        self.occurrence = occurrence
        self.index = index
        self.playing = playing
        canNext = more || autoplay || PlaybackSource.skip(index: index, count: count, repeatMode: repeatMode, forward: true) != nil
        self.position = position.isFinite ? max(0, position) : 0
        self.duration = duration.isFinite ? max(0, duration) : 0
        self.miniWaveform = miniWaveform.isEmpty ? [] : MiniWaveform.normalize(miniWaveform)
    }

    /// The shipping widget identifies a song by profile, track and index. A replacement
    /// at the same index in the running app must invalidate controls from the old queue.
    public func replaces(_ previous: WidgetSong?) -> Bool {
        guard let previous else { return false }
        return occurrence != previous.occurrence && id == previous.id && index == previous.index
    }

    func accepts(_ action: String) -> Bool {
        switch action {
        case "open", "previous": return true
        case "play": return !playing
        case "pause": return playing
        case "next": return canNext
        default: return false
        }
    }
}

#if os(iOS)
import MediaPlayer

/// Supplied only by the opt-in iPhone app target. The owner is an opaque, server-scoped profile key.
@MainActor
public protocol WidgetSink: AnyObject {
    func select(owner: String)
    func publish(owner: String, song: WidgetSong, artwork: MPMediaItemArtwork?)
    func action(_ url: URL, owner: String, song: WidgetSong) -> String?
    func clear()
}

@MainActor
extension LibraryPlayer {
    var widgetSong: WidgetSong? {
        let trackDuration = duration > 0 ? duration : (current?.durationSeconds ?? 0)
        return WidgetSong(
            track: current,
            occurrence: occurrence,
            index: index,
            count: queue.count,
            repeatMode: repeatMode,
            playing: playing,
            preview: !preview.target.allowsQueueSettings,
            more: canPageForward || canRequestStationNext,
            autoplay: canAutoplayNext,
            position: currentPlaybackPosition,
            duration: trackDuration,
            miniWaveform: cachedMiniWaveform
        )
    }

    @discardableResult
    public func performWidgetAction(_ url: URL, owner: String, sink: WidgetSink) -> Bool {
        guard let song = widgetSong, let action = sink.action(url, owner: owner, song: song),
              song.accepts(action) else { return false }
        switch action {
        case "play": resume()
        case "pause": pause()
        case "previous": previous()
        case "next": next()
        default: break
        }
        return true
    }
}
#endif
