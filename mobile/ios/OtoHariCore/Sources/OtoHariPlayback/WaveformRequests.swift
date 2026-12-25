import Foundation

/// A layout change can briefly show two rails for the same song. Subscribe
/// both to one extraction, cancelling the worker when the last view leaves.
@MainActor
final class WaveformRequests {
    typealias Progress = @MainActor ([Float]) -> Void
    private var token: UUID?
    private var generation = UUID()
    private var work: Task<[Float], Never>?
    private var observers: [UUID: Progress] = [:]
    private var latest: [Float] = []

    func cancel() {
        work?.cancel()
        work = nil
        token = nil
        generation = UUID()
        observers.removeAll()
        latest = []
    }

    private func leave(_ viewer: UUID) {
        guard observers.removeValue(forKey: viewer) != nil else { return }
        if observers.isEmpty { cancel() }
    }

    func read(_ occurrence: UUID, progress: Progress?,
              load: @escaping @MainActor (@escaping Progress) async -> [Float]) async -> [Float] {
        guard !Task.isCancelled else { return [] }
        if occurrence != token { cancel() }
        let viewer = UUID()
        observers[viewer] = progress ?? { _ in }
        if !latest.isEmpty { progress?(latest) }
        if work == nil {
            token = occurrence
            let scan = UUID()
            generation = scan
            work = Task { [weak self] in
                defer {
                    if let self, self.token == occurrence, self.generation == scan {
                        self.work = nil
                        self.latest = []
                    }
                }
                guard !Task.isCancelled else { return [] }
                return await load { [weak self] prefix in
                    guard let self, self.token == occurrence, self.generation == scan, prefix.count > self.latest.count else { return }
                    self.latest = prefix
                    for callback in self.observers.values { callback(prefix) }
                }
            }
        }
        guard let activeWork = work else { return [] }
        let activeScan = generation
        defer { leave(viewer) }
        return await withTaskCancellationHandler {
            let peaks = await activeWork.value
            return Task.isCancelled || self.generation != activeScan || observers[viewer] == nil ? [] : peaks
        } onCancel: {
            Task { @MainActor in self.leave(viewer) }
        }
    }
}
