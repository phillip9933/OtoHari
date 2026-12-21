import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// The registry is a one-time suggestion for a new local profile, never a synced layout.
public struct BoardDefaults: Sendable {
    public let home: [HomeShelf]
    public let discover: DiscoverLayout
    fileprivate let legacyRefresh: Bool
    let loungeEligible: Bool
    public var encoded: String { "1|" + home.map(\.rawValue).joined(separator: ",") + "|" + discover.order }

    public init?(encoded: String?) {
        guard let encoded, encoded.utf8.count <= 4096 else { return nil }
        let fields = encoded.components(separatedBy: "|")
        guard fields.count == 3, fields[0] == "1" else { return nil }
        legacyRefresh = false
        loungeEligible = false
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
        loungeEligible = registry["top_picks"] == true && registry["listeners_like_you"] != false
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
        try await sectionData().flatMap { BoardDefaults(data: $0) }
    }

    private func sectionData(homeLayout: Bool = false, timeout: TimeInterval = 2.5) async throws -> Data? {
        try Task.checkCancellation()
        guard !offlineOnly, timeout > 0 else { return nil }
        var query = request(homeLayout ? "me/layouts/home" : "me/section-prefs")
        query.timeoutInterval = timeout
        do {
            let reply = try await client.fetch(query, 524288)
            guard reply.status == 200 else { return nil }
            try Task.checkCancellation()
            return reply.data
        } catch DNError.signedOut { throw DNError.signedOut }
          catch is CancellationError { throw CancellationError() }
          catch { try Task.checkCancellation(); return nil }
    }
}

// Inspect only the current account's visibility flags when Home omits history.
// DN 3.5 uses the effective layout, including a shared house layout if selected.
private struct HistoryRegistry: Decodable {
    struct Entry: Decodable { let key: String; let enabled: Bool }
    struct Pages: Decodable { let home: [Entry]?; let discover: [Entry]? }
    let pages: Pages
}

private struct HistoryLayout: Decodable {
    struct Item: Decodable { let kind: String; let widget: String? }
    struct Document: Decodable { let version: Int; let items: [Item]; let hidden: [String] }
    let page: String
    let document: Document
}

extension DroppedNeedle.LibrarySession {
    func missingHistoryNote() async throws -> InterfaceLabel {
        let key = "recently_played"
        let deadline = ProcessInfo.processInfo.systemUptime + 2.5
        guard let data = try await sectionData(),
              let pages = try? JSONDecoder().decode(HistoryRegistry.self, from: data).pages else { return .historyNoRecent }
        if let rows = pages.home {
            let matches = rows.filter { $0.key == key }
            return matches.count == 1 && !matches[0].enabled ? .historyDisabled : .historyNoRecent
        }
        guard pages.discover != nil,
              let data = try await sectionData(homeLayout: true, timeout: deadline - ProcessInfo.processInfo.systemUptime),
              let layout = try? JSONDecoder().decode(HistoryLayout.self, from: data),
              layout.page == "home", layout.document.version == 1,
              layout.document.hidden.contains(key),
              !layout.document.items.contains(where: { $0.kind == "builtin" && ($0.widget == nil || $0.widget == key) })
        else { return .historyNoRecent }
        return .historyHidden
    }
}
