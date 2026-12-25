import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
#if canImport(Network)
import Network
#endif

/// The concrete server route used for an outgoing request or stream.
public enum ServerRouteKind: String, Codable, CaseIterable, Sendable {
    case wan = "WAN"
    case lan = "LAN"
}

/// User preference for choosing between the primary remote (WAN) URL and optional local (LAN) URL.
public enum ServerRouteMode: String, Codable, CaseIterable, Sendable {
    case auto = "Auto"
    case lan = "LAN"
    case wan = "WAN"
}

/// High-level route status shown in Settings UI.
public enum ServerRouteStatus: String, Equatable, Sendable {
    case lan = "LAN"
    case wan = "WAN"
    case auto = "Auto"
}

/// Platform-independent snapshot of the device's current network path for LAN eligibility checks.
public struct ServerRouteNetwork: Equatable, Sendable {
    public enum Transport: String, Codable, Equatable, Sendable {
        case wifi, ethernet, cellular, other, offline, unknown
    }

    public let transport: Transport
    public let ssid: String?

    public init(transport: Transport, ssid: String? = nil) {
        self.transport = transport
        let trimmed = ssid?.trimmingCharacters(in: .whitespacesAndNewlines)
        self.ssid = trimmed?.isEmpty == false ? trimmed : nil
    }

    public init(connection: DeviceReport.Connection, ssid: String? = nil) {
        let mapped: Transport
        switch connection {
        case .wifi: mapped = .wifi
        case .ethernet: mapped = .ethernet
        case .cellular: mapped = .cellular
        case .other: mapped = .other
        case .offline: mapped = .offline
        case .unknown: mapped = .unknown
        }
        self.init(transport: mapped, ssid: ssid)
    }

    public var isLocalEligible: Bool {
        transport == .wifi || transport == .ethernet
    }
}

/// Per-account dual-server routing configuration (LAN URL alongside primary WAN URL).
public struct ServerRouteConfig: Codable, Equatable, Sendable {
    public var lanURL: String?
    public var allowLocalHTTP: Bool
    public var mode: ServerRouteMode
    public var lanSSIDs: [String]
    public var bypassProxyOnLAN: Bool
    public var attachProxyOnWAN: Bool
    public var probeTimeoutSeconds: TimeInterval

    public var autoSwitch: Bool {
        get { mode == .auto }
        set {
            if newValue { mode = .auto }
            else if mode == .auto { mode = .wan }
        }
    }

    public init(
        lanURL: String? = nil,
        allowLocalHTTP: Bool = false,
        mode: ServerRouteMode = .auto,
        lanSSIDs: [String] = [],
        bypassProxyOnLAN: Bool = true,
        attachProxyOnWAN: Bool = true,
        probeTimeoutSeconds: TimeInterval = 1.5
    ) {
        self.lanURL = lanURL
        self.allowLocalHTTP = allowLocalHTTP
        self.mode = mode
        self.lanSSIDs = Self.normalizeSSIDs(lanSSIDs)
        self.bypassProxyOnLAN = bypassProxyOnLAN
        self.attachProxyOnWAN = attachProxyOnWAN
        self.probeTimeoutSeconds = min(max(probeTimeoutSeconds, 0.25), 10.0)
    }

    public static func normalizeSSIDs(_ items: [String]) -> [String] {
        var seen = Set<String>()
        var result = [String]()
        for raw in items {
            let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmed.isEmpty, trimmed.utf8.count <= 64, seen.insert(trimmed).inserted else { continue }
            result.append(trimmed)
            if result.count == 16 { break }
        }
        return result
    }

    public static func parseSSIDs(_ text: String) -> [String] {
        let parts = text.split(whereSeparator: { $0 == "," || $0 == "\n" }).map(String.init)
        return normalizeSSIDs(parts)
    }

    public static func validateURL(_ raw: String, allowLocalHTTP: Bool = false, clientID: String = "otohari") throws -> URL {
        var input = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        while input.hasSuffix("/") { input.removeLast() }
        guard !input.isEmpty, !input.contains("\\"),
              let parts = URLComponents(string: input),
              let scheme = parts.scheme?.lowercased(),
              scheme == "https" ||
                (allowLocalHTTP && (clientID == "otohari" || clientID == "otohari-tv") && ServerAddress.localHTTP(input)),
              parts.host?.isEmpty == false,
              parts.user == nil, parts.password == nil,
              parts.query == nil, parts.fragment == nil,
              !parts.percentEncodedPath.lowercased().contains("%2f"),
              parts.path.split(separator: "/").allSatisfy({ validID(String($0)) }),
              (1...65535).contains(parts.port ?? (scheme == "http" ? 80 : 443)),
              let url = parts.url
        else { throw DNError.invalidServer }
        return url
    }

    public func validated(clientID: String = "otohari") throws -> ServerRouteConfig {
        var copy = self
        if let raw = lanURL?.trimmingCharacters(in: .whitespacesAndNewlines), !raw.isEmpty {
            let url = try Self.validateURL(raw, allowLocalHTTP: allowLocalHTTP, clientID: clientID)
            copy.lanURL = url.absoluteString
        } else {
            copy.lanURL = nil
        }
        copy.lanSSIDs = Self.normalizeSSIDs(lanSSIDs)
        copy.probeTimeoutSeconds = min(max(probeTimeoutSeconds, 0.25), 10.0)
        return copy
    }
}

/// Observable routing state exposed to Settings UI and diagnostics.
public struct ServerRouteState: Equatable, Sendable {
    public let mode: ServerRouteMode
    public let activeRoute: ServerRouteKind
    public let status: ServerRouteStatus
    public let remoteURL: URL
    public let lanURL: URL?
    public let activeURL: URL
    public let network: ServerRouteNetwork
    public let lanReachable: Bool?
    public let fallbackActive: Bool
    public let usingProxyHeaders: Bool
    public let lastError: String?

    public var badgeTitle: String {
        guard lanURL != nil else { return ServerRouteKind.wan.rawValue }
        switch mode {
        case .lan: return ServerRouteKind.lan.rawValue
        case .wan: return ServerRouteKind.wan.rawValue
        case .auto: return "\(ServerRouteStatus.auto.rawValue) · \(activeRoute.rawValue)"
        }
    }
}

/// Result of an explicit or automatic reachability check.
public struct ServerRouteProbeResult: Equatable, Sendable {
    public let route: ServerRouteKind
    public let url: URL
    public let reachable: Bool
    public let statusCode: Int?
    public let errorMessage: String?
}

/// Thread-safe per-session router shared across every struct copy of `DroppedNeedle.LibrarySession`.
package final class ServerRouteController: @unchecked Sendable {
    private enum LANHealth {
        case unknown
        case reachable
        case unreachable(until: TimeInterval)
    }

    private let lock = NSLock()
    private let remoteURL: URL
    private let clientID: String
    private let token: String
    private let remoteProxy: AccessProxy?
    private let liveEvents: Bool
    private let fetch: (URLRequest, Int) async throws -> Reply
    private let now: () -> TimeInterval
    private let cooldownSeconds: TimeInterval

    private var _config = ServerRouteConfig()
    private var _lanURL: URL?
    private var lanProxy: AccessProxy?
    private var _network = ServerRouteNetwork(transport: .unknown)
    private var health: LANHealth = .unknown
    private var _lastError: String?
    private var observers: [UUID: @Sendable (ServerRouteState) -> Void] = [:]
    private var inFlightProbe: Task<ServerRouteProbeResult, Never>?
    #if canImport(Network)
    private var monitor: NWPathMonitor?
    #endif

    init(
        remoteURL: URL,
        clientID: String,
        token: String,
        proxy: AccessProxy?,
        liveEvents: Bool,
        fetch: @escaping (URLRequest, Int) async throws -> Reply,
        now: @escaping () -> TimeInterval,
        cooldownSeconds: TimeInterval = 30
    ) {
        self.remoteURL = remoteURL
        self.clientID = clientID
        self.token = token
        self.remoteProxy = proxy
        self.liveEvents = liveEvents
        self.fetch = fetch
        self.now = now
        self.cooldownSeconds = cooldownSeconds
    }

    deinit {
        #if canImport(Network)
        monitor?.cancel()
        #endif
    }

    package var config: ServerRouteConfig {
        lock.lock()
        defer { lock.unlock() }
        return _config
    }

    package var state: ServerRouteState {
        lock.lock()
        let snapshot = buildStateLocked(currentTime: now())
        lock.unlock()
        return snapshot
    }

    package var activeBaseURL: URL {
        lock.lock()
        let kind = resolvedRouteKindLocked(currentTime: now())
        let base = kind == .lan ? (_lanURL ?? remoteURL) : remoteURL
        lock.unlock()
        return base
    }

    @discardableResult
    package func observe(_ handler: @escaping @Sendable (ServerRouteState) -> Void) -> UUID {
        let id = UUID()
        lock.lock()
        observers[id] = handler
        let snapshot = buildStateLocked(currentTime: now())
        lock.unlock()
        handler(snapshot)
        return id
    }

    package func removeObserver(_ id: UUID) {
        lock.lock()
        observers.removeValue(forKey: id)
        lock.unlock()
    }

    package func configure(_ next: ServerRouteConfig) throws {
        let clean = try next.validated(clientID: clientID)
        let parsedLAN = clean.lanURL.flatMap(URL.init(string:))
        let newLANProxy: AccessProxy?
        if let parsedLAN, parsedLAN.scheme?.lowercased() == "https", let remoteProxy {
            newLANProxy = try? AccessProxy(base: parsedLAN, id: remoteProxy.record.id, secret: remoteProxy.record.secret)
        } else {
            newLANProxy = nil
        }

        lock.lock()
        let oldConfig = _config
        _config = clean
        _lanURL = parsedLAN
        lanProxy = newLANProxy
        if oldConfig.lanURL != clean.lanURL || oldConfig.lanSSIDs != clean.lanSSIDs || oldConfig.mode != clean.mode ||
            oldConfig.bypassProxyOnLAN != clean.bypassProxyOnLAN || oldConfig.allowLocalHTTP != clean.allowLocalHTTP {
            health = .unknown
            _lastError = nil
            inFlightProbe?.cancel()
            inFlightProbe = nil
        }
        let shouldMonitor = liveEvents && parsedLAN != nil
        let snapshot = buildStateLocked(currentTime: now())
        let list = Array(observers.values)
        lock.unlock()

        updatePathMonitor(active: shouldMonitor)
        for handler in list { handler(snapshot) }
    }

    package func updateNetwork(_ network: ServerRouteNetwork) {
        var shouldWarmProbe = false
        lock.lock()
        guard _network != network else { lock.unlock(); return }
        let wasEligible = isNetworkEligibleForLANLocked(_network)
        _network = network
        let nowEligible = isNetworkEligibleForLANLocked(network)
        if !nowEligible {
            _lastError = nil
            inFlightProbe?.cancel()
            inFlightProbe = nil
        } else if !wasEligible {
            health = .unknown
            _lastError = nil
            shouldWarmProbe = liveEvents && _lanURL != nil && _config.mode == .auto
        }
        let snapshot = buildStateLocked(currentTime: now())
        let list = Array(observers.values)
        lock.unlock()

        for handler in list { handler(snapshot) }
        if shouldWarmProbe {
            Task { _ = await self.probeLANIfNeeded() }
        }
    }

    package func prepareRequest(_ request: URLRequest, schemaProbe: Bool = false) -> URLRequest {
        lock.lock()
        let kind = resolvedRouteKindLocked(currentTime: now())
        let snapshotConfig = _config
        let targetLAN = _lanURL
        let activeLANProxy = lanProxy
        lock.unlock()
        return Self.prepareRequest(
            request,
            for: kind,
            remoteURL: remoteURL,
            lanURL: targetLAN,
            config: snapshotConfig,
            remoteProxy: remoteProxy,
            lanProxy: activeLANProxy,
            schemaProbe: schemaProbe
        )
    }

    package func prepareReplayRequest(_ request: URLRequest) -> URLRequest {
        prepareRequest(request, schemaProbe: false)
    }

    package func execute(
        _ request: URLRequest,
        limit: Int,
        originalFetch: @escaping (URLRequest, Int) async throws -> Reply,
        schemaProbe: Bool = false
    ) async throws -> Reply {
        guard targetsServer(request.url) else {
            return try await originalFetch(request, limit)
        }

        lock.lock()
        let snapshotConfig = _config
        let targetLAN = _lanURL
        let activeLANProxy = lanProxy
        let eligible = isNetworkEligibleForLANLocked(_network)
        let currentHealth = health
        let currentTime = now()
        lock.unlock()

        guard let targetLAN else {
            let call = Self.prepareRequest(request, for: .wan, remoteURL: remoteURL, lanURL: nil,
                                           config: snapshotConfig, remoteProxy: remoteProxy, lanProxy: nil, schemaProbe: schemaProbe)
            return try await originalFetch(call, limit)
        }

        switch snapshotConfig.mode {
        case .wan:
            let call = Self.prepareRequest(request, for: .wan, remoteURL: remoteURL, lanURL: targetLAN,
                                           config: snapshotConfig, remoteProxy: remoteProxy, lanProxy: activeLANProxy, schemaProbe: schemaProbe)
            return try await originalFetch(call, limit)
        case .lan:
            let call = Self.prepareRequest(request, for: .lan, remoteURL: remoteURL, lanURL: targetLAN,
                                           config: snapshotConfig, remoteProxy: remoteProxy, lanProxy: activeLANProxy, schemaProbe: schemaProbe)
            return try await originalFetch(call, limit)
        case .auto:
            guard eligible else {
                let call = Self.prepareRequest(request, for: .wan, remoteURL: remoteURL, lanURL: targetLAN,
                                               config: snapshotConfig, remoteProxy: remoteProxy, lanProxy: activeLANProxy, schemaProbe: schemaProbe)
                return try await originalFetch(call, limit)
            }

            let needsProbe: Bool
            switch currentHealth {
            case .unknown: needsProbe = true
            case .unreachable(let until): needsProbe = currentTime >= until
            case .reachable: needsProbe = false
            }

            if needsProbe {
                _ = await probeLANIfNeeded()
            }

            lock.lock()
            let active = resolvedRouteKindLocked(currentTime: now())
            let latestConfig = _config
            let latestLAN = _lanURL
            let latestLANProxy = lanProxy
            lock.unlock()

            guard active == .lan else {
                let call = Self.prepareRequest(request, for: .wan, remoteURL: remoteURL, lanURL: latestLAN,
                                               config: latestConfig, remoteProxy: remoteProxy, lanProxy: latestLANProxy, schemaProbe: schemaProbe)
                return try await originalFetch(call, limit)
            }

            let lanCall = Self.prepareRequest(request, for: .lan, remoteURL: remoteURL, lanURL: latestLAN,
                                              config: latestConfig, remoteProxy: remoteProxy, lanProxy: latestLANProxy, schemaProbe: schemaProbe)
            do {
                let reply = try await originalFetch(lanCall, limit)
                if (502...504).contains(reply.status) {
                    markLANUnreachable(error: "HTTP \(reply.status)")
                    let wanCall = Self.prepareRequest(request, for: .wan, remoteURL: remoteURL, lanURL: latestLAN,
                                                      config: latestConfig, remoteProxy: remoteProxy, lanProxy: latestLANProxy, schemaProbe: schemaProbe)
                    return try await originalFetch(wanCall, limit)
                }
                return reply
            } catch {
                if error is DNError || error is CancellationError { throw error }
                guard Self.shouldFailoverToWAN(error: error, request: lanCall) else { throw error }
                markLANUnreachable(error: error.localizedDescription)
                let wanCall = Self.prepareRequest(request, for: .wan, remoteURL: remoteURL, lanURL: latestLAN,
                                                  config: latestConfig, remoteProxy: remoteProxy, lanProxy: latestLANProxy, schemaProbe: schemaProbe)
                return try await originalFetch(wanCall, limit)
            }
        }
    }

    @discardableResult
    package func testConnection() async -> ServerRouteProbeResult {
        lock.lock()
        let snapshotConfig = _config
        let targetLAN = _lanURL
        let eligible = isNetworkEligibleForLANLocked(_network)
        lock.unlock()

        if let targetLAN, snapshotConfig.mode == .lan || (snapshotConfig.mode == .auto && eligible) {
            let lanResult = await runProbe(route: .lan, baseURL: targetLAN)
            if lanResult.reachable {
                return lanResult
            }
            if snapshotConfig.mode == .auto {
                let wanResult = await runProbe(route: .wan, baseURL: remoteURL)
                if wanResult.reachable {
                    return ServerRouteProbeResult(
                        route: .wan,
                        url: remoteURL,
                        reachable: true,
                        statusCode: wanResult.statusCode,
                        errorMessage: lanResult.errorMessage.map { "LAN unreachable (\($0)); using WAN." }
                    )
                }
            }
            return lanResult
        }

        return await runProbe(route: .wan, baseURL: remoteURL)
    }

    private func probeLANIfNeeded() async -> ServerRouteProbeResult {
        lock.lock()
        guard let targetLAN = _lanURL else {
            lock.unlock()
            return ServerRouteProbeResult(route: .wan, url: remoteURL, reachable: false, statusCode: nil, errorMessage: nil)
        }
        if let existing = inFlightProbe {
            lock.unlock()
            return await existing.value
        }
        let task = Task<ServerRouteProbeResult, Never> { [weak self] in
            guard let self else {
                return ServerRouteProbeResult(route: .wan, url: targetLAN, reachable: false, statusCode: nil, errorMessage: nil)
            }
            let result = await self.runProbe(route: .lan, baseURL: targetLAN)
            self.clearInFlightProbe()
            return result
        }
        inFlightProbe = task
        lock.unlock()
        return await task.value
    }

    private func clearInFlightProbe() {
        lock.lock()
        inFlightProbe = nil
        lock.unlock()
    }

    private func runProbe(route: ServerRouteKind, baseURL: URL) async -> ServerRouteProbeResult {
        lock.lock()
        let snapshotConfig = _config
        let targetLAN = _lanURL
        let activeLANProxy = lanProxy
        lock.unlock()

        let probeURL = baseURL.appendingPathComponent("api/v3/version")
        var head = URLRequest(url: probeURL, cachePolicy: .reloadIgnoringLocalCacheData)
        head.httpMethod = "HEAD"
        head.timeoutInterval = snapshotConfig.probeTimeoutSeconds
        head.setValue("Bearer " + token, forHTTPHeaderField: "Authorization")
        head = Self.prepareRequest(head, for: route, remoteURL: remoteURL, lanURL: targetLAN,
                                   config: snapshotConfig, remoteProxy: remoteProxy, lanProxy: activeLANProxy)

        do {
            var reply = try await fetch(head, 4096)
            if reply.status == 405 {
                var get = head
                get.httpMethod = "GET"
                reply = try await fetch(get, 4096)
            }
            if (200..<300).contains(reply.status) {
                if route == .lan {
                    markLANReachable()
                }
                return ServerRouteProbeResult(route: route, url: baseURL, reachable: true, statusCode: reply.status, errorMessage: nil)
            }
            let message = "HTTP \(reply.status)"
            if route == .lan {
                markLANUnreachable(error: message)
            }
            return ServerRouteProbeResult(route: route, url: baseURL, reachable: false, statusCode: reply.status, errorMessage: message)
        } catch {
            let message: String
            if case DNError.signedOut = error {
                message = "Authentication rejected on \(route.rawValue)."
            } else {
                message = error.localizedDescription
            }
            if route == .lan {
                markLANUnreachable(error: message)
            }
            return ServerRouteProbeResult(route: route, url: baseURL, reachable: false, statusCode: nil, errorMessage: message)
        }
    }

    private func markLANReachable() {
        lock.lock()
        health = .reachable
        _lastError = nil
        let snapshot = buildStateLocked(currentTime: now())
        let list = Array(observers.values)
        lock.unlock()
        for handler in list { handler(snapshot) }
    }

    private func markLANUnreachable(error: String) {
        lock.lock()
        health = .unreachable(until: now() + cooldownSeconds)
        _lastError = error
        let snapshot = buildStateLocked(currentTime: now())
        let list = Array(observers.values)
        lock.unlock()
        for handler in list { handler(snapshot) }
    }

    private func isNetworkEligibleForLANLocked(_ network: ServerRouteNetwork) -> Bool {
        guard _lanURL != nil else { return false }
        switch network.transport {
        case .cellular, .offline, .other:
            return false
        case .ethernet:
            return true
        case .wifi:
            if _config.lanSSIDs.isEmpty { return true }
            guard let ssid = network.ssid else { return false }
            return _config.lanSSIDs.contains(ssid)
        case .unknown:
            return _config.lanSSIDs.isEmpty
        }
    }

    private func resolvedRouteKindLocked(currentTime: TimeInterval) -> ServerRouteKind {
        guard _lanURL != nil else { return .wan }
        switch _config.mode {
        case .wan:
            return .wan
        case .lan:
            return .lan
        case .auto:
            guard isNetworkEligibleForLANLocked(_network) else { return .wan }
            switch health {
            case .reachable:
                return .lan
            case .unknown, .unreachable:
                return .wan
            }
        }
    }

    private func buildStateLocked(currentTime: TimeInterval) -> ServerRouteState {
        let active = resolvedRouteKindLocked(currentTime: currentTime)
        let activeURL = active == .lan ? (_lanURL ?? remoteURL) : remoteURL
        let status: ServerRouteStatus
        if _lanURL == nil {
            status = .wan
        } else {
            switch _config.mode {
            case .auto: status = .auto
            case .lan: status = .lan
            case .wan: status = .wan
            }
        }

        let lanReachable: Bool?
        switch health {
        case .unknown: lanReachable = nil
        case .reachable: lanReachable = true
        case .unreachable: lanReachable = false
        }

        let eligible = isNetworkEligibleForLANLocked(_network)
        let fallbackActive = _lanURL != nil && _config.mode == .auto && eligible && active == .wan && lanReachable == false

        let usingProxyHeaders: Bool
        switch active {
        case .wan:
            usingProxyHeaders = _config.attachProxyOnWAN && remoteProxy != nil
        case .lan:
            usingProxyHeaders = !_config.bypassProxyOnLAN && lanProxy != nil
        }

        return ServerRouteState(
            mode: _config.mode,
            activeRoute: active,
            status: status,
            remoteURL: remoteURL,
            lanURL: _lanURL,
            activeURL: activeURL,
            network: _network,
            lanReachable: lanReachable,
            fallbackActive: fallbackActive,
            usingProxyHeaders: usingProxyHeaders,
            lastError: _lastError
        )
    }

    private func targetsServer(_ url: URL?) -> Bool {
        guard let url else { return false }
        lock.lock()
        let lan = _lanURL
        lock.unlock()
        return Self.relativeSuffix(of: url, matching: remoteURL) != nil ||
            (lan.flatMap { Self.relativeSuffix(of: url, matching: $0) } != nil)
    }

    private static func relativeSuffix(of url: URL, matching base: URL) -> String? {
        let urlString = url.absoluteString
        let baseString = base.absoluteString
        if urlString == baseString { return "" }
        if urlString.hasPrefix(baseString + "/") || urlString.hasPrefix(baseString + "?") {
            return String(urlString.dropFirst(baseString.count))
        }
        return nil
    }

    private static func prepareRequest(
        _ request: URLRequest,
        for route: ServerRouteKind,
        remoteURL: URL,
        lanURL: URL?,
        config: ServerRouteConfig,
        remoteProxy: AccessProxy?,
        lanProxy: AccessProxy?,
        schemaProbe: Bool = false
    ) -> URLRequest {
        guard let url = request.url else { return request }
        let suffix = relativeSuffix(of: url, matching: remoteURL) ?? lanURL.flatMap { relativeSuffix(of: url, matching: $0) }
        guard let suffix else { return request }

        var out = request
        let targetBase = route == .lan ? (lanURL ?? remoteURL) : remoteURL
        if let rewritten = URL(string: targetBase.absoluteString + suffix) {
            out.url = rewritten
        }

        out.setValue(nil, forHTTPHeaderField: "CF-Access-Client-Id")
        out.setValue(nil, forHTTPHeaderField: "CF-Access-Client-Secret")

        switch route {
        case .wan:
            if config.attachProxyOnWAN, let remoteProxy {
                out = remoteProxy.attach(out, schemaProbe: schemaProbe)
            }
        case .lan:
            if !config.bypassProxyOnLAN, let lanProxy {
                out = lanProxy.attach(out, schemaProbe: schemaProbe)
            }
        }
        return out
    }

    private static func shouldFailoverToWAN(error: Error, request: URLRequest) -> Bool {
        guard let urlError = error as? URLError else { return false }
        let isPlaybackStop = request.url?.path.hasSuffix("/api/v3/playback/stop") == true
        switch urlError.code {
        case .cannotConnectToHost, .cannotFindHost, .dnsLookupFailed, .notConnectedToInternet,
             .internationalRoamingOff, .callIsActive, .dataNotAllowed:
            return true
        case .timedOut, .networkConnectionLost, .secureConnectionFailed, .serverCertificateUntrusted,
             .serverCertificateHasBadDate, .serverCertificateHasUnknownRoot, .serverCertificateNotYetValid:
            // Preserve DroppedNeedle's invariant: never retry an ambiguous playback/stop.
            return !isPlaybackStop
        default:
            return false
        }
    }

    private func updatePathMonitor(active: Bool) {
        #if canImport(Network)
        lock.lock()
        let existing = monitor
        if !active {
            monitor = nil
            lock.unlock()
            existing?.cancel()
            return
        }
        guard existing == nil else { lock.unlock(); return }
        let created = NWPathMonitor()
        monitor = created
        lock.unlock()

        created.pathUpdateHandler = { [weak self] path in
            let transport: ServerRouteNetwork.Transport
            if path.status != .satisfied {
                transport = .offline
            } else if path.usesInterfaceType(.cellular) {
                transport = .cellular
            } else if path.usesInterfaceType(.wifi) {
                transport = .wifi
            } else if path.usesInterfaceType(.wiredEthernet) {
                transport = .ethernet
            } else {
                transport = .other
            }
            self?.updateNetwork(ServerRouteNetwork(transport: transport))
        }
        created.start(queue: DispatchQueue(label: "app.otohari.server-route"))
        #endif
    }
}
