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
        let correction: Bool
    }

    enum Result { case ignore, seekAgain, resume, stayPaused, failed }

    // A successful seek callback tells us where the timebase landed. It
    // doesn't guarantee that there is any playable audio at that location.
    private(set) var awaitingMedia = false

    mutating func checkMedia(stream: Bool, empty: Bool, likely: Bool, bufferedAhead: Double,
                             availableLocally: Bool = false) {
        guard awaitingMedia else { return }
        // A keep-up forecast can outlive the data at the old seek position.
        // Trust it alone only for complete files, which may report no ranges.
        if !stream || !empty || bufferedAhead > 0.05 || (availableLocally && likely) {
            awaitingMedia = false
        }
    }

    private var latest: Request?
    private var inFlight: UUID?
    var pending: Bool { latest != nil }
    // A newer drag can be queued behind a hung seek. Recovery uses the newest target.
    var waitingFor: UUID? { inFlight == nil ? nil : latest?.id }

    mutating func set(_ seconds: Double) {
        guard seconds.isFinite, seconds >= 0 else { return }
        awaitingMedia = false
        latest = Request(seconds: seconds, correction: false)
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

    mutating func complete(_ id: UUID, finished: Bool, playing: Bool, itemFailed: Bool = false,
                           landed: Double = .nan) -> Result {
        guard inFlight == id else { return .ignore }
        inFlight = nil
        guard let target = latest, target.id == id else { return .seekAgain }
        latest = nil
        if itemFailed { return .failed }
        // An interrupted seek or a restricted seekable range can leave the
        // paused item at the old position. Retry once with a fresh request ID.
        // A permanently limited stream must still resume at its actual clock.
        let missed = landed.isFinite && abs(landed - target.seconds) > 0.1
        if !target.correction && (!finished || missed) {
            latest = Request(seconds: target.seconds, correction: true)
            return .seekAgain
        }
        awaitingMedia = true
        return playing ? .resume : .stayPaused
    }
}

/// The end notification can arrive before AVQueuePlayer switches items.
/// Give gapless promotion the first opportunity. Never infer an end just
/// because the scrubber reached the advertised duration.
struct PlaybackEnd {
    // Only after a confirmed terminal boundary. Library metadata may be
    // rounded or stale, so never use it to invent a new playback position.
    static func finalTime(decodedDuration: Double) -> Double? {
        guard decodedDuration.isFinite, decodedDuration > 0, decodedDuration <= 604800 else { return nil }
        return decodedDuration
    }

    private var deadline: ContinuousClock.Instant?

    mutating func reported(now: ContinuousClock.Instant = .now) {
        if deadline == nil { deadline = now.advanced(by: .milliseconds(500)) }
    }

    mutating func cancel() { deadline = nil }

    mutating func takeIfOverdue(now: ContinuousClock.Instant = .now) -> Bool {
        guard let deadline, now >= deadline else { return false }
        cancel()
        return true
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

/// AVPlayer takes a time preference, not a byte limit. Estimate from the
/// actual HTTP representation. Zero leaves buffering under system control.
enum SongBuffer {
    static func cellularPreference(in defaults: UserDefaults, owner: String) -> Bool {
        defaults.object(forKey: owner + ".bufferOnCellular") as? Bool ?? true
    }

    static func allowsReadAhead(route: StreamRecovery.Route?, constrained: Bool,
                                expensive: Bool, cellular: Bool) -> Bool {
        guard !constrained else { return false }
        switch route {
        case .cellular: return cellular
        case .wifi, .ethernet: return !expensive
        case .other, nil: return false
        }
    }

    static func seconds(duration: Double, bytes: Int64?, enabled: Bool) -> Double {
        guard enabled, duration.isFinite, duration > 0, duration <= 604800,
              let bytes, bytes > 0 else { return 0 }
        return min(300, duration, duration * (48 * 1024 * 1024) / Double(bytes))
    }
}

/// One upcoming queue entry. Index matters even for identical adjacent tracks.
struct PlaybackSource: Equatable {
    fileprivate(set) var index: Int
    let track: Track
    let file: URL?
    let localSource: String?
    let fromCache: Bool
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
        self.fromCache = local?.cached == true
        self.quality = local == nil ? quality : StreamQuality()
    }

    // Only retry an original FLAC as a single bounded transfer after the
    // listener taps Retry. Keep network, permission and certificate errors
    // on the normal path and never change the selected quality.
    func retryAsFile(problem: PlaybackProblem?, position: Double, metered: Bool) -> Bool {
        !metered && file == nil && position == 0 && quality.codec == .original &&
            track.format?.lowercased() == "flac" && (problem == .range || problem == .decoder || problem == .http(416))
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

/// A connection loss while preloading must not disable the next handoff
/// for the entire song. Use the player tick and the normal read-ahead gates.
/// Never retry a rejected request, a decoder failure or a local file.
struct NextPreparationFailure {
    let source: PlaybackSource
    private let retryAfter: TimeInterval?

    init(_ source: PlaybackSource, transportFailure: Bool = false, previous: Self? = nil,
         now: TimeInterval = ProcessInfo.processInfo.systemUptime) {
        self.source = source
        retryAfter = transportFailure && source.file == nil && previous?.source != source ? now + 2 : nil
    }

    func blocks(_ next: PlaybackSource, now: TimeInterval = ProcessInfo.processInfo.systemUptime) -> Bool {
        guard next == source else { return false }
        guard let retryAfter else { return true }
        return now < retryAfter
    }

    var status: InterfaceLabel { retryAfter == nil ? .fadeNextFailed : .fadeWaiting }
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
    var pendingEnd = PlaybackEnd()
    private var signalFormat: StreamInfo.DecoderFormat?
    var signal: StreamInfo {
        // Wait for the decoder, then reuse the format across player clock ticks.
        if signalFormat == nil { signalFormat = StreamInfo.format(item) }
        let delivery = stream.map { StreamDelivery(quality: source.quality, wifi: source.wifi,
                                                  opusSupported: $0.opusSupported, result: $0.response) }
        return StreamInfo(source: source.localSource ?? stream?.playbackSource ?? "DN stream",
                          decoder: signalFormat, delivery: delivery)
    }
    private var stream: LibraryStream?
    var retryable: Bool? { stream?.retryable }
    var problem: PlaybackProblem? { stream?.problem }
    var attemptedSignal: StreamInfo {
        let delivery = stream.map { StreamDelivery(quality: source.quality, wifi: source.wifi,
                                                  opusSupported: $0.opusSupported, result: nil) }
        return StreamInfo(source: source.localSource ?? "DN stream", decoder: nil, delivery: delivery)
    }

    /// Each decoder gets a fresh asset. Never fall back to scanning item.asset
    /// while the player is using it, even for a locally cached song.
    func independentAsset(for use: AudioAssetUse = .analysis) -> AVURLAsset? {
        if let file = source.file { return use.asset(at: file) }
        return stream?.makeAsset(for: use)
    }

    // The queued item owns the loader until promotion. Abandoning the
    // standby must leave the queued item and its normal intro playable.
    init?(shadowing original: PlaybackItem) {
        guard let asset = original.independentAsset(for: .playback) else { return nil }
        source = original.source
        routeRevision = original.routeRevision
        item = AVPlayerItem(asset: asset)
    }

    func takeStream(from original: PlaybackItem) {
        // The queue may have advanced its history window while the fade was prepared.
        source = original.source
        stream = original.stream
        original.stream = nil
    }

    var bufferedAudio: CapturedAudio? { stream?.bufferedAudio }
    var availableLocally: Bool { source.file != nil || stream?.stagedInFull == true || stream?.bufferedInFull == true }

    func deferUpcoming(remaining: Double) -> Bool {
        remaining > 30 && stream?.canFill == true
    }

    func updateBuffer(duration: Double, enabled: Bool) {
        stream?.readAhead(enabled)
        let target = SongBuffer.seconds(duration: duration, bytes: stream?.validatedSize, enabled: enabled)
        if item.preferredForwardBufferDuration != target { item.preferredForwardBufferDuration = target }
    }

    private var hasPlayed = false
    func beganPlaying(downloads: SavedMusic?) {
        guard !hasPlayed else { return }
        hasPlayed = true
        stream?.capture?.activate()
        downloads?.touchCached(source.track.id)
    }

    init(_ source: PlaybackSource, session: DroppedNeedle.LibrarySession, downloads: SavedMusic?,
         routeRevision: UInt64, stageOriginal: Bool = false) throws {
        self.routeRevision = routeRevision
        self.source = source
        if let file = source.file {
            stream = nil
            item = AVPlayerItem(asset: AudioAssetUse.playback.asset(at: file))
        } else {
            let opus = AVURLAsset.isPlayableExtendedMIMEType("audio/ogg; codecs=\"opus\"")
            let converted = source.quality.codec == .original ? nil :
                try session.stream(source.track, quality: source.quality, opusSupported: opus)
            let loader = LibraryStream(request: try session.stream(source.track), converted: converted, opusSupported: opus,
                                       capture: downloads?.capture(source.track), originalFormat: source.track.format,
                                       stageOriginal: stageOriginal && converted == nil)
            stream = loader
            item = AVPlayerItem(asset: loader.makeAsset(for: .playback))
        }
    }

    func close() {
        sound.reset()
        stream?.close()
    }
}
#endif
