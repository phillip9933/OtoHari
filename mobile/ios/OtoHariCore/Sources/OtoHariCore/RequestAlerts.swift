import Foundation

// DN 3.5.0 checkpoint and delivery policy. The host owns opt-in and OS scheduling.
enum AlertError: Error { case invalid, unavailable, incomplete, stale }
struct AlertAccess: Equatable, Sendable {
    // Opaque offlineScope, never the token or server address.
    let scope: String
    let viewer: String
    var admin = false
    var enabled = false
    var authorized = false
    var requestsAllowed = false
    var offline = false

    var permitted: Bool {
        enabled && authorized && requestsAllowed && !scope.isEmpty && (1...256).contains(viewer.utf8.count)
    }
}

struct AlertRow: Decodable, Sendable {
    enum Kind: String, Decodable { case album, track }
    let musicbrainz_id: UUID
    let request_kind: Kind
    let requested_at: UInt64
    let user_id: String?
    let status: String
    var key: String { request_kind.rawValue + ":" + musicbrainz_id.uuidString.lowercased() }
    var stamp: AlertStamp { AlertStamp(time: requested_at, status: RequestStatus(rawValue: status) ?? .unknown) }
}

struct AlertPage: Decodable, Sendable {
    let page, total_pages: Int
    let items: [AlertRow]
}

struct AlertStamp: Equatable, Codable, Sendable {
    let time: UInt64
    let raw: String
    init(time: UInt64, status: RequestStatus) {
        self.time = time
        raw = status.rawValue
    }
    var status: RequestStatus { RequestStatus(rawValue: raw) ?? .unknown }
    var watching: Bool {
        switch status {
        case .imported, .fulfilled, .completed, .rejected, .cancelled, .stopped: return false
        default: return true
        }
    }
    var event: RequestStatus {
        switch status {
        case .fulfilled, .completed: return .imported
        case .partial: return .incomplete
        default: return status
        }
    }
}

package struct AlertNews: Equatable, Sendable {
    package var arrived = 0, partial = 0, declined = 0, approvals = 0
    package var personal: Int { arrived + partial + declined }
}

struct AlertCheckpoint: Equatable, Codable, Sendable {
    fileprivate let version: Int
    fileprivate let scope: String, viewer: String
    fileprivate var through: UInt64 = 0
    fileprivate var ceiling: UInt64 = 0
    fileprivate var marks: [String:AlertStamp] = [:]
    fileprivate var missing: Set<String> = []
    fileprivate var approvals: Set<String>?
    fileprivate(set) var resume = 1
    fileprivate func belongs(to access: AlertAccess) -> Bool {
        scope == access.scope && viewer == access.viewer
    }
    fileprivate var valid: Bool {
        version == 1 && !scope.isEmpty && (1...256).contains(viewer.utf8.count) && ceiling >= through &&
        (1...1_000_000).contains(resume) && missing.isSubset(of: marks.keys) &&
        marks.count <= 8192 && (approvals?.count ?? 0) <= 8192 &&
        marks.keys.allSatisfy { $0.count <= 128 } &&
        (approvals ?? []).allSatisfy { !$0.isEmpty && $0.utf8.count <= 512 }
    }
}

struct AlertPlan: Sendable {
    fileprivate let nonce: UUID
    fileprivate let checkpoint: AlertCheckpoint
    let news: AlertNews
}

struct AlertPoll: Sendable {
    fileprivate let access: AlertAccess
    fileprivate let nonce: UUID
    fileprivate let before: AlertCheckpoint?

    // Ordinary users receive server-scoped rows including co-requests. Admin history
    // must be requested with requester=mine and independently filtered by owner.
    private func mine(_ row: AlertRow) -> Bool { !access.admin || row.user_id == access.viewer }

    private func scan(active: [AlertRow], history: (Int) async throws -> AlertPage) async throws -> (AlertCheckpoint,AlertNews) {
        var next = before ?? AlertCheckpoint(version: 1, scope: access.scope, viewer: access.viewer)
        var news = AlertNews()
        let visible = active.filter(mine)
        let open = Set(visible.map(\.key))
        if next.resume == 1 { next.missing = Set(next.marks.filter { $0.value.watching }.keys) }
        next.missing.subtract(open)
        for row in visible { next.marks[row.key] = row.stamp }
        var page = next.resume
        for _ in 0..<4 {
            let response = try await history(page)
            guard response.page == page, response.total_pages >= 1, response.items.count <= 100
            else { throw AlertError.invalid }
            let rows = response.items.filter(mine)
            for row in rows {
                let id = row.key, mark = row.stamp
                if page == 1 { next.ceiling = max(next.ceiling, mark.time) }
                next.missing.remove(id)
                if open.contains(id) { continue }
                let old = next.marks[id]
                if old == nil && mark.time < next.through && mark.status != .failed { continue }
                if let old, old.time > mark.time { continue }
                next.marks[id] = mark
                if before == nil || (old?.time == mark.time && old?.event == mark.event) { continue }
                switch mark.event {
                case .imported: news.arrived += 1
                case .incomplete: news.partial += 1
                case .rejected: news.declined += 1
                default: break
                }
            }
            let floor = before == nil ? next.ceiling : next.through
            if page >= response.total_pages || (next.missing.isEmpty && rows.contains { $0.requested_at < floor }) {
                for key in next.missing { next.marks.removeValue(forKey: key) }
                next.missing.removeAll()
                next.through = next.ceiling
                next.marks = next.marks.filter { $0.value.watching || $0.value.time >= next.through }
                next.resume = 1
                return (next,news)
            }
            page += 1
        }
        guard before != nil else { throw AlertError.incomplete }
        next.resume = page - 1 // overlap one page, never advance the watermark mid-scan
        return (next,news)
    }

    // A nil lane is a failed read, not an empty response. Approvals are already grouped
    // into stable card IDs, per-album library-add IDs and individual request identities.
    func evaluate(active: [AlertRow]?, approvals: Set<String>? = nil,
                  history: (Int) async throws -> AlertPage) async throws -> AlertPlan {
        var next: AlertCheckpoint, news: AlertNews
        do {
            guard let active else { throw AlertError.unavailable }
            (next,news) = try await scan(active: active, history: history)
        } catch AlertError.unavailable {
            guard access.admin, approvals != nil, let before else { throw AlertError.unavailable }
            next = before
            news = AlertNews()
        }
        if !access.admin { next.approvals = nil }
        else if let approvals {
            if let prior = before?.approvals { news.approvals = approvals.subtracting(prior).count }
            next.approvals = approvals
        }
        guard next.valid else { throw AlertError.invalid }
        return AlertPlan(nonce: nonce, checkpoint: next, news: news)
    }
}

// Reset invalidates in-flight completions even when the same user immediately switches alerts on again.
struct AlertMonitor: Sendable {
    private(set) var checkpoint: AlertCheckpoint?
    private var ticket: UUID?
    private var viewer: AlertAccess?

    init() {}
    init(saved: Data, access: AlertAccess) throws {
        guard saved.count <= 2_097_152 else { throw AlertError.invalid }
        let prior = try JSONDecoder().decode(AlertCheckpoint.self, from: saved)
        guard prior.valid, access.permitted, prior.belongs(to: access) else { throw AlertError.invalid }
        checkpoint = prior
    }
    func saved() throws -> Data? {
        guard let checkpoint else { return nil }
        let data = try JSONEncoder().encode(checkpoint)
        guard data.count <= 2_097_152 else { throw AlertError.invalid }
        return data
    }
    mutating func reset() { ticket = nil; viewer = nil; checkpoint = nil }

    mutating func begin(_ access: AlertAccess) -> AlertPoll? {
        ticket = nil
        guard access.permitted, checkpoint?.belongs(to: access) != false else { reset(); return nil }
        guard !access.offline else { return nil }
        if !access.admin { checkpoint?.approvals = nil }
        let nonce = UUID()
        ticket = nonce
        viewer = access
        return AlertPoll(access: access, nonce: nonce, before: checkpoint)
    }

    // Recheck before delivery and again on commit. A real host must cancel
    // pending notifications when authorization or the active account changes.
    func valid(_ plan: AlertPlan, current: AlertAccess) -> Bool {
        ticket == plan.nonce && current == viewer && current.permitted && !current.offline
    }

    mutating func finish(_ plan: AlertPlan, current: AlertAccess,
                         personalSent: Bool, approvalsSent: Bool) throws {
        guard ticket == plan.nonce else { throw AlertError.stale }
        defer { ticket = nil; viewer = nil }
        if !current.permitted || !plan.checkpoint.belongs(to: current) { reset(); throw AlertError.stale }
        if !current.admin { checkpoint?.approvals = nil }
        guard valid(plan, current: current) else { throw AlertError.stale }
        let old = checkpoint
        if plan.news.personal == 0 || personalSent { checkpoint = plan.checkpoint }
        checkpoint?.approvals = plan.news.approvals == 0 || approvalsSent
            ? plan.checkpoint.approvals : old?.approvals
    }
}

/// One authenticated poll. Persist each lane only after its notification has been accepted.
package struct RequestAlertUpdate: Sendable {
    fileprivate let access: AlertAccess
    fileprivate let plan: AlertPlan
    fileprivate let monitor: AlertMonitor
    package var news: AlertNews { plan.news }
    package var admin: Bool { access.admin }

    package func checkpoint(personalSent: Bool, approvalsSent: Bool) throws -> Data {
        var next = monitor
        try next.finish(plan, current: access, personalSent: personalSent, approvalsSent: approvalsSent)
        guard let data = try next.saved() else { throw AlertError.invalid }
        return data
    }
}

extension DroppedNeedle.LibrarySession {
    private struct AlertItems: Decodable { let items: [AlertRow] }
    private struct AlertOwner: Decodable { let id, role: String }

    private func alertRead<T: Decodable>(_ path: String, _ query: [URLQueryItem] = []) async throws -> T {
        try Task.checkCancellation()
        guard !offlineOnly else { throw CancellationError() }
        let reply = try await client.fetch(request(path, query: query), 8_388_608)
        try Task.checkCancellation()
        guard !offlineOnly else { throw CancellationError() }
        switch reply.status {
        case 401: throw DNError.signedOut
        case 403: throw DNError.denied
        case 200: return try JSONDecoder().decode(T.self, from: reply.data)
        default: throw AlertError.unavailable
        }
    }

    private func alertAccess(_ scope: String) async throws -> AlertAccess {
        let owner: AlertOwner = try await alertRead("me")
        guard ["user", "trusted", "admin"].contains(owner.role), validID(owner.id)
        else { throw DNError.denied }
        return AlertAccess(scope: scope, viewer: owner.id, admin: owner.role == "admin",
                           enabled: true, authorized: true, requestsAllowed: true, offline: offlineOnly)
    }

    // A lost session, permission or network policy invalidates both lanes. An unreachable
    // or incomplete endpoint leaves its own lane untouched until the next successful scan.
    private func readLane<T>(_ read: () async throws -> T) async throws -> T? {
        do { return try await read() }
        catch DNError.signedOut { throw DNError.signedOut }
        catch DNError.denied { throw DNError.denied }
        catch is CancellationError { throw CancellationError() }
        catch { try Task.checkCancellation(); return nil }
    }

    package func pollRequestAlerts(scope: String, saved: Data?) async throws -> RequestAlertUpdate {
        let access = try await alertAccess(scope)
        var monitor: AlertMonitor
        if let saved {
            do { monitor = try AlertMonitor(saved: saved, access: access) }
            catch { throw DNError.denied } // A stale owner must explicitly opt in again.
        } else { monitor = AlertMonitor() }
        guard let poll = monitor.begin(access) else { throw AlertError.stale }
        let active: AlertItems? = try await readLane {
            try await alertRead("requests/active", [.init(name: "mine_only", value: "true")])
        }
        var approvals: Set<String>?
        if access.admin {
            approvals = try await readLane {
                let singles: AlertItems = try await alertRead("requests/approvals")
                let cards = try await playlistApprovalCards(for: .init(id: access.viewer, admin: access.admin, reviewOthers: false))
                return approvalAlertKeys(cards, singles: singles.items)
            }
        }
        let plan = try await poll.evaluate(active: active?.items, approvals: approvals) { page in
            var query = [URLQueryItem(name: "page", value: String(page)),
                         URLQueryItem(name: "page_size", value: "100")]
            if access.admin { query.append(.init(name: "requester", value: "mine")) }
            guard let result: AlertPage = try await readLane({ try await alertRead("requests/history", query) })
            else { throw AlertError.unavailable }
            return result
        }
        // Check the role again after paginating. A promotion must never deliver another
        // listener’s history as if it belonged to a co-requester.
        let current = try await alertAccess(scope)
        guard current.viewer == access.viewer else { throw DNError.denied }
        guard monitor.valid(plan, current: current) else { throw AlertError.stale }
        return RequestAlertUpdate(access: current, plan: plan, monitor: monitor)
    }
}
