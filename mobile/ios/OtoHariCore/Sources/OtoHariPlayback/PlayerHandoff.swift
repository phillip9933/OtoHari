import Foundation
import OtoHariCore

struct HandoffPreference: Codable, Equatable {
    var enabled = false
    var name: String

    static func validName(_ input: String) -> String? {
        let value = input.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !value.isEmpty, value.utf8.count <= 60,
              value.rangeOfCharacter(from: .controlCharacters) == nil else { return nil }
        return value
    }
}

// DN sends a transfer to the source first. The source pauses and returns
// its snapshot, then DN asks the destination to restore it.
struct HandoffRoute: Equatable {
    let target: String
    let destination: String?

    init?(local: String, peer: String, action: HandoffAction, moveThere: Bool) {
        guard local.lowercased() != peer.lowercased(), action == .transfer || !moveThere else { return nil }
        target = moveThere ? local : peer
        destination = action == .transfer ? (moveThere ? peer : local) : nil
    }
}

// Replay recent acknowledgements without executing a second skip or reloading
// a queue. Remember only one full payload, even after several large transfers.
struct HandoffReceipts {
    private var recent = [HandoffReceipt]()
    private(set) var pending: HandoffReceipt?

    mutating func replay(_ id: String) -> Bool {
        guard let receipt = recent.first(where: { $0.id.lowercased() == id.lowercased() }) else { return false }
        pending = receipt
        return true
    }

    mutating func remember(_ receipt: HandoffReceipt) {
        if receipt.queue != nil, let index = recent.firstIndex(where: { $0.queue != nil }) {
            recent[index] = HandoffReceipt(id: recent[index].id, error: "This queue was already transferred.")
        }
        if recent.count == 32 { recent.removeFirst() }
        recent.append(receipt)
        pending = receipt
    }

    mutating func acknowledged() { pending = nil }
}

#if canImport(AVFoundation)
import Combine
import CryptoKit

@MainActor
public final class PlayerHandoff: ObservableObject {
    @Published public private(set) var enabled = false
    @Published public private(set) var name = ""
    @Published public private(set) var devices = [HandoffDevice]()
    @Published public private(set) var issue: String?
    @Published public private(set) var working = false
    @Published public private(set) var blocked = false
    @Published public private(set) var available = false

    private var id = UUID().uuidString.lowercased()
    private var owner = ""
    private var active = false
    private var verified = false
    private var suspended = false
    private weak var player: LibraryPlayer?
    private var session: DroppedNeedle.LibrarySession?
    private var poll: Task<Void, Never>?
    private var control: Task<Void, Never>?
    private var receipts = HandoffReceipts()
    private var transferCheck: (revision: UUID, index: Int, valid: Bool)?

    public var here: HandoffDevice? { devices.first { $0.id.lowercased() == id } }
    public var peers: [HandoffDevice] { devices.filter { $0.id.lowercased() != id } }
    public var online: Bool { active && player?.preferences.online == true && session?.offlineOnly == false }
    private var ready: Bool { enabled && available && !suspended && online }
    private var key: String { owner + ".player-handoff.v1" }

    // The Home owner is derived from the exact DN base address and /me ID.
    // Never connect a cached profile until it matches a fresh server response.
    public func connect(player: LibraryPlayer, session: DroppedNeedle.LibrarySession, owner: String,
                        verified: Bool, defaultName: String) {
        guard self.session == nil, !owner.isEmpty else { return }
        self.player = player
        self.session = session
        self.owner = owner
        self.verified = verified
        name = defaultName
        if let data = UserDefaults.standard.data(forKey: key),
           let saved = try? JSONDecoder().decode(HandoffPreference.self, from: data),
           let value = HandoffPreference.validName(saved.name) {
            name = value
            enabled = saved.enabled
        }
        available = true
        refresh()
    }

    private func save(_ allowed: Bool, _ value: String) -> Bool {
        guard available, let data = try? JSONEncoder().encode(HandoffPreference(enabled: allowed, name: value))
        else { return false }
        UserDefaults.standard.set(data, forKey: key)
        return UserDefaults.standard.data(forKey: key) == data
    }

    public func rename(_ input: String) -> Bool {
        guard let value = HandoffPreference.validName(input), save(enabled, value) else { return false }
        name = value
        refresh()
        return true
    }

    public func enable(_ allowed: Bool) {
        guard available, allowed != enabled else { return }
        let saved = save(allowed, name)
        guard !allowed || saved else { issue = "Couldn’t save this setting."; return }
        if !allowed, online, verified, let session {
            let current = id
            let label = name
            Task {
                _ = try? await session.handoffSync(id: current, name: label, playing: false,
                                                   canTransfer: false, title: nil, disconnect: true)
            }
        }
        stop()
        receipts = HandoffReceipts()
        id = UUID().uuidString.lowercased()
        enabled = allowed
        issue = saved ? nil : "Off for this session. Couldn’t save the change."
        refresh()
    }

    public func foreground(_ value: Bool) {
        active = value
        if !online { stop() }
        else if poll == nil, !suspended { refresh() }
    }

    private func stop() {
        poll?.cancel()
        poll = nil
        control?.cancel()
        control = nil
        devices = []
        working = false
        blocked = false
    }

    func close() {
        stop()
        active = false
        enabled = false
        available = false
        receipts = HandoffReceipts()
        player = nil
        session = nil
        owner = ""
        id = UUID().uuidString.lowercased()
        verified = false
        suspended = false
        issue = nil
        transferCheck = nil
    }

    public func refresh() {
        guard enabled, online, available, let session else { return }
        poll?.cancel()
        suspended = false
        issue = nil
        poll = Task { [weak self] in
            await self?.player?.awaitQueueRestore()
            while !Task.isCancelled, let delay = await self?.sync(session) {
                if delay > 0 { try? await Task.sleep(nanoseconds: delay) }
            }
        }
    }

    private func suspend(_ message: String) {
        suspended = true
        stop()
        issue = message
    }

    private func expired() {
        available = false
        suspend("Sign in again to use player handoff.")
    }

    private nonisolated static func validate(_ snapshot: QueueSnapshot) async -> Bool {
        HandoffQueue.capture(snapshot, playing: false) != nil
    }

    private func canTransfer(_ player: LibraryPlayer) async -> Bool {
        guard let snapshot = player.handoffSnapshot() else { return false }
        let revision = player.queueRevision
        if let cached = transferCheck, cached.revision == revision, cached.index == snapshot.index {
            return cached.valid
        }
        let valid = await Self.validate(snapshot)
        guard !Task.isCancelled, revision == player.queueRevision, player.index == snapshot.index else { return false }
        transferCheck = (revision, snapshot.index, valid)
        return valid
    }

    // At most one in-flight sync. Keep the receipt until a successful response.
    private func sync(_ session: DroppedNeedle.LibrarySession) async -> UInt64? {
        guard ready, !Task.isCancelled, let player else { return nil }
        do {
            if !verified {
                let identity = try await session.homeScope()
                guard !Task.isCancelled, ready else { return nil }
                let digest = SHA256.hash(data: identity).map { String(format: "%02x", $0) }.joined()
                guard "pins.v1." + digest == owner else { expired(); return nil }
                verified = true
            }
            let transferable = player.allowsHandoff(session) ? await canTransfer(player) : false
            guard ready, !Task.isCancelled else { return nil }
            let local = player.allowsHandoff(session)
            if blocked != !local { blocked = !local }
            let reply = try await session.handoffSync(id: id, name: name, playing: local && player.playing,
                canTransfer: local && transferable, title: local ? player.current?.title : nil, receipt: receipts.pending)
            guard ready, !Task.isCancelled else { return nil }
            guard let reply else { suspend("Player handoff isn’t available on this server for your account."); return nil }
            receipts.acknowledged()
            if devices != reply.devices { devices = reply.devices }
            if issue != here?.error { issue = here?.error }
            if let command = reply.command {
                if receipts.replay(command.id) { return 2_000_000_000 }
                receipts.remember(perform(command, player, session))
                return 0
            }
            return 2_000_000_000
        } catch {
            guard !Task.isCancelled, ready else { return nil }
            if case DNError.signedOut = error { expired(); return nil }
            devices = []
            issue = "Can’t reach linked players. Trying again shortly."
            return 12_000_000_000
        }
    }

    private func perform(_ command: HandoffCommand, _ player: LibraryPlayer,
                         _ session: DroppedNeedle.LibrarySession) -> HandoffReceipt {
        func reject(_ reason: String) -> HandoffReceipt { HandoffReceipt(id: command.id, error: reason) }
        guard !command.invalid else { return reject("Invalid or oversized queue.") }
        guard player.allowsHandoff(session) else { return reject("This player is busy.") }
        if command.action != .transfer && player.current == nil { return reject("No music queued.") }
        switch command.action {
        case .play: player.resume()
        case .pause: player.pause()
        case .next: player.next()
        case .previous: player.previous()
        case .transfer:
            if let incoming = command.queue {
                guard player.receiveHandoff(incoming, session: session) else { return reject("Couldn’t load this queue.") }
            } else {
                guard let state = player.handoffSnapshot(),
                      let outgoing = HandoffQueue.capture(state, playing: player.playing) else {
                    return reject("Choose a complete queue of up to 2,000 local DN songs.")
                }
                player.pause()
                return HandoffReceipt(id: command.id, queue: outgoing)
            }
        }
        return HandoffReceipt(id: command.id)
    }

    public func send(_ action: HandoffAction, to peer: HandoffDevice, moveThere: Bool = false) {
        guard ready, !working, let session, let current = peers.first(where: { $0.id == peer.id }),
              let route = HandoffRoute(local: id, peer: current.id, action: action, moveThere: moveThere),
              !current.busy, !blocked, player?.allowsHandoff(session) == true else { return }
        if action == .transfer {
            guard let here, !here.busy,
                  moveThere ? here.canTransfer : current.canTransfer else { return }
        } else if current.title == nil { return }
        working = true
        issue = nil
        control = Task { [weak self] in
            defer { if !Task.isCancelled { self?.working = false } }
            do {
                try Task.checkCancellation()
                try await session.handoffControl(target: route.target, action: action, destination: route.destination)
                guard !Task.isCancelled else { return }
                self?.refresh()
            } catch {
                guard !Task.isCancelled else { return }
                if case DNError.signedOut = error { self?.expired() }
                else { self?.issue = "Couldn’t send the command. Check the other player and try again." }
            }
        }
    }
}
#endif
