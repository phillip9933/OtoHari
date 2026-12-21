import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

public enum ImportStage: String, Decodable, Sendable {
    case pending, exporting, importing, current, failed, forgotten
    public var active: Bool { self == .pending || self == .exporting || self == .importing }
    public var title: InterfaceLabel {
        switch self {
        case .pending: return .historyWaiting
        case .exporting: return .historyExporting
        case .importing: return .historyImporting
        case .current: return .historyCurrent
        case .failed: return .historyFailed
        case .forgotten: return .historyPaused
        }
    }
}

public struct DiscoverHistory: Decodable, Equatable, Sendable {
    public let state: ImportStage?
    public let plays, importedListens: Int64
    public let account: String?
    public let lastSyncedAt: Int64?
    public let source: String?
    public let oldestListenedAt, newestListenedAt: Int64?

    fileprivate static func read(_ reply: Reply) throws -> Self {
        let history = try reply.decode(Self.self)
        guard let row = try JSONSerialization.jsonObject(with: reply.data) as? Row, row["state"] != nil,
              history.source.map({ ["upload", "export"].contains($0) }) ?? true,
              history.plays >= 0, history.importedListens >= 0,
              [history.lastSyncedAt, history.oldestListenedAt, history.newestListenedAt].allSatisfy({ ($0 ?? 0) >= 0 })
        else { throw DNError.invalidResponse }
        return history
    }
}

/// Discover only needs an offer or a stage, never the linked account or play counts.
public enum HistoryPrompt: Equatable, Sendable {
    case offer
    case progress(ImportStage)

    public var active: Bool {
        if case let .progress(stage) = self { return stage.active }
        return false
    }
}

public struct HistoryStatus: Equatable, Sendable {
    public let history: DiscoverHistory
    public let canImport: Bool
}
public struct HistoryConsentRequired: Error {}
private let historyPath = "me/listening-history"

// A 3.2 history read can itself request an export. Only a stable,
// opt-in release can be checked from Discover in the background.
func supportsHistoryOptIn(_ version: String) -> Bool {
    guard version.range(of: #"^v?[0-9]+\.[0-9]+\.[0-9]+(?:\+[A-Za-z0-9_.-]+)?\z"#, options: .regularExpression) != nil else { return false }
    let parts = version.dropFirst(version.hasPrefix("v") ? 1 : 0).split(separator: ".")
    guard let major = Int(parts[0]), let minor = Int(parts[1]) else { return false }
    return major > 3 || major == 3 && minor >= 3
}

public extension DroppedNeedle.LibrarySession {
    private func historyFlag(_ path: String, check: (Reply) throws -> Bool) async throws -> Bool {
        do {
            let reply = try await client.fetch(request(path), 65536)
            guard reply.status == 200 else { return false }
            return try check(reply)
        } catch DNError.signedOut { throw DNError.signedOut }
        catch { try Task.checkCancellation(); return false }
    }

    private func supportsOptIn() async throws -> Bool {
        struct Version: Decodable { let version: String }
        return try await historyFlag("version") { supportsHistoryOptIn(try $0.decode(Version.self).version) }
    }

    private func importEnabled() async throws -> Bool {
        struct Integrations: Decodable { let listenbrainz: Bool }
        return try await historyFlag("home/integration-status") { try $0.decode(Integrations.self).listenbrainz }
    }

    private func historySnapshot() async throws -> DiscoverHistory? {
        try Task.checkCancellation()
        let reply = try await client.fetch(request(historyPath), 65536)
        if [404, 405, 501].contains(reply.status) { return nil }
        guard reply.status == 200 else { throw DNError.invalidResponse }
        return try DiscoverHistory.read(reply)
    }

    func discoverImportPrompt(following: Bool) async throws -> HistoryPrompt? {
        guard try await supportsOptIn(), try await importEnabled(), let history = try await historySnapshot() else { return nil }
        guard let stage = history.state else { return .offer }
        guard stage != .forgotten, following || stage.active else { return nil }
        return .progress(stage)
    }

    func offerHistoryImport() async throws -> Bool {
        try await discoverImportPrompt(following: false) == .offer
    }

    func discoverHistory(allowLegacy: Bool = false) async throws -> HistoryStatus? {
        let optIn = try await supportsOptIn()
        guard optIn || allowLegacy else { throw HistoryConsentRequired() }
        guard let history = try await historySnapshot() else { return nil }
        let eligible = history.state == nil ? optIn : history.state == .failed || history.state == .forgotten
        let canImport = eligible ? try await importEnabled() : false
        return HistoryStatus(history: history, canImport: canImport)
    }

    func startHistoryImport(_ original: HistoryStatus, allowLegacy: Bool = false) async throws -> HistoryStatus {
        guard original.canImport, try await discoverHistory(allowLegacy: allowLegacy) == original else { throw AnswerChanged() }
        var call = request(historyPath + "/import")
        call.httpMethod = "POST"
        try Task.checkCancellation()
        let reply = try await client.fetch(call, 65536)
        if [409, 412].contains(reply.status) { throw AnswerChanged() }
        guard reply.status == 202 else { throw DNError.invalidResponse }
        let started = try DiscoverHistory.read(reply)
        guard started.state?.active == true || started.state == .current else { throw DNError.invalidResponse }
        return HistoryStatus(history: started, canImport: false)
    }

    func forgetDiscoverHistory(_ original: HistoryStatus, allowLegacy: Bool = false) async throws -> HistoryStatus {
        guard try await discoverHistory(allowLegacy: allowLegacy)?.history == original.history else { throw AnswerChanged() }
        var call = request("discover/history")
        call.httpMethod = "DELETE"
        let deletion = call
        let reply = try await observations.forget { try await client.fetch(deletion, 65536) }
        if [409, 412].contains(reply.status) { throw AnswerChanged() }
        guard reply.status == 204, let result = try await discoverHistory(allowLegacy: allowLegacy),
              result.history.state == .forgotten, result.history.importedListens == 0 else { throw DNError.invalidResponse }
        return result
    }
}
