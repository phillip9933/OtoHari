import Foundation
import OtoHariCore

/// One or two compact JSON lines in the same atomic file. Legacy caches
/// contain just the first. A bad undo record should not lose the current queue.
struct QueueRecovery: Sendable {
    let current: QueueSnapshot
    let previous: QueueSnapshot?
    static let maxBytes = QueueSnapshot.maxBytes * 2 + 1

    func encoded() -> Data? {
        guard var data = current.recoveryData() else { return nil }
        if let undo = previous?.recoveryData() {
            data.append(10)
            data.append(undo)
        }
        return data
    }

    static func decode(_ data: Data) -> Self? {
        guard data.count <= maxBytes else { return nil }
        let rows = data.split(separator: 10, maxSplits: 1, omittingEmptySubsequences: false)
        guard let active = QueueSnapshot.decode(rows[0]) else { return nil }
        return Self(current: active, previous: rows.count > 1 ? QueueSnapshot.decode(rows[1]) : nil)
    }
}

/// A batch owns the newest snapshot until the writer starts. Reads and sign-out
/// break coalescing so a later save can never replace an earlier operation.
/// All mutable state, including the batch value, is accessed under the same lock.
final class CheckpointWrites: @unchecked Sendable {
    private final class Batch: @unchecked Sendable {
        var value: QueueRecovery
        init(_ value: QueueRecovery) { self.value = value }
    }
    private let lock = NSLock()
    private var pending: Batch?

    func barrier() {
        lock.lock()
        pending = nil
        lock.unlock()
    }

    func offer(_ value: QueueRecovery) -> (@Sendable () -> QueueRecovery)? {
        lock.lock()
        defer { lock.unlock() }
        if let pending {
            pending.value = value
            return nil
        }
        let batch = Batch(value)
        pending = batch
        return { [self] in
            lock.lock()
            defer { lock.unlock() }
            if pending === batch { pending = nil }
            return batch.value
        }
    }
}
