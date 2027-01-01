import Foundation
import CoreFoundation

func requestCount(_ value: Any?) -> Int? {
    guard let number = value as? NSNumber, CFGetTypeID(number) != CFBooleanGetTypeID(),
          let count = number as? Int, count >= 0 else { return nil }
    return count
}

public enum RequestHistoryStatus: String, CaseIterable, Sendable {
    case any = "All statuses", imported = "Imported", incomplete = "Incomplete", failed = "Failed"
    case cancelled = "Cancelled", rejected = "Rejected", reimportable = "Can reimport"
    var key: String { self == .reimportable ? "reimportable" : rawValue.lowercased() }
}

public enum RequestHistoryOrder: String, CaseIterable, Sendable {
    case newest = "Newest first", oldest = "Oldest first", status = "By status"
}

public enum HistoryOwner: String, Sendable, CaseIterable {
    case all = "Everyone", mine = "My requests", others = "Other listeners"
}
public struct RequestHistoryFilter: Hashable, Sendable {
    public var owner: HistoryOwner = .all
    public var status: RequestHistoryStatus = .any
    public var order: RequestHistoryOrder = .newest
    public init() {}
}

// Terminal and approval rows can still carry details from an earlier task.
package enum RequestStatus: String, Sendable {
    case pending
    case queued
    case downloading
    case awaitingReview = "awaiting_review"
    case awaitingApproval = "awaiting_approval"
    case importing
    case searching
    case cancelling
    case cancelled
    case failed
    case imported
    case incomplete
    case rejected
    case noDownloadSource = "no_download_source"
    case requestQuotaFull = "request_quota_full"
    case storageFull = "storage_full"
    case waitingToStart = "waiting_to_start"
    case scheduled = "scheduled_for_release"
    case settingsUnreadable = "settings_unreadable"
    case completed
    case fulfilled
    case partial
    case processing
    case heldForReview = "held_for_review"
    case watching
    case retrying
    case stopped
    case unknown

    static func resolve(_ state: String, task: String, waiting: String) -> Self {
        let row = Self(rawValue: state) ?? .unknown
        guard row == .pending || row == .queued || row == .downloading else { return row }
        if let live = Self(rawValue: task) {
            switch live {
            case .awaitingReview, .importing, .searching, .downloading, .queued,
                 .processing, .heldForReview, .watching, .retrying: return live
            default: break
            }
        }
        if let reason = Self(rawValue: waiting) {
            switch reason {
            case .noDownloadSource, .requestQuotaFull, .storageFull, .waitingToStart, .scheduled, .settingsUnreadable: return reason
            default: break
            }
        }
        return row
    }

    var label: String {
        switch self {
        case .pending: return "Pending"
        case .queued: return "Queued"
        case .downloading: return "Downloading"
        case .awaitingReview: return "Waiting for release selection"
        case .awaitingApproval: return "Awaiting approval"
        case .importing: return "Importing"
        case .searching: return "Searching"
        case .cancelling: return "Cancelling"
        case .cancelled: return "Cancelled"
        case .failed: return "Failed"
        case .imported: return "Imported"
        case .incomplete: return "Incomplete"
        case .rejected: return "Declined"
        case .noDownloadSource: return "Waiting for a download source"
        case .requestQuotaFull: return "Waiting for request quota"
        case .storageFull: return "Waiting for storage space"
        case .waitingToStart: return "Waiting to start"
        case .scheduled: return "Scheduled"
        case .settingsUnreadable: return "Waiting for server settings"
        case .completed: return "Completed"
        case .fulfilled: return "Fulfilled"
        case .partial: return "Partial"
        case .processing: return "Processing"
        case .heldForReview: return "Held for review"
        case .watching: return "Watching"
        case .retrying: return "Retrying"
        case .stopped: return "Stopped"
        case .unknown: return "Status unavailable"
        }
    }

    package var tone: StatusTone? {
        switch self {
        case .downloading, .importing, .processing, .watching: return .info
        case .imported, .completed, .fulfilled: return .success
        case .settingsUnreadable, .awaitingReview, .awaitingApproval, .incomplete, .noDownloadSource, .requestQuotaFull, .storageFull, .partial, .heldForReview, .retrying: return .warning
        case .failed, .rejected: return .error
        case .scheduled, .pending, .queued, .searching, .cancelling, .cancelled, .waitingToStart, .stopped, .unknown: return nil
        }
    }
}

public struct RequestEntry: Sendable {
    public let title, detail: String
    package let state: RequestStatus
    public var status: String { state.label }
    public let progress: Int?

    public let request: RequestHandle?
    public let requester: String
    public let kind: CatalogKind?
    public let artworkGroup: String?
    public let sample: CatalogItem?
    public let date: Date?
    public let completed: Bool

    init(_ row: Row, viewer: RequestViewer?, lane: RequestLane, page: Int, filter: RequestHistoryFilter = .init()) {
        requester = viewer?.admin == true ? row.text("requested_by_name") : ""
        func text(_ key: String) -> String { row.text(key).trimmingCharacters(in: .whitespacesAndNewlines) }
        let album = text("album_title")
        let track = text("request_kind") == "track" ? text("track_title") : ""
        kind = CatalogKind(rawValue: text("request_kind"))
        if let kind {
            artworkGroup = UUID(uuidString: text(kind == .track ? "track_release_group_mbid" : "musicbrainz_id"))?.uuidString.lowercased()
            let name = kind == .track ? track : album
            let artist = text("artist_name")
            sample = text("status") != "imported" && !name.isEmpty && !artist.isEmpty
                ? CatalogItem(kind: kind, title: name, artist: artist, context: "", requested: true) : nil
        } else { artworkGroup = nil; sample = nil }
        func timestamp(_ key: String) -> Date? {
            guard let value = requestCount(row[key]), (1...253402300799).contains(value) else { return nil }
            return Date(timeIntervalSince1970: TimeInterval(value))
        }
        let finished = timestamp("completed_at")
        completed = finished != nil
        date = finished ?? timestamp("requested_at")
        title = !track.isEmpty ? track : album.isEmpty ? "Untitled" : album
        let scheduled = kind == .album && ["queued", "awaiting_approval"].contains(text("status"))
            && text("task_id").isEmpty && text("task_state").isEmpty ? releaseDate(text("scheduled_for")) : nil
        let reason = text("waiting_reason")
        let waiting = reason.isEmpty && scheduled != nil ? RequestStatus.scheduled.rawValue : reason
        state = .resolve(text("status"), task: text("task_state"), waiting: waiting)
        let dispatchDate = state == .scheduled ? scheduled : nil
        request = viewer.flatMap { RequestHandle(row, viewer: $0, lane: lane, page: page, filter: filter, scheduledFor: dispatchDate) }
        detail = [scheduled.map { "Release \($0)" } ?? "", text("artist_name"), track.isEmpty ? "" : album, text("quality")]
            .filter { !$0.isEmpty }.joined(separator: " · ")
        if state == .downloading, let value = row["progress"] as? NSNumber,
           CFGetTypeID(value) != CFBooleanGetTypeID(), (0...100).contains(value.doubleValue) {
            progress = value.intValue
        } else { progress = nil }
    }
}

public struct RequestActivity: Sendable {
    public let items: [RequestEntry]
    public let page, pages: Int
    public let admin: Bool
    public let total: Int?
}

public enum RequestLane: String, CaseIterable, Sendable {
    case mine = "My active", history = "History", all = "All active", approvals = "Approvals"
}

public enum RequestAction: String, Sendable {
    case searchNow = "Search now"
    case withdraw = "Withdraw", cancel = "Cancel request", retry = "Retry", approve = "Approve", reject = "Decline"
    public var effect: String {
        switch self {
        case .searchNow: return "Start searching before release day. This counts toward request quota."
        case .withdraw: return "Remove your request. Other listeners keep theirs."
        case .cancel: return "Ask DroppedNeedle to stop this request for all listeners."
        case .retry: return "Submit this request again under the server’s approval rules."
        case .approve: return "Allow DroppedNeedle to start this request."
        case .reject: return "Decline this request for its listeners."
        }
    }
}

public struct RequestChanged: Error {}

struct RequestViewer: Equatable, Sendable {
    let id: String
    let admin, reviewOthers: Bool
    func mayReview(_ owner: String) -> Bool { owner == id || reviewOthers }
}

public struct RequestHandle: Equatable, Sendable {
    let viewer: RequestViewer
    let lane: RequestLane
    let filter: RequestHistoryFilter
    let page: Int
    let id, kind, owner, task: String
    let group: String?
    private let state, taskState, edition: String
    private let requestedAt, others: Int
    private let scheduledFor: String?

    init?(_ row: Row, viewer: RequestViewer, lane: RequestLane, page: Int, filter: RequestHistoryFilter = .init(),
          scheduledFor: String? = nil) {
        guard let mbid = UUID(uuidString: row.text("musicbrainz_id")),
              ["track", "album"].contains(row.text("request_kind")),
              !row.text("user_id").isEmpty, let timestamp = row["requested_at"] as? Int else { return nil }
        self.viewer = viewer
        self.scheduledFor = scheduledFor
        self.lane = lane
        self.filter = filter
        self.page = page
        requestedAt = timestamp
        others = row["requester_count"] as? Int ?? 0
        id = mbid.uuidString.lowercased()
        kind = row.text("request_kind")
        owner = row.text("user_id")
        group = kind == "album" ? id : UUID(uuidString: row.text("track_release_group_mbid"))?.uuidString.lowercased()
        task = row.text("task_id")
        state = row.text("status")
        taskState = row["task_state"] as? String ?? state
        edition = row.text("release_mbid")
    }
    private var active: Bool { lane == .mine || lane == .all }
    public var canReview: Bool {
        active && viewer.mayReview(owner) && group != nil && !task.isEmpty && taskState == "awaiting_review"
            && ["queued", "pending", "downloading", "awaiting_review"].contains(state)
    }
    public var actions: [RequestAction] {
        if lane == .approvals && viewer.admin && state == "awaiting_approval" { return [.approve, .reject] }
        if active && kind == "album" && (viewer.admin || viewer.id == owner) && state == "queued"
            && releaseDate(scheduledFor, future: true) != nil { return [.searchNow, .cancel] }
        if active && ["pending", "queued", "downloading", "awaiting_approval"].contains(state) && taskState != "importing" {
            return [!viewer.admin && viewer.id != owner ? .withdraw : .cancel]
        }
        if lane == .history && ["failed", "cancelled", "incomplete"].contains(state) { return [.retry] }
        return []
    }
}

extension DroppedNeedle.LibrarySession {
    private func optionalRequestField(_ path: String) async throws -> Row? {
        do { return try await read(path) }
        catch DNError.signedOut { throw DNError.signedOut }
        catch { try Task.checkCancellation(); return nil }
    }

    func requestViewer() async throws -> RequestViewer? {
        guard let profile = try await optionalRequestField("me"), !profile.text("id").isEmpty,
              ["user", "trusted", "admin"].contains(profile.text("role")) else { return nil }
        let admin = profile.text("role") == "admin"
        var others = false
        // Reviewing another listener's search requires stable DN 3.4 or newer.
        if admin, let version = try await optionalRequestField("version")?.text("version"),
           version.range(of: #"^v?[0-9]+\.[0-9]+\.[0-9]+(?:\+[\w.-]+)?$"#, options: .regularExpression) != nil {
            let parts = version.drop(while: { $0 == "v" }).split(separator: ".")
            let major = Int(parts[0]) ?? 0
            others = major > 3 || (major == 3 && (Int(parts[1]) ?? 0) >= 4)
        }
        return RequestViewer(id: profile.text("id"), admin: admin, reviewOthers: others)
    }

    public func requestActivity(_ lane: RequestLane, page: Int = 1, filter: RequestHistoryFilter = .init()) async throws -> RequestActivity {
        guard lane == .history || filter == RequestHistoryFilter() else { throw DNError.invalidResponse }
        guard page >= 1, lane == .history || page == 1 else { throw DNError.invalidResponse }
        let viewer = try await requestViewer()
        guard lane == .mine || lane == .history || viewer?.admin == true else { throw DNError.denied }
        guard filter.status != .reimportable || viewer?.admin == true else { throw DNError.denied }
        let data: Row
        switch lane {
        case .history:
            var query = [
                URLQueryItem(name: "page", value: String(page)), URLQueryItem(name: "page_size", value: "30")
            ]
            if filter.owner != .all {
                guard viewer?.admin == true, libraryAccess?.admin == true else { throw DNError.denied }
                query.append(.init(name: "requester", value: filter.owner == .mine ? "mine" : "others"))
            }
            if filter.status != .any { query.append(.init(name: "status", value: filter.status.key)) }
            if filter.order != .newest { query.append(.init(name: "sort", value: filter.order == .oldest ? "oldest" : "status")) }
            data = try await read("requests/history", query: query)
        case .mine: data = try await read("requests/active", query: [URLQueryItem(name: "mine_only", value: "true")])
        case .all: data = try await read("requests/active")
        case .approvals: data = try await read("requests/approvals")
        }
        let pages = lane == .history ? data["total_pages"] as? Int ?? 0 : 1
        guard let items = data["items"] as? [Row], lane != .history || (data["page"] as? Int == page && pages >= page)
        else { throw DNError.invalidResponse }
        // Older servers may ignore mine_only for administrators. Keep other users in All active.
        let rows = items.filter { lane != .mine || viewer?.admin != true || $0.text("user_id") == viewer?.id }
        return RequestActivity(items: rows.map { RequestEntry($0, viewer: viewer, lane: lane, page: page, filter: filter) },
                               page: page, pages: pages, admin: viewer?.admin == true, total: lane == .history ? requestCount(data["total"]) : nil)
    }

    func checkRequest(_ handle: RequestHandle) async throws {
        let current = try await requestActivity(handle.lane, page: handle.page, filter: handle.filter).items.compactMap(\.request)
            .filter { $0.id == handle.id && $0.kind == handle.kind }
        guard current == [handle] else { throw RequestChanged() }
    }

    func submitRequest(_ path: String, kind: String? = nil, delete: Bool = false, body: Data? = nil,
                       query: [URLQueryItem] = []) async throws -> Row {
        var call = request(path, query: query + (kind.map { [URLQueryItem(name: "kind", value: $0)] } ?? []))
        call.httpMethod = delete ? "DELETE" : "POST"
        if let body {
            call.setValue("application/json", forHTTPHeaderField: "Content-Type")
            call.httpBody = body
        }
        try Task.checkCancellation()
        let reply = try await client.fetch(call, 65536)
        guard reply.status == 200, let data = try JSONSerialization.jsonObject(with: reply.data) as? Row else {
            throw DNError.invalidResponse
        }
        return data
    }

    public func changeRequest(_ handle: RequestHandle, action: RequestAction) async throws {
        guard handle.actions.contains(action) else { throw DNError.denied }
        if action == .searchNow, !(await supportsDN36()) { throw RequestChanged() }
        try await checkRequest(handle)
        let path: String
        switch action {
        case .approve: path = "approvals/\(handle.id)/approve"
        case .reject: path = "approvals/\(handle.id)/reject"
        case .retry: path = "retry/" + handle.id
        case .searchNow: path = "active/\(handle.id)/dispatch-now"
        default: path = "active/" + handle.id
        }
        let reply = try await submitRequest("requests/" + path, kind: action == .searchNow ? nil : handle.kind,
                                            delete: action == .cancel || action == .withdraw)
        guard reply["success"] as? Bool == true else { throw RequestChanged() }
    }
}
