import Foundation

private struct YearList: Decodable {
    let id, name: String
    let isOwner, isRedacted: Bool
    let isPublic, isShared, canEdit: Bool?
    let kind, sourceRef: String?
    let trackCount: Int
    let tracks: [PlaylistEntry]?
    private struct Rotation: Decodable {}
    private let rotation: Rotation?

    func verified(_ ref: String) throws -> Pin {
        guard validID(id), isOwner, !isRedacted, sourceRef == ref,
              !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { throw PlaylistChanged() }
        return Pin(.playlist, id, name)
    }

    func draftIDs() throws -> [String] {
        guard isPublic == false, isShared == false, canEdit == true, (kind == "own" || kind == "imported"), rotation == nil,
              let tracks, tracks.count == trackCount else { throw PlaylistChanged() }
        return try tracks.enumerated().map { index, row in
            guard row.sourceType == "local", row.position == index, let id = row.trackSourceId else { throw PlaylistChanged() }
            return id
        }
    }
}

public extension DroppedNeedle.LibrarySession {
    /// The same account source_ref as the shipping client. Never re-append after an uncertain response.
    func saveYear(_ review: ListeningYear, draft: String) async throws -> Pin {
        let year = review.summary.year, songs = review.tracks
        let name = "Your Year \(year)", ref = "otohari-year:\(year)"
        let suffix = #" \[OH-[a-f0-9]{8}-[a-f0-9]{4}\]$"#
        guard (1...9999).contains(year), (1...10).contains(songs.count),
              draft.range(of: "^" + name + suffix, options: .regularExpression) != nil else { throw DNError.invalidResponse }
        func find() async throws -> YearList? {
            struct Lists: Decodable { let playlists: [YearList] }
            let lists = try await playlistRequest("GET", []).decode(Lists.self)
            let owned = lists.playlists.filter { $0.isOwner && $0.sourceRef == ref }
            guard owned.count <= 1 else { throw PlaylistChanged() }
            return owned.first
        }
        let target: YearList
        if let existing = try await find() { target = existing }
        else {
            do {
                target = try await playlistRequest("POST", [], ["name": draft, "source_ref": ref]).decode(YearList.self)
            } catch is PlaylistChanged {
                guard let found = try await find() else { throw PlaylistChanged() }
                target = found
            }
        }
        let pin = try target.verified(ref)
        guard pin.title.range(of: suffix, options: .regularExpression) != nil else { return pin }
        guard pin.title == draft else { throw PlaylistChanged() }
        func checkedDraft() async throws -> [String] {
            let detail = try await playlistRequest("GET", [pin.key]).decode(YearList.self)
            let confirmed = try detail.verified(ref)
            guard confirmed == pin else { throw PlaylistChanged() }
            return try detail.draftIDs()
        }
        var existing = try await checkedDraft()
        if existing.isEmpty {
            _ = try await playlistRequest("POST", [pin.key, "tracks"], ["tracks": try songs.map { try $0.playlistInput() }])
            existing = try await checkedDraft()
        }
        guard existing == songs.map(\.id) else { throw PlaylistChanged() }
        let renamed = try await playlistRequest("PUT", [pin.key], ["name": name]).decode(YearList.self).verified(ref)
        guard renamed.key == pin.key, renamed.title == name else { throw PlaylistChanged() }
        return renamed
    }
}
