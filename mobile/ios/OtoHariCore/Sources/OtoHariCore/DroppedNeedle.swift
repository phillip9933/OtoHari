import Foundation
#if canImport(CryptoKit)
import CryptoKit
#endif
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

public struct Track: Identifiable, Codable, Equatable, Sendable {
    public let id, title, artistName, albumId, albumTitle: String
    public var hasDownloadID: Bool { validID(id) }
    public internal(set) var loudness = Loudness()
    public internal(set) var seed: RadioSeed? = nil
    public internal(set) var durationSeconds: Double? = nil
    public internal(set) var trackNumber: Int? = nil
    public internal(set) var discNumber: Int? = nil
    public internal(set) var artistId: String? = nil
    public internal(set) var dateAdded: Double? = nil
    public internal(set) var albumArtistId: String? = nil
    public internal(set) var albumArtistName: String? = nil
    public internal(set) var year: Int? = nil
    public internal(set) var format: String? = nil
    // Only the validated tile survives queue and download serialization.
    var coverTile: String? = nil
    var sourceAudio: SourceAudio? = nil
    public internal(set) var membership: AlbumPlace? = nil
    public var artworkKey: String {
        if let coverTile { return coverTile }
        return albumId.isEmpty ? "track:" + id : "album:" + albumId
    }
}

public struct TrackPage: Decodable, Sendable {
    public let items: [Track]
    public let next: String?
    var approvalAlbums: [Pick] = []
    var playStats: [String: SmartStat]? = nil
    public internal(set) var serverPlays = [String: Int]()
    public internal(set) var listenBrainzCounts = [String: Int]()
    var dailyMix: Pin? = nil
    var mix: DailyMix? = nil
    var playlistOrder: [PlaylistSlot]? = nil
    public internal(set) var extent: QueueExtent? = nil
    private enum CodingKeys: String, CodingKey { case items, next, total }
}

extension TrackPage {
    public init(from decoder: Decoder) throws {
        let fields = try decoder.container(keyedBy: CodingKeys.self)
        items = try fields.decode([Track].self, forKey: .items)
        next = try fields.decodeIfPresent(String.self, forKey: .next)
        if next != nil {
            extent = QueueExtent(consumed: items.count, total: try? fields.decode(Int.self, forKey: .total))
        }
    }
}

struct TrackPlaces: Decodable {
    struct Item: Decodable { let place: String? }
    let items: [Item]
}

private struct ServerTotals: Decodable {
    let serverPlays: [String: Int]
}

private struct PageHistory: Decodable {
    let playStats: [String: SmartStat]?
}

public struct Approval: Sendable {
    public let code, address, qr: String
}

public enum DNError: Error, LocalizedError {
    case invalidServer, unsupported, invalidResponse, denied, expired, signedOut
    case proxyRequired, proxyRejected
    public var errorDescription: String? {
        switch self {
        case .invalidServer: return "Enter your DN HTTPS address."
        case .proxyRequired: return "Couldn’t reach DN. Check the server address and whether it needs proxy authentication."
        case .proxyRejected: return "Couldn’t reach DN. Check the server address and proxy service token."
        case .unsupported: return "Enable Sign in with a code for this app in DN Connect Apps, or update DN."
        case .invalidResponse: return "Check your server address and app registration."
        case .denied: return "Sign-in was declined."
        case .expired: return "The code expired. Request a new one."
        case .signedOut: return "Please pair this device again."
        }
    }
}

final class NoRedirect: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}

struct Reply {
    let status: Int
    let data: Data
    var type: String = ""
    var skippedTracks: Int? = nil
    func decode<T: Decodable>(_ type: T.Type) throws -> T {
        let decoder = JSONDecoder()
        decoder.keyDecodingStrategy = .convertFromSnakeCase
        return try decoder.decode(type, from: data)
    }
}

private let gallerySite = "https://phillip9933.github.io/OtoHari-Community/"
private let galleryRelease = "https://github.com/phillip9933/OtoHari-Community/releases/download/gallery/"

func galleryURL(_ path: String) -> URL? {
    let release = path.hasPrefix(galleryRelease)
    guard release || path.hasPrefix("files/"),
          String(path.dropFirst(release ? galleryRelease.count : 6))
            .range(of: #"^[A-Za-z0-9_-]{1,180}\.json\z"#, options: .regularExpression) != nil else { return nil }
    return URL(string: release ? path : gallerySite + path)
}

func galleryRedirect(_ location: String) -> URL? {
    guard location.range(of: #"^https://release-assets\.githubusercontent\.com/github-production-release-asset/1494496880/[a-fA-F0-9-]{36}(\?[^#\\\s]*)?\z"#,
                         options: .regularExpression) != nil else { return nil }
    return URL(string: location)
}

func fetchGalleryFile(_ path: String, limit: Int) async throws -> Data {
    guard let url = path == "catalog.json" ? URL(string: gallerySite + path) : galleryURL(path) else {
        throw DNError.invalidResponse
    }
    // Only a Community release can take one hop to this repository's signed asset.
    // Use a fresh public request, with the normal redirect prohibition still in force.
    let (data, response) = try await Connection.replies.fetch(URLRequest(url: url), in: Connection.session, limit: limit)
    guard let http = response as? HTTPURLResponse else { throw DNError.invalidResponse }
    if http.statusCode == 200 { return data }
    guard http.statusCode == 302, path.hasPrefix(galleryRelease),
          let location = http.value(forHTTPHeaderField: "Location"), let asset = galleryRedirect(location) else {
        throw DNError.invalidResponse
    }
    try Task.checkCancellation()
    let reply = try await Connection.fetch(URLRequest(url: asset), limit: limit)
    guard reply.status == 200 else { throw DNError.invalidResponse }
    return reply.data
}

private enum Connection {
    static let replies = BoundedReplies()
    static let session: URLSession = {
        let config = URLSessionConfiguration.ephemeral
        config.httpCookieStorage = nil
        config.urlCredentialStorage = nil
        config.urlCache = nil
        config.timeoutIntervalForResource = 20
        return URLSession(configuration: config, delegate: replies, delegateQueue: nil)
    }()

    static func fetch(_ request: URLRequest, limit: Int) async throws -> Reply {
        let (data, response) = try await replies.fetch(request, in: session, limit: limit)
        guard let http = response as? HTTPURLResponse else { throw DNError.invalidResponse }
        if http.statusCode == 401, request.value(forHTTPHeaderField: "Authorization") != nil { throw DNError.signedOut }
        let skipped = http.value(forHTTPHeaderField: "X-DroppedNeedle-Skipped-Tracks").flatMap(Int.init)
        return Reply(status: http.statusCode, data: data, type: http.mimeType ?? "",
                     skippedTracks: skipped.flatMap { $0 >= 0 ? $0 : nil })
    }
}

private struct Providers: Decodable {
    let deviceAuthorization, plex, local, jellyfin, oidc: Bool?
    enum CodingKeys: CodingKey { case deviceAuthorization, plex, local, jellyfin, oidc }
    init(from decoder: Decoder) throws {
        let data = try decoder.container(keyedBy: CodingKeys.self)
        deviceAuthorization = data.contains(.deviceAuthorization) ? try data.decode(Bool.self, forKey: .deviceAuthorization) : nil
        if deviceAuthorization == true { plex = try? data.decode(Bool.self, forKey: .plex) }
        else { plex = try data.decodeIfPresent(Bool.self, forKey: .plex) }
        local = try? data.decode(Bool.self, forKey: .local)
        jellyfin = try? data.decode(Bool.self, forKey: .jellyfin)
        oidc = try? data.decode(Bool.self, forKey: .oidc)
    }
}
private struct PasswordProviders: Decodable { let local, jellyfin: Bool? }
private struct PasswordResult: Decodable { let token: String }

public enum PasswordProblem: Error, LocalizedError {
    case unavailable, credentials, limited, failed
    public var errorDescription: String? {
        switch self {
        case .unavailable: return "Password sign-in isn’t available on this server."
        case .credentials: return "Check your username and password."
        case .limited: return "Too many attempts. Try again later."
        case .failed: return "Couldn’t sign in. Check your server."
        }
    }
}
private struct Challenge: Decodable {
    let deviceCode, userCode, verificationUri: String
    let verificationUriComplete: String?
    let expiresIn: Int
    let interval: Int?
}
private struct Token: Decodable { let accessToken, tokenType, credentialKind: String }
private struct Failure: Decodable { let error: String }

func validID(_ value: String) -> Bool {
    !value.isEmpty && value != "." && value != ".." && !value.contains(where: { "/\\%".contains($0) })
}

public struct DroppedNeedle {
    private let clientID: String
    private let base: URL
    private var proxy: AccessProxy?

    public func withProxy(id: String, secret: String) throws -> Self {
        var client = self
        client.proxy = try AccessProxy(base: base, id: id, secret: secret)
        return client
    }

    private func api(_ call: URLRequest) -> URLRequest { proxy?.attach(call) ?? call }
    public var serverAddress: String { base.absoluteString }
    private(set) var liveEvents = false
    private(set) var fetch: (URLRequest, Int) async throws -> Reply
    private let now: () -> TimeInterval
    private let wait: (UInt64) async throws -> Void

    public init(address: String, clientID: String, allowLocalHTTP: Bool = false) throws {
        try self.init(address: address, clientID: clientID, fetch: Connection.fetch, now: { ProcessInfo.processInfo.systemUptime },
                      wait: { try await Task.sleep(nanoseconds: $0 * 1_000_000_000) }, allowLocalHTTP: allowLocalHTTP)
        liveEvents = true
    }

    init(address: String, clientID: String, fetch: @escaping (URLRequest, Int) async throws -> Reply,
         now: @escaping () -> TimeInterval, wait: @escaping (UInt64) async throws -> Void,
         allowLocalHTTP: Bool = false) throws {
        var input = address.trimmingCharacters(in: .whitespacesAndNewlines)
        while input.hasSuffix("/") { input.removeLast() }
        guard let parts = URLComponents(string: input),
              parts.scheme?.lowercased() == "https" ||
                (allowLocalHTTP && (clientID == "otohari" || clientID == "otohari-tv") && ServerAddress.localHTTP(input)),
              parts.host?.isEmpty == false, parts.user == nil, parts.password == nil,
              parts.query == nil, parts.fragment == nil, !parts.percentEncodedPath.lowercased().contains("%2f"),
              parts.path.split(separator: "/").allSatisfy({ validID(String($0)) }),
              let url = parts.url else { throw DNError.invalidServer }
        self.clientID = clientID
        base = url
        self.fetch = fetch
        self.now = now
        self.wait = wait
    }

    private func post(_ path: String, _ fields: [String: String]) async throws -> Reply {
        var request = URLRequest(url: base.appendingPathComponent("api/v3/auth/app-connect/" + path))
        request.httpMethod = "POST"
        request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        var values = fields
        values["client_id"] = clientID
        let form = try values.sorted(by: { $0.key < $1.key }).map { field -> String in
            guard let encoded = field.value.addingPercentEncoding(withAllowedCharacters: .alphanumerics)
            else { throw DNError.invalidResponse }
            return field.key + "=" + encoded
        }.joined(separator: "&")
        request.httpBody = Data(form.utf8)
        return try await fetch(api(request), 32768)
    }

    private func providers(registration: String? = nil) async throws -> Reply {
        let url = base.appendingPathComponent("api/v3/auth/providers")
            .appending(queryItems: [URLQueryItem(name: "client_id", value: registration ?? clientID)])
        let response = try await fetch(api(URLRequest(url: url)), 65536)
        if (300...399).contains(response.status) || response.status == 401 || response.status == 403 ||
            response.type.lowercased().hasPrefix("text/html") {
            throw proxy == nil ? DNError.proxyRequired : DNError.proxyRejected
        }
        return response
    }

    public enum PasswordMethod: String, Sendable {
        case local = "DroppedNeedle"
        case jellyfin = "Jellyfin"
    }

    /// Use the same checked server origin and base path for discovery and sign-in.
    public struct PasswordOptions {
        fileprivate let client: DroppedNeedle
        public let choices: [PasswordMethod]
        public var address: String { client.base.absoluteString }

        public func signIn(_ method: PasswordMethod, username: String, password: String, name: String) async throws -> LibrarySession {
            guard choices.contains(method) else { throw PasswordProblem.unavailable }
            guard !username.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, !password.isEmpty
            else { throw PasswordProblem.credentials }
            let path = method == .local ? "api/v3/auth/login" : "api/v3/auth/jellyfin/login"
            var call = URLRequest(url: client.base.appendingPathComponent(path))
            call.httpMethod = "POST"
            call.setValue("application/json", forHTTPHeaderField: "Content-Type")
            call.httpBody = try JSONEncoder().encode(["username": username, "password": password, "transport": "bearer"])
            try Task.checkCancellation()
            let reply = try await client.fetch(client.api(call), 65536)
            switch reply.status {
            case 401: throw PasswordProblem.credentials
            case 403: throw PasswordProblem.unavailable
            case 429: throw PasswordProblem.limited
            case 200: break
            default: throw PasswordProblem.failed
            }
            guard let token = try? reply.decode(PasswordResult.self).token, (1...8192).contains(token.utf8.count),
                  token.utf8.allSatisfy({ (33...126).contains($0) }) else { throw PasswordProblem.failed }
            return LibrarySession(client: client, token: token, device: name)
        }
    }

    public func passwordOptions() async throws -> PasswordOptions {
        let response = try await providers()
        guard response.status == 200 else { throw PasswordProblem.failed }
        let fields = try response.decode(PasswordProviders.self)
        var choices = [PasswordMethod]()
        if fields.local == true { choices.append(.local) }
        if fields.jellyfin == true { choices.append(.jellyfin) }
        guard !choices.isEmpty else { throw PasswordProblem.unavailable }
        return PasswordOptions(client: self, choices: choices)
    }

    public enum PhoneMethod: Hashable { case code, browser, plex, password }

    /// The server and sign-in method are fixed before the confirmation step.
    public struct Pairing {
        fileprivate let client: DroppedNeedle
        public let usesPlex: Bool
        public let offersBrowser: Bool
        public let passwords: PasswordOptions?
        public let phoneMethods: [PhoneMethod]
        public let codeSupportsSSO: Bool

        /// Only for an explicit selection. A failed code never initiates Plex.
        public func explicitPlex() throws -> Pairing {
            guard phoneMethods.contains(.plex) else { throw DNError.unsupported }
            return Pairing(client: client, usesPlex: true, offersBrowser: false, passwords: nil, phoneMethods: [], codeSupportsSSO: false)
        }

        #if canImport(CryptoKit)
        public func browser(name: String, open: @MainActor (URL) async throws -> URL) async throws -> LibrarySession {
            try await browser(name: name, sha256: { Data(SHA256.hash(data: $0)) }, open: open)
        }
        #endif

        func browser(name: String, sha256: (Data) -> Data,
                     open: @MainActor (URL) async throws -> URL) async throws -> LibrarySession {
            guard offersBrowser else { throw DNError.unsupported }
            try Task.checkCancellation()
            let attempt = try BrowserLogin(server: client.base, client: client.clientID, name: name, sha256: sha256)
            let started = client.now()
            let callback = try await open(attempt.address)
            try Task.checkCancellation()
            guard (0...600).contains(client.now() - started) else { throw DNError.expired }
            let reply = try await client.post("token", attempt.exchange(callback))
            try Task.checkCancellation()
            guard reply.status == 200, reply.type.lowercased().split(separator: ";").first == "application/json"
            else { throw DNError.invalidResponse }
            let token = try client.deviceSessionToken(reply)
            let session = try await client.signInWithToken(token, name: name)
            guard (0...600).contains(client.now() - started) else { throw DNError.expired }
            return session
        }

        public var address: String { client.base.absoluteString }

        public func start(name: String, canPoll: @MainActor () -> Bool = { true },
                          show: @MainActor (Approval) -> Void) async throws -> LibrarySession {
            try Task.checkCancellation()
            guard client.base.scheme?.lowercased() == "https", usesPlex || !offersBrowser else { throw DNError.unsupported }
            guard usesPlex else { return try await client.deviceLink(name: name, canPoll: canPoll, show: show) }
            let token = try await plexLogin(address: address, now: client.now, wait: client.wait, show: show) { claim in
                let path = claim == nil ? "api/v3/auth/plex/start" : "api/v3/auth/plex/poll/login"
                var call = URLRequest(url: client.base.appendingPathComponent(path))
                call.httpMethod = "POST"
                if let claim {
                    call.setValue("application/json", forHTTPHeaderField: "Content-Type")
                    call.httpBody = claim
                }
                return try await client.fetch(client.api(call), 65_536)
            }
            return LibrarySession(client: client, token: token, device: name)
        }
    }

    /// Public capability check only. Never issue a device code or start a browser session.
    public func codeSignInCheck() async throws -> CodeSignInCheck {
        guard base.scheme?.lowercased() == "https" else { throw DNError.unsupported }
        func offered(_ id: String) async throws -> Bool? {
            try Task.checkCancellation()
            let reply = try await providers(registration: id)
            try Task.checkCancellation()
            guard reply.status == 200 else { throw DNError.invalidResponse }
            return try reply.decode(Providers.self).deviceAuthorization
        }
        let phone = try await offered("otohari")
        let tv = try await offered("otohari-tv")
        return CodeSignInCheck(phone: phone, tv: tv)
    }

    public func pairing(allowBrowser: Bool = false) async throws -> Pairing {
        let response = try await providers()
        try Task.checkCancellation()
        guard response.status == 200, let fields = try? response.decode(Providers.self) else { throw DNError.unsupported }
        let phone = allowBrowser && clientID == "otohari"
        let localDevice = clientID == "otohari" || clientID == "otohari-tv"
        let secure = base.scheme?.lowercased() == "https"
        let code = secure && fields.deviceAuthorization == true
        let browser = secure && phone && !code
        let plex = secure && fields.plex == true
        guard code || plex || phone || (!secure && localDevice) else { throw DNError.unsupported }
        var methods = [PhoneMethod]()
        var passwords: PasswordOptions?
        if phone || (!secure && localDevice) {
            if phone && code { methods.append(.code) }
            if phone && browser && fields.oidc == true { methods.append(.browser) }
            var choices = [PasswordMethod]()
            if fields.local == true { choices.append(.local) }
            if fields.jellyfin == true { choices.append(.jellyfin) }
            if !choices.isEmpty {
                passwords = PasswordOptions(client: self, choices: choices)
                methods.append(.password)
            }
            if phone && plex { methods.append(.plex) }
            if browser && fields.oidc != true && (fields.deviceAuthorization == nil || fields.oidc == nil) {
                methods.append(.browser)
            }
        }
        return Pairing(client: self, usesPlex: !code && plex, offersBrowser: browser,
                       passwords: passwords, phoneMethods: methods,
                       codeSupportsSSO: methods.contains(.code) && fields.oidc == true)
    }

    public func link(name: String, show: @MainActor (Approval) -> Void) async throws -> LibrarySession {
        let method = try await pairing()
        guard !method.usesPlex else { throw DNError.unsupported }
        return try await method.start(name: name, show: show)
    }

    private func deviceSessionToken(_ reply: Reply) throws -> String {
        let token = try reply.decode(Token.self)
        guard token.tokenType == "Bearer", token.credentialKind == "device_session",
              (1...8192).contains(token.accessToken.utf8.count),
              token.accessToken.utf8.allSatisfy({ (33...126).contains($0) })
        else { throw DNError.invalidResponse }
        return token.accessToken
    }

    private func deviceLink(name: String, canPoll: @MainActor () -> Bool,
                            show: @MainActor (Approval) -> Void) async throws -> LibrarySession {
        let response = try await post("device", ["name": name])
        guard response.status == 200 else { throw DNError.invalidResponse }
        let grant = try response.decode(Challenge.self)
        let address = base.appendingPathComponent("connect/device").absoluteString
        let code = grant.userCode
        let qr = grant.verificationUriComplete ?? address
        var interval = grant.interval ?? 5
        guard grant.verificationUri == address, qr == address || qr == address + "#code=" + code,
              code.range(of: "^[A-Z2-9]{3}-?[A-Z2-9]{3}$", options: .regularExpression) != nil,
              (1...86400).contains(grant.expiresIn), (1...86400).contains(interval),
              (1...512).contains(grant.deviceCode.utf8.count), grant.deviceCode.utf8.allSatisfy({ (33...126).contains($0) })
        else { throw DNError.invalidResponse }
        let deadline = now() + Double(grant.expiresIn)
        try Task.checkCancellation()
        await show(Approval(code: code, address: address, qr: qr))
        var interruptions = 0
        while now() < deadline {
            try await wait(UInt64(min(Double(interval), max(1, (deadline - now()).rounded(.up)))))
            try Task.checkCancellation()
            // Keep the same grant while the browser is in front. An iPhone
            // can suspend a request just as the server consumes a one-use code.
            while now() < deadline {
                if await canPoll() { break }
                try await wait(1)
                try Task.checkCancellation()
            }
            try Task.checkCancellation()
            guard now() < deadline else { break }
            let result: Reply
            do {
                result = try await post("token", ["grant_type": "urn:ietf:params:oauth:grant-type:device_code",
                                                  "device_code": grant.deviceCode])
            } catch let error as URLError {
                try Task.checkCancellation()
                switch error.code {
                case .networkConnectionLost, .notConnectedToInternet, .timedOut, .cancelled,
                     .cannotConnectToHost, .cannotFindHost, .dnsLookupFailed:
                    guard interruptions < 3 else { throw error }
                    interruptions += 1
                    interval = min(86400, interval * 2)
                    continue
                default: throw error
                }
            }
            try Task.checkCancellation()
            guard now() < deadline else { break }
            interruptions = 0
            if result.status == 429 { interval += 5; continue }
            if result.status == 200 {
                return LibrarySession(client: self, token: try deviceSessionToken(result), device: name)
            }
            switch try result.decode(Failure.self).error {
            case "authorization_pending": continue
            case "slow_down": interval += 5
            case "expired_token", "invalid_grant": throw DNError.expired
            case "access_denied": throw DNError.denied
            default: throw DNError.invalidResponse
            }
        }
        throw DNError.expired
    }

    private struct Record: Codable {
        let address, clientID, device, token: String
        let proxy: AccessProxy.Record?
        let localHTTPAddress: String?
        let route: ServerRouteConfig?
    }

    public static func restore(_ data: Data, clientID: String) throws -> LibrarySession {
        let record = try JSONDecoder().decode(Record.self, from: data)
        guard record.clientID == clientID, (1...8192).contains(record.token.utf8.count),
              record.token.utf8.allSatisfy({ (33...126).contains($0) }) else { throw DNError.invalidResponse }
        var client = try DroppedNeedle(address: record.address, clientID: clientID,
                                       allowLocalHTTP: record.localHTTPAddress == record.address)
        if let proxy = record.proxy { client = try client.withProxy(id: proxy.id, secret: proxy.secret) }
        let session = LibrarySession(client: client, token: record.token, device: record.device)
        if let route = record.route {
            try session.configureRoute(route)
        }
        return session
    }

    // A LibrarySession is copied into playback, CarPlay and background workers. Every
    // copy must observe the switch. A separate sign-in must keep its own policy.
    package final class NetworkPolicy: @unchecked Sendable {
        private let lock = NSLock()
        private let router: ServerRouteController

        init(router: ServerRouteController) {
            self.router = router
        }
        private var cachedProfile = false
        private var notifyHistory: (@Sendable () -> Void)?

        // The current network path can be up while this particular DN is down.
        // Only delay playback reporting. Browsing can still detect recovery.
        package var deferHistory: Bool {
            lock.lock(); defer { lock.unlock() }
            return offlineOnly || cachedProfile
        }

        package func observeHistory(_ notify: @escaping @Sendable () -> Void) {
            lock.lock(); notifyHistory = notify; lock.unlock()
        }

        package func usingCachedProfile(_ cached: Bool) {
            lock.lock()
            guard !offlineOnly, cachedProfile != cached else { lock.unlock(); return }
            cachedProfile = cached
            let notify = notifyHistory
            lock.unlock()
            notify?()
        }
        private var access: LibraryAccess?
        var libraryAccess: LibraryAccess? {
            get { lock.lock(); defer { lock.unlock() }; return access }
            set { lock.lock(); access = newValue; lock.unlock() }
        }
        private var media: ViewedMedia?
        package var viewedMedia: ViewedMedia? {
            get { lock.lock(); defer { lock.unlock() }; return media }
            set { lock.lock(); media = newValue; lock.unlock() }
        }
        package var offlineOnly: Bool {
            get { router.offlineOnly }
            set { router.offlineOnly = newValue }
        }
        func check() throws {
            if offlineOnly { throw URLError(.notConnectedToInternet) }
        }
    }

    public struct LibrarySession {
        package let policy: NetworkPolicy
        package let routeController: ServerRouteController
        public var offlineOnly: Bool { policy.offlineOnly }

        // Older servers ignore unknown query fields on downloads/clear. Never probe support with a write.
        func supportsAlbumDismissal() async throws -> Bool {
            try policy.check()
            var call = URLRequest(url: routeController.activeBaseURL.appendingPathComponent("openapi.json"),
                                  cachePolicy: .reloadIgnoringLocalCacheData)
            call.setValue("no-cache", forHTTPHeaderField: "Cache-Control")
            // The regular session fetch routes again as a non-probe and drops the proxy headers.
            let reply = try await routeController.execute(call, limit: 4_194_304, schemaProbe: true)
            guard reply.status == 200, let spec = try JSONSerialization.jsonObject(with: reply.data) as? Row,
                  let params = spec.row("paths").row("/api/v3/downloads/clear").row("post")["parameters"] as? [Row]
            else { return false }
            return params.contains {
                $0.text("in") == "query" && $0.text("name") == "release_group_mbid" && $0.row("schema").text("type") == "string"
            }
        }
        public var viewedMedia: ViewedMedia? { policy.viewedMedia }

        init(client: DroppedNeedle, token: String, device: String) {
            let routeController = ServerRouteController(
                remoteURL: client.base,
                clientID: client.clientID,
                token: token,
                proxy: client.proxy,
                liveEvents: client.liveEvents,
                fetch: client.fetch,
                now: client.now
            )
            let policy = NetworkPolicy(router: routeController)
            self.policy = policy
            self.routeController = routeController
            self.token = token
            self.device = device
            var guarded = client
            guarded.fetch = { request, limit in
                try policy.check()
                let reply = try await routeController.execute(request, limit: limit)
                if request.httpMethod == "GET", request.value(forHTTPHeaderField: "Authorization") != nil, reply.status == 200 {
                    policy.usingCachedProfile(false)
                }
                return reply
            }
            self.client = guarded
        }

        let client: DroppedNeedle
        fileprivate let token: String
        public let device: String

        let albumRoute = AlbumArtworkRoute()
        private let albumCovers = AlbumCoverVersions()
        package func coverVersion(_ album: String) -> Int64? { albumCovers[album] }
        let observations = PickObservations()
        package let sessionScope = UUID()
        var sessionsPage: URL? { profilePage("sessions") }

        public func webPage(_ pin: Pin) -> URL? {
            switch pin.kind {
            case .album: return webDetail("library/albums", pin.key)
            case .artist: return webDetail("library/artists", pin.key)
            case .playlist: return webDetail("playlists", pin.key)
            default: return nil
            }
        }

        public func webAlbum(_ group: String?) -> URL? {
            guard let group, UUID(uuidString: group) != nil else { return nil }
            return webDetail("album", group)
        }

        private func webDetail(_ route: String, _ key: String) -> URL? {
            guard !offlineOnly, validID(key), key.utf16.count <= 256,
                  !key.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
                  key.rangeOfCharacter(from: .controlCharacters) == nil else { return nil }
            return client.base.appendingPathComponent(route).appendingPathComponent(key)
        }

        func sameLogin(as other: Self) -> Bool {
            client.base == other.client.base && client.clientID == other.client.clientID && token == other.token
        }
        /// Discover code sign-in only. DN decides approval rights at review time.
        public func deviceApprovalPage() async throws -> URL? {
            guard client.base.scheme?.lowercased() == "https" else { return nil }
            for registration in ["otohari-tv", "otohari"] {
                guard !offlineOnly else { return nil }
                let reply = try await client.providers(registration: registration)
                guard reply.status == 200 else { return nil }
                if try reply.decode(Providers.self).deviceAuthorization == true {
                    return client.base.appendingPathComponent("connect/device")
                }
            }
            return nil
        }

        public var connectedAddress: String { client.serverAddress }
        public var activeAddress: String { routeController.state.activeURL.absoluteString }
        public var routeConfig: ServerRouteConfig { routeController.config }
        public var routeState: ServerRouteState { routeController.state }
        public var hasProxyCredentials: Bool { client.proxy != nil }

        public func configureRoute(_ config: ServerRouteConfig) throws {
            try routeController.configure(config)
        }

        public func updateRouteNetwork(_ network: ServerRouteNetwork) {
            routeController.updateNetwork(network)
        }

        @discardableResult
        public func testRouteConnection() async -> ServerRouteProbeResult {
            return await routeController.testConnection()
        }

        @discardableResult
        public func observeRoute(_ handler: @escaping @Sendable (ServerRouteState) -> Void) -> UUID {
            routeController.observe(handler)
        }

        public func removeRouteObserver(_ id: UUID) {
            routeController.removeObserver(id)
        }

        public func serverVersion() async throws -> String {
            guard !offlineOnly else { throw URLError(.notConnectedToInternet) }
            let reply = try await read("version")
            let value = (reply["version"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            guard (1...80).contains(value.utf16.count), value.rangeOfCharacter(from: .controlCharacters) == nil
            else { throw DNError.invalidResponse }
            return value
        }

        public var webTools: [(String, URL)] {
            guard !offlineOnly else { return [] }
            let links: [(String, URL?)] = [
                ("Account security and avatar", accountPage),
                ("Connect apps", profilePage("connect-apps")),
                ("Connected services", servicesPage),
                ("Custom CSS and saved styles", profilePage("appearance")),
                ("Profile and linked media accounts", client.base.appendingPathComponent("profile")),
                ("Listening and scrobbling", historyUploadPage),
                ("Spotify connection", profilePage("spotify")),
                ("Your libraries", profilePage("libraries"))
            ]
            return links.compactMap { name, url in url.map { (name, $0) } }
        }

        public var accountPage: URL? { profilePage("account") }
        public var servicesPage: URL? { profilePage("connected-services") }
        public var scrobbleServersPage: URL? { offlineOnly ? nil : profilePage("my-scrobble-servers") }

        public func downloadSourcesPage(_ page: TransferPage) -> URL? {
            guard !offlineOnly, page.viewer.admin, page.sourceNotice != nil else { return nil }
            var parts = URLComponents(url: client.base.appendingPathComponent("settings"), resolvingAgainstBaseURL: false)
            parts?.queryItems = [URLQueryItem(name: "tab", value: "sources")]
            return parts?.url
        }

        public var historyUploadPage: URL? { profilePage("scrobbling") }
        private func profilePage(_ section: String) -> URL? {
            var parts = URLComponents(url: client.base.appendingPathComponent("profile"), resolvingAgainstBaseURL: false)
            parts?.fragment = section
            return parts?.url
        }

        package func withPlaybackAuthorization<T>(_ use: (String, String) -> T) -> T {
            use(client.base.absoluteString, token)
        }

        package var replayHeaders: @Sendable (URLRequest) -> URLRequest {
            { [routeController] call in routeController.prepareReplayRequest(call) }
        }

        public func saveToVault(_ store: (Data) throws -> Void) throws {
            let config = routeController.config
            let record = Record(address: client.base.absoluteString, clientID: client.clientID, device: device, token: token,
                                proxy: client.proxy?.record,
                                localHTTPAddress: client.base.scheme?.lowercased() == "http" ? client.serverAddress : nil,
                                route: config == ServerRouteConfig() ? nil : config)
            try store(JSONEncoder().encode(record))
        }

        public func revoke() async throws {
            var call = request("auth/logout")
            call.httpMethod = "POST"
            guard try await routeController.execute(call, limit: 65536, logout: true).status == 204 else {
                throw DNError.invalidResponse
            }
        }

        private struct StopResult: Decodable {
            let accepted, scrobbled: Bool
        }

        /// True only for a confirmed addition to DN history. Never retry an ambiguous stop.
        @discardableResult
        public func report(_ operation: String, payload: Data) async throws -> Bool {
            guard ["start", "progress", "stop"].contains(operation) else { throw DNError.invalidResponse }
            var call = request("playback/" + operation)
            call.httpMethod = "POST"
            call.timeoutInterval = 5
            call.setValue("application/json", forHTTPHeaderField: "Content-Type")
            call.httpBody = payload
            let reply = try await client.fetch(call, 65536)
            guard (200..<300).contains(reply.status) else { throw DNError.invalidResponse }
            guard operation == "stop", let stop = try? JSONDecoder().decode(StopResult.self, from: reply.data) else { return false }
            return stop.accepted && stop.scrobbled
        }

        func request(_ path: String, query: [URLQueryItem] = [], component: String? = nil) -> URLRequest {
            var url = routeController.activeBaseURL.appendingPathComponent("api/v3/" + path)
            if let component { url = url.appending(component: component, directoryHint: .notDirectory) }
            if !query.isEmpty {
                // Form parsers treat a literal plus as a space. Preserve opaque paging cursors.
                var parts = URLComponents(url: url, resolvingAgainstBaseURL: false)!
                parts.queryItems = query
                parts.percentEncodedQuery = parts.percentEncodedQuery?.replacingOccurrences(of: "+", with: "%2B")
                url = parts.url!
            }
            var request = URLRequest(url: url)
            request.setValue("Bearer " + token, forHTTPHeaderField: "Authorization")
            return routeController.prepareRequest(request)
        }

        func read(_ path: String, query: [URLQueryItem] = [], component: String? = nil) async throws -> Row {
            let reply = try await client.fetch(request(path, query: query, component: component), 8_388_608)
            guard reply.status == 200, let json = try JSONSerialization.jsonObject(with: reply.data) as? Row
            else { throw DNError.invalidResponse }
            if path == "me" { policy.libraryAccess = LibraryAccess(json) }
            albumCovers.observe(path, json)
            return json
        }

        public func homeScope() async throws -> Data {
            let owner = try await read("me")
            guard let id = owner["id"] as? String, !id.isEmpty else { throw DNError.invalidResponse }
            return try JSONEncoder().encode([client.base.absoluteString, id])
        }

        public func tracks(favorites: Bool, cursor: String? = nil,
                           source: Pin? = nil, recent: Bool = false, term: String = "", shuffle: Bool = false,
                           filter: TrackFilter = TrackFilter(), contributor: String? = nil, limit: Int = 40,
                           includePlayStats: Bool = false, account: AccountRules? = nil,
                           serverOrder: ServerOrder? = nil, view: AlbumView = .mine) async throws -> TrackPage {
            guard (1...100).contains(limit) else { throw DNError.invalidResponse }
            var query = [URLQueryItem(name: "limit", value: String(limit))]
            if view != .mine {
                guard source == nil, !favorites, !recent, libraryAccess?.views.contains(view) == true else { throw DNError.denied }
                query.append(.init(name: "view", value: view.rawValue))
            }
            if includePlayStats { query.append(.init(name: "include_play_stats", value: "true")) }
            if let source {
                switch source.kind {
                case .album:
                    query.append(.init(name: "album_id", value: source.key))
                    if libraryAccess?.restricted == false { query.append(.init(name: "view", value: "server")) }
                case .artist: query.append(.init(name: "artist_id", value: source.key))
                case .genre: query.append(.init(name: "genre", value: source.key))
                case .catalogAlbum, .catalogArtist: throw DNError.invalidResponse
                default: break
                }
            }
            if let contributor {
                guard source?.kind == .album, validID(contributor) else { throw DNError.invalidResponse }
                query.append(.init(name: "artist_id", value: contributor))
            }
            if !term.isEmpty { query.append(.init(name: "q", value: term)) }
            if let serverOrder {
                guard !shuffle, !recent, source == nil, contributor == nil else { throw DNError.invalidResponse }
                query += [.init(name: "sort", value: "server_plays"), .init(name: "order", value: serverOrder.rawValue),
                          .init(name: "include_server_plays", value: "true")]
            } else if shuffle { query.append(.init(name: "sort", value: "random")) }
            else if source?.kind == .album {
                query += [.init(name: "sort", value: "album"), .init(name: "order", value: "asc")]
            }
            else if recent { query += [.init(name: "sort", value: "date_added"), .init(name: "order", value: "desc")] }
            if let account {
                guard !filter.active, !recent, source == nil, contributor == nil else { throw DNError.invalidResponse }
                query.append(.init(name: "rule_group", value: try account.browseQuery(.tracks)))
                if !shuffle, serverOrder == nil {
                    query += [.init(name: "sort", value: account.sort.rawValue), .init(name: "order", value: account.order)]
                }
            }
            query += try filter.parameters(ordered: !shuffle && !recent && source == nil && serverOrder == nil)
            if favorites || filter.favorites { query.append(URLQueryItem(name: "favorites", value: "true")) }
            if let cursor { query.append(URLQueryItem(name: "after", value: cursor)) }
            let reply = try await client.fetch(request("library/tracks", query: query), 1_048_576)
            guard reply.status == 200 else { throw DNError.invalidResponse }
            var page = try reply.decode(TrackPage.self)
            if source?.kind == .album, let access = libraryAccess {
                let playable = page.items.filter { $0.membership == nil || access.direct($0.membership) }
                if playable.count != page.items.count {
                    page = TrackPage(items: playable, next: page.next)
                }
            }
            if view != .mine {
                guard let access = libraryAccess, access.views.contains(view), page.items.count <= limit else { throw DNError.denied }
                let places = try reply.decode(TrackPlaces.self).items
                var albums = [Pick]()
                var playable = [Track]()
                for (song, row) in zip(page.items, places) {
                    guard validID(song.albumId), validID(song.id) else { throw DNError.invalidResponse }
                    let place = row.place.flatMap(AlbumPlace.init(rawValue:))
                    if access.direct(place) { playable.append(song) }
                    else if !albums.contains(where: { $0.pin.key == song.albumId }) {
                        let detail = song.artistName + " · " + (place?.label ?? "On the server")
                        albums.append(Pick(Pin(.album, song.albumId, song.albumTitle, detail), "Albums"))
                    }
                }
                page = TrackPage(items: playable, next: page.next, approvalAlbums: albums)
            }
            if includePlayStats { page.playStats = try reply.decode(PageHistory.self).playStats }
            if serverOrder != nil {
                let counts = try reply.decode(ServerTotals.self).serverPlays
                for track in page.items {
                    let value = counts[track.id] ?? 0
                    guard value >= 0 else { throw DNError.invalidResponse }
                    page.serverPlays[track.id] = value
                }
            }
            guard page.items.count <= limit, page.items.allSatisfy({ validID($0.id) && validID($0.albumId) }),
                  page.next.map({ (1...8192).contains($0.count) && $0 != cursor }) ?? true
            else { throw DNError.invalidResponse }
            return page
        }

        #if canImport(CryptoKit)
        public var offlineScope: String {
            let components = ["offline.v1", client.base.absoluteString, client.clientID, token]
            return SHA256.hash(data: Data(components.joined(separator: "\0").utf8))
                .map { String(format: "%02x", $0) }.joined()
        }
        #endif

        package func checkDownloadAccess() async throws {
            let access = try await client.fetch(request("download/access"), 65536)
            struct Permission: Decodable { let allowed: Bool }
            guard access.status == 200, try access.decode(Permission.self).allowed else { throw DNError.denied }
            try policy.check()
        }

        public func downloadRequest(_ track: Track, quality: StreamQuality = StreamQuality(),
                                    opusSupported: Bool = true) async throws -> URLRequest {
            guard validID(track.id) else { throw DNError.invalidResponse }
            try await checkDownloadAccess()
            var call = quality.codec == .original ? request("download/local/track/" + track.id)
                : try stream(track, quality: quality, opusSupported: opusSupported)
            call.setValue("identity", forHTTPHeaderField: "Accept-Encoding")
            return call
        }

        private let analyses = TrackAnalysisCache()

        public func loudness(_ id: String) async throws -> Loudness {
            try await audioAnalysis(id).loudness
        }

        public func audioAnalysis(_ id: String) async throws -> TrackAnalysis {
            guard validID(id) else { throw DNError.invalidResponse }
            try policy.check()
            return try await analyses.read(id) {
                var call = self.request("library/tracks/" + id + "/loudness")
                call.timeoutInterval = 5
                let reply = try await self.client.fetch(call, 4096)
                guard reply.status == 200, let row = try JSONSerialization.jsonObject(with: reply.data) as? Row else {
                    return TrackAnalysis([:])
                }
                return TrackAnalysis(row)
            }
        }

        public func conversionState() async throws -> String {
            let json = try await read("playback/conversion")
            guard let value = json["conversion"] as? String else { throw DNError.invalidResponse }
            return value
        }

        public func stream(_ track: Track, quality: StreamQuality = StreamQuality(), opusSupported: Bool = true) throws -> URLRequest {
            guard validID(track.id) else { throw DNError.invalidResponse }
            try policy.check()
            return request("stream/local/" + track.id, query: quality.query(opusSupported: opusSupported))
        }

        public func artistImage(_ pin: Pin) async throws -> Data? {
            guard pin.kind == .artist, validID(pin.key) else { throw DNError.invalidResponse }
            if let mbid = pin.radioID, let id = UUID(uuidString: mbid) {
                let image = try await self.image("covers/artist/" + id.uuidString.lowercased())
                if image.status == 200 && !image.data.isEmpty { return image.data }
                if image.status != 404 { return nil }
            }
            let reply = try await image("library/artists/" + pin.key + "/artwork")
            return reply.status == 200 ? reply.data : nil
        }

        public func cover(albumId: String) async throws -> Data? {
            try await cover(albumId: albumId, cache: true)
        }

        public func cover(albumId: String, cache: Bool, group: String? = nil) async throws -> Data? {
            if albumId.isEmpty { return nil }
            guard validID(albumId) else { throw DNError.invalidResponse }
            let reply = try await coverImage("covers/album/" + albumId, cache: cache, group: group)
            return reply.status == 200 ? reply.data : nil
        }
    }
}
