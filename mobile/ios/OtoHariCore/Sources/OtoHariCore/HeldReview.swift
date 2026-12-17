import Foundation

public enum HeldAction: String, CaseIterable, Sendable {
    case ingest = "import", retry, version = "use_this_version", replace = "use_this_file"
    case recheck, album = "get_from_album", match, discard

    public var label: String {
        switch self {
        case .ingest: return "Import"
        case .retry: return "Retry import"
        case .version: return "Use this version"
        case .replace: return "Use this file"
        case .recheck: return "Recheck fingerprint"
        case .album: return "Get from album"
        case .match: return "Match to album"
        case .discard: return "Discard"
        }
    }
}

public struct HeldAlbum: Identifiable, Sendable {
    public let id, label: String
}

private func heldID(_ value: Any?) throws -> Int {
    guard let id = requestCount(value), id > 0 else { throw RequestChanged() }
    return id
}

private func recording(_ row: Row, _ field: String = "recording_mbid") -> String? {
    UUID(uuidString: row.text(field))?.uuidString.lowercased()
}

public struct HeldFile: Identifiable, Equatable, Sendable {
    public let id: Int
    public let name, title, detail, reason: String
    fileprivate let stamp, disc, number: Int
    fileprivate let source, task, cause: String
    fileprivate let trackID: String?
    fileprivate let actions: Set<String>

    fileprivate init(_ row: Row) throws {
        id = try heldID(row["id"])
        name = row.text("original_name")
        guard !name.isEmpty, let date = requestCount(row["created_at"]), let keys = row["actions"] as? [String]
        else { throw RequestChanged() }
        stamp = date
        actions = Set(keys)
        disc = row["disc_number"] as? Int ?? 1
        number = row["track_number"] as? Int ?? 0
        source = row.text("source")
        task = row.text("source_task_id")
        cause = row.text("reason")
        trackID = recording(row)
        title = row.text("track_title").isEmpty ? name : row.text("track_title")
        reason = [row.text("reason_text"), row.text("reason_action")].filter { !$0.isEmpty }.joined(separator: " ")
        func duration(_ key: String, _ prefix: String) -> String {
            guard let value = row[key] as? Double, (0...604800).contains(value) else { return "" }
            return prefix + String(Int(value.rounded())) + " s"
        }
        detail = [row.text("file_format"), duration("duration_seconds", "Length "), duration("expected_duration_seconds", "Expected "),
                  row.text("evidence_title"), row.text("evidence_artist"), row.text("reason_detail")]
            .filter { !$0.isEmpty }.joined(separator: " · ")
    }

    public func sample(artist: String) -> CatalogItem {
        CatalogItem(kind: .track, title: title, artist: artist, context: "Held file", requested: false, heldID: id)
    }
}

public struct HeldEntry: Identifiable, Equatable, Sendable {
    public let id: Int
    public let title, artist, origin, state: String
    public let expires: Date?
    public let files: [HeldFile]
    public let checkAlbum: String?
    fileprivate let stamp: Int
    let trackID, group: String?
    fileprivate let curator: Bool

    public func editionFiles(_ ids: Set<Int>) -> [HeldFile] {
        guard curator, state == "held", checkAlbum != nil, ["download", "upload", "import_folder"].contains(origin) else { return [] }
        return files.filter { ids.contains($0.id) && $0.cause == "album_needs_check" }
    }

    public var source: String {
        ["download": "Download", "upload": "Upload", "import_folder": "Import folder"][origin] ?? "Unknown source"
    }

    public func eligible(_ ids: Set<Int>, _ action: HeldAction) -> [HeldFile] {
        guard state == "held", ["download", "upload", "import_folder"].contains(origin) else { return [] }
        let offered = files.filter { file in
            guard ids.contains(file.id) else { return false }
            switch action {
            case .discard: return true
            case .match: return curator
            case .album: return file.actions.contains(action.rawValue) && (file.trackID ?? trackID) != nil
            default: return file.actions.contains(action.rawValue)
            }
        }
        return action == .album && offered.count != 1 ? [] : offered
    }

    public func effect(_ action: HeldAction) -> String {
        switch action {
        case .ingest: return "Import despite the failed check. DN still compares existing copies."
        case .retry: return "Try importing the selected files again."
        case .version: return "Replace the library copy with this version, even if its quality is lower. The old copy moves to the recycle bin."
        case .replace: return "Replace the library copy. The old copy moves to the recycle bin."
        case .recheck: return "DN can import files it identifies."
        case .album: return "Request this recording from its album."
        case .match: return "Import these files into the chosen album."
        case .discard: return origin == "import_folder" ? "Permanently delete these original files from the import folder." :
            "Delete these held copies. Automatic download retries can resume."
        }
    }
}

public struct HeldReview: Sendable {
    public let entries: [HeldEntry]
    let task: String?
    fileprivate let viewer, role: String
    public var scope: String { role == "admin" ? "All listeners" : "Your files" }
    public var rechecks: [HeldEntry] {
        guard task == nil else { return [] }
        return Array(entries.lazy.filter { !$0.eligible(Set($0.files.map(\.id)), .recheck).isEmpty }.prefix(25))
    }

    func matches(_ other: HeldReview) -> Bool {
        viewer == other.viewer && role == other.role && task == other.task
    }
}

public extension DroppedNeedle.LibrarySession {
    func heldReview(task: String? = nil) async throws -> HeldReview {
        let me = try await read("me")
        let viewer = me.text("id"), role = me.text("role")
        guard !viewer.isEmpty, ["admin", "trusted", "user"].contains(role) else { throw RequestChanged() }
        var params = [URLQueryItem]()
        if let task {
            guard validTransferID(task) else { throw RequestChanged() }
            params.append(.init(name: "task_id", value: task))
        }
        if role == "admin" { params.append(.init(name: "all", value: "true")) }
        let page = try await read("held", query: params)
        guard let rows = page["entries"] as? [Row] else { throw RequestChanged() }
        var seen = Set<Int>(), fileIDs = Set<Int>(), entries = [HeldEntry]()
        for row in rows {
            let id = try heldID(row["id"])
            guard seen.insert(id).inserted, let raw = row["files"] as? [Row],
                  let stamp = requestCount(row["created_at"]) else { throw RequestChanged() }
            var files = [HeldFile]()
            for wire in raw {
                let file = try HeldFile(wire)
                guard fileIDs.insert(file.id).inserted else { throw RequestChanged() }
                if task == nil || task == file.task { files.append(file) }
            }
            files.sort { ($0.disc, $0.number, $0.id) < ($1.disc, $1.number, $1.id) }
            guard let first = files.first else { continue }
            let album = row.text("album_title"), check = row.text("check_album_id")
            let fallback = first.name.components(separatedBy: CharacterSet(charactersIn: "/\\")).last ?? first.name
            let expires = requestCount(row["expires_at"]).map { Date(timeIntervalSince1970: Double($0) / 1000) }
            entries.append(HeldEntry(id: id, title: album.isEmpty ? fallback : album, artist: row.text("artist_name"),
                origin: row.text("origin"), state: row.text("state"), expires: expires, files: files,
                checkAlbum: check.isEmpty ? nil : check, stamp: stamp, trackID: recording(row),
                group: recording(row, "release_group_mbid"), curator: role != "user"))
        }
        return HeldReview(entries: entries, task: task, viewer: viewer, role: role)
    }

    func heldAlbums(query: String) async throws -> [HeldAlbum] {
        let term = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard (1...256).contains(term.utf16.count) else { throw DNError.invalidResponse }
        let page = try await read("search/albums", query: [.init(name: "q", value: term),
            .init(name: "limit", value: "20"), .init(name: "offset", value: "0")])
        var ids = Set<String>()
        return Array(page.rows("results").compactMap { row -> HeldAlbum? in
            let title = row.text("title")
            guard !title.isEmpty, let group = recording(row, "musicbrainz_id"), ids.insert(group).inserted else { return nil }
            let year = requestCount(row["year"]).flatMap { (1...9999).contains($0) ? String($0) : nil } ?? ""
            let label = [title, row.text("artist"), year].filter { !$0.isEmpty }.joined(separator: " · ")
            return HeldAlbum(id: group, label: label)
        }.prefix(20))
    }

    func applyHeld(_ review: HeldReview, entry: HeldEntry, ids: Set<Int>, action: HeldAction, album: HeldAlbum? = nil) async throws -> String {
        let files = entry.eligible(ids, action)
        guard review.entries.contains(entry), !files.isEmpty, files.count == ids.count, (action == .match) == (album != nil)
        else { throw RequestChanged() }
        let now = try await heldReview(task: review.task)
        guard review.matches(now), now.entries.contains(entry) else { throw RequestChanged() }
        if action == .album {
            guard let id = files.first?.trackID ?? entry.trackID else { throw RequestChanged() }
            let answer = try await submitRequest("requests/tracks/\(id)/from-album")
            guard answer["success"] as? Bool == true else { throw RequestChanged() }
            return answer.text("message").isEmpty ? "Requested from the album." : answer.text("message")
        }
        let route = [HeldAction.match, .discard, .recheck].contains(action) ? action.rawValue : "import"
        var body: Row = ["file_ids": files.map(\.id)]
        if let album { body["release_group_mbid"] = album.id }
        let answer = try await submitRequest("held/\(entry.id)/\(route)", body: JSONSerialization.data(withJSONObject: body))
        return try heldReceipt(answer)
    }

    internal func heldReceipt(_ answer: Row) throws -> String {
        var parts = [String]()
        for key in ["imported", "discarded", "already_owned", "still_held"] {
            guard let count = requestCount(answer[key]) else { throw RequestChanged() }
            if count > 0 { parts.append(String(count) + " " + key.replacingOccurrences(of: "_", with: " ")) }
        }
        let summary = parts.isEmpty ? "No files changed" : parts.joined(separator: ", ")
        return [summary + ".", answer.text("message")].filter { !$0.isEmpty }.joined(separator: " ")
    }

    func recheckHeld(_ review: HeldReview) async throws -> String {
        let targets = review.rechecks
        guard !targets.isEmpty else { throw RequestChanged() }
        let now = try await heldReview()
        guard review.matches(now), targets == now.rechecks else { throw RequestChanged() }
        let body = try JSONSerialization.data(withJSONObject: ["entry_ids": targets.map(\.id)])
        let answer = try await submitRequest("held/recheck", body: body)
        guard let results = answer["results"] as? [Row] else { throw RequestChanged() }
        var eligible = Dictionary(uniqueKeysWithValues: targets.map { entry in
            (entry.id, Set(entry.eligible(Set(entry.files.map(\.id)), .recheck).map(\.id)))
        })
        let statuses = try results.map { row -> String in
            let entry = try heldID(row["entry_id"]), file = try heldID(row["file_id"])
            guard eligible[entry]?.remove(file) != nil else { throw RequestChanged() }
            return row.text("status")
        }
        guard statuses.allSatisfy({ ["imported", "still_held", "error"].contains($0) }) else { throw RequestChanged() }
        let counts = Dictionary(grouping: statuses, by: { $0 }).mapValues(\.count)
        return "\(counts["imported", default: 0]) imported · \(counts["still_held", default: 0]) still held · \(counts["error", default: 0]) failed"
    }
}
