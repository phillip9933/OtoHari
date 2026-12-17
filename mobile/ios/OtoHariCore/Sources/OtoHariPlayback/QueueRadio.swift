import Foundation
import OtoHariCore

/// A transport skip can be requested while paused. Natural end is only reached
/// from playing audio, although the ended item itself is already stopped.
struct RadioAdvance {
    let queue: UUID
    let occurrence: UUID
    let manual: Bool

    func resume(queue: UUID, occurrence: UUID, playing: Bool, ended: Bool) -> Bool? {
        guard queue == self.queue, occurrence == self.occurrence, manual || ended else { return nil }
        return !manual || playing
    }
}

public enum RadioStatus {
    case finding, failed, empty

    public var canRetry: Bool { self != .finding }

    public var message: InterfaceLabel {
        switch self {
        case .finding: return .findingSimilar
        case .failed: return .autoplayFailed
        case .empty: return .autoplayEmpty
        }
    }
}

/// A suspended plan belongs only to the queue that requested it.
@MainActor
final class QueueRadio {
    private var task: Task<Void, Never>?

    func cancel() {
        task?.cancel()
        task = nil
    }

    func start(_ queue: [Track], plan: @escaping ([Track]) async throws -> [Track],
               result: @escaping ([Track]?, RadioStatus?) -> Void) {
        guard !queue.isEmpty, task == nil else { return }
        task = Task { [weak self] in
            let songs = try? await plan(queue)
            guard !Task.isCancelled, let self else { return }
            task = nil
            if let songs, !songs.isEmpty { result(songs, nil) }
            else { result(nil, songs == nil ? .failed : .empty) }
        }
    }
}
