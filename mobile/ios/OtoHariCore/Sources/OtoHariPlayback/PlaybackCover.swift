#if canImport(CoreGraphics)
import CoreGraphics
#endif
import Foundation
import OtoHariCore

/// Single album, scoped to the active player. UI cancellation must not interrupt lock-screen art.
@MainActor
final class PlaybackCover {
    private var album = ""
    private var cached: Data?
    #if canImport(CoreGraphics)
    private var decoded = [Int: CGImage]()
    #endif
    private var pending: Task<Data?, Never>?
    private var generation = 0

    func clear() {
        generation &+= 1
        pending?.cancel()
        pending = nil
        cached = nil
        #if canImport(CoreGraphics)
        decoded.removeAll()
        #endif
        album = ""
    }

    #if canImport(CoreGraphics)
    func cachedImage(for id: String, limit: Int) -> CGImage? {
        guard !id.isEmpty, id == album else { return nil }
        return decoded[limit] ?? decoded.values.first
    }

    func storeImage(_ image: CGImage, for id: String, limit: Int) {
        guard !id.isEmpty, id == album else { return }
        decoded[limit] = image
    }
    #endif

    func data(_ id: String, read: @escaping @MainActor () async -> Data?) async -> Data? {
        guard !id.isEmpty, !Task.isCancelled else { return nil }
        if id != album { clear(); album = id }
        if let cached { return cached }
        if pending == nil {
            generation &+= 1
            pending = Task {
                guard let value = await read(), !Task.isCancelled, (1...ViewedKind.artwork.maxItem).contains(value.count) else { return nil }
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
