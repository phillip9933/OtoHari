import Foundation

/// A review is valid only for this listener and this exact set of rules.
public struct EarlierDownloadRules: Equatable, Sendable {
    private let owner: String
    public let sources: [DownloadCollection]
    public let skipped: Int
    private let limit: Int?
    private let unmetered, waveforms, completeDownloads: Bool?
    private let quality: StreamQuality?
    private let removed: Set<String>
    public var removalCount: Int { removed.count }

    public func merged(_ draft: DownloadPolicy) -> DownloadPolicy? {
        var result = draft
        let keys = Set(draft.sources.map(\.id))
        result.sources += sources.filter { !keys.contains($0.id) }
        if let quality { result.quality = quality }
        if let limit { result.limitMiB = limit }
        if let unmetered { result.unmetered = unmetered }
        if let completeDownloads { result.completeDownloads = completeDownloads }
        if let waveforms { result.waveforms = waveforms }
        return result.valid ? result : nil
    }

    public func applying(_ index: DownloadIndex, downloaded: Set<String>) -> DownloadIndex {
        var result = index
        result.excluded.formUnion(removed)
        result.excluded.subtract(downloaded)
        return result
    }

    private struct Options: Decodable {
        struct Quality: Decodable {
            let format: String
            let rate: Int
        }
        let downloadQuality: Quality?
        let autoDownload: String?
        let downloadMiB: Int?
        let unmeteredOnly, downloadWaveforms, completeDownloads: Bool?
    }

    public static func read(owner: String, index: [String: Any], filters: [FilteredSection]) throws -> Self? {
        guard let options = index["options"] as? [String: Any],
              let pins = (options["offlinePins"] ?? []) as? [Any],
              let excluded = (index["excluded"] ?? []) as? [String],
              excluded.allSatisfy(validID) else { throw DNError.invalidResponse }
        let settings = try JSONDecoder().decode(Options.self, from: JSONSerialization.data(withJSONObject: options))
        if let limit = settings.downloadMiB, !DownloadPolicy.limits.contains(limit) { throw DNError.invalidResponse }
        var quality: StreamQuality?
        if let profile = settings.downloadQuality {
            guard let codec = Codec.allCases.first(where: { $0.rawValue.lowercased() == profile.format }),
                  StreamQuality.rates.contains(profile.rate) else { throw DNError.invalidResponse }
            quality = StreamQuality(codec: codec, kbps: profile.rate)
        }
        let legacy = settings.autoDownload ?? "off"
        if legacy == "off", pins.isEmpty, excluded.isEmpty, settings.downloadMiB == nil,
           settings.unmeteredOnly == nil, settings.completeDownloads == nil, settings.downloadWaveforms == nil, quality == nil { return nil }

        var sources = [DownloadCollection](), seen = Set<String>(), skipped = 0
        func add(_ source: DownloadCollection?) {
            guard let source else { skipped += 1; return }
            if seen.insert(source.id).inserted { sources.append(source) }
        }
        if legacy != "off" { add(legacySource(legacy)) }
        for item in pins {
            try Task.checkCancellation()
            add((item as? [String: Any]).flatMap { pin($0, filters: filters) })
        }
        return Self(owner: owner, sources: sources, skipped: skipped, limit: settings.downloadMiB,
                    unmetered: settings.unmeteredOnly, waveforms: settings.downloadWaveforms,
                    completeDownloads: settings.completeDownloads, quality: quality, removed: Set(excluded))
    }

    private static func legacySource(_ value: String) -> DownloadCollection? {
        if value == "favorites" { return .favorites }
        if value == "recent" { return .recent }
        guard value.hasPrefix("playlist:"), value.utf8.count <= 351 else { return nil }
        let encoded = String(value.dropFirst(9)).replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        let padded = encoded + String(repeating: "=", count: (4 - encoded.utf8.count % 4) % 4)
        guard !value.contains(where: { "+/=".contains($0) }), let data = Data(base64Encoded: padded),
              (1...256).contains(data.count), data.base64EncodedString() == padded,
              let id = String(data: data, encoding: .utf8), id.rangeOfCharacter(from: .controlCharacters) == nil,
              !id.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
        return DownloadCollection(Pin(.playlist, id, "DN playlist"))
    }

    private static func pin(_ row: [String: Any], filters: [FilteredSection]) -> DownloadCollection? {
        guard let kind = row["kind"] as? String, let id = row["id"] as? String, let name = row["name"] as? String,
              !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, name.utf16.count <= 512,
              !id.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, id.utf16.count <= 256,
              id.rangeOfCharacter(from: .controlCharacters) == nil,
              row.keys.allSatisfy({ ["id", "kind", "name"].contains($0) ||
                  kind == "filter" && ["filters", "group"].contains($0) }) else { return nil }
        switch kind {
        case "favorites": return id == kind ? .favorites : nil
        case "recent": return id == kind ? .recent : nil
        case "playlist": return DownloadCollection(Pin(.playlist, id, name))
        case "artist": return DownloadCollection(Pin(.artist, id, name))
        case "filter":
            guard id.hasPrefix("library-filter-"), let group = row["group"] as? String,
                  let p = row["filters"] as? [String: String],
                  let section = filter(id, name, group, p) else { return nil }
            guard var linked = filters.first(where: { $0.id == section.id }) else {
                return DownloadCollection(section, snapshot: true)
            }
            linked.home = nil
            linked.library = nil
            return linked == section ? DownloadCollection(section) : nil
        default: return nil
        }
    }

    private static func filter(_ id: String, _ name: String, _ group: String, _ p: [String: String]) -> FilteredSection? {
        let allowed: Set<String> = ["q", "sort", "order", "favorites", "rating", "rating_mode", "formats", "format_mode"]
        guard allowed.isSuperset(of: p.keys), p.values.allSatisfy({ $0.utf16.count <= 4096 }),
              let sort = p["sort"], p["order"] == (["date_added", "year", "album_count"].contains(sort) ? "desc" : "asc"),
              p["favorites"] == nil || p["favorites"] == "true",
              (p["rating"] == nil) == (p["rating_mode"] == nil),
              (p["formats"] == nil) == (p["format_mode"] == nil) else { return nil }
        var row: [String: Any] = ["kind": group, "name": name, "sort": sort, "query": p["q"] ?? "",
                                  "favorites": p["favorites"] != nil]
        if let raw = p["rating"] {
            guard raw.count == 1, let rating = Int(raw), (1...5).contains(rating) else { return nil }
            row["rating"] = rating
            row["ratingMode"] = p["rating_mode"]
        }
        if let formats = p["formats"] {
            row["formats"] = formats.components(separatedBy: ",")
            row["formatMode"] = p["format_mode"]
        }
        return SavedHomeFilters.decode(id, row)
    }
}
