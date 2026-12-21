import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// DN translates Navidrome rules into an unsaved draft. Only the account editor may create a playlist.
public struct NspImport: Sendable {
    public let title, summary: String
    public let rules: AccountRules?
    public let artists: [String: String]
    public let notes: [String]

    init(_ row: Row) throws {
        guard let kept = ruleInteger(row["kept"]), let total = ruleInteger(row["total"]), kept >= 0, kept <= total,
              let direction = row["direction"] as? String, let entries = row["notes"] as? [Row],
              let names = row["artist_names"] as? [String: String] else { throw DNError.invalidResponse }
        artists = names
        notes = try entries.map { note in
            guard let outcome = note["outcome"] as? String, let reason = note["reason"] as? String,
                  let source = note["source"] as? String else { throw DNError.invalidResponse }
            return (outcome + " · " + reason).replacingOccurrences(of: "_", with: " ") + "\n" + String(source.prefix(200))
        }
        if let draft = row["draft"] as? Row {
            guard kept > 0, let name = draft["name"] as? String,
                  Set(draft.keys).isSubset(of: ["name", "rule_group", "sort", "order", "limit"]) else { throw DNError.invalidResponse }
            title = name
            rules = try AccountRules(row: draft)
            let impact = ["exact": "Same matches expected.", "wider": "May match more songs.",
                          "narrower": "May match fewer songs."][direction] ?? "Matches may differ."
            summary = "\(kept) of \(total) rules kept. \(impact)"
        } else {
            guard kept == 0, row["draft"] == nil || row["draft"] is NSNull else { throw DNError.invalidResponse }
            rules = nil
            title = ""
            summary = "No usable rules."
        }
    }
}

public extension DroppedNeedle.LibrarySession {
    func previewNsp(_ file: URL) async throws -> NspImport? {
        guard !offlineOnly, libraryAccess != nil, file.isFileURL, file.pathExtension.lowercased() == "nsp"
        else { throw DNError.invalidResponse }
        let content = try await PlaylistImportFile.readText(file, limit: 65536)
        var call = request("smart-playlists/import")
        call.httpMethod = "POST"
        call.setValue("application/json", forHTTPHeaderField: "Content-Type")
        call.httpBody = try JSONSerialization.data(withJSONObject: ["file_name": file.lastPathComponent, "content": content])
        try Task.checkCancellation()
        let reply = try await client.fetch(call, 8_388_608)
        if [404, 405, 501].contains(reply.status) { return nil }
        guard reply.status == 200, let row = try JSONSerialization.jsonObject(with: reply.data) as? Row
        else { throw DNError.invalidResponse }
        return try NspImport(row)
    }
}
