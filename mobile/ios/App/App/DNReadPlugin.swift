import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
#if canImport(Capacitor)
import Capacitor
#endif

enum DNReadKind: String {
    case artwork, preview, search, json, auth
    case providerPreview = "provider-preview"
    var isJSON: Bool { self == .search || self == .json || self == .auth }
    var limit: Int {
        switch self {
        case .auth: return 256 * 1024
        case .preview, .providerPreview: return 2 * 1024 * 1024
        case .artwork, .search, .json: return 8 * 1024 * 1024
        }
    }
    var accept: String {
        switch self {
        case .artwork: return "image/*"
        case .preview, .providerPreview: return "audio/*, application/octet-stream"
        case .search, .json, .auth: return "application/json"
        }
    }
    static func jsonMIME(_ mime: String) -> Bool {
        mime.range(of: #"^application/(json|[\w.+-]+\+json)$"#, options: .regularExpression) != nil
    }
    func accepts(_ mime: String) -> Bool {
        switch self {
        case .artwork: return ["image/jpeg", "image/png", "image/webp", "image/avif", "image/gif"].contains(mime)
        case .preview, .providerPreview: return mime.hasPrefix("audio/") || ["application/octet-stream", "application/ogg", "application/flac"].contains(mime)
        case .search, .json, .auth: return Self.jsonMIME(mime)
        }
    }
}

// Each ephemeral session delivers its delegate calls serially. Bytes are checked before appending.
final class DNReadTransfer: NSObject, URLSessionDataDelegate, @unchecked Sendable {
    let kind: DNReadKind
    private var buffer = Data()
    private var status = 0, limit = 0
    private var mime = "", readBody = false, accepted = false
    typealias Reply = (Int, String, String?)
    typealias Body = (status: Int, mime: String, data: Data?)
    private let completion: (Body?) -> Void
    private let budget: Int
    private let allowed: () -> Bool

    private init(kind: DNReadKind, budget: Int, allowed: @escaping () -> Bool, receive: @escaping (Body?) -> Void) {
        self.kind = kind
        self.budget = min(budget, kind.limit)
        self.allowed = allowed
        self.completion = receive
    }

    convenience init(kind: DNReadKind, completion: @escaping (Reply?) -> Void) {
        self.init(kind: kind, budget: kind.limit, allowed: { true }) { body in
            guard let body else { completion(nil); return }
            let text = !(200...299).contains(body.status) || kind.isJSON
            let data = body.data.flatMap { text ? String(data: $0, encoding: .utf8) : $0.base64EncodedString() }
            completion((body.status, body.mime, data))
        }
    }

    // Deliver at most one bounded reply. Cancelling the waiting task also stops the network read.
    static func companion(_ request: URLRequest, configuration: URLSessionConfiguration, kind: DNReadKind,
                          budget: Int, allowed: @escaping () -> Bool) async -> Body? {
        guard !Task.isCancelled, allowed(), budget > 0 else { return nil }
        let (replies, receiver) = AsyncStream<Body>.makeStream()
        let delegate = DNReadTransfer(kind: kind, budget: budget, allowed: allowed) { body in
            if let body { receiver.yield(body) }
            receiver.finish()
        }
        let session = URLSession(configuration: configuration, delegate: delegate, delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        session.dataTask(with: request).resume()
        for await body in replies { return Task.isCancelled ? nil : body }
        return nil
    }
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) { completionHandler(nil) }
    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive response: URLResponse,
                    completionHandler: @escaping (URLSession.ResponseDisposition) -> Void) {
        guard let http = response as? HTTPURLResponse else { completionHandler(.cancel); return }
        status = http.statusCode
        mime = http.mimeType?.lowercased() ?? ""
        let ok = (200...299).contains(status)
        let noBody = (kind == .artwork && status == 202) || (kind.isJSON && status == 204)
        readBody = !noBody && (ok && !kind.isJSON || DNReadKind.jsonMIME(mime))
        limit = ok ? budget : min(budget, 32768)
        let validStatus = kind == .providerPreview ? status == 200 || status == 206 : status == (kind == .preview ? 206 : 200)
        guard noBody || !ok || kind.isJSON || (validStatus && kind.accepts(mime)),
              !readBody || response.expectedContentLength <= Int64(limit) else { completionHandler(.cancel); return }
        accepted = true
        completionHandler(readBody ? .allow : .cancel)
    }
    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        guard accepted, readBody else { return }
        guard allowed(), data.count <= limit - buffer.count else { accepted = false; dataTask.cancel(); return }
        buffer.append(data)
    }
    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        guard accepted, error == nil || !readBody else { completion(nil); return }
        completion((status, mime, readBody ? buffer : nil))
    }
}

#if canImport(Capacitor)
@objc(DNReadPlugin)
public final class DNReadPlugin: CAPPlugin, CAPBridgedPlugin {
    public let identifier = "DNReadPlugin"
    public let jsName = "DNRead"
    public let pluginMethods: [CAPPluginMethod] = [
        CAPPluginMethod(name: "read", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "cancel", returnType: CAPPluginReturnPromise)
    ]
    private let lock = NSLock()
    private var active: [UUID: URLSessionDataTask] = [:]

    @objc func read(_ call: CAPPluginCall) {
        guard let id = UUID(uuidString: call.getString("id") ?? ""), let kind = DNReadKind(rawValue: call.getString("kind") ?? ""),
              let token = call.getString("token"), token.utf8.allSatisfy({ (33...126).contains($0) }),
              let base = URLComponents(string: call.getString("server") ?? ""), let host = base.host?.lowercased(),
              let url = URLComponents(string: call.getString("url") ?? ""), let endpoint = url.url,
              ["https", "http"].contains(base.scheme ?? ""),
              base.user == nil, base.password == nil, base.query == nil, base.fragment == nil,
              url.scheme == base.scheme, url.host?.lowercased() == host, url.port == base.port,
              url.user == nil, url.password == nil, url.fragment == nil else { call.reject("Invalid DroppedNeedle read."); return }
        let prefix = base.percentEncodedPath.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        let api = (prefix.isEmpty ? "" : "/" + prefix) + "/api/v3/"
        let provider = kind == .providerPreview
        let publicHost = host.hasSuffix(".dzcdn.net") || host.hasSuffix(".mzstatic.com") ||
            host == "audio-ssl.itunes.apple.com"
        guard provider ? (base.scheme == "https" && (url.port ?? 443) == 443 && publicHost && token.isEmpty)
                       : url.percentEncodedPath.hasPrefix(api),
              url.percentEncodedPath.split(separator: "/").allSatisfy({ part in
                guard let decoded = part.removingPercentEncoding else { return false }
                return decoded != ".." && decoded != "." && !decoded.contains("/") && !decoded.contains("\\")
              }) else { call.reject("Invalid DroppedNeedle read."); return }
        var request = URLRequest(url: endpoint)
        request.httpShouldHandleCookies = false
        let method = call.getString("method") ?? "GET"
        let body = call.getString("body")
        let contentType = call.getString("contentType") ?? "application/json"
        let operation = String(url.percentEncodedPath.dropFirst(api.count))
        let form = kind == .auth && base.scheme == "https" && url.query == nil && token.isEmpty &&
            ["auth/app-connect/device", "auth/app-connect/token"].contains(operation) &&
            method == "POST" && contentType == "application/x-www-form-urlencoded" &&
            body.map { !$0.isEmpty && $0.utf8.count <= 4096 } == true
        guard ["GET", "POST", "PUT", "PATCH", "DELETE"].contains(method),
              method != "GET" || body == nil,
              kind.isJSON || ((provider || !token.isEmpty) && method == "GET"),
              contentType == "application/json" || form else {
            call.reject("Invalid DroppedNeedle read."); return
        }
        request.httpMethod = method
        if let body {
            request.httpBody = Data(body.utf8)
            request.setValue(contentType, forHTTPHeaderField: "Content-Type")
        }
        if !token.isEmpty { request.setValue("Bearer " + token, forHTTPHeaderField: "Authorization") }
        request.setValue(kind.accept, forHTTPHeaderField: "Accept")
        if kind == .preview { request.setValue("bytes=0-2097151", forHTTPHeaderField: "Range") }
        let config = URLSessionConfiguration.ephemeral
        config.urlCache = nil
        config.httpCookieStorage = nil
        config.urlCredentialStorage = nil
        config.timeoutIntervalForResource = 30
        let transfer = DNReadTransfer(kind: kind) { [weak self] reply in
            if let self { self.lock.lock(); self.active.removeValue(forKey: id); self.lock.unlock() }
            guard let (status, type, data) = reply else { call.reject("Could not finish the DroppedNeedle request."); return }
            var result: [String: Any] = ["status": status, "type": type]
            result["data"] = data
            call.resolve(result)
        }
        lock.lock()
        guard active[id] == nil else { lock.unlock(); call.reject("Duplicate read."); return }
        let session = URLSession(configuration: config, delegate: transfer, delegateQueue: nil)
        let task = session.dataTask(with: request)
        active[id] = task
        lock.unlock()
        task.resume()
        session.finishTasksAndInvalidate()
    }

    @objc func cancel(_ call: CAPPluginCall) {
        if let id = UUID(uuidString: call.getString("id") ?? "") {
            lock.lock(); let task = active[id]; lock.unlock(); task?.cancel()
        }
        call.resolve()
    }
    deinit { for task in active.values { task.cancel() } }
}
#endif
