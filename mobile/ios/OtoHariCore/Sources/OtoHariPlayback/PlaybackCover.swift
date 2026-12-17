import Foundation

/// Single album, scoped to the active player. UI cancellation must not interrupt lock-screen art.
@MainActor
final class PlaybackCover {
    private var album = ""
    private var cached: Data?
    private var pending: Task<Data?, Never>?
    private var generation = 0

    func clear() {
        generation &+= 1
        pending?.cancel()
        pending = nil
        cached = nil
        album = ""
    }

    func data(_ id: String, read: @escaping @MainActor () async -> Data?) async -> Data? {
        guard !id.isEmpty, !Task.isCancelled else { return nil }
        if id != album { clear(); album = id }
        if let cached { return cached }
        if pending == nil {
            generation &+= 1
            pending = Task {
                guard let value = await read(), !Task.isCancelled, (1...2_097_152).contains(value.count) else { return nil }
                return value
            }
        }
        let token = generation
        let result = await pending?.value
        guard token == generation else { return nil }
        cached = result
        pending = nil
        return Task.isCancelled ? nil : result
    }
}
