import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// The prerelease suffix is not part of Apple's CFBundleShortVersionString.
public enum InstalledNotes {
    public static let version = "2.1.0-alpha.1"
    static let tag = "ios-v" + version
    private static let cacheKey = "otohari.notes." + tag
    private struct Entry: Codable {
        let date: Date
        let text: String
    }

    static func parse(_ data: Data) throws -> String {
        struct Release: Decodable {
            let tag_name: String
            let draft: Bool
            let body: String?
        }
        guard data.count <= 512 * 1024 else { throw DNError.invalidResponse }
        let release = try JSONDecoder().decode(Release.self, from: data)
        guard release.tag_name == tag, !release.draft else { throw DNError.invalidResponse }
        return plain(release.body ?? "")
    }

    private static func plain(_ value: String) -> String {
        let body = value.replacingOccurrences(
            of: #"[\x00-\x08\x0b\x0c\x0e-\x1f\x7f-\x9f\u202a-\u202e\u2066-\u2069]"#,
            with: "", options: .regularExpression)
        return String(body.trimmingCharacters(in: .whitespacesAndNewlines).prefix(8000))
    }

    public static func load(online: Bool) async -> String? {
        await load(online: online, now: Date(), defaults: .standard, fetch: fetchRelease)
    }

    // Match the installed-tag lookup in 1.8. A missing release can appear
    // later. An outage can fall back to the last good copy for this tag.
    static func load(online: Bool, now: Date, defaults: UserDefaults,
                     fetch: () async throws -> (Int, Data)) async -> String? {
        let cache = defaults.data(forKey: cacheKey).flatMap { data -> Entry? in
            guard data.count <= 512 * 1024 else { return nil }
            return try? JSONDecoder().decode(Entry.self, from: data)
        }
        let saved = cache.map { plain($0.text) }.flatMap { $0.isEmpty ? nil : $0 }
        guard online, !Task.isCancelled else { return saved }
        if let cache, (0..<86400).contains(now.timeIntervalSince(cache.date)) { return saved }
        do {
            let (status, data) = try await fetch()
            try Task.checkCancellation()
            if status == 404 {
                defaults.removeObject(forKey: cacheKey)
                return nil
            }
            guard status == 200 else { return saved }
            let text = try parse(data)
            defaults.set(try JSONEncoder().encode(Entry(date: now, text: text)), forKey: cacheKey)
            return text.isEmpty ? nil : text
        } catch { return saved }
    }

    private static func fetchRelease() async throws -> (Int, Data) {
        guard let url = URL(string: "https://api.github.com/repos/phillip9933/OtoHari/releases/tags/" + tag)
        else { throw DNError.invalidResponse }
        let config = URLSessionConfiguration.ephemeral
        config.httpCookieStorage = nil
        config.urlCredentialStorage = nil
        config.timeoutIntervalForResource = 15
        let bounded = BoundedReplies()
        let client = URLSession(configuration: config, delegate: bounded, delegateQueue: nil)
        defer { client.invalidateAndCancel() }
        let (data, response) = try await bounded.fetch(URLRequest(url: url), in: client, limit: 512 * 1024)
        guard let http = response as? HTTPURLResponse else { throw DNError.invalidResponse }
        return (http.statusCode, data)
    }
}
