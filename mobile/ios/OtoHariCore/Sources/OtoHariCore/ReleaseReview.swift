import Foundation
import CoreFoundation

private let objections = [
    "quality_outside_range": "Quality outside your configured range",
    "over_size_cap": "Exceeds your size limit",
    "ignored_term": "Contains an ignored term",
    "required_term_missing": "Missing a required term",
    "below_minimum_score": "Below your minimum score"
]

public struct ReleaseMatch: Equatable, Sendable {
    public let index: Int
    public let title, source, summary, note, tier: String
    public let files: [String]
    private let refused: [String]
    private let identity: Data

    public var warnings: [String] { refused.map { objections[$0] ?? "Unknown download restriction" } }
    public var canPick: Bool {
        guard refused.allSatisfy({ objections[$0] != nil }) else { return false }
        switch tier {
        case "recommended", "possible": return refused.isEmpty
        case "refused": return !refused.isEmpty
        default: return false
        }
    }
    public var label: String {
        switch tier {
        case "recommended": return "Recommended match"
        case "possible": return "Possible match"
        case "refused": return "Outside download settings"
        default: return "Unsupported match"
        }
    }

    init(_ item: Row) throws {
        guard let index = item["candidate_index"] as? Int, index >= 0,
              let files = item["files"] as? [Row], let bytes = item["size_bytes"] as? Int,
              item["refusal"] == nil || item["refusal"] is [String], !item.text("title").isEmpty
        else { throw DNError.invalidResponse }
        self.index = index
        title = item.text("title")
        tier = item.text("tier")
        note = item.row("note").text("text")
        refused = item["refusal"] as? [String] ?? []
        let provider = item.text("source")
        let user = item.text("username")
        source = [provider.hasPrefix("plugin:") ? String(provider.dropFirst(7)) : provider,
                  user.isEmpty ? item.text("indexer") : user].filter { !$0.isEmpty }.joined(separator: " · ")
        var summary = [item.text("format")]
        if let matched = item["tracks_matched"] as? Int, let total = item["tracks_total"] as? Int, total > 0 {
            summary.append("\(matched) of \(total) tracks")
        } else if let count = item["file_count"] as? Int, count > 0 {
            summary.append(count == 1 ? "1 file" : "\(count) files")
        }
        if bytes > 0 { summary.append("\(Int(ceil(Double(bytes) / 1048576))) MiB") }
        self.summary = summary.filter { !$0.isEmpty }.joined(separator: " · ")
        self.files = files.map { file in
            let name = file.text("filename").components(separatedBy: CharacterSet(charactersIn: "/\\")).last ?? ""
            if let rate = file["bitrate"] as? Int, rate > 0 { return "\(name) · \(rate) kbps" }
            return name
        }
        // Preserve full paths and exact byte counts for conflict detection. Show only file names.
        identity = try JSONSerialization.data(withJSONObject: [provider, user, item.text("indexer"), bytes, files] as [Any],
                                              options: [.sortedKeys])
    }
}

public enum SearchEnd: String, Sendable {
    case watch = "Keep watching", stop = "Stop search"
    public var effect: String {
        self == .watch ? "Pass on these matches and add the album to the wanted watchlist?"
                       : "Close the search and cancel the waiting download?"
    }
}

public struct ReleaseReview: Equatable, Sendable {
    enum Origin: Equatable, Sendable {
        case request(RequestHandle)
        case download(TransferReview)
    }
    let origin: Origin
    let jobID, edition: String
    public let status, reason: String
    public let matches: [ReleaseMatch]
    let linked: Bool
    public var choices: [SearchEnd] {
        guard ["searching", "completed", "failed"].contains(status) else { return [] }
        return status == "completed" && linked ? [.watch, .stop] : [.stop]
    }
}

extension DroppedNeedle.LibrarySession {
    public func releaseReview(_ handle: RequestHandle) async throws -> ReleaseReview {
        guard handle.canReview, let group = handle.group else { throw DNError.denied }
        let task = try await findTransfer(group, id: handle.task)
        guard task.releaseGroupMbid?.lowercased() == group, let owner = task.userId,
              !owner.isEmpty, handle.viewer.mayReview(owner), task.status == "queued", task.candidateIndex == nil,
              task.heldForReview == false, let job = task.searchJobId, validTransferID(job)
        else { throw RequestChanged() }
        return try await fetchReview(.request(handle), id: job, expectedGroup: group)
    }

    public func releaseReview(_ review: TransferReview) async throws -> ReleaseReview {
        try await checkTransfer(review)
        return try await fetchReview(.download(review), id: review.job, expectedGroup: review.ticket.group)
    }

    private func fetchReview(_ origin: ReleaseReview.Origin, id: String, expectedGroup: String) async throws -> ReleaseReview {
        let job = try await read("downloads/search/" + id)
        let group = job["release_group_mbid"] as? String
        guard job.text("job_id") == id, group == nil || group?.lowercased() == expectedGroup,
              let candidates = job["candidates"] as? [Row] else { throw RequestChanged() }
        let reason = job.row("reason")
        let detail = [reason.text("text"), reason.text("action")].filter { !$0.isEmpty }.joined(separator: " ")
        let status = job.text("status")
        // A completed manual search must match the edition choice we sent, even if DN reused a job.
        if status == "completed", case .download(let review) = origin, let search = review.search,
           let pinned = review.ticket.editionPinned {
            let expected = pinned && search != .searchAny
            guard group?.lowercased() == expectedGroup, let flag = job["edition_pinned"] as? NSNumber,
                  CFGetTypeID(flag) == CFBooleanGetTypeID(), flag.boolValue == expected,
                  !expected || job.text("release_mbid").lowercased() == review.ticket.edition else { throw RequestChanged() }
        }
        let matches = status == "completed" ? try candidates.map(ReleaseMatch.init) : []
        guard Set(matches.map(\.index)).count == matches.count else { throw RequestChanged() }
        return ReleaseReview(origin: origin, jobID: id, edition: job.text("release_mbid"), status: status,
                             reason: detail, matches: matches, linked: group != nil)
    }

    private func checkReview(_ review: ReleaseReview) async throws {
        let current: ReleaseReview
        switch review.origin {
        case .request(let handle):
            try await checkRequest(handle)
            current = try await releaseReview(handle)
        case .download(let download): current = try await releaseReview(download)
        }
        guard current == review else { throw RequestChanged() }
    }

    public func selectRelease(_ review: ReleaseReview, match: ReleaseMatch, overrideSettings: Bool) async throws {
        guard review.matches.contains(match), match.canPick, overrideSettings == !match.warnings.isEmpty
        else { throw DNError.denied }
        try await checkReview(review)
        let body = try JSONSerialization.data(withJSONObject: [
            "candidate_index": match.index, "confirm_policy_break": overrideSettings
        ] as [String: Any])
        let reply = try await submitRequest("downloads/search/\(review.jobID)/pick", body: body)
        guard !reply.text("task_id").isEmpty else { throw RequestChanged() }
    }

    public func endSearch(_ review: ReleaseReview, choice: SearchEnd) async throws {
        guard review.choices.contains(choice) else { throw DNError.denied }
        try await checkReview(review)
        let path = choice == .watch ? "dismiss" : "cancel"
        let reply = try await submitRequest("downloads/search/\(review.jobID)/\(path)")
        guard reply["success"] as? Bool == true else { throw RequestChanged() }
    }
}
