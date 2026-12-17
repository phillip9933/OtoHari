import Foundation
import OtoHariCore

/// Merge rejoin presses, event notifications and periodic reconciliation. Only one
/// read can be in flight. A dropped event stream falls back to timed reads.
@MainActor
final class JamUpdates {
    private var timer: Task<Void, Never>?
    private var events: Task<Void, Never>?
    private var live = false
    private var settleUntil: TimeInterval = 0
    private let signal: AsyncStream<Void>.Continuation
    let ticks: AsyncStream<Void>

    init(session: DroppedNeedle.LibrarySession) {
        (ticks, signal) = AsyncStream<Void>.makeStream(bufferingPolicy: .bufferingNewest(1))
        signal.yield(())
        #if !canImport(FoundationNetworking)
        events = Task { [weak self] in
            try? await session.readJamEvents { [weak self] in
                Task { @MainActor in
                    self?.live = true
                    self?.refresh()
                }
            }
            if !Task.isCancelled {
                self?.live = false
                self?.refresh()
            }
        }
        #endif
    }

    func refresh() { signal.yield(()) }

    func settle() { settleUntil = ProcessInfo.processInfo.systemUptime + 2 }

    func schedule() {
        timer?.cancel()
        // An early stream.hello must not postpone the decoder's first drift check.
        let remaining = settleUntil - ProcessInfo.processInfo.systemUptime
        let delay = remaining > 0 ? remaining : (live ? 15.0 : 2.0)
        timer = Task { [signal] in
            do { try await Task.sleep(nanoseconds: UInt64(delay * 1_000_000_000)) } catch { return }
            signal.yield(())
        }
    }

    func close() {
        signal.finish()
        events?.cancel()
        timer?.cancel()
    }
}
