import Foundation
import OtoHariCore

/// A sample can own the transport before its audio is ready, or after a lookup failed.
/// In either case Pause remains available, but Play, skip and seek must not reach the queue.
enum TransportTarget: Equatable {
    case queue, sample, unavailable

    init(previewOpen: Bool, ready: Bool) {
        if !previewOpen { self = .queue }
        else { self = ready ? .sample : .unavailable }
    }

    var allowsNavigation: Bool { self != .unavailable }
    var allowsQueueSettings: Bool { self == .queue }
}

/// The queue and a Discover sample have independent timing, navigation and artwork.
struct RemoteTransport: Equatable {
    let title, artist, album: String
    let index, count: Int
    let elapsed, duration, rate: Double
    let previous, next, seek: Bool

    init?(title: String, artist: String, album: String, index: Int, count: Int, repeatMode: Int,
          position: Double, duration: Double, rate: Double, seek: Bool, sample: Bool = false, more: Bool = false) {
        guard index >= 0, index < count else { return nil }
        self.title = title
        self.artist = artist
        self.album = album
        self.index = index
        self.count = count
        self.duration = duration.isFinite && duration > 0 ? duration : 0
        let value = position.isFinite ? max(0, position) : 0
        elapsed = self.duration > 0 ? min(value, self.duration) : value
        self.rate = rate.isFinite ? max(0, rate) : 0
        self.seek = seek && self.duration > 0
        previous = (!sample && self.seek) || PlaybackSource.skip(index: index, count: count, repeatMode: repeatMode, forward: false) != nil
        next = (!sample && more) || PlaybackSource.skip(index: index, count: count, repeatMode: repeatMode, forward: true) != nil
    }

    static func sample(_ clips: [PreviewClip], index: Int, position: Double, duration: Double, playing: Bool) -> Self? {
        guard clips.indices.contains(index), duration.isFinite, duration > 0 else { return nil }
        let clip = clips[index]
        return Self(title: clip.title, artist: clip.artist, album: "Preview", index: index, count: clips.count,
                    repeatMode: 0, position: position, duration: duration, rate: playing ? 1 : 0, seek: true, sample: true)
    }
}

/// A TV Play/Pause press can be delivered to both the focused SwiftUI view and MediaPlayer.
/// Consume only the matching cross-source echo. Rapid presses from one source still count.
struct TVPlayPause {
    enum Source { case view, system }
    private var recent: (Source, TimeInterval)?

    mutating func accept(_ source: Source, at time: TimeInterval = ProcessInfo.processInfo.systemUptime) -> Bool {
        if let (other, previous) = recent, source != other, (0..<0.15).contains(time - previous) {
            recent = nil
            return false
        }
        recent = (source, time)
        return true
    }
}

/// Queue settings never apply to a preview, even if its load finishes
/// between delivery of a system command and execution on the main actor.
struct RemoteQueueOptions {
    let repeatMode: Int
    let shuffle: Bool
    let canShuffle: Bool

    init?(current: Int, count: Int, preview: Bool, repeatMode: Int, order: UpcomingOrder) {
        guard !preview, current >= 0, current < count else { return nil }
        self.repeatMode = repeatMode
        shuffle = order.shuffled
        canShuffle = order.canToggle(current)
    }

    func shouldToggle(_ desired: Bool) -> Bool { canShuffle && desired != shuffle }
}
