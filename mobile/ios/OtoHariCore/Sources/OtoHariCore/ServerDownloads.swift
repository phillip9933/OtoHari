import Foundation

public enum TransferStage: String, CaseIterable, Sendable {
    case review = "Needs review", active = "In progress", queued = "Queued"
    case retries = "Scheduled retries", history = "Download history"
}

public enum TransferAction: String, Sendable {
    case cancel = "Cancel download", retry = "Retry download", stop = "Stop automatic retries"
    case retryPinned = "Retry pinned edition", retryAny = "Retry any edition", searchAny = "Search any edition"
    case next = "Try next source", reimport = "Retry import", search = "Search manually"

    public var isSearch: Bool { self == .search || self == .searchAny }

    public var effect: String {
        switch self {
        case .cancel: return "Stop the transfer and its wanted watch?"
        case .retry: return "Ask DN to retry now? Retrying an album clears its source blocklist."
        case .retryPinned: return "Retry the selected edition and clear this album’s source blocklist?"
        case .retryAny: return "Allow DN to choose another edition and clear this album’s source blocklist?"
        case .searchAny: return "Search all editions of this album and choose a match?"
        case .stop: return "Stop scheduled retries and the wanted watch?"
        case .next: return "Leave this source’s queue and try the next match?"
        case .reimport: return "Check the downloaded files again and import matching tracks?"
        case .search: return "Search for this album on DN and choose a match?"
        }
    }

    fileprivate var route: String {
        switch self {
        case .cancel, .stop: return "cancel"
        case .retry, .retryPinned, .retryAny: return "retry"
        case .next: return "next-source"
        case .reimport: return "reimport"
        case .search, .searchAny: return "search"
        }
    }
}

func validTransferID(_ id: String) -> Bool {
    (1...256).contains(id.utf8.count) && id.utf8.allSatisfy {
        (48...57).contains($0) || (65...90).contains($0) || (97...122).contains($0) || $0 == 45 || $0 == 95
    }
}

// A task may make progress during confirmation. Compare its identity and attempt instead.
struct TransferTicket: Equatable, Sendable {
    let viewer: RequestViewer
    let id, owner, group, kind, status, artist, album, source: String
    let edition, job, peer, track, recording, releaseTrack: String?
    let candidate, year: Int?
    let created: Double
    let attempt, retries: Int
    let retryAt: Double?
    let editionPinned: Bool?
    let origin: String?

    var canBroaden: Bool {
        kind == "album" && editionPinned == true && edition != nil &&
            ["user", "approval", "retry", "wanted", "follow"].contains(origin ?? "")
    }
}

public struct TransferReview: Equatable, Sendable {
    let ticket: TransferTicket
    let job: String
    let search: TransferAction?
    public func belongs(to row: ServerDownload) -> Bool { ticket == row.ticket }
}

public struct ServerDownload: Identifiable, Sendable {
    public let id, title, detail: String
    public let stage: TransferStage
    public let status: String
    public let progress: Int?
    public let files, reason: String
    public let retryAt: Date?
    public let active: Bool
    let ticket: TransferTicket?
    public let actions: [TransferAction]
    public let review: TransferReview?
    public let held: Bool
}

public struct AlbumDismissalUnavailable: Error {}

public struct TransferPage: Sendable {
    public let items: [ServerDownload]
    public let hasMore: Bool
    let viewer: RequestViewer
    let group: String?
    let page: Int
    public let sourceNotice: String?
    public var historyAction: String { group == nil ? "Hide history" : "Dismiss album notices" }
    public var historyScope: String { viewer.admin ? "for everyone on this server" : "for your account" }
    public var historyPrompt: String {
        "Hide finished, stopped and failed downloads " +
        (group == nil ? "" : "for this album only ") + "\(historyScope) across all pages? " +
        "DN keeps active transfers, scheduled retries and held files. No music is deleted."
    }
    var settled: [TransferTicket] { items.filter { $0.stage == .history }.compactMap(\.ticket) }
    public var canHideHistory: Bool {
        settled.contains {
            if group != nil { return $0.retryAt == nil && ["failed", "partial"].contains($0.status) }
            return ["completed", "failed", "partial", "cancelled"].contains($0.status)
        }
    }
}

public struct TransferResult: Sendable {
    public let message: String
    public let review: TransferReview?
}

// Request lookups can have just the ID and review fields.
struct TransferWire: Decodable {
    struct Reason: Decodable { let text: String? }
    let id: String
    let userId, downloadType, status, artistName, albumTitle, source: String?
    let releaseGroupMbid, releaseMbid, searchJobId, sourceUsername, trackTitle, recordingMbid, releaseTrackMbid, qualityFormat: String?
    let candidateIndex, year, attemptNumber, retryCount, retryMax, progressPercent: Int?
    let filesCompleted, filesTotal, filesFailed, downloadedBytes: Int?
    let createdAt, nextRetryAt: Double?
    let origin: String?
    let remoteQueued, heldForReview, hasNextSource, editionPinned: Bool?
    let reason: Reason?

    func ticket(_ viewer: RequestViewer) -> TransferTicket? {
        guard let userId, let downloadType, let status, let artistName, let albumTitle, let source,
              validTransferID(id), heldForReview == false, ["track", "album"].contains(downloadType),
              let group = releaseGroupMbid.flatMap(UUID.init(uuidString:))?.uuidString.lowercased(),
              editionPinned != true || releaseMbid != nil,
              releaseMbid.map({ UUID(uuidString: $0) != nil }) ?? true, searchJobId.map(validTransferID) ?? true,
              (candidateIndex ?? 0) >= 0, let createdAt, let attemptNumber, attemptNumber >= 0,
              let retryCount, retryCount >= 0, (0...253402300799).contains(nextRetryAt ?? 0)
        else { return nil }
        return TransferTicket(viewer: viewer, id: id, owner: userId, group: group, kind: downloadType,
                              status: status, artist: artistName, album: albumTitle, source: source,
                              edition: releaseMbid?.lowercased(), job: searchJobId, peer: sourceUsername,
                              track: trackTitle, recording: recordingMbid, releaseTrack: releaseTrackMbid,
                              candidate: candidateIndex, year: year, created: createdAt, attempt: attemptNumber,
                              retries: retryCount, retryAt: nextRetryAt, editionPinned: editionPinned, origin: origin)
    }

    func display(_ viewer: RequestViewer) -> ServerDownload? {
        guard let userId, let downloadType, let status, let artistName, let albumTitle, let source,
              !userId.isEmpty, viewer.admin || userId == viewer.id else { return nil }
        let held = heldForReview == true
        let waiting = status == "downloading" && remoteQueued == true
        let empty = downloadedBytes == 0 && filesCompleted == 0
        let pending = status == "queued" && searchJobId?.isEmpty == false && candidateIndex == nil
        let failed = status == "partial" || status == "failed"
        let scheduled = failed && (retryMax ?? 0) > 0 && nextRetryAt != nil
        let active = ["queued", "downloading", "processing"].contains(status)
        let stage: TransferStage
        if held || pending { stage = .review }
        else if status == "queued" || waiting && empty { stage = .queued }
        else if active { stage = .active }
        else { stage = scheduled ? .retries : .history }
        let label: String
        if held { label = "Held for review" }
        else if pending { label = "Choose a match" }
        else if waiting { label = "Waiting for a source" }
        else if status == "queued" && (searchJobId ?? "").isEmpty { label = "Searching" }
        else if status == "processing" { label = "Importing" }
        else if status == "partial" { label = "Partly imported" }
        else if ["downloading", "queued", "failed", "completed", "cancelled"].contains(status) { label = status.capitalized }
        else { label = "Unknown status" }

        let ticket = ticket(viewer)
        var review: TransferReview?
        var actions = [TransferAction]()
        if let ticket {
            if pending, let job = searchJobId, viewer.mayReview(userId) {
                review = TransferReview(ticket: ticket, job: job, search: nil)
            }
            if status == "downloading" || status == "queued" && !pending { actions.append(.cancel) }
            if waiting && empty && source == "soulseek" && candidateIndex != nil && hasNextSource == true { actions.append(.next) }
            if failed || status == "cancelled" {
                actions.append(editionPinned == true ? .retryPinned : .retry)
                if ticket.canBroaden { actions.append(.retryAny) }
                if downloadType == "album" && !artistName.isEmpty && !albumTitle.isEmpty {
                    actions.append(.search)
                    if ticket.canBroaden { actions.append(.searchAny) }
                }
                if failed && nextRetryAt != nil { actions.append(.stop) }
                if failed && viewer.admin && searchJobId != nil && candidateIndex != nil &&
                    (source == "usenet" || sourceUsername?.isEmpty == false) { actions.append(.reimport) }
            }
        }
        let title = downloadType == "track" && trackTitle?.isEmpty == false ? (trackTitle ?? albumTitle) : albumTitle
        let provider = source.hasPrefix("plugin:") ? String(source.dropFirst(7)) : source
        let detail = [artistName, albumTitle == title ? "" : albumTitle, provider, qualityFormat ?? "",
                      editionPinned == true ? "Pinned edition" : "", userId == viewer.id ? "" : "Another listener"].filter { !$0.isEmpty }.joined(separator: " · ")
        var files = [String]()
        if let filesTotal, filesTotal > 0 { files.append("\(filesCompleted ?? 0) of \(filesTotal) files") }
        if let filesFailed, filesFailed > 0 { files.append("\(filesFailed) failed") }
        let progress = progressPercent.flatMap { active && !held && !pending && (0...100).contains($0) ? $0 : nil }
        let retry = nextRetryAt.flatMap { scheduled && !held && (0...253402300799).contains($0) ? Date(timeIntervalSince1970: $0) : nil }
        return ServerDownload(id: id, title: title, detail: detail, stage: stage, status: label, progress: progress,
                              files: files.joined(separator: " · "), reason: reason?.text ?? "", retryAt: retry,
                              active: active || scheduled, ticket: ticket, actions: actions, review: review, held: held && validTransferID(id))
    }
}

private struct TransferEnvelope: Decodable {
    let page: Int?
    let pageSize: Int
    let hasMore: Bool?
    var moreAvailable: Bool { !items.isEmpty && (hasMore ?? (items.count == pageSize)) }
    let items: [TransferWire]
    let sourcesPaused: Bool?
    let clientIssues: [Issue]?

    struct Issue: Decodable {
        let client: String?
        let kind: String?
    }

    func sourceNotice(admin: Bool) -> String? {
        var messages = sourcesPaused == true ? ["DN downloads are paused until a source is available."] : []
        if admin {
            let clients = ["slskd": "slskd", "sabnzbd": "SABnzbd", "nzbget": "NZBGet", "deemix": "deemix"]
            let reasons = ["not_set_up": "needs setup", "not_signed_in": "needs sign-in",
                           "unreachable": "is unreachable", "folder_unusable": "can’t use its download folder"]
            for issue in clientIssues ?? [] {
                guard let client = clients[issue.client ?? ""], let reason = reasons[issue.kind ?? ""] else { continue }
                let message = "\(client) \(reason)."
                if !messages.contains(message) { messages.append(message) }
            }
        }
        return messages.isEmpty ? nil : messages.joined(separator: "\n")
    }
}

extension DroppedNeedle.LibrarySession {
    private func transferRows(page: Int, size: Int, filter: [URLQueryItem]) async throws -> TransferEnvelope {
        try Task.checkCancellation()
        let call = request("downloads/tasks", query: [
            URLQueryItem(name: "page", value: String(page)), URLQueryItem(name: "page_size", value: String(size))
        ] + filter)
        let reply = try await client.fetch(call, 8_388_608)
        guard reply.status == 200 else { throw DNError.invalidResponse }
        let data = try reply.decode(TransferEnvelope.self)
        guard (1...100).contains(data.pageSize), data.items.count <= data.pageSize,
              data.page == nil || data.page == page else { throw DNError.invalidResponse }
        return data
    }

    public func serverDownloads(page: Int = 1, group: String? = nil) async throws -> TransferPage {
        guard page > 0, group.map({ UUID(uuidString: $0)?.uuidString.lowercased() == $0 }) ?? true,
              let viewer = try await requestViewer() else { throw RequestChanged() }
        let filter = group.map { [URLQueryItem(name: "release_group_mbid", value: $0)] } ?? []
        let response = try await transferRows(page: page, size: 30, filter: filter)
        let (recent, more) = (response.items, response.moreAvailable)
        if let group, recent.contains(where: { $0.releaseGroupMbid?.lowercased() != group }) { throw RequestChanged() }
        var order = [String]()
        var tasks = [String: ServerDownload]()
        func include(_ task: ServerDownload) {
            if tasks.updateValue(task, forKey: task.id) == nil { order.append(task.id) }
        }
        for row in recent { if let task = row.display(viewer) { include(task) } }
        // Keep older active transfers visible alongside each page of recent history.
        if group == nil && (page > 1 || more) {
            for status in ["downloading", "processing", "queued"] {
                var seen = Set<String>()
                var index = 1
                while true {
                    let batch = try await transferRows(page: index, size: 100, filter: [URLQueryItem(name: "status", value: status)])
                    let (rows, next) = (batch.items, batch.moreAvailable)
                    let before = seen.count
                    for row in rows where row.status == status {
                        guard let task = row.display(viewer) else { continue }
                        seen.insert(task.id)
                        include(task)
                    }
                    guard next, seen.count > before else { break }
                    index += 1
                }
            }
        }
        let sorted = order.compactMap { tasks[$0] }
        return TransferPage(items: TransferStage.allCases.flatMap { stage in sorted.filter { $0.stage == stage } }, hasMore: more, viewer: viewer,
                            group: group, page: page, sourceNotice: response.sourceNotice(admin: viewer.admin))
    }

    // DN acts on every page within this scope. Check for a role change before submitting.
    public func hideDownloadHistory(_ page: TransferPage) async throws -> Int {
        guard page.canHideHistory else { throw RequestChanged() }
        let query: [URLQueryItem]
        if let group = page.group {
            guard try await supportsAlbumDismissal() else { throw AlbumDismissalUnavailable() }
            let fresh = try await serverDownloads(page: page.page, group: group)
            guard fresh.viewer == page.viewer, fresh.settled == page.settled else { throw RequestChanged() }
            query = [URLQueryItem(name: "release_group_mbid", value: group)]
        } else {
            guard try await requestViewer() == page.viewer else { throw RequestChanged() }
            query = []
        }
        try Task.checkCancellation()
        let reply = try await submitRequest("downloads/clear", query: query)
        guard let count = requestCount(reply["cleared"]) else { throw RequestChanged() }
        return count
    }

    func findTransfer(_ group: String, id: String) async throws -> TransferWire {
        var page = 1
        var seen = Set<String>()
        while true {
            let batch = try await transferRows(page: page, size: 100, filter: [URLQueryItem(name: "release_group_mbid", value: group)])
            let (rows, next) = (batch.items, batch.moreAvailable)
            let matches = rows.filter { $0.id == id }
            guard matches.count <= 1 else { throw RequestChanged() }
            if let match = matches.first { return match }
            let before = seen.count
            seen.formUnion(rows.map { $0.id })
            guard next, seen.count > before else { throw RequestChanged() }
            page += 1
        }
    }

    private func currentTransfer(_ ticket: TransferTicket) async throws -> ServerDownload {
        guard try await requestViewer() == ticket.viewer else { throw RequestChanged() }
        let data = try await findTransfer(ticket.group, id: ticket.id)
        guard let row = data.display(ticket.viewer), row.ticket == ticket else { throw RequestChanged() }
        return row
    }

    func checkTransfer(_ review: TransferReview) async throws {
        let row = try await currentTransfer(review.ticket)
        guard review.search.map(row.actions.contains) ?? (row.review == review) else { throw RequestChanged() }
    }

    public func changeTransfer(_ row: ServerDownload, action: TransferAction) async throws -> TransferResult {
        guard let ticket = row.ticket, row.actions.contains(action), try await currentTransfer(ticket).actions.contains(action)
        else { throw RequestChanged() }
        if action.isSearch {
            var payload = ["artist_name": ticket.artist, "album_title": ticket.album, "release_group_mbid": ticket.group] as [String: Any]
            // DN may use a reference edition for ranking alone. Legacy responses only contain the ID.
            if action != .searchAny && ticket.editionPinned != false { payload["release_mbid"] = ticket.edition }
            payload["year"] = ticket.year
            let reply = try await submitRequest("downloads/search/album", body: JSONSerialization.data(withJSONObject: payload))
            if reply.text("status") == "already_in_library" { return TransferResult(message: "Already in your library.", review: nil) }
            let job = reply.text("job_id")
            guard reply.text("status") == "searching", validTransferID(job) else { throw RequestChanged() }
            return TransferResult(message: "Search started.", review: TransferReview(ticket: ticket, job: job, search: action))
        }
        var body: Data?
        if action == .next, let candidate = ticket.candidate {
            body = try JSONSerialization.data(withJSONObject: ["expected_candidate_index": candidate])
        }
        let query = action == .retryAny ? [URLQueryItem(name: "drop_edition_pin", value: "true")] : []
        let reply = try await submitRequest("downloads/tasks/\(ticket.id)/\(action.route)", body: body, query: query)
        guard reply["success"] as? Bool == true, action.route != "retry" || validTransferID(reply.text("task_id"))
        else { throw RequestChanged() }
        let partial = action == .reimport && reply.text("status") == "partial"
        return TransferResult(message: partial ? "Partly imported." : "Download updated.", review: nil)
    }
}
