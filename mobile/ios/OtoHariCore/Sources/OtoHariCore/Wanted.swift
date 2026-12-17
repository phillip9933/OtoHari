import Foundation
import CoreFoundation

public enum WatchAction: String, Sendable {
    case check = "Check now", stop = "Stop watching", resume = "Resume watching"
    case seen = "Mark matches as seen", remove = "Remove watch"

    public var effect: String {
        switch self {
        case .check: return "Ask DroppedNeedle to check for matches soon."
        case .stop: return "Pause future checks until resumed."
        case .resume: return "Start checking for this release again."
        case .seen: return "Clear the new match count."
        case .remove: return "Remove the watch and stop future checks."
        }
    }

    fileprivate var suffix: String {
        switch self {
        case .check, .resume: return "/resume"
        case .stop: return "/stop"
        case .seen: return "/seen"
        case .remove: return ""
        }
    }
}

public struct WantedRow: Equatable, Sendable, Identifiable {
    public let id, title, detail, status: String
    public let due: Date?
    fileprivate let state: String
    private let viewer: RequestViewer?
    private let owner: String?
    private let created: Int?
    private let matches: Int
    private let artist: String

    // The admin attribution in detail is private to the server.
    public var album: CatalogItem {
        CatalogItem(kind: .album, title: title, artist: artist, context: "", requested: false, group: id)
    }

    public var actions: [WatchAction] {
        guard let viewer, created != nil, ["watching", "stopped", "fulfilled"].contains(state),
              viewer.admin ? owner?.isEmpty == false : (owner == nil || owner == viewer.id) else { return [] }
        var actions: [WatchAction] = []
        if state == "watching" { actions = [.check, .stop] }
        if state == "stopped" { actions = [.resume] }
        if matches > 0 { actions.append(.seen) }
        return actions + [.remove]
    }

    fileprivate init(_ row: Row, viewer: RequestViewer?, retry: Bool) throws {
        func text(_ key: String) -> String { row.text(key).trimmingCharacters(in: .whitespacesAndNewlines) }
        guard let uuid = UUID(uuidString: text("musicbrainz_id")) else { throw DNError.invalidResponse }
        id = uuid.uuidString.lowercased()
        self.viewer = viewer
        owner = row["user_id"] == nil ? nil : text("user_id")
        created = requestCount(row["created_at"])
        matches = requestCount(row["new_candidate_count"]) ?? 0
        title = text("album_title").isEmpty ? "Untitled" : text("album_title")
        artist = text("album_title").isEmpty ? "" : text("artist_name")
        detail = [text("artist_name"), requestCount(row["year"]).map(String.init) ?? "",
                  viewer?.admin == true && !text("user_name").isEmpty ? "For " + text("user_name") : ""]
            .filter { !$0.isEmpty }.joined(separator: " · ")
        state = retry ? "retry" : text("state")
        let maximum = requestCount(row["max_attempts"]).map(String.init) ?? "–"
        let retryInfo = "Retries \(requestCount(row["retry_count"]) ?? 0) / " + maximum
        let labels = ["watching": "Watching", "stopped": "Stopped", "fulfilled": "Found", "retry": retryInfo]
        var parts = [labels[state] ?? "Status unavailable"]
        if text("kind") == "partial" { parts.append("Missing tracks") }
        if matches > 0 { parts.append(matches == 1 ? "1 new match" : "\(matches) new matches") }
        if state == "watching" {
            if let n = requestCount(row["check_count"]) { parts.append(n == 1 ? "1 check" : "\(n) checks") }
            let outcomes = ["quiet": "No copies", "outside_settings": "Outside download settings",
                            "error": "Last check failed", "dispatched": "Download started"]
            if let outcome = outcomes[text("last_outcome")] { parts.append(outcome) }
        }
        status = parts.joined(separator: " · ")
        if (retry || state == "watching"), let seconds = requestCount(row[retry ? "next_retry_at" : "next_check_at"]),
           (1...253402300799).contains(seconds) {
            due = Date(timeIntervalSince1970: Double(seconds))
        } else { due = nil }
    }
}

public struct WantedList: Sendable {
    public let watches, retries: [WantedRow]
    public let admin: Bool
    fileprivate var finished: [String: WantedRow] {
        Dictionary(uniqueKeysWithValues: watches.filter { $0.state != "watching" }.map { ($0.id, $0) })
    }
    public var canClear: Bool { !finished.isEmpty && finished.values.allSatisfy { !$0.actions.isEmpty } }
}

public extension DroppedNeedle.LibrarySession {
    func wanted() async throws -> WantedList {
        let viewer = try await requestViewer()
        let reply = try await read("requests/wanted")
        func rows(_ key: String) throws -> [WantedRow] {
            guard let items = reply[key] as? [Row] else { throw DNError.invalidResponse }
            let result = try items.map { try WantedRow($0, viewer: viewer, retry: key == "retrying") }
            guard Set(result.map(\.id)).count == result.count else { throw DNError.invalidResponse }
            return result
        }
        let watches = try rows("items")
        guard requestCount(reply["count"]) == watches.count else { throw DNError.invalidResponse }
        return try WantedList(watches: watches, retries: rows("retrying"), admin: viewer?.admin == true)
    }

    func changeWatch(_ row: WantedRow, action: WatchAction) async throws {
        guard row.actions.contains(action) else { throw DNError.denied }
        let current = try await wanted()
        guard current.watches.contains(row) else { throw RequestChanged() }
        let reply = try await submitRequest("requests/wanted/" + row.id + action.suffix, delete: action == .remove)
        if action == .remove {
            guard requestCount(reply["removed"]) == 1 else { throw RequestChanged() }
        } else {
            guard let success = reply["success"] as? NSNumber, CFGetTypeID(success) == CFBooleanGetTypeID(),
                  success.boolValue else { throw RequestChanged() }
        }
    }

    func clearFinishedWatches(_ list: WantedList) async throws {
        guard list.canClear else { throw DNError.denied }
        let current = try await wanted()
        guard current.finished == list.finished else { throw RequestChanged() }
        let reply = try await submitRequest("requests/wanted/clear-finished")
        guard requestCount(reply["removed"]) == list.finished.count else { throw RequestChanged() }
    }
}
