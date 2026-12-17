import Foundation

/// UIKit shares one timer across windows, including overlapping full-screen presentations.
public struct PlayerIdleTimer {
    private var owners = Set<UUID>()
    private var previous = false

    public init() {}

    public static func shouldHold(enabled: Bool, active: Bool, television: Bool, rendering: Bool) -> Bool {
        enabled && active && (!television || rendering)
    }

    /// Only the first arrival and final departure can change system state.
    public mutating func update(id: UUID, hold: Bool, current: Bool) -> Bool? {
        if hold {
            guard owners.insert(id).inserted, owners.count == 1 else { return nil }
            previous = current
            return current ? nil : true
        }
        guard owners.remove(id) != nil, owners.isEmpty else { return nil }
        return previous == current ? nil : previous
    }
}
