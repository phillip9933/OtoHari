/// A route loss, explicit pause or track replacement cancels the right to auto-resume.
struct Interruption {
    private var pending = false
    mutating func begin(wasPlaying: Bool, routeDisconnected: Bool = false) {
        pending = wasPlaying && !routeDisconnected
    }
    mutating func cancel() { pending = false }
    mutating func end(permitted: Bool) -> Bool {
        defer { cancel() }
        return permitted && pending
    }
}
