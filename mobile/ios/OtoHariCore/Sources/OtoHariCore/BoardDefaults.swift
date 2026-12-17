import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// The registry is a one-time suggestion for a new local profile, never a synced layout.
public struct BoardDefaults: Sendable {
    public let home: [HomeShelf]
    public let discover: DiscoverLayout
    fileprivate let legacyRefresh: Bool
    public var encoded: String { "1|" + home.map(\.rawValue).joined(separator: ",") + "|" + discover.order }

    public init?(encoded: String?) {
        guard let encoded, encoded.utf8.count <= 4096 else { return nil }
        let fields = encoded.components(separatedBy: "|")
        guard fields.count == 3, fields[0] == "1" else { return nil }
        legacyRefresh = false
        home = fields[1].components(separatedBy: ",").compactMap(HomeShelf.init(rawValue:))
        discover = DiscoverLayout(order: fields[2])
        guard !home.isEmpty, Set(home).count == home.count, self.encoded == encoded else { return nil }
    }

    private struct Registry: Decodable {
        struct Entry: Decodable {
            let key: String
            let enabled: Bool
            let available, turned_off: Bool?
        }
        struct Pages: Decodable {
            let discover: [Entry]
            let home: [Entry]?
        }
        let pages: Pages
    }

    init?(data: Data) {
        func page(_ items: [Registry.Entry]) -> [String: Bool]? {
            guard items.count <= 256 else { return nil }
            var result = [String: Bool]()
            for item in items {
                guard result[item.key] == nil else { return nil }
                result[item.key] = item.enabled && item.available != false && item.turned_off != true
            }
            return result
        }
        guard let pages = try? JSONDecoder().decode(Registry.self, from: data).pages,
              let registry = page(pages.discover), let library = page(pages.home ?? []) else { return nil }
        let modern = registry["weekly_set"] != nil
        guard modern || registry["top_picks"] != nil || registry["discover_queue"] != nil else { return nil }

        legacyRefresh = !modern
        var shelves = [HomeShelf]()
        if library["recently_added"] != false { shelves.append(.added) }
        if library["recently_played"] != false { shelves.append(.listens) }
        if modern && registry["weekly_set"] == true { shelves.append(.week) }
        if !modern && registry["top_picks"] == true { shelves.append(.topPicks) }
        home = shelves.isEmpty ? [.tracks] : shelves

        var blocks = [DiscoverBlock]()
        if modern {
            if registry["weekly_set"] == true { blocks.append(.later) }
            if registry["sound_bench"] == true { blocks.append(.byEar) }
            blocks.append(.taste)
        }
        blocks += [.charts, .year, .requests]
        if modern {
            blocks.append(.settings)
            if registry["weekly_set"] == true { blocks.append(.weekPreview) }
            for block in [DiscoverBlock.releases, .gaps, .albums, .mixes, .stations] where registry[block.rawValue] == true {
                blocks.append(block)
            }
        } else {
            if registry["top_picks"] == true { blocks.append(.topPicks) }
            if registry["because_you_listen_to"] == true { blocks.append(.because) }
            if registry["fresh_releases"] == true { blocks.append(.fresh) }
            else if registry["new_from_followed"] == true { blocks.append(.newFollowed) }
        }
        if registry["genre_list"] == true { blocks.append(.genres) }
        discover = DiscoverLayout(order: blocks.map(\.rawValue).joined(separator: ","))
    }
}

public extension DroppedNeedle.LibrarySession {
    /// Only a direct Refresh gesture may request the DN 3.1 background rebuild.
    /// Saved layouts can outlive server upgrades, so check the live registry.
    func requestDiscoverRefresh() async throws -> Bool {
        guard try await boardDefaults()?.legacyRefresh == true, !offlineOnly else { return false }
        try Task.checkCancellation()
        var call = request("discover/refresh")
        call.httpMethod = "POST"
        let reply = try await client.fetch(call, 65536)
        guard reply.status == 202, let body = try JSONSerialization.jsonObject(with: reply.data) as? Row,
              body["status"] as? String == "ok" else { throw DNError.invalidResponse }
        return true
    }

    func boardDefaults() async throws -> BoardDefaults? {
        guard !offlineOnly else { return nil }
        var query = request("me/section-prefs")
        query.timeoutInterval = 2.5
        do {
            let reply = try await client.fetch(query, 524288)
            guard reply.status == 200 else { return nil }
            return BoardDefaults(data: reply.data)
        } catch DNError.signedOut { throw DNError.signedOut }
          catch is CancellationError { throw CancellationError() }
          catch { try Task.checkCancellation(); return nil }
    }
}
