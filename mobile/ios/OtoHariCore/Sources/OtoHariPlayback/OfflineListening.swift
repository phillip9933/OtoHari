import Foundation
import OtoHariCore

/// A retired player may still own an in-flight claim or a queued disk write.
/// Reuse its journal until that work ends so a stale index cannot overwrite a
/// newer privacy decision. Never retain a player, its login or the journal here.
final class NativeListenJournals: @unchecked Sendable {
    static let shared = NativeListenJournals()
    private final class Entry {
        weak var journal: OfflineListenJournal?
        var changed: @Sendable () -> Void = {}
    }
    private let access = DispatchQueue(label: "app.otohari.listen-journals")
    private var entries: [URL: Entry] = [:]

    func open(folder: URL, clock: @escaping @Sendable () -> Int64 = { Int64(Date().timeIntervalSince1970) },
              changed: @escaping @Sendable () -> Void = {}) throws -> OfflineListenJournal {
        // On Apple platforms standardization can add a trailing slash once
        // the journal creates the directory. Always key it as a directory, even
        // on first use, so late writes see the active player's privacy policy.
        let key = URL(fileURLWithPath: folder.standardizedFileURL.path, isDirectory: true)
        return try access.sync {
            entries = entries.filter { $0.value.journal != nil }
            if let entry = entries[key], let journal = entry.journal {
                entry.changed = changed
                return journal
            }
            let entry = Entry()
            let journal = try OfflineListenJournal(folder: key, clock: clock) { [weak self] in
                // The callback can arrive on either the writer or the replay worker.
                self?.access.async { [weak self] in self?.entries[key]?.changed() }
            }
            entry.journal = journal
            entry.changed = changed
            entries[key] = entry
            return journal
        }
    }
}

/// Capture one signed-in owner for both live and delayed reports. Do not choose a route
/// until both the privacy policy and the first network state are known.
@MainActor
final class ListenRoutes {
    let replay: OfflineListenReplay

    init(session: DroppedNeedle.LibrarySession) {
        replay = OfflineListenReplay(send: { [headers = session.replayHeaders] request, body, permission in
            OfflineListenPost.submit(headers(request), body, permission)
        })
    }
    private var owner: OfflineListenReplay.Session?
    private var closed = false

    func connect(_ session: DroppedNeedle.LibrarySession, account: String, journal: OfflineListenJournal?) {
        guard !closed else { return }
        session.policy.observeHistory { [weak replay] in replay?.policyChanged() }
        owner = session.withPlaybackAuthorization { server, token in
            OfflineListenReplay.Session(server: server, token: token, user: account, account: account,
                                        journal: journal, offlineOnly: { [policy = session.policy] in policy.deferHistory })
        }
        replay.authorize(owner)
    }

    func route(_ track: Track) -> PlaybackHistory.Route {
        guard owner != nil || closed else { return .waitingForNetwork }
        return replay.route(owner, title: track.title, artist: track.artistName, album: track.albumTitle)
    }

    var live: Bool { owner.map(replay.live) ?? false }

    func record(_ event: PlaybackHistory.Event) {
        if let journal = owner?.journal { replay.record(event, journal: journal) }
    }

    func close() {
        closed = true
        replay.authorize(nil)
        owner = nil
    }
}

#if canImport(Combine) && canImport(Network) && canImport(CryptoKit)
import Combine
import Network

@MainActor
public final class OfflineListening: ObservableObject {
    let routes: ListenRoutes
    private let monitor = NWPathMonitor()
    private let account: String
    private static let disk = DispatchQueue(label: "app.otohari.offline-policy")
    @Published public private(set) var enabled = false
    @Published public private(set) var pending = 0
    @Published public private(set) var failed = false
    @Published public private(set) var busy = true
    @Published public private(set) var ready = false
    private var journal: OfflineListenJournal?
    private var closed = false

    init(session: DroppedNeedle.LibrarySession) {
        routes = ListenRoutes(session: session)
        let account = session.offlineScope
        self.account = account
        let replay = routes.replay
        monitor.pathUpdateHandler = { [weak self] path in
            replay.connection(path.status == .satisfied, pathChanged: true)
            if path.status == .satisfied {
                Task { @MainActor [weak self] in
                    // Downloads may remain open without another browse after a path change.
                    guard let self, !self.closed, self.enabled, !session.offlineOnly,
                          session.policy.deferHistory else { return }
                    _ = try? await session.homeScope()
                }
            }
        }
        monitor.start(queue: DispatchQueue(label: "app.otohari.listen-network"))
        let changed: @Sendable () -> Void = { [weak self] in
            Task { @MainActor in self?.refresh() }
        }
        Self.disk.async { [weak self] in
            let journal = try? Self.open(account, changed: changed)
            Task { @MainActor in
                guard let self, !self.closed else { return }
                self.journal = journal
                self.routes.connect(session, account: account, journal: journal)
                self.failed = journal == nil
                self.ready = journal != nil
                self.busy = false
                self.refresh()
            }
        }
    }

    nonisolated private static func open(_ account: String, changed: @escaping @Sendable () -> Void) throws -> OfflineListenJournal {
        let manager = FileManager.default
        var folder = try manager.url(for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: true)
            .appendingPathComponent("OfflineListens", isDirectory: true).appendingPathComponent(account, isDirectory: true)
        try manager.createDirectory(at: folder, withIntermediateDirectories: true, attributes: [.posixPermissions: 0o700])
        var metadata = URLResourceValues()
        metadata.isExcludedFromBackup = true
        try folder.setResourceValues(metadata)
        return try NativeListenJournals.shared.open(folder: folder, changed: changed)
    }

    private func refresh() {
        guard !closed, let journal else { return }
        Self.disk.async { [weak self] in
            let status = try? journal.status()
            Task { @MainActor in
                guard let self, !self.closed else { return }
                guard let status else { self.failed = true; return }
                self.enabled = status.enabled
                self.pending = status.pending
            }
        }
    }

    public func setEnabled(_ value: Bool) { update { _ = try $0.setEnabled(value) } }
    public func discard() { update { _ = try $0.discard() } }

    private func update(_ action: @escaping @Sendable (OfflineListenJournal) throws -> Void) {
        guard !closed, !busy, let journal else { return }
        busy = true
        let replay = routes.replay
        Self.disk.async { [weak self] in
            let success = (try? action(journal)) != nil
            replay.policyChanged()
            Task { @MainActor in
                self?.failed = !success
                self?.busy = false
                self?.refresh()
            }
        }
    }

    func close(forget: Bool) {
        closed = true
        monitor.cancel()
        routes.close()
        if forget {
            // Sign-out can race the first disk read. The serial queue orders a late cleanup
            // after that read even if its result never reached the main actor.
            Self.disk.async { [journal, account] in
                let store = journal ?? (try? Self.open(account, changed: {}))
                _ = try? store?.discard()
            }
        }
    }

    deinit { monitor.cancel() }
}
#endif
