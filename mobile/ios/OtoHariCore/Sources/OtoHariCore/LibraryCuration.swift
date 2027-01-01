import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

public struct LibraryPermissions: Equatable, Sendable {
    public let role: String
    public var isAdmin: Bool { role == "admin" }
    public var canCurate: Bool { role == "admin" || role == "trusted" }

    public init(role: String) {
        self.role = role.lowercased()
    }
}

public struct LibraryEditionStatus: Equatable, Sendable {
    public let albumId: String
    public let state: String
    public let identityRevision: Int
    public let releaseMbid: String?
    public let canUndo: Bool
    public let writing: Bool
    public let identifying: Bool
    public let reason: String

    public var busy: Bool { writing || identifying }
    public var canConfirm: Bool { !busy && state == "unconfirmed" && releaseMbid != nil }
    public var canReset: Bool { !busy && state == "chosen" }
    public var stateLabel: String {
        switch state {
        case "chosen": return "Chosen edition"
        case "confirmed": return "Confirmed edition"
        case "unconfirmed": return "Unconfirmed best match"
        case "unmatched": return "Unmatched"
        case "unidentified": return "Unidentified"
        case "custom": return "Custom edition"
        case "unmanaged": return "Unmanaged"
        default: return state.capitalized
        }
    }
}

public struct LibraryEditionPlan: Equatable, Sendable {
    public let status: LibraryEditionStatus
    public let releaseMbid: String
    public let title: String
    public let summary: String
    public let isCurrent: Bool
    public let overrideNeeded: Bool
}

public struct EditionApplyResult: Equatable, Sendable {
    public let status: LibraryEditionStatus?
    public let joinedIntoAlbumId: String?
    public let message: String
}

public struct RemovalReceipt: Equatable, Sendable {
    public let removalId: String?
    public let albumId: String
    public let removedTrackIds: [String]
    public let message: String
}

private func parseEditionStatus(_ albumId: String, from row: Row) throws -> LibraryEditionStatus {
    guard let revision = requestCount(row["identity_revision"]) else { throw RequestChanged() }
    let state = row.text("state")
    guard !state.isEmpty else { throw RequestChanged() }
    let release = UUID(uuidString: row.text("release_mbid"))?.uuidString.lowercased()
    return LibraryEditionStatus(
        albumId: row.text("album_id").isEmpty ? albumId : row.text("album_id"),
        state: state,
        identityRevision: revision,
        releaseMbid: release,
        canUndo: row["can_undo"] as? Bool == true,
        writing: row["writing"] as? Bool == true,
        identifying: row["identifying"] as? Bool == true,
        reason: (row["reason"] as? Row)?.text("message") ?? ""
    )
}

private func revisionToken(_ row: Row, _ key: String) -> String? {
    if let n = row[key] as? NSNumber { return String(n.int64Value) }
    let text = row.text(key).trimmingCharacters(in: .whitespacesAndNewlines)
    return text.isEmpty ? nil : text
}

// An admin override requires the same login, file, revision and removal options.
public struct SharedRemoval: Error, Sendable {
    fileprivate let policy: DroppedNeedle.NetworkPolicy
    fileprivate let path: String
    fileprivate let options: [URLQueryItem]
    fileprivate let confirmation = AlbumConfirmation()
    public let canConfirm: Bool
}

public extension DroppedNeedle.LibrarySession {
    private func removeFile(_ path: String, options: [URLQueryItem], admin: Bool,
                            confirmation: SharedRemoval?) async throws -> Reply {
        guard !offlineOnly else { throw RequestChanged() }
        var query = options
        if let confirmation {
            guard admin, confirmation.canConfirm, policy === confirmation.policy,
                  path == confirmation.path, options == confirmation.options,
                  await confirmation.confirmation.claim() else { throw RequestChanged() }
            query.append(.init(name: "for_everyone", value: "true"))
        }
        var call = request(path, query: query)
        call.httpMethod = "DELETE"
        try Task.checkCancellation()
        let reply = try await client.fetch(call, 65536)
        if reply.status == 409 {
            if confirmation == nil, let body = (try? JSONSerialization.jsonObject(with: reply.data)) as? Row,
               let error = body["error"] as? Row, error.text("code") == "OTHERS_HAVE_IT" {
                throw SharedRemoval(policy: policy, path: path, options: options, canConfirm: admin)
            }
            throw RequestChanged()
        }
        return reply
    }

    func libraryPermissions() async throws -> LibraryPermissions {
        guard !offlineOnly else { return LibraryPermissions(role: "user") }
        let user = try await read("me")
        let role = user.text("role")
        return LibraryPermissions(role: role.isEmpty ? "user" : role)
    }

    func albumEditionStatus(_ albumId: String) async throws -> LibraryEditionStatus? {
        guard !offlineOnly, validID(albumId) else { return nil }
        do {
            let row = try await read("library/albums/\(albumId)/edition")
            return try parseEditionStatus(albumId, from: row)
        } catch DNError.signedOut {
            throw DNError.signedOut
        } catch {
            try Task.checkCancellation()
            return nil
        }
    }

    func albumEditionPlan(_ status: LibraryEditionStatus, releaseMbid: String) async throws -> LibraryEditionPlan {
        guard validID(status.albumId) else { throw RequestChanged() }
        let row = try await read(
            "library/albums/\(status.albumId)/edition/plan",
            query: [.init(name: "release_mbid", value: releaseMbid)]
        )
        let isCurrent = row["is_current"] as? Bool == true
        let summary = ["kept", "missing", "extra", "duplicate", "other_version"].map { key in
            let count = requestCount(row[key + "_count"]) ?? 0
            return "\(count) \(key.replacingOccurrences(of: "_", with: " "))"
        }.joined(separator: " · ")
        let files = row["files"] as? [Row] ?? []
        let overrideNeeded = !isCurrent && (requestCount(row["kept_count"]) ?? 0) == 0 && !files.isEmpty
        let title = [row.text("title"), row.text("artist_name")].filter { !$0.isEmpty }.joined(separator: " · ")
        return LibraryEditionPlan(
            status: status,
            releaseMbid: releaseMbid,
            title: title,
            summary: summary,
            isCurrent: isCurrent,
            overrideNeeded: overrideNeeded
        )
    }

    func applyAlbumEdition(_ plan: LibraryEditionPlan, useAnyway: Bool = false) async throws -> EditionApplyResult {
        guard validID(plan.status.albumId) else { throw RequestChanged() }
        var body: Row = [
            "release_mbid": plan.releaseMbid,
            "expected_identity_revision": plan.status.identityRevision,
        ]
        if useAnyway { body["use_anyway"] = true }
        var call = request("library/albums/\(plan.status.albumId)/edition")
        call.httpMethod = "PUT"
        call.setValue("application/json", forHTTPHeaderField: "Content-Type")
        call.httpBody = try JSONSerialization.data(withJSONObject: body)
        try Task.checkCancellation()
        let reply = try await client.fetch(call, 8_388_608)
        if reply.status == 409 { throw RequestChanged() }
        guard reply.status == 200, let json = try JSONSerialization.jsonObject(with: reply.data) as? Row else {
            throw DNError.invalidResponse
        }
        let updated = (json["status"] as? Row).flatMap { try? parseEditionStatus(plan.status.albumId, from: $0) }
        let joined = json.text("joined_into_album_id")
        let joinedId = joined.isEmpty ? nil : joined
        let message = joinedId != nil
            ? "Edition changed and merged with an existing library copy."
            : "Edition updated on DroppedNeedle."
        return EditionApplyResult(status: updated, joinedIntoAlbumId: joinedId, message: message)
    }

    func confirmAlbumEdition(_ status: LibraryEditionStatus) async throws -> LibraryEditionStatus {
        guard validID(status.albumId) else { throw RequestChanged() }
        var call = request("library/albums/\(status.albumId)/edition/confirm")
        call.httpMethod = "POST"
        call.setValue("application/json", forHTTPHeaderField: "Content-Type")
        call.httpBody = try JSONSerialization.data(withJSONObject: ["expected_identity_revision": status.identityRevision])
        try Task.checkCancellation()
        let reply = try await client.fetch(call, 8_388_608)
        if reply.status == 409 { throw RequestChanged() }
        guard reply.status == 200, let json = try JSONSerialization.jsonObject(with: reply.data) as? Row else {
            throw DNError.invalidResponse
        }
        return try parseEditionStatus(status.albumId, from: (json["status"] as? Row) ?? json)
    }

    func undoAlbumEdition(_ status: LibraryEditionStatus) async throws -> LibraryEditionStatus {
        guard validID(status.albumId) else { throw RequestChanged() }
        var call = request("library/albums/\(status.albumId)/edition/undo")
        call.httpMethod = "POST"
        call.setValue("application/json", forHTTPHeaderField: "Content-Type")
        call.httpBody = try JSONSerialization.data(withJSONObject: ["expected_identity_revision": status.identityRevision])
        try Task.checkCancellation()
        let reply = try await client.fetch(call, 8_388_608)
        if reply.status == 409 { throw RequestChanged() }
        guard reply.status == 200, let json = try JSONSerialization.jsonObject(with: reply.data) as? Row else {
            throw DNError.invalidResponse
        }
        return try parseEditionStatus(status.albumId, from: (json["status"] as? Row) ?? json)
    }

    func resetAlbumEdition(_ status: LibraryEditionStatus) async throws -> LibraryEditionStatus {
        guard validID(status.albumId) else { throw RequestChanged() }
        var call = request(
            "library/albums/\(status.albumId)/edition",
            query: [.init(name: "expected_identity_revision", value: String(status.identityRevision))]
        )
        call.httpMethod = "DELETE"
        try Task.checkCancellation()
        let reply = try await client.fetch(call, 8_388_608)
        if reply.status == 409 { throw RequestChanged() }
        guard reply.status == 200, let json = try JSONSerialization.jsonObject(with: reply.data) as? Row else {
            throw DNError.invalidResponse
        }
        return try parseEditionStatus(status.albumId, from: (json["status"] as? Row) ?? json)
    }

    func removeLibraryTrack(_ track: Track, confirmation: SharedRemoval? = nil) async throws -> RemovalReceipt {
        let permissions = try await libraryPermissions()
        guard permissions.canCurate else { throw DNError.denied }
        guard validID(track.id) else { throw RequestChanged() }
        let detail = try await read("library/tracks/\(track.id)")
        guard let revision = revisionToken(detail, "row_revision") else { throw RequestChanged() }
        let reply = try await removeFile(
            "library/tracks/\(track.id)",
            options: [
                .init(name: "expected_revision", value: revision),
                .init(name: "delete_file", value: "true"),
            ], admin: permissions.isAdmin, confirmation: confirmation
        )
        guard (200...204).contains(reply.status) else { throw DNError.invalidResponse }
        let json = (try? JSONSerialization.jsonObject(with: reply.data)) as? Row
        let removalId = json.flatMap { revisionToken($0, "removal_id") }
        let albumId = json.flatMap { let a = $0.text("album_id"); return a.isEmpty ? nil : a } ?? track.albumId
        let removedIds = (json?["removed_track_ids"] as? [String]).flatMap { $0.isEmpty ? nil : $0 } ?? [track.id]
        return RemovalReceipt(
            removalId: removalId,
            albumId: albumId,
            removedTrackIds: removedIds,
            message: "Moved “\(track.title)” to DroppedNeedle’s recycle bin."
        )
    }

    func removeLibraryAlbum(_ albumId: String, title: String, stopWanted: Bool, confirmation: SharedRemoval? = nil) async throws -> RemovalReceipt {
        guard try await libraryPermissions().isAdmin else { throw DNError.denied }
        guard validID(albumId) else { throw RequestChanged() }
        let detail = try await read("library/albums/\(albumId)")
        guard let rowRev = revisionToken(detail, "row_revision"),
              let listRev = revisionToken(detail, "listing_revision") else { throw RequestChanged() }
        let reply = try await removeFile(
            "library/albums/\(albumId)",
            options: [
                .init(name: "expected_revision", value: rowRev),
                .init(name: "expected_listing_revision", value: listRev),
                .init(name: "delete_files", value: "true"),
                .init(name: "stop_wanted", value: stopWanted ? "true" : "false"),
            ], admin: true, confirmation: confirmation
        )
        guard (200...204).contains(reply.status) else { throw DNError.invalidResponse }
        let json = (try? JSONSerialization.jsonObject(with: reply.data)) as? Row
        let removalId = json.flatMap { revisionToken($0, "removal_id") }
        let removedIds = json?["removed_track_ids"] as? [String] ?? []
        return RemovalReceipt(
            removalId: removalId,
            albumId: albumId,
            removedTrackIds: removedIds,
            message: "Moved “\(title)” to DroppedNeedle’s recycle bin."
        )
    }

    func putBackRemoval(_ receipt: RemovalReceipt) async throws -> String {
        guard let removalId = receipt.removalId, validID(removalId), validID(receipt.albumId) else {
            throw RequestChanged()
        }
        var call = request("library/albums/\(receipt.albumId)/removals/\(removalId)/put-back")
        call.httpMethod = "POST"
        try Task.checkCancellation()
        let reply = try await client.fetch(call, 65536)
        if reply.status == 409 { throw RequestChanged() }
        guard (200...204).contains(reply.status) else { throw DNError.invalidResponse }
        return "Restored from DroppedNeedle’s recycle bin."
    }
}
