import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

public struct ServerDiagnostics: Sendable {
    public struct Queue: Sendable, Decodable {
        public let kind: String
        public let queued, running, failed: UInt64
    }
    public struct Job: Sendable, Decodable {
        public let name, state: String
        public let lastHeartbeatAt: UInt64?
        public let lastError: String?
    }
    public struct Calls: Sendable, Decodable {
        public let source, priority, outcome: String
        public let calls, callsLastMinute: UInt64
    }
    public struct Limiter: Sendable, Decodable {
        public let source: String
        public let perSecond: Double
        public let remaining, burst: UInt64
    }
    public let queues: [Queue]
    public let jobs: [Job]
    public let calls: [Calls]
    public let limiters: [Limiter]
}

public struct LibraryRun: Sendable, Decodable {
    public let kind, state: String
    public let queuedAt: UInt64
}

public struct LibraryScans: Sendable {
    fileprivate let scope: UUID
    fileprivate let admin: String
    fileprivate let revision: String?
    public let enabled: Bool
    public let stats: LibraryStatistics
    public let active, queued: LibraryRun?
    public let recent: [LibraryRun]
    public var canScan: Bool { enabled && revision?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty == false }
    public var busy: Bool { active != nil || queued != nil }
}

public enum ScanResult: String, Sendable {
    case started, queued, coalesced, expanded, conflict, changed
    public var message: String {
        switch self {
        case .started: return "Scan started."
        case .queued: return "Scan queued."
        case .coalesced: return "An existing scan already covers these files."
        case .expanded: return "The queued scan now includes these files."
        case .conflict: return "Another scan is using the worker."
        case .changed: return "The library settings changed or scanning was disabled. Review the refreshed status before trying again."
        }
    }
}

extension DroppedNeedle.LibrarySession {
    private func adminIdentity() async throws -> String? {
        try policy.check()
        let me = try await read("me")
        try policy.check()
        guard me["role"] as? String == "admin" else { return nil }
        guard let id = me["id"] as? String, !id.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        else { throw DNError.invalidResponse }
        return id
    }

    public func isServerAdmin() async throws -> Bool { try await adminIdentity() != nil }
    @discardableResult
    func requireServerAdmin() async throws -> String {
        guard let id = try await adminIdentity() else { throw DNError.invalidResponse }
        return id
    }

    private func adminRead<T: Decodable>(_ path: String, query: [URLQueryItem] = []) async throws -> T {
        try policy.check()
        let reply = try await client.fetch(request(path, query: query), 8_388_608)
        guard reply.status == 200 else { throw DNError.invalidResponse }
        return try reply.decode(T.self)
    }

    public func serverDiagnostics() async throws -> ServerDiagnostics {
        struct Work: Decodable { let jobs: [ServerDiagnostics.Job], queues: [ServerDiagnostics.Queue] }
        struct Providers: Decodable { let calls: [ServerDiagnostics.Calls], limiters: [ServerDiagnostics.Limiter] }
        try await requireServerAdmin()
        let work: Work = try await adminRead("admin/queue-stats")
        let providers: Providers = try await adminRead("admin/provider-stats")
        guard providers.limiters.allSatisfy({ $0.perSecond.isFinite && $0.perSecond >= 0 })
        else { throw DNError.invalidResponse }
        return ServerDiagnostics(queues: work.queues, jobs: work.jobs, calls: providers.calls, limiters: providers.limiters)
    }

    public func libraryScans() async throws -> LibraryScans {
        struct Policy: Decodable { let enabled: Bool, policyRevision: String? }
        struct History: Decodable { let items: [LibraryRun] }
        struct Current: Decodable {
            let active, queued: LibraryRun?
            enum CodingKeys: String, CodingKey { case active, queued }
            init(from decoder: Decoder) throws {
                let values = try decoder.container(keyedBy: CodingKeys.self)
                active = try values.decode(LibraryRun?.self, forKey: .active)
                queued = try values.decode(LibraryRun?.self, forKey: .queued)
            }
        }
        let admin = try await requireServerAdmin()
        let settings: Policy = try await adminRead("settings/library")
        let stats = try await libraryStatistics()
        let current: Current = try await adminRead("library/scan/runs/current")
        let history: History = try await adminRead("library/scan/runs/history", query: [.init(name: "limit", value: "5")])
        return LibraryScans(scope: sessionScope, admin: admin, revision: settings.policyRevision,
                            enabled: settings.enabled, stats: stats, active: current.active, queued: current.queued,
                            recent: Array(history.items.prefix(5)))
    }

    public func startLibraryScan(_ reviewed: LibraryScans) async throws -> ScanResult {
        guard reviewed.canScan, sessionScope == reviewed.scope, let revision = reviewed.revision,
              try await requireServerAdmin() == reviewed.admin else { throw DNError.invalidResponse }
        var call = request("library/scan/runs")
        call.httpMethod = "POST"
        call.setValue("application/json", forHTTPHeaderField: "Content-Type")
        call.httpBody = try JSONSerialization.data(withJSONObject: [
            "kind": "incremental", "scope_ids": [String](), "expected_policy_revision": revision
        ] as [String: Any])
        try policy.check()
        try Task.checkCancellation()
        let reply = try await client.fetch(call, 65536)
        if reply.status == 409 { return .changed }
        struct Answer: Decodable { let disposition: String }
        guard reply.status == 202, let value = ScanResult(rawValue: try reply.decode(Answer.self).disposition),
              value != .changed else { throw DNError.invalidResponse }
        return value
    }
}
