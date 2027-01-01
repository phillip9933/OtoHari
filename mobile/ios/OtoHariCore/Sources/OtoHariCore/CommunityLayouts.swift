import Foundation
#if canImport(CryptoKit)
import CryptoKit
#endif

/// Resolve one target in one revision before reading its style. A pack's theme is independent.
private struct GalleryAsset: Sendable {
    public let id, name, author: String
    let target: LayoutTarget?
    public let version: Int
    private let path, sha: String
    let formatVersion: Int
    private let size: Int
    let style: String?
    private let downloads: Int64?
    let appearance: LayoutAppearance?

    var credit: String {
        let count = downloads.map { $0 == 1 ? " · 1 download" : " · \($0) downloads" } ?? ""
        return "\(author) · v\(version)" + count
    }

    func matches(_ data: Data, hash: (Data) -> String) -> Bool { data.count == size && hash(data) == sha }

    func fetch() async throws -> Data { try await fetchGalleryFile(path, limit: size) }

    static func digest(_ data: Data) -> String {
        #if canImport(CryptoKit)
        return SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
        #else
        return "" // No platform verifier. Never match a catalog digest.
        #endif
    }

    private struct Design: Decodable {
        struct Version: Decodable {
            struct Asset: Decodable {
                let role: String
                let target, style: String?
                let url, sha256: String
                let bytes, formatVersion: Int
            }
            let version: Int
            let assets: [Asset]
        }
        let id, name, author: String
        let versions: [Version]
    }

    // A malformed optional count should never block an otherwise valid download.
    private struct Totals: Decodable { let downloads: Int64 }

    private init?(_ design: Design, row: [String: Any], profile: LayoutTarget?, totals: Totals?) {
        downloads = totals.map(\.downloads).flatMap { $0 >= 0 ? $0 : nil }
        guard design.id.range(of: #"^[A-Za-z0-9_-]{1,100}\z"#, options: .regularExpression) != nil,
              Set(design.versions.map(\.version)).count == design.versions.count,
              design.versions.allSatisfy({ $0.version > 0 && $0.version <= Int32.max }),
              let revision = design.versions.max(by: { $0.version < $1.version }) else { return nil }
        var layouts = [LayoutTarget: Design.Version.Asset]()
        let asset: Design.Version.Asset
        if let profile {
            for item in revision.assets where item.role == "layout" {
                guard let raw = item.target, let device = LayoutTarget(rawValue: raw), layouts[device] == nil else { return nil }
                layouts[device] = item
            }
            guard let chosen = layouts[profile] == nil ? profile.fallback : profile, let item = layouts[chosen],
                  [3, 5, 6].contains(item.formatVersion), (1...65536).contains(item.bytes) else { return nil }
            target = chosen
            asset = item
        } else {
            let themes = revision.assets.filter { $0.role == "theme" }
            guard themes.count == 1, let item = themes.first, item.target == nil, item.style == nil,
                  item.formatVersion == 1, (1...(ThemeDraft.limit * 4)).contains(item.bytes) else { return nil }
            target = nil
            asset = item
        }
        guard galleryURL(asset.url) != nil,
              asset.sha256.range(of: #"^[a-f0-9]{64}\z"#, options: .regularExpression) != nil else { return nil }
        id = design.id
        name = design.name.trimmingCharacters(in: .whitespacesAndNewlines)
        author = design.author.trimmingCharacters(in: .whitespacesAndNewlines)
        guard [name, author].allSatisfy({ (1...100).contains($0.utf16.count) && $0.rangeOfCharacter(from: .controlCharacters) == nil }) else { return nil }
        guard let rows = row["versions"] as? [[String: Any]],
              let selected = rows.first(where: { $0["version"] as? Int == revision.version }) else { return nil }
        var chosen: LayoutAppearance?
        if let target, let options = selected["appearance"] {
            guard let map = options as? [String: [String: Any]], !map.isEmpty else { return nil }
            for (key, value) in map {
                guard let source = LayoutTarget(rawValue: key), layouts[source] != nil,
                      let settings = LayoutAppearance(value) else { return nil }
                if source == target { chosen = settings }
            }
        }
        appearance = chosen
        version = revision.version
        path = asset.url
        sha = asset.sha256
        formatVersion = asset.formatVersion
        size = asset.bytes
        style = asset.style
    }

    static func read(_ data: Data, profile: LayoutTarget?) throws -> [Self] {
        guard data.count <= 1048576, let catalog = try JSONSerialization.jsonObject(with: data) as? [String: Any],
              catalog["schemaVersion"] as? Int == 2, let rows = catalog["designs"] as? [Any] else { throw DNError.invalidResponse }
        var seen = Set<String>()
        return rows.compactMap { row in
            guard let object = row as? [String: Any], let bytes = try? JSONSerialization.data(withJSONObject: object),
                  let design = try? JSONDecoder().decode(Design.self, from: bytes),
                  let item = Self(design, row: object, profile: profile, totals: try? JSONDecoder().decode(Totals.self, from: bytes)),
                  seen.insert(item.id).inserted else { return nil }
            return item
        }
    }

}

/// Commit a batch only after verification completes. A cancelled request or failed
/// refresh must not clear the last working page or skip over a missing preview.
public struct CommunityPage<Entry: Sendable, Preview: Sendable>: Sendable {
    public enum Action: Equatable, Sendable { case more, retry, refresh }

    private var catalog: [Entry]?
    private var next = 0
    private var failed = [Int]()
    private var verified = [Int: Preview]()
    public var loaded: Bool { catalog != nil }
    public var hasMore: Bool { next < (catalog?.count ?? 0) }
    public var canRetry: Bool { !failed.isEmpty }
    public var items: [Preview] { (0..<next).compactMap { verified[$0] } }

    public init() {}

    public func loading(_ action: Action, list: () async throws -> [Entry],
                        preview: (Entry) async throws -> Preview?) async throws -> Self {
        var page = action == .refresh ? Self() : self
        try Task.checkCancellation()
        if page.catalog == nil { page.catalog = try await list() }
        guard let entries = page.catalog else { throw DNError.invalidResponse }
        let indices: [Int]
        if action == .retry {
            indices = Array(page.failed.prefix(10))
            page.failed.removeFirst(indices.count)
        } else {
            indices = Array((page.next..<entries.count).prefix(10))
            page.next += indices.count
        }
        for index in indices {
            try Task.checkCancellation()
            if let item = try? await preview(entries[index]) { page.verified[index] = item }
            else { page.failed.append(index) }
        }
        try Task.checkCancellation()
        if action == .refresh && !verified.isEmpty && page.verified.isEmpty && page.canRetry {
            throw DNError.invalidResponse
        }
        return page
    }
}

public struct CommunityLayout: Identifiable, Sendable {
    private let asset: GalleryAsset
    public var id: String { asset.id }
    public var name: String { asset.name }
    public var author: String { asset.author }
    public var version: Int { asset.version }
    public let target: LayoutTarget

    func verified(_ data: Data, hash: (Data) -> String) -> LayoutChoice? {
        guard asset.matches(data, hash: hash),
              let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              object["version"] as? Int == asset.formatVersion, let grid = PlayerGrid.decode(data),
              asset.style == nil || asset.style == LayoutCategory(grid).rawValue.lowercased() else { return nil }
        let resolved: PlayerGrid
        if let appearance = asset.appearance {
            guard let next = appearance.apply(grid) else { return nil }
            resolved = next
        } else { resolved = grid }
        return LayoutChoice(id: "gallery:\(id):\(version):" + target.rawValue, name: name, target: target, grid: resolved,
                            subtitle: asset.credit, removable: true)
    }

    public func preview() async throws -> LayoutChoice? {
        try await verified(asset.fetch(), hash: GalleryAsset.digest)
    }

    static func read(_ data: Data, profile: LayoutTarget) throws -> [Self] {
        try GalleryAsset.read(data, profile: profile).compactMap { item in
            item.target.map { Self(asset: item, target: $0) }
        }
    }

    public static func list(_ profile: LayoutTarget) async throws -> [Self] {
        try await read(fetchGalleryFile("catalog.json", limit: 1048576), profile: profile)
    }
}

public struct CommunityTheme: Sendable {
    private let asset: GalleryAsset

    func verified(_ data: Data, hash: (Data) -> String) -> ThemeCopy? {
        guard asset.matches(data, hash: hash), let text = String(data: data, encoding: .utf8),
              let theme = ThemeDraft.read(text)?.applied() else { return nil }
        return ThemeCopy(id: "gallery:\(asset.id):\(asset.version):theme", name: asset.name, credit: asset.credit, theme: theme)
    }

    public func preview() async throws -> ThemeCopy? {
        try await verified(asset.fetch(), hash: GalleryAsset.digest)
    }

    static func read(_ data: Data) throws -> [Self] {
        try GalleryAsset.read(data, profile: nil).map { Self(asset: $0) }
    }

    public static func list() async throws -> [Self] {
        try await read(fetchGalleryFile("catalog.json", limit: 1048576))
    }
}
