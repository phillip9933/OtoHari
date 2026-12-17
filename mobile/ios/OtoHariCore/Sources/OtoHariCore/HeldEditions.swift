import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

public struct HeldEditions: Sendable {
    fileprivate let entry: HeldEntry
    fileprivate let snapshot: EditionSnapshot
    public let choices: [HeldRelease]
    public let note: String
    public let partial: Bool
}

public struct HeldRelease: Identifiable, Equatable, Sendable {
    public let id, label: String
}

private struct EditionSnapshot: Equatable, Sendable {
    let id: String
    let revision: Int
    let current: String?
    let state: String
    let automatic: Bool
}

public struct HeldPlan: Equatable, Sendable {
    fileprivate let entry: HeldEntry
    fileprivate let snapshot: EditionSnapshot
    fileprivate let release: String
    public let label, summary: String
    public let tracks: [String]
    public let overrideNeeded: Bool
    fileprivate let current, saved: Bool
    fileprivate let placements: Data

    public var button: String {
        if saved { return "Retry selected files" }
        return current ? "Confirm edition and retry" : "Use edition and retry"
    }
    public var automatic: Bool { !saved && snapshot.automatic }
}

private func releaseID(_ row: Row, _ field: String = "release_mbid") -> String? {
    UUID(uuidString: row.text(field))?.uuidString.lowercased()
}

extension DroppedNeedle.LibrarySession {
    private func heldIdentity(_ entry: HeldEntry) async throws -> (EditionSnapshot, Row) {
        guard let id = entry.checkAlbum, validID(id) else { throw RequestChanged() }
        let status = try await read("library/albums/\(id)/edition")
        let state = status.text("state")
        guard status.text("album_id") == id, let revision = requestCount(status["identity_revision"]),
              ["chosen", "confirmed", "unconfirmed", "unmatched", "unidentified"].contains(state),
              status["writing"] as? Bool != true, status["identifying"] as? Bool != true else { throw RequestChanged() }
        return (EditionSnapshot(id: id, revision: revision, current: releaseID(status), state: state,
                                automatic: status["files_by_itself"] as? Bool == true), status)
    }

    public func heldEditions(_ entry: HeldEntry) async throws -> HeldEditions {
        guard !entry.editionFiles(Set(entry.files.map(\.id))).isEmpty else { throw RequestChanged() }
        let (snapshot, row) = try await heldIdentity(entry)
        var ids = [String](), labels = [String: String]()
        if let id = snapshot.current { ids.append(id); labels[id] = "Current edition" }
        for option in row.rows("candidates") {
            guard let id = releaseID(option), labels[id] == nil, let count = requestCount(option["matched_files"]) else { continue }
            ids.append(id)
            labels[id] = option.text("album_title") + " · \(count) matching files"
        }
        let group = releaseID(row, "release_group_mbid") ?? releaseID(row, "named_release_group_mbid") ?? entry.group
        var partial = false
        if let group {
            do {
                let item = CatalogItem(kind: .album, title: entry.title, artist: entry.artist, context: "", requested: false, group: group)
                for edition in try await albumEditions(item) {
                    if labels[edition.release] == nil { ids.append(edition.release) }
                    labels[edition.release] = edition.description + (snapshot.current == edition.release ? " · Current" : "")
                }
            } catch DNError.signedOut { throw DNError.signedOut }
            catch { try Task.checkCancellation(); partial = true }
        }
        let note = (row["reason"] as? Row)?.text("message") ?? ""
        let choices = ids.map { HeldRelease(id: $0, label: labels[$0] ?? $0) }
        return HeldEditions(entry: entry, snapshot: snapshot, choices: choices, note: note, partial: partial)
    }

    public func heldPlan(_ options: HeldEditions, release: HeldRelease) async throws -> HeldPlan {
        guard options.choices.contains(release) else { throw RequestChanged() }
        return try await heldPlanFor(options.entry, options.snapshot, release.id)
    }

    private func heldPlanFor(_ entry: HeldEntry, _ snapshot: EditionSnapshot, _ release: String) async throws -> HeldPlan {
        let row = try await read("library/albums/\(snapshot.id)/edition/plan", query: [.init(name: "release_mbid", value: release)])
        guard row.text("album_id") == snapshot.id, releaseID(row) == release,
              requestCount(row["identity_revision"]) == snapshot.revision, let current = row["is_current"] as? Bool,
              current == (snapshot.current == release), let files = row["files"] as? [Row],
              let songs = row["tracks"] as? [Row] else { throw RequestChanged() }
        let summary = try ["kept", "missing", "extra", "duplicate", "other_version"].map { key -> String in
            guard let count = requestCount(row[key + "_count"]) else { throw RequestChanged() }
            return String(count) + " " + key.replacingOccurrences(of: "_", with: " ")
        }.joined(separator: " · ")
        let tracks = try songs.map { song -> String in
            guard let disc = requestCount(song["disc_number"]), let number = requestCount(song["position"]) else { throw RequestChanged() }
            return "\(disc).\(number)  " + song.text("title") + (song.text("local_track_id").isEmpty ? " · Missing" : " · Matched")
        }
        // Compare the actual assignments too. Totals alone can hide a swapped file.
        let changes = try files.compactMap { file -> String? in
            let fate = file.text("fate")
            guard ["extra", "other_version", "duplicate", "keep"].contains(fate),
                  !file.text("local_track_id").isEmpty else { throw RequestChanged() }
            return fate == "keep" ? nil : "Library · " + file.text("title") + " · " + fate.replacingOccurrences(of: "_", with: " ")
        }
        let placements = try JSONSerialization.data(withJSONObject: [songs, files], options: [.sortedKeys])
        let needsOverride = !current && requestCount(row["kept_count"]) == 0 && !files.isEmpty
        let saved = current && ["chosen", "confirmed"].contains(snapshot.state)
        return HeldPlan(entry: entry, snapshot: snapshot, release: release, label: row.text("title") + " · " + row.text("artist_name"),
                        summary: summary, tracks: tracks + changes, overrideNeeded: needsOverride, current: current, saved: saved,
                        placements: placements)
    }

    /// A successful edition write is independent of the subsequent import. Never replay either after a lost response.
    public func applyHeldPlan(_ review: HeldReview, plan: HeldPlan, ids: Set<Int>, useAnyway: Bool) async throws -> String {
        let entry = plan.entry
        let targets = entry.editionFiles(ids)
        guard !targets.isEmpty, targets.count == ids.count, review.entries.contains(entry),
              plan.overrideNeeded == useAnyway else { throw RequestChanged() }
        let latest = try await heldReview(task: review.task)
        guard review.matches(latest), latest.entries.contains(entry),
              try await heldIdentity(entry).0 == plan.snapshot,
              try await heldPlanFor(entry, plan.snapshot, plan.release) == plan else { throw RequestChanged() }
        if !plan.saved {
            let path = "library/albums/\(plan.snapshot.id)/edition"
            var body: Row = ["expected_identity_revision": plan.snapshot.revision]
            let status: Row
            if plan.current {
                status = try await submitRequest(path + "/confirm", body: JSONSerialization.data(withJSONObject: body))
            } else {
                body["release_mbid"] = plan.release
                if useAnyway { body["use_anyway"] = true }
                var call = request(path)
                call.httpMethod = "PUT"
                call.setValue("application/json", forHTTPHeaderField: "Content-Type")
                call.httpBody = try JSONSerialization.data(withJSONObject: body)
                try Task.checkCancellation()
                let reply = try await client.fetch(call, 8_388_608)
                guard reply.status == 200, let result = try JSONSerialization.jsonObject(with: reply.data) as? Row,
                      let savedStatus = result["status"] as? Row else { throw RequestChanged() }
                status = savedStatus
            }
            guard status.text("album_id") == plan.snapshot.id, releaseID(status) == plan.release,
                  ["chosen", "confirmed"].contains(status.text("state")) else { throw RequestChanged() }
        }
        do {
            let body = try JSONSerialization.data(withJSONObject: ["file_ids": targets.map(\.id)])
            let result = try await submitRequest("held/\(entry.id)/import", body: body)
            return try heldReceipt(result)
        } catch DNError.signedOut { throw DNError.signedOut }
        catch {
            try Task.checkCancellation()
            return "Edition saved. File import couldn’t be confirmed. Check the refreshed list."
        }
    }
}
