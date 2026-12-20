import Foundation

/// The full queue, player and Jam sheets can all be visible during a transition.
/// Share one decoded thumbnail per album and cancel only after its last row leaves.
@MainActor
package final class QueueCovers<Key: Hashable, Value> {
    private final class Request {
        let read: @MainActor () async -> Value?
        var listeners = [UUID: CheckedContinuation<Value?, Never>]()
        var work: Task<Void, Never>?

        init(_ read: @escaping @MainActor () async -> Value?) { self.read = read }
    }

    private let parallelism: Int
    private let capacity: Int
    private var active = 0
    private var requests = [Key: Request]()
    private var waiting = [Key]()
    private var recent = [(key: Key, image: Value)]()

    init(parallelism: Int = 3, capacity: Int = 48) {
        self.parallelism = max(1, parallelism)
        self.capacity = max(1, capacity)
    }

    package func cached(_ key: Key) -> Value? {
        recent.first(where: { $0.key == key })?.image
    }

    package func image(_ key: Key, read: @escaping @MainActor () async -> Value?) async -> Value? {
        guard !Task.isCancelled else { return nil }
        if let i = recent.firstIndex(where: { $0.key == key }) {
            let hit = recent.remove(at: i)
            recent.append(hit)
            return hit.image
        }
        let listener = UUID()
        let result = await withTaskCancellationHandler {
            await withCheckedContinuation { (reply: CheckedContinuation<Value?, Never>) in
                if let pending = requests[key] {
                    pending.listeners[listener] = reply
                } else {
                    if waiting.count >= 64 { discard(waiting.removeFirst()) }
                    let request = Request(read)
                    request.listeners[listener] = reply
                    requests[key] = request
                    waiting.append(key)
                    drain()
                }
            }
        } onCancel: {
            Task { @MainActor in self.cancel(key, listener) }
        }
        return Task.isCancelled ? nil : result
    }

    private func drain() {
        while active < parallelism, !waiting.isEmpty {
            let key = waiting.removeFirst()
            guard let request = requests[key] else { continue }
            active += 1
            request.work = Task {
                let image = Task.isCancelled ? nil : await request.read()
                // Even a cancelled network read occupies its slot until it returns.
                active -= 1
                defer { drain() }
                guard requests[key] === request else { return }
                requests[key] = nil
                if let image {
                    if recent.count >= capacity { recent.removeFirst() }
                    recent.append((key, image))
                }
                for listener in request.listeners.values { listener.resume(returning: image) }
            }
        }
    }

    private func cancel(_ key: Key, _ listener: UUID) {
        guard let request = requests[key], let reply = request.listeners.removeValue(forKey: listener) else { return }
        reply.resume(returning: nil)
        if request.listeners.isEmpty {
            waiting.removeAll { $0 == key }
            discard(key)
        }
    }

    private func discard(_ key: Key) {
        guard let request = requests.removeValue(forKey: key) else { return }
        request.work?.cancel()
        for listener in request.listeners.values { listener.resume(returning: nil) }
    }

    func clear() {
        waiting.removeAll()
        recent.removeAll()
        for key in Array(requests.keys) { discard(key) }
    }
}
