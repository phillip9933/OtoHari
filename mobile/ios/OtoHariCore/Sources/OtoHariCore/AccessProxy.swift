import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// Apply only to requests built by DN sign-in, the authenticated API and offline replay.
struct AccessProxy: Sendable, CustomStringConvertible {
    struct Record: Codable, Sendable, CustomStringConvertible {
        let id, secret: String
        var description: String { "Proxy credentials" }
    }

    private let host: String
    private let port: Int
    private let prefix, schema: String
    let record: Record
    var description: String { "Access proxy" }

    init(base: URL, id: String, secret: String) throws {
        guard let parts = URLComponents(url: base, resolvingAgainstBaseURL: false),
              parts.scheme?.lowercased() == "https", let host = parts.host, !host.isEmpty,
              parts.user == nil, parts.password == nil, parts.query == nil, parts.fragment == nil,
              Self.safe(parts.percentEncodedPath),
              (1...256).contains(id.utf8.count), (1...512).contains(secret.utf8.count),
              id.utf8.allSatisfy({ (33...126).contains($0) }),
              secret.utf8.allSatisfy({ (33...126).contains($0) }) else { throw DNError.invalidResponse }
        self.host = host.lowercased()
        port = parts.port ?? 443
        let path = parts.percentEncodedPath
        let root = path.hasSuffix("/") ? String(path.dropLast()) : path
        prefix = root + "/api/v3/"
        schema = root + "/openapi.json"
        record = Record(id: id, secret: secret)
    }

    private static func safe(_ path: String) -> Bool {
        !path.split(separator: "/").contains { $0 == "." || $0 == ".." } &&
            path.range(of: "%(2e|2f|5c|25)", options: [.regularExpression, .caseInsensitive]) == nil
    }

    func attach(_ request: URLRequest, schemaProbe: Bool = false) -> URLRequest {
        guard let url = request.url, let parts = URLComponents(url: url, resolvingAgainstBaseURL: false),
              parts.scheme?.lowercased() == "https", parts.host?.lowercased() == host,
              (parts.port ?? 443) == port, parts.user == nil, parts.password == nil, parts.fragment == nil,
              Self.safe(parts.percentEncodedPath) else { return request }
        if schemaProbe {
            guard request.httpMethod == "GET", parts.query == nil, parts.percentEncodedPath == schema else { return request }
        } else if !parts.percentEncodedPath.hasPrefix(prefix) { return request }
        var call = request
        call.setValue(record.id, forHTTPHeaderField: "CF-Access-Client-Id")
        call.setValue(record.secret, forHTTPHeaderField: "CF-Access-Client-Secret")
        return call
    }
}
