import Foundation
#if canImport(CryptoKit)
import CryptoKit
#endif
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

public enum CreditRole: String, CaseIterable, Codable, Hashable, Sendable {
    case performer
    case vocals
    case instrument
    case producer
    case engineer
    case mixing
    case mastering
    case composer
    case lyricist
    case label
    case other

    public var displayName: String {
        switch self {
        case .performer: return "Performer"
        case .vocals: return "Vocals"
        case .instrument: return "Instrument"
        case .producer: return "Producer"
        case .engineer: return "Engineer"
        case .mixing: return "Mixing"
        case .mastering: return "Mastering"
        case .composer: return "Composer"
        case .lyricist: return "Lyricist"
        case .label: return "Label"
        case .other: return "Other"
        }
    }

    public var sortOrder: Int {
        switch self {
        case .performer: return 0
        case .vocals: return 1
        case .instrument: return 2
        case .producer: return 3
        case .engineer: return 4
        case .mixing: return 5
        case .mastering: return 6
        case .composer: return 7
        case .lyricist: return 8
        case .label: return 9
        case .other: return 10
        }
    }

    public init(parsing raw: String) {
        let normalized = raw
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .lowercased()
            .replacingOccurrences(of: "_", with: " ")
            .replacingOccurrences(of: "-", with: " ")
        if let exact = Self(rawValue: normalized) {
            self = exact
            return
        }
        if normalized.contains("vocal") || normalized.contains("singer") || normalized.contains("chorus") {
            self = .vocals
        } else if normalized.contains("mix") {
            self = .mixing
        } else if normalized.contains("master") {
            self = .mastering
        } else if normalized.contains("produc") {
            self = .producer
        } else if normalized.contains("engineer") || normalized.contains("record") {
            self = .engineer
        } else if normalized.contains("compos") || normalized.contains("arrang") {
            self = .composer
        } else if normalized.contains("lyric") || normalized.contains("writer") || normalized.contains("words") {
            self = .lyricist
        } else if normalized.contains("label") || normalized.contains("publish") || normalized.contains("imprint") {
            self = .label
        } else if normalized.contains("perform") || normalized.contains("feat") || normalized == "artist" {
            self = .performer
        } else if normalized.contains("instrument") || Self.instrumentKeywords.contains(where: { normalized.contains($0) }) {
            self = .instrument
        } else {
            self = .other
        }
    }

    private static let instrumentKeywords = [
        "guitar", "bass", "drum", "piano", "key", "synth", "violin", "cello",
        "viola", "horn", "trumpet", "sax", "flute", "percussion", "organ", "harp"
    ]

    public init(from decoder: Decoder) throws {
        let container = try decoder.singleValueContainer()
        let raw = try container.decode(String.self)
        self.init(parsing: raw)
    }

    public func encode(to encoder: Encoder) throws {
        var container = encoder.singleValueContainer()
        try container.encode(rawValue)
    }
}

private struct AnyCodingKey: CodingKey {
    let stringValue: String
    let intValue: Int?
    init?(stringValue: String) {
        self.stringValue = stringValue
        self.intValue = nil
    }
    init?(intValue: Int) {
        self.stringValue = String(intValue)
        self.intValue = intValue
    }
    init(_ value: String) {
        self.stringValue = value
        self.intValue = nil
    }
}

private extension KeyedDecodingContainer where Key == AnyCodingKey {
    func firstText(_ keys: [String]) -> String? {
        for name in keys {
            guard let key = AnyCodingKey(stringValue: name),
                  let raw = try? decodeIfPresent(String.self, forKey: key) else { continue }
            let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            if !trimmed.isEmpty { return trimmed }
        }
        return nil
    }

    func firstInt64(_ keys: [String]) -> Int64? {
        for name in keys {
            guard let key = AnyCodingKey(stringValue: name) else { continue }
            if let value = try? decodeIfPresent(Int64.self, forKey: key) { return value }
            if let value = try? decodeIfPresent(Int.self, forKey: key) { return Int64(value) }
        }
        return nil
    }

    func firstID(_ keys: [String]) -> String? {
        for name in keys {
            guard let key = AnyCodingKey(stringValue: name) else { continue }
            if let text = try? decodeIfPresent(String.self, forKey: key) {
                let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
                if !trimmed.isEmpty { return trimmed }
            }
            if let number = try? decodeIfPresent(Int64.self, forKey: key) {
                return String(number)
            }
        }
        return nil
    }
}

private struct LossyDecodable<Element: Decodable>: Decodable {
    let value: Element?
    init(from decoder: Decoder) {
        value = try? Element(from: decoder)
    }
}

public struct CreditEntry: Codable, Hashable, Identifiable, Sendable {
    public let name: String
    public let role: CreditRole
    public let detail: String?

    public var id: String { "\(role.rawValue)|\(name)|\(detail ?? "")" }

    public init(name: String, role: CreditRole, detail: String? = nil) {
        self.name = name.trimmingCharacters(in: .whitespacesAndNewlines)
        self.role = role
        let trimmed = detail?.trimmingCharacters(in: .whitespacesAndNewlines)
        self.detail = trimmed?.isEmpty == true ? nil : trimmed
    }

    public init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: AnyCodingKey.self)
        guard let name = container.firstText(["name", "artist", "person", "contributor", "credit"]) else {
            throw DecodingError.dataCorrupted(.init(codingPath: decoder.codingPath, debugDescription: "Missing credit name"))
        }
        let rawRole = container.firstText(["role", "type", "category", "kind"]) ?? "other"
        let role = CreditRole(parsing: rawRole)
        var detail = container.firstText(["detail", "instrument", "note", "description", "subtitle", "roleDetail", "role_detail"])
        if detail == nil {
            let normalizedRaw = rawRole.lowercased().replacingOccurrences(of: "_", with: " ").replacingOccurrences(of: "-", with: " ")
            if (role == .instrument || role == .other) &&
                normalizedRaw != role.rawValue &&
                normalizedRaw != "misc" &&
                normalizedRaw != "unknown" {
                detail = rawRole
            }
        }
        self.init(name: name, role: role, detail: detail)
    }

    public func encode(to encoder: Encoder) throws {
        var container = encoder.container(keyedBy: AnyCodingKey.self)
        try container.encode(name, forKey: AnyCodingKey("name"))
        try container.encode(role, forKey: AnyCodingKey("role"))
        try container.encodeIfPresent(detail, forKey: AnyCodingKey("detail"))
    }
}

public struct BookletAsset: Codable, Hashable, Identifiable, Sendable {
    public let id: String
    public let title: String
    public let mime: String
    public let bytes: Int64?
    public let path: String

    public init(id: String, title: String, mime: String = "application/pdf", bytes: Int64? = nil, path: String) {
        self.id = id
        self.title = title
        self.mime = mime
        self.bytes = bytes
        self.path = path
    }

    public var isPDF: Bool {
        mime.lowercased().contains("pdf") || path.lowercased().hasSuffix(".pdf")
    }

    public var formattedSize: String? {
        guard let bytes, bytes > 0 else { return nil }
        return ByteCountFormatter.string(fromByteCount: bytes, countStyle: .file)
    }

    public init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: AnyCodingKey.self)
        guard let path = container.firstText(["path", "url", "href", "endpoint", "downloadPath", "download_path"]) else {
            throw DecodingError.dataCorrupted(.init(codingPath: decoder.codingPath, debugDescription: "Missing booklet path"))
        }
        let id = container.firstID(["id", "assetId", "asset_id", "bookletId", "booklet_id"]) ?? path
        let title = container.firstText(["title", "name", "filename", "label"]) ?? "Digital Booklet"
        let mime = container.firstText(["mime", "mimeType", "mime_type", "contentType", "content_type"]) ?? "application/pdf"
        let rawBytes = container.firstInt64(["bytes", "size", "fileSize", "file_size", "fileSizeBytes", "file_size_bytes"])
        let bytes = rawBytes.flatMap { $0 > 0 ? $0 : nil }
        self.init(id: id, title: title, mime: mime, bytes: bytes, path: path)
    }

    public func encode(to encoder: Encoder) throws {
        var container = encoder.container(keyedBy: AnyCodingKey.self)
        try container.encode(id, forKey: AnyCodingKey("id"))
        try container.encode(title, forKey: AnyCodingKey("title"))
        try container.encode(mime, forKey: AnyCodingKey("mime"))
        try container.encodeIfPresent(bytes, forKey: AnyCodingKey("bytes"))
        try container.encode(path, forKey: AnyCodingKey("path"))
    }
}

public struct TrackCreditsPayload: Codable, Equatable, Sendable {
    public struct RoleGroup: Identifiable, Equatable, Sendable {
        public let role: CreditRole
        public let entries: [CreditEntry]
        public var id: CreditRole { role }

        public init(role: CreditRole, entries: [CreditEntry]) {
            self.role = role
            self.entries = entries
        }
    }

    public let credits: [CreditEntry]
    public let linerNotes: String?
    public let booklets: [BookletAsset]
    public let label: String?

    public static let empty = TrackCreditsPayload()

    public init(credits: [CreditEntry] = [], linerNotes: String? = nil, booklets: [BookletAsset] = [], label: String? = nil) {
        self.credits = credits.filter { !$0.name.isEmpty }
        let cleanNotes = linerNotes?.trimmingCharacters(in: .whitespacesAndNewlines)
        self.linerNotes = cleanNotes?.isEmpty == true ? nil : cleanNotes
        self.booklets = booklets.filter { !$0.path.isEmpty }
        let cleanLabel = label?.trimmingCharacters(in: .whitespacesAndNewlines)
        self.label = cleanLabel?.isEmpty == true ? nil : cleanLabel
    }

    public var isEmpty: Bool {
        credits.isEmpty && linerNotes == nil && booklets.isEmpty && label == nil
    }

    public var pdfBooklets: [BookletAsset] {
        booklets.filter(\.isPDF)
    }

    public var groupedCredits: [RoleGroup] {
        var byRole = [CreditRole: [CreditEntry]]()
        var seen = Set<String>()
        for entry in credits where !entry.name.isEmpty {
            let key = "\(entry.role.rawValue)|\(entry.name.lowercased())|\((entry.detail ?? "").lowercased())"
            guard seen.insert(key).inserted else { continue }
            byRole[entry.role, default: []].append(entry)
        }
        return byRole
            .map { RoleGroup(role: $0.key, entries: $0.value) }
            .sorted { $0.role.sortOrder < $1.role.sortOrder }
    }

    public init(from decoder: Decoder) throws {
        let single = try? decoder.singleValueContainer()
        if single?.decodeNil() == true {
            self.init()
            return
        }
        let container = try decoder.container(keyedBy: AnyCodingKey.self)
        var parsedCredits = [CreditEntry]()
        let creditKeys = ["credits", "contributors", "personnel", "trackCredits", "track_credits", "albumCredits", "album_credits"]
        for name in creditKeys {
            guard let key = AnyCodingKey(stringValue: name), container.contains(key) else { continue }
            if let list = try? container.decode([LossyDecodable<CreditEntry>].self, forKey: key) {
                parsedCredits.append(contentsOf: list.compactMap(\.value))
            } else if let grouped = try? container.decode([String: [String]].self, forKey: key) {
                for (rawRole, names) in grouped.sorted(by: { $0.key < $1.key }) {
                    let role = CreditRole(parsing: rawRole)
                    for person in names {
                        let entry = CreditEntry(name: person, role: role)
                        if !entry.name.isEmpty { parsedCredits.append(entry) }
                    }
                }
            } else if let singleGrouped = try? container.decode([String: String].self, forKey: key) {
                for (rawRole, person) in singleGrouped.sorted(by: { $0.key < $1.key }) {
                    let role = CreditRole(parsing: rawRole)
                    let entry = CreditEntry(name: person, role: role)
                    if !entry.name.isEmpty { parsedCredits.append(entry) }
                }
            }
        }

        var parsedBooklets = [BookletAsset]()
        for name in ["booklets", "assets", "pdfs", "linerBooklets", "liner_booklets"] {
            guard let key = AnyCodingKey(stringValue: name), container.contains(key) else { continue }
            if let list = try? container.decode([LossyDecodable<BookletAsset>].self, forKey: key) {
                parsedBooklets.append(contentsOf: list.compactMap(\.value))
            }
        }
        if let singleKey = AnyCodingKey(stringValue: "booklet"), container.contains(singleKey),
           let asset = try? container.decode(BookletAsset.self, forKey: singleKey) {
            parsedBooklets.append(asset)
        }

        let linerNotes = container.firstText(["linerNotes", "liner_notes", "notes", "editorialNotes", "editorial_notes"])
        let label = container.firstText(["label", "recordLabel", "record_label", "copyright", "publisher"])
        self.init(credits: parsedCredits, linerNotes: linerNotes, booklets: parsedBooklets, label: label)
    }

    public func encode(to encoder: Encoder) throws {
        var container = encoder.container(keyedBy: AnyCodingKey.self)
        try container.encode(credits, forKey: AnyCodingKey("credits"))
        try container.encodeIfPresent(linerNotes, forKey: AnyCodingKey("linerNotes"))
        try container.encode(booklets, forKey: AnyCodingKey("booklets"))
        try container.encodeIfPresent(label, forKey: AnyCodingKey("label"))
    }

    public static func decode(from data: Data) throws -> TrackCreditsPayload {
        if data.isEmpty { return .empty }
        return try JSONDecoder().decode(TrackCreditsPayload.self, from: data)
    }
}

public actor BookletCache {
    public static let maxPDFBytes = 64 * 1_048_576
    private static let defaultDirectory: URL = {
        #if os(tvOS)
        let location = FileManager.SearchPathDirectory.cachesDirectory
        #else
        let location = FileManager.SearchPathDirectory.applicationSupportDirectory
        #endif
        let base = FileManager.default.urls(for: location, in: .userDomainMask).first ?? FileManager.default.temporaryDirectory
        return base.appendingPathComponent("OtoHariBooklets", isDirectory: true)
    }()

    public static let shared = BookletCache()
    private let root: URL
    private let files = FileManager.default

    public init(directory: URL? = nil) {
        self.root = directory ?? Self.defaultDirectory
    }

    private func digest(_ value: String) -> String {
        #if canImport(CryptoKit)
        return SHA256.hash(data: Data(value.utf8)).map { String(format: "%02x", $0) }.joined()
        #else
        return Data(value.utf8).map { String(format: "%02x", $0) }.joined().prefix(64).description
        #endif
    }

    private func pdfURL(for asset: BookletAsset, scope: String) -> URL {
        let key = digest("\(scope)\0pdf\0\(asset.id)\0\(asset.path)")
        return root.appendingPathComponent("pdf-\(key).pdf")
    }

    private func creditsURL(for trackID: String, scope: String) -> URL {
        let key = digest("\(scope)\0credits\0\(trackID)")
        return root.appendingPathComponent("credits-\(key).json")
    }

    private static func isPDFData(_ data: Data) -> Bool {
        !data.isEmpty && data.count <= maxPDFBytes && data.starts(with: "%PDF-".utf8)
    }

    public func cachedPDFURL(for asset: BookletAsset, scope: String) -> URL? {
        let url = pdfURL(for: asset, scope: scope)
        guard let handle = try? FileHandle(forReadingFrom: url) else { return nil }
        defer { try? handle.close() }
        let header = (try? handle.read(upToCount: 5)) ?? Data()
        guard header.starts(with: "%PDF-".utf8) else { return nil }
        return url
    }

    public func hasCachedPDF(for asset: BookletAsset, scope: String) -> Bool {
        cachedPDFURL(for: asset, scope: scope) != nil
    }

    public func savePDF(_ data: Data, for asset: BookletAsset, scope: String) throws -> URL {
        guard Self.isPDFData(data) else { throw DNError.invalidResponse }
        try files.createDirectory(at: root, withIntermediateDirectories: true)
        let url = pdfURL(for: asset, scope: scope)
        try data.write(to: url, options: .atomic)
        return url
    }

    public func removePDF(for asset: BookletAsset, scope: String) {
        try? files.removeItem(at: pdfURL(for: asset, scope: scope))
    }

    public func cachedCredits(for trackID: String, scope: String) -> TrackCreditsPayload? {
        let url = creditsURL(for: trackID, scope: scope)
        guard let data = try? Data(contentsOf: url), !data.isEmpty else { return nil }
        return try? TrackCreditsPayload.decode(from: data)
    }

    public func saveCredits(_ payload: TrackCreditsPayload, for trackID: String, scope: String) {
        guard !payload.isEmpty, let data = try? JSONEncoder().encode(payload) else { return }
        try? files.createDirectory(at: root, withIntermediateDirectories: true)
        try? data.write(to: creditsURL(for: trackID, scope: scope), options: .atomic)
    }
}

public extension DroppedNeedle.LibrarySession {
    var bookletCacheScope: String {
        #if canImport(CryptoKit)
        return offlineScope
        #else
        return connectedAddress
        #endif
    }

    func trackCredits(_ track: Track, cache: BookletCache = .shared) async throws -> TrackCreditsPayload {
        let scope = bookletCacheScope
        if offlineOnly {
            return await cache.cachedCredits(for: track.id, scope: scope) ?? .empty
        }
        guard validID(track.id) else { throw DNError.invalidResponse }
        var call = request("library/tracks/" + track.id + "/credits")
        call.timeoutInterval = 10
        let reply: Reply
        do {
            reply = try await client.fetch(call, 2_097_152)
        } catch {
            if error is CancellationError || error is DNError { throw error }
            if let cached = await cache.cachedCredits(for: track.id, scope: scope) {
                return cached
            }
            throw error
        }
        if [404, 405, 501].contains(reply.status) {
            return .empty
        }
        guard reply.status == 200 else { throw DNError.invalidResponse }
        let payload = try TrackCreditsPayload.decode(from: reply.data)
        if !payload.isEmpty {
            await cache.saveCredits(payload, for: track.id, scope: scope)
        }
        return payload
    }

    func bookletRequest(for asset: BookletAsset) throws -> URLRequest {
        let trimmed = asset.path.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, trimmed.rangeOfCharacter(from: .controlCharacters) == nil else {
            throw DNError.invalidResponse
        }
        if let components = URLComponents(string: trimmed), let scheme = components.scheme?.lowercased() {
            guard scheme == "https" || scheme == "http",
                  let url = components.url,
                  let activeBase = URLComponents(url: routeController.activeBaseURL, resolvingAgainstBaseURL: false),
                  components.host?.lowercased() == activeBase.host?.lowercased(),
                  components.port == activeBase.port,
                  scheme == activeBase.scheme?.lowercased(),
                  !url.pathComponents.contains("..") else {
                throw DNError.invalidResponse
            }
            var req = URLRequest(url: url)
            if let auth = request("").value(forHTTPHeaderField: "Authorization") {
                req.setValue(auth, forHTTPHeaderField: "Authorization")
            }
            return routeController.prepareRequest(req)
        }
        let parts = URLComponents(string: trimmed)
        var relative = parts?.path ?? trimmed
        while relative.hasPrefix("/") { relative.removeFirst() }
        if relative.hasPrefix("api/v3/") {
            relative = String(relative.dropFirst("api/v3/".count))
        }
        guard !relative.isEmpty,
              !relative.split(separator: "/").contains("..") else {
            throw DNError.invalidResponse
        }
        return request(relative, query: parts?.queryItems ?? [])
    }

    func bookletPDF(_ asset: BookletAsset, cache: BookletCache = .shared, forceRefresh: Bool = false) async throws -> URL {
        let scope = bookletCacheScope
        if !forceRefresh, let local = await cache.cachedPDFURL(for: asset, scope: scope) {
            return local
        }
        try policy.check()
        var call = try bookletRequest(for: asset)
        call.timeoutInterval = 30
        let reply = try await client.fetch(call, BookletCache.maxPDFBytes)
        guard reply.status == 200 else { throw DNError.invalidResponse }
        return try await cache.savePDF(reply.data, for: asset, scope: scope)
    }
}
