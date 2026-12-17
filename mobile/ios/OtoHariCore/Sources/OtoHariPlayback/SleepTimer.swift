/// Keep edits separate from the running timer, including when the listener switches modes.
public struct SleepDraft: Sendable {
    public var minutes = true
    public var finish = false
    private var duration = 15
    private var tracks = 1
    public init() {}
    public var limit: Int { minutes ? 240 : 99 }
    public var count: Int {
        get { minutes ? duration : tracks }
        set {
            let value = min(limit, max(1, newValue))
            if minutes { duration = value } else { tracks = value }
        }
    }
}

/// Use continuous time so changing the device clock or playback rate cannot move a deadline.
struct SleepTimer {
    private(set) var deadline: ContinuousClock.Instant?
    private(set) var tracks = 0
    private var finish = false

    mutating func start(_ count: Int, minutes: Bool, finish: Bool, now: ContinuousClock.Instant = .now) {
        guard (1...(minutes ? 240 : 99)).contains(count) else { return }
        tracks = minutes ? 0 : count
        deadline = minutes ? now.advanced(by: .seconds(count * 60)) : nil
        self.finish = minutes && finish
    }

    static func waitForCheck(until deadline: ContinuousClock.Instant) async throws {
        let wake = min(deadline, ContinuousClock.now.advanced(by: .seconds(15)))
        try await Task.sleep(until: wake, clock: .continuous)
    }

    mutating func check(playing: Bool, now: ContinuousClock.Instant = .now) -> Bool {
        guard let deadline, now >= deadline else { return false }
        if finish && playing {
            start(1, minutes: false, finish: false)
            return false
        }
        self = SleepTimer()
        return true
    }

    mutating func transition(automatic: Bool) -> Bool {
        guard tracks > 0 else { return false }
        if !automatic { tracks = 0; return false }
        tracks -= 1
        return tracks == 0
    }

    func label(now: ContinuousClock.Instant = .now) -> String? {
        if tracks == 1 { return "End of track" }
        if tracks > 1 { return "\(tracks) tracks" }
        guard let deadline else { return nil }
        let remaining = now.duration(to: deadline).components
        let seconds = remaining.seconds + (remaining.attoseconds > 0 ? 1 : 0)
        return "\(max(1, (seconds + 59) / 60)) min" + (finish ? " + finish track" : "")
    }
}
