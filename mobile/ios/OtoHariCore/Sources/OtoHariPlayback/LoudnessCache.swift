import OtoHariCore

/// Owned by one player session. Reuse a prefetch when advancing to that song.
/// Abandoned lookups cannot modify the cache or trigger a render after logout.
@MainActor
final class LoudnessCache {
    private var values = [String: Loudness]()
    private var order = [String]()
    private var pending = [String: Task<Void, Never>]()
    private var wanted = Set<String>()
    private var refresh: (() -> Void)?

    // Track demand even after a failed request so the playback clock never
    // retries on every tick. Only a new selection or network change retries it.
    var lookupEnabled: Bool { !wanted.isEmpty }

    func value(_ id: String) -> Loudness { values[id] ?? Loudness() }

    func update(current: String?, next: String?, fetch: @escaping (String) async throws -> Loudness,
                refresh: @escaping () -> Void) {
        wanted = Set([current, next].compactMap { $0 })
        self.refresh = refresh
        let ids = [current, next].compactMap { $0 }
        for id in Array(pending.keys) where !ids.contains(id) {
            pending.removeValue(forKey: id)?.cancel()
        }
        for id in ids where pending[id] == nil && values[id] == nil {
            pending[id] = Task { [weak self] in
                let tags = try? await fetch(id)
                guard !Task.isCancelled, let self else { return }
                pending[id] = nil
                guard let tags else { return }
                if order.count >= 128 { values[order.removeFirst()] = nil }
                order.append(id)
                values[id] = tags
                if self.wanted.contains(id) { self.refresh?() }
            }
        }
    }

    func cancelRequests() {
        pending.values.forEach { $0.cancel() }
        pending.removeAll()
        wanted = []
        refresh = nil
    }

    func clear() {
        cancelRequests()
        values.removeAll()
        order.removeAll()
    }
}
