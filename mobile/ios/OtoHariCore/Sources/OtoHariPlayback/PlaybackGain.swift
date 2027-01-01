import OtoHariCore

/// Per AVPlayerItem. Allow prefetch to refine the level until audio starts.
/// When the user changes modes during playback, accept one new result for that mode.
struct PlaybackGain {
    private var mode: ReplayGain = .off
    private var audible = false
    private(set) var factor = 1.0
    private(set) var held = false
    private(set) var inferredForRetry: Double?

    mutating func select(_ requested: ReplayGain) {
        guard requested != mode else { return }
        mode = requested
        inferredForRetry = nil
        held = false
        if mode == .off { factor = 1 }
    }

    /// Seed the first audible callback synchronously. A mode change on a
    /// playing item must still let resolve() fill missing album tags and peaks
    /// from the asset before locking the new level.
    mutating func prepare(_ requested: ReplayGain, tags: Loudness) {
        select(requested)
        guard !held, tags.trackGain != nil || (requested == .album && tags.albumGain != nil) else { return }
        factor = tags.factor(requested)
    }

    // A replacement item resumes the same listen. Late metadata is for the next
    // play, even if a network change forces AVFoundation to reopen this one.
    var forRetry: Self? {
        guard held, mode != .off else { return nil }
        var copy = self
        copy.audible = false
        return copy
    }

    /// An estimated gain already includes the correct preamp and peak ceiling.
    /// Preserve the audible scale exactly when a seek or recovery reopens the item.
    func forRetry(inferredScale: Double?) -> Self? {
        guard var copy = forRetry else { return nil }
        if let inferredScale, mode == .track { copy.inferredForRetry = inferredScale }
        return copy
    }

    mutating func started() {
        guard !audible else { return }
        audible = true
        held = true
    }

    mutating func resolve(_ tags: Loudness) -> Double {
        if !held {
            factor = tags.factor(mode)
            held = audible
        }
        return factor
    }
}
