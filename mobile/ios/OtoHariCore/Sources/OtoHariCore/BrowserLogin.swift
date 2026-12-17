import Foundation

/// Only the system browser gets the URL. The verifier and state live for one invocation.
struct BrowserLogin {
    let address: URL
    private let verifier: String
    private let state: String
    private let redirect = "app.droppedneedle.mobile://connect"

    init(server: URL, client: String, name: String, sha256: (Data) -> Data) throws {
        func encoded(_ data: Data) -> String {
            data.base64EncodedString().replacingOccurrences(of: "+", with: "-")
                .replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
        }
        func nonce() -> String { encoded(Data((0..<32).map { _ in UInt8.random(in: .min ... .max) })) }
        verifier = nonce()
        state = nonce()
        let challenge = encoded(sha256(Data(verifier.utf8)))
        guard challenge.utf8.count == 43,
              var parts = URLComponents(url: server.appendingPathComponent("connect"), resolvingAgainstBaseURL: false)
        else { throw DNError.invalidResponse }
        parts.queryItems = [
            .init(name: "response_type", value: "code"), .init(name: "client_id", value: client),
            .init(name: "redirect_uri", value: redirect), .init(name: "state", value: state),
            .init(name: "code_challenge_method", value: "S256"), .init(name: "code_challenge", value: challenge),
            .init(name: "name", value: name)
        ]
        parts.percentEncodedQuery = parts.percentEncodedQuery?.replacingOccurrences(of: "+", with: "%2B")
        guard let url = parts.url else { throw DNError.invalidServer }
        address = url
    }

    func exchange(_ callback: URL) throws -> [String: String] {
        let raw = callback.absoluteString
        guard raw.utf8.count <= 2048, raw.hasPrefix(redirect + "?") else { throw DNError.invalidResponse }
        let fields = raw.dropFirst(redirect.count + 1).split(separator: "&", omittingEmptySubsequences: false)
        let expected = "state=" + state
        guard fields.count == 2, fields.contains(where: { $0 == expected }),
              let other = fields.first(where: { $0 != expected }) else { throw DNError.invalidResponse }
        if other == "error=access_denied" { throw DNError.denied }
        let code = other.dropFirst(5)
        guard other.hasPrefix("code="), code.utf8.count == 43,
              code.utf8.allSatisfy({ (48...57).contains($0) || (65...90).contains($0) ||
                  (97...122).contains($0) || $0 == 45 || $0 == 95 }) else { throw DNError.invalidResponse }
        return ["grant_type": "authorization_code", "redirect_uri": redirect,
                "code_verifier": verifier, "code": String(code)]
    }
}
