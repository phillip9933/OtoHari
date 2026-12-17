import Foundation
import OtoHariCore

/// A saved queue has no AVPlayerItem until Play. Keep the original offset even
/// if an old duration tag is missing or shorter than the last decoded position.
struct PausedTimeline {
    let position: Double
    let duration: Double
    var progress: Double { duration > 0 ? min(position / duration, 1) : 0 }

    init(track: Track?, offset: Double) {
        position = offset.isFinite ? max(0, offset) : 0
        if let seconds = track?.durationSeconds, seconds >= 0.001, seconds <= 604800 {
            duration = seconds
        } else { duration = 0 }
    }

    func seek(_ seconds: Double) -> Double? {
        guard seconds.isFinite, duration > 0 else { return nil }
        return max(0, min(seconds, duration - 0.001))
    }
}

/// AVPlayer can report zero or an old time while a converted song is loading.
/// Keep the listener's latest target until the current item's exact seek completes.
struct PlaybackSeek {
    struct Request {
        let id = UUID()
        let seconds: Double
    }

    enum Result { case ignore, seekAgain, resume, stayPaused, failed }

    private var latest: Request?
    private var inFlight: UUID?
    var pending: Bool { latest != nil }

    mutating func set(_ seconds: Double) {
        guard seconds.isFinite, seconds >= 0 else { return }
        latest = Request(seconds: seconds)
    }

    func position(clock: @autoclosure () -> Double, previous: Double) -> Double {
        if let latest { return latest.seconds }
        let seconds = clock()
        return seconds.isFinite && seconds >= 0 ? seconds : previous
    }

    mutating func begin(ready: Bool) -> Request? {
        guard ready, inFlight == nil, let latest else { return nil }
        inFlight = latest.id
        return latest
    }

    mutating func complete(_ id: UUID, finished: Bool, playing: Bool, itemFailed: Bool = false) -> Result {
        guard inFlight == id else { return .ignore }
        inFlight = nil
        guard latest?.id == id else { return .seekAgain }
        latest = nil
        // A route change can cancel a seek on an otherwise healthy item.
        // Release the optimistic offset and let the next tick read the item clock.
        if !finished && itemFailed { return .failed }
        return playing ? .resume : .stayPaused
    }
}

/// Values from the opened stream, independent of later settings and network changes.
public struct StreamDelivery: Equatable {
    public let profile, requested: String
    public let response: String?

    enum Response: String {
        case direct = "Original file"
        case converted = "Live conversion"
        case declined = "Original after conversion declined"
    }

    init(quality: StreamQuality, wifi: Bool?, opusSupported: Bool, result: Response?) {
        profile = wifi.map { $0 ? "Wi-Fi" : "Mobile data" } ?? "Mobile data (connection unknown)"
        let codec: Codec = quality.codec == .opus && !opusSupported ? .mp3 : quality.codec
        requested = codec == .original ? "Original" : "\(codec.rawValue) · \(quality.kbps) kbps"
        response = result?.rawValue
    }
}

/// One upcoming queue entry. Index matters even for identical adjacent tracks.
struct PlaybackSource: Equatable {
    fileprivate(set) var index: Int
    let track: Track
    let file: URL?
    let localSource: String?
    let quality: StreamQuality

    let wifi: Bool?

    // A profile change or promoting a cache entry must not discard the same prepared audio.
    static func == (lhs: Self, rhs: Self) -> Bool {
        lhs.index == rhs.index && lhs.track == rhs.track && lhs.file == rhs.file && lhs.quality == rhs.quality
    }

    init(index: Int, track: Track, saved: SavedTrack? = nil, quality: StreamQuality, wifi: Bool? = nil) {
        let local = saved.flatMap { $0.track.id == track.id ? $0 : nil }
        self.wifi = local == nil ? wifi : nil
        self.index = index
        self.track = track
        self.file = local?.file
        self.localSource = local?.playbackSource
        self.quality = local == nil ? quality : StreamQuality()
    }

    static func next(index: Int, count: Int, repeatMode: Int, sleepTracks: Int) -> Int? {
        guard index >= 0, index < count, sleepTracks != 1 else { return nil }
        if repeatMode == 1 { return index }
        if index + 1 < count { return index + 1 }
        return repeatMode == 2 ? 0 : nil
    }

    // The remote preview follows the decoder, including a pending sleep boundary.
    static func upcoming(index: Int, count: Int, repeatMode: Int, sleepTracks: Int) -> [Int] {
        var positions = [Int]()
        var current = index
        for offset in 0..<min(3, max(0, count)) {
            let remaining = sleepTracks > 0 ? sleepTracks - offset : 0
            guard let target = next(index: current, count: count, repeatMode: repeatMode, sleepTracks: remaining),
                  !positions.contains(target) else { break }
            positions.append(target)
            current = target
        }
        return positions
    }

    static func skip(index: Int, count: Int, repeatMode: Int, forward: Bool) -> Int? {
        guard index >= 0, index < count else { return nil }
        let target = index + (forward ? 1 : -1)
        if target >= 0 && target < count { return target }
        return repeatMode == 2 ? (forward ? 0 : count - 1) : nil
    }

    // A swipe always chooses the adjacent item. Only the transport button supplies
    // a restart position, and only when the current item can actually seek.
    static func shouldRestart(index: Int, count: Int, repeatMode: Int, position: Double?) -> Bool {
        guard index >= 0, index < count, let position, position.isFinite else { return false }
        return position > 3 || (index == 0 && (repeatMode != 2 || count == 1))
    }

    enum Boundary: Equatable {
        case promote, select(Int), stop
    }

    // Recheck the actual queue after the player advances. A removal, repeat change or
    // sleep deadline can invalidate a scheduled item before its notification arrives.
    static func boundary(index: Int, queue: [Track], repeatMode: Int, advanced: PlaybackSource?,
                         playing: Bool, sleep: Bool) -> Boundary {
        guard !sleep, let target = next(index: index, count: queue.count, repeatMode: repeatMode, sleepTracks: 0)
        else { return .stop }
        if let advanced, advanced.index == target, advanced.track == queue[target] { return .promote }
        return playing ? .select(target) : .stop
    }

    func canKeepPrepared(for replacement: PlaybackSource) -> Bool {
        file == nil && replacement.file != nil && index == replacement.index && track == replacement.track
    }

    func shouldPrepare(playing: Bool, duration: Double, position: Double, speed: Float, metered: Bool,
                       readingAhead: Bool = false) -> Bool {
        guard playing else { return false }
        if file != nil { return true }
        if !metered && quality.codec == .original {
            // Give the cache a head start, but leave time for Smart Fade analysis at 48 seconds.
            return !readingAhead || !duration.isFinite || duration <= 0 || !position.isFinite ||
                duration - position <= 55 * max(1, Double(speed))
        }
        return duration.isFinite && duration > 0 && position.isFinite && position >= 0 &&
            duration - position <= 30 * Double(speed)
    }
}

#if canImport(AVFoundation)
import AVFoundation

extension AVPlayerItem {
    /// Reading currentTime() can wait on MediaToolbox's item lock while the
    /// decoder starts. Read the item's playback timebase instead. It tracks
    /// buffering, speed and pause, and is absent before attachment or after
    /// an advance. Never infer progress from wall time.
    var playbackSeconds: Double {
        guard status == .readyToPlay, let timebase else { return .nan }
        return CMTimebaseGetTime(timebase).seconds
    }
}

/// The loader and processing mix live exactly as long as the item they belong to.
@MainActor
final class PlaybackItem {
    private(set) var source: PlaybackSource
    let routeRevision: UInt64

    func reindex(_ index: Int) { source.index = index }

    let item: AVPlayerItem
    let sound = ItemSound()
    var albumIntro = false
    private var signalFormat = ""
    var signal: StreamInfo {
        // Wait for the decoder, then reuse the format across player clock ticks.
        if signalFormat.isEmpty { signalFormat = StreamInfo.format(item) }
        let delivery = stream.map { StreamDelivery(quality: source.quality, wifi: source.wifi,
                                                  opusSupported: $0.opusSupported, result: $0.response) }
        return StreamInfo(source: source.localSource ?? stream?.playbackSource ?? "DN stream",
                          format: signalFormat, delivery: delivery)
    }
    private var stream: LibraryStream?
    var retryable: Bool? { stream?.retryable }

    // AVPlayerItems cannot be shared across players. Borrow the queued item's
    // asset while preparing, then move loader ownership only on promotion.
    init(shadowing original: PlaybackItem) {
        source = original.source
        routeRevision = original.routeRevision
        item = AVPlayerItem(asset: original.item.asset)
    }

    func takeStream(from original: PlaybackItem) {
        // The queue may have advanced its history window while the fade was prepared.
        source = original.source
        stream = original.stream
        original.stream = nil
    }

    private var hasPlayed = false
    func beganPlaying(downloads: SavedMusic?) {
        guard !hasPlayed else { return }
        hasPlayed = true
        stream?.capture?.activate()
        downloads?.touchCached(source.track.id)
    }

    init(_ source: PlaybackSource, session: DroppedNeedle.LibrarySession, downloads: SavedMusic?,
         routeRevision: UInt64) throws {
        self.routeRevision = routeRevision
        self.source = source
        if let file = source.file {
            stream = nil
            item = AVPlayerItem(url: file)
        } else {
            let opus = AVURLAsset.isPlayableExtendedMIMEType("audio/ogg; codecs=\"opus\"")
            let converted = source.quality.codec == .original ? nil :
                try session.stream(source.track, quality: source.quality, opusSupported: opus)
            let loader = LibraryStream(request: try session.stream(source.track), converted: converted, opusSupported: opus,
                                       capture: downloads?.capture(source.track))
            stream = loader
            item = AVPlayerItem(asset: loader.asset)
        }
    }

    func close() {
        sound.reset()
        stream?.close()
    }
}
#endif
