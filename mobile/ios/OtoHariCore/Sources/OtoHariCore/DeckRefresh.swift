import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

public enum DeckRefresh: String, Sendable {
    case ready = "Show updated picks"
    case building = "Still updating. Reopen Discover later."
    case disabled = "Queue refresh is disabled on this server."
    case failed = "DroppedNeedle couldn’t update these picks."

    public func label(_ language: AppLanguage) -> String {
        switch self {
        case .ready: return language[.deckReady]
        case .building: return language[.deckBuilding]
        case .disabled: return language[.deckDisabled]
        case .failed: return language[.deckFailed]
        }
    }
}

extension DroppedNeedle.LibrarySession {
    public func refreshDeck(_ guide: DiscoverGuide) async throws -> DeckRefresh {
        try await refreshDeck(guide) { try await Task.sleep(nanoseconds: 4_000_000_000) }
    }

    // Never force-replace a newer deck or resubmit after a failed request.
    func refreshDeck(_ guide: DiscoverGuide, pause: () async throws -> Void) async throws -> DeckRefresh {
        guard guide.canRefreshDeck else { throw DNError.denied }
        func changed(_ row: Row) throws -> Bool {
            let id = row.text("queue_id")
            guard !id.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { throw DNError.invalidResponse }
            return id != guide.deckID
        }
        var row = try await read("discover/queue/status")
        switch row.text("status") {
        case "ready": if try changed(row) { return .ready }
        case "building", "idle", "error": break
        default: throw DNError.invalidResponse
        }
        if row.text("status") != "building" {
            var call = request("discover/queue/generate")
            call.httpMethod = "POST"
            call.setValue("application/json", forHTTPHeaderField: "Content-Type")
            call.httpBody = try JSONSerialization.data(withJSONObject: ["force": true])
            try Task.checkCancellation()
            let reply = try await client.fetch(call, 65536)
            guard reply.status == 200, let result = try JSONSerialization.jsonObject(with: reply.data) as? Row else {
                throw DNError.invalidResponse
            }
            row = result
            switch row.text("action") {
            case "disabled": return .disabled
            case "started", "already_building", "already_ready": break
            default: throw DNError.invalidResponse
            }
        }
        for _ in 0..<12 {
            guard row.text("status") == "building" else { break }
            try await pause()
            try Task.checkCancellation()
            row = try await read("discover/queue/status")
        }
        switch row.text("status") {
        case "ready": return try changed(row) ? .ready : .failed
        case "building": return .building
        case "error": return .failed
        default: throw DNError.invalidResponse
        }
    }
}
