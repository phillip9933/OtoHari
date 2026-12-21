import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

private let endpoint = "smart-playlists"
public struct SmartLimit: Error {}
public struct AccountList: Identifiable, Equatable, Sendable {
    public let id, title: String
    public let minimum: Int
    // Legacy minimums are 1–5. An unknown group is still evidence of DN support.
    public var usesRuleGroup: Bool { minimum == 0 }
    public let editable: Bool
    public let revision: Int?
    public let definition: AccountRules?
    public let artistNames: [String: String]
    public var pin: Pin {
        let detail: String
        if !editable { detail = "View only" }
        else if let definition {
            detail = definition.matchLabel + " · " + (definition.rules.map { $0.label(names: artistNames) } + definition.groups.map { $0.label(names: artistNames) }).joined(separator: " · ")
        } else { detail = "\(minimum) ★ and up" }
        return Pin(.smart, id, title, "DN · " + detail)
    }
    fileprivate var condition: [URLQueryItem] {
        guard let revision else { return [] }
        return [URLQueryItem(name: "expected_revision", value: String(revision))]
    }

    fileprivate init(_ row: Row) throws {
        guard let key = row["id"] as? String, validID(key), let label = row["name"] as? String,
              !label.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { throw DNError.invalidResponse }
        let modern = row["rule_group"] != nil
        let rating = ruleInteger(row["min_rating"]) ?? 0
        guard modern || (1...5).contains(rating) else { throw DNError.invalidResponse }
        id = key
        title = label
        minimum = modern ? 0 : rating
        artistNames = row["artist_names"] as? [String: String] ?? [:]
        revision = ruleInteger(row["revision"]).flatMap { $0 > 0 ? $0 : nil }
        definition = modern ? try? AccountRules(row: row) : nil
        let known = ["name", "id", "cover_urls", "track_count", "revision"] +
            (modern ? ["rule_group", "artist_names", "sort", "order", "limit"] : ["min_rating"])
        editable = Set(row.keys).isSubset(of: known) && (!modern || definition != nil)
            && (revision != nil || !modern && row["revision"] == nil)
    }
}

/// Resolve a shortcut against the current listener's definitions, never its
/// cached title, row position or another source with the same key.
package enum SmartEditTarget: Equatable, Sendable {
    case device(DeviceList), account(AccountList)
    case missing, readOnly, offline
}

extension DroppedNeedle.LibrarySession {
    package func smartEditTarget(_ pin: Pin, layout: HomeLayout, canSaveSmart: Bool, online: Bool) async throws -> SmartEditTarget {
        switch pin.kind {
        case .localSmart:
            guard canSaveSmart else { return .readOnly }
            guard let list = layout.smart.first(where: { $0.pin.id == pin.id }), list.valid else { return .missing }
            return .device(list)
        case .smart:
            guard online, !offlineOnly else { return .offline }
            guard let lists = try await accountLists(), let list = lists.first(where: { $0.pin.id == pin.id }) else { return .missing }
            return list.editable ? .account(list) : .readOnly
        default: return .missing
        }
    }
}

public extension DroppedNeedle.LibrarySession {
    // An older DN silently ignores unknown query parameters. With no saved lists
    // require a specific validation response before offering the group editor.
    func supportsRuleGroups() async throws -> Bool {
        let call = request("library/tracks", query: [
            .init(name: "rule_group", value: #"{"match":"all","rules":[]}"#), .init(name: "limit", value: "1")])
        let reply = try await client.fetch(call, 1_048_576)
        if reply.status == 408 || reply.status == 429 || (500...599).contains(reply.status) {
            throw DNError.invalidResponse
        }
        guard reply.status == 400, let row = try JSONSerialization.jsonObject(with: reply.data) as? Row,
              let error = row["error"] as? Row else { return false }
        return error["message"] as? String == "rule_group must include at least 1 rule"
    }

    func previewAccount(_ rules: AccountRules) async throws -> [Track] {
        let count = min(10, rules.limit ?? 10)
        let previewSort: String
        switch rules.playlistOrder {
        case nil: previewSort = rules.sort.rawValue
        case .random: previewSort = PlaylistOrder.random.rawValue
        default: previewSort = TrackSort.title.rawValue
        }
        let call = request("library/tracks", query: [
            .init(name: "limit", value: String(count)), .init(name: "rule_group", value: try rules.query()),
            .init(name: "sort", value: previewSort), .init(name: "order", value: rules.order)])
        let reply = try await client.fetch(call, 8_388_608)
        guard reply.status == 200 else { throw DNError.invalidResponse }
        let items = try reply.decode(SmartPage.self).items
        guard items.count <= count, items.allSatisfy({ validID($0.id) && validID($0.albumId) }) else { throw DNError.invalidResponse }
        return items
    }

    func accountLists() async throws -> [AccountList]? {
        try await smartSummaries()?.map { $0.0 }
    }

    internal func smartSummaries() async throws -> [(AccountList, CollectionArt)]? {
        let reply = try await client.fetch(request(endpoint), 8_388_608)
        if [404, 405, 501].contains(reply.status) { return nil }
        guard reply.status == 200, let rows = try JSONSerialization.jsonObject(with: reply.data) as? [Row]
        else { throw DNError.invalidResponse }
        let items = rows.compactMap { row -> (AccountList, CollectionArt)? in
            guard let list = try? AccountList(row) else { return nil }
            // A smart ID must never resolve a regular playlist's custom cover.
            return (list, CollectionArt(playlist: row, id: ""))
        }
        guard Set(items.map { $0.0.id }).count == items.count else { throw DNError.invalidResponse }
        return items
    }

    private func recheck(_ original: AccountList) async throws -> AccountList {
        guard original.editable, validID(original.id) else { throw PlaylistChanged() }
        let reply = try await client.fetch(request(endpoint + "/" + original.id), 8_388_608)
        guard reply.status == 200, let row = try JSONSerialization.jsonObject(with: reply.data) as? Row,
              let current = try? AccountList(row), current.id == original.id, current.editable,
              current.revision == original.revision, (current.definition == nil) == (original.definition == nil)
        else { throw PlaylistChanged() }
        return current
    }

    func saveAccountList(_ name: String, minimum: Int, original: AccountList? = nil) async throws -> AccountList {
        var title = name.trimmingCharacters(in: .whitespacesAndNewlines)
        var rating = minimum
        guard !title.isEmpty, title.utf8.count <= 200, title.rangeOfCharacter(from: .controlCharacters) == nil,
              (1...5).contains(minimum) else { throw DNError.invalidResponse }
        if let original {
            guard original.minimum > 0 else { throw PlaylistChanged() }
            let latest = try await recheck(original)
            func merge<T: Equatable>(_ old: T, _ current: T, _ wanted: T) throws -> T {
                if wanted == old { return current }
                if current == old || current == wanted { return wanted }
                throw PlaylistChanged()
            }
            title = try merge(original.title, latest.title, title)
            rating = try merge(original.minimum, latest.minimum, rating)
            if title == latest.title && rating == latest.minimum { return latest }
        }
        return try await writeDefinition(["name": title, "min_rating": rating], original)
    }

    func saveAccountList(_ name: String, rules: AccountRules, original: AccountList? = nil, createKey: UUID) async throws -> AccountList {
        let title = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !title.isEmpty, title.utf8.count <= 200, title.rangeOfCharacter(from: .controlCharacters) == nil
        else { throw DNError.invalidResponse }
        if let original, !original.editable || original.definition == nil || original.revision == nil { throw PlaylistChanged() }
        var body: Row = ["name": title, "rule_group": try rules.group(), "sort": rules.sortKey,
                         "order": rules.order, "limit": rules.limit as Any? ?? NSNull()]
        if original == nil { body["idempotency_key"] = createKey.uuidString }
        let result = try await writeDefinition(body, original)
        guard result.revision != nil, result.definition != nil else { throw DNError.invalidResponse }
        return result
    }

    private func writeDefinition(_ body: Row, _ original: AccountList?) async throws -> AccountList {
        var call = request(original.map { endpoint + "/" + $0.id } ?? endpoint, query: original?.condition ?? [])
        call.httpMethod = original == nil ? "POST" : "PUT"
        call.setValue("application/json", forHTTPHeaderField: "Content-Type")
        call.httpBody = try JSONSerialization.data(withJSONObject: body)
        try Task.checkCancellation()
        let reply = try await client.fetch(call, 8_388_608)
        if [404, 409, 412].contains(reply.status) { throw PlaylistChanged() }
        guard [200, 201].contains(reply.status), let row = try JSONSerialization.jsonObject(with: reply.data) as? Row
        else { throw DNError.invalidResponse }
        let result = try AccountList(row)
        guard original == nil || original?.id == result.id else { throw DNError.invalidResponse }
        return result
    }

    func deleteAccountList(_ original: AccountList) async throws {
        guard original.editable else { throw PlaylistChanged() }
        if original.revision == nil, try await recheck(original) != original { throw PlaylistChanged() }
        var call = request(endpoint + "/" + original.id, query: original.condition)
        call.httpMethod = "DELETE"
        try Task.checkCancellation()
        let status = try await client.fetch(call, 65536).status
        if [404, 409, 412].contains(status) { throw PlaylistChanged() }
        guard status == 204 else { throw DNError.invalidResponse }
    }

    func previewSmart(_ rules: SmartRules) async throws -> [Track] {
        guard rules.valid else { throw DNError.invalidResponse }
        var sample = rules
        sample.limit = min(10, rules.limit ?? 10)
        return try await resolveSmart(rules: sample)
    }

    internal func resolveSmart(id: String? = nil, rules: SmartRules? = nil,
                               now: Double = Date().timeIntervalSince1970, automatic: Bool = false,
                               prefixCount: Int? = nil, preview: (@MainActor @Sendable (Int, [Track]) -> Void)? = nil) async throws -> [Track] {
        try await smartResults(id: id, rules: rules, now: now, automatic: automatic, prefixCount: prefixCount, preview: preview).items
    }

    // Use one collection for all pages and side queries. Only rows matching
    // the complete filter can become playable songs or album approval links.
    internal func smartResults(id: String? = nil, rules: SmartRules? = nil,
                              now: Double = Date().timeIntervalSince1970, automatic: Bool = false,
                              prefixCount: Int? = nil, preview: (@MainActor @Sendable (Int, [Track]) -> Void)? = nil,
                              view: AlbumView = .mine) async throws -> TrackPage {
        guard (id == nil) != (rules == nil), id.map(validID) ?? true else { throw DNError.invalidResponse }
        let access = view == .mine ? nil : libraryAccess
        if view != .mine {
            guard access?.views.contains(view) == true, id == nil, !automatic, prefixCount == nil,
                  preview == nil, rules?.limit == nil else { throw DNError.denied }
        }
        var albums = [Pick]()
        var albumIDs = Set<String>()
        var merge: SmartMerge?
        if let rules, rules.orderedMerge { merge = try SmartMerge(rules) }
        let others = merge?.others.map { ($0.0, SmartCursor(self, $0.1, automatic, view)) } ?? []
        let plans = try merge.map { [$0.main] } ?? rules?.plans() ?? [SmartPlan()]
        var songs = [Track]()
        var union = Set<String>()
        for plan in plans {
            let stream = SmartCursor(self, plan, automatic, view, id)
            var seen = Set<String>()
            while let page = try await stream.page() {
                for (index, track) in page.items.enumerated() {
                    guard validID(track.id), validID(track.albumId), seen.insert(track.id).inserted else { throw PlaylistChanged() }
                    for (i, other) in others {
                        let matched = try await other.consume(track.id)
                        merge?.flags[i] = matched
                    }
                    let stat = page.playStats?[track.id]
                    let matches = merge?.matches(track, stat, now) ?? plan.matches(track.year, stat, now)
                    if matches {
                        let place = page.places?[index].place.flatMap(AlbumPlace.init(rawValue:))
                        if let access, !access.direct(place) {
                            if albumIDs.insert(track.albumId).inserted {
                                let detail = track.artistName + " · " + (place?.label ?? "On the server")
                                albums.append(Pick(Pin(.album, track.albumId, track.albumTitle, detail), "Albums"))
                            }
                        } else if union.insert(track.id).inserted { songs.append(track) }
                    }
                    if songs.count + albums.count > 10_000 { throw SmartLimit() }
                    if songs.count == rules?.limit || (id != nil && songs.count == prefixCount) {
                        return TrackPage(items: songs, next: nil)
                    }
                }
                if let preview, !stream.ended, !songs.isEmpty {
                    try Task.checkCancellation()
                    await preview(songs.count, Array(songs.prefix(40)))
                }
            }
        }
        for (_, other) in others {
            if try await other.peek() != nil { throw PlaylistChanged() }
        }
        if let access, libraryAccess != access { throw PlaylistChanged() }
        return TrackPage(items: songs, next: nil, approvalAlbums: albums)
    }
}

// The driver checks uniqueness across pages. A secondary stream only buffers
// the current page of IDs, since the driver visits each matching ID once.
private final class SmartCursor {
    let session: DroppedNeedle.LibrarySession
    let plan: SmartPlan
    let automatic: Bool
    let view: AlbumView
    let id: String?
    private var cursors = Set<String>()
    private var total: Int?
    private var count = 0
    private var cursor: String?
    private(set) var ended = false
    private var pending = ArraySlice<String>()

    init(_ session: DroppedNeedle.LibrarySession, _ plan: SmartPlan, _ automatic: Bool, _ view: AlbumView, _ id: String? = nil) {
        self.view = view
        self.session = session
        self.plan = plan
        self.automatic = automatic
        self.id = id
    }

    func page() async throws -> SmartPage? {
        try Task.checkCancellation()
        if ended { return nil }
        let path = id.map { endpoint + "/" + $0 + "/tracks" } ?? "library/tracks"
        var params = plan.params
        if view != .mine { params["view"] = view.rawValue }
        params["limit"] = "200"
        if let cursor { params[id == nil ? "after" : "cursor"] = cursor }
        let query = params.sorted { $0.key < $1.key }.map { URLQueryItem(name: $0.key, value: $0.value) }
        let reply = try await session.client.fetch(session.request(path, query: query), 8_388_608)
        guard reply.status == 200 else { throw DNError.invalidResponse }
        var page = try reply.decode(SmartPage.self)
        guard page.items.count <= 200, !plan.history || page.playStats != nil else { throw DNError.invalidResponse }
        if view != .mine {
            page.places = try reply.decode(TrackPlaces.self).items
            guard page.places?.count == page.items.count else { throw DNError.invalidResponse }
        }
        cursor = id == nil ? page.next : page.nextCursor
        count += page.items.count
        if automatic {
            guard page.hasTotal, id == nil ? page.total != nil : page.hasCursor,
                  total == nil || page.total == total else { throw PlaylistChanged() }
            total = page.total
            if let total, cursor == nil ? total != count : total <= count { throw PlaylistChanged() }
        }
        if let cursor {
            guard !page.items.isEmpty, (1...8192).contains(cursor.count), cursors.insert(cursor).inserted else { throw PlaylistChanged() }
        }
        ended = cursor == nil
        return page
    }

    func peek() async throws -> String? {
        if pending.isEmpty, let page = try await page() {
            pending = page.items.map { $0.id }[...]
        }
        return pending.first
    }

    func consume(_ track: String) async throws -> Bool {
        guard try await peek() == track else { return false }
        pending.removeFirst()
        return true
    }
}

private struct SmartPage: Decodable {
    var places: [TrackPlaces.Item]?
    let items: [Track]
    let playStats: [String: SmartStat]?
    let next, nextCursor: String?
    let hasTotal, hasCursor: Bool
    let total: Int?

    private enum Keys: CodingKey { case items, playStats, next, nextCursor, total }
    init(from decoder: Decoder) throws {
        let values = try decoder.container(keyedBy: Keys.self)
        items = try values.decode([Track].self, forKey: .items)
        playStats = try values.decodeIfPresent([String: SmartStat].self, forKey: .playStats)
        next = try values.decodeIfPresent(String.self, forKey: .next)
        nextCursor = try values.decodeIfPresent(String.self, forKey: .nextCursor)
        total = try values.decodeIfPresent(Int.self, forKey: .total)
        hasTotal = values.contains(.total)
        hasCursor = values.contains(.nextCursor)
    }
}
