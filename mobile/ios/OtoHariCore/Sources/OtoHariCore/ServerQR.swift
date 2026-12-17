import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

public enum ServerQR {
    /// Read configuration only. A device grant, token or redirect is never a server address.
    public static func address(_ text: String) -> String? {
        guard (9...1024).contains(text.utf8.count),
              text.utf8.allSatisfy({ (33...126).contains($0) }),
              !text.contains(where: { "\\%@".contains($0) }),
              let parts = URLComponents(string: text),
              !parts.percentEncodedPath.contains("%"),
              let authority = text.split(separator: "/", omittingEmptySubsequences: true).dropFirst().first,
              !authority.hasSuffix(":"), (1...65535).contains(parts.port ?? 443),
              let client = try? DroppedNeedle(address: text, clientID: "otohari"),
              !client.serverAddress.hasSuffix("/connect/device") else { return nil }
        return client.serverAddress
    }

    public static func approval(_ text: String, page: URL) -> URL? {
        let prefix = page.absoluteString + "#code="
        guard text.hasPrefix(prefix) else { return nil }
        let code = String(text.dropFirst(prefix.count))
        guard code.range(of: #"\A[A-Z2-9]{3}-?[A-Z2-9]{3}\z"#, options: .regularExpression) != nil else { return nil }
        return URL(string: prefix + code)
    }
}

public enum DeviceConsentError: Error {
    case changed, throttled
}

public struct DeviceConsent {
    fileprivate let scope: UUID
    fileprivate let requestID: String
    public let code, app: String
    public let name: String?
    public let replaces, atLimit: Bool
}

public extension DroppedNeedle.LibrarySession {
    var serverQRAddress: String? { ServerQR.address(client.serverAddress) }

    private func consentCall(_ endpoint: String, _ fields: [String: Any]) async throws -> Reply {
        guard !offlineOnly else { throw DNError.unsupported }
        var call = request("auth/app-connect/device/" + endpoint)
        call.httpMethod = "POST"
        call.setValue("application/json", forHTTPHeaderField: "Content-Type")
        call.httpBody = try JSONSerialization.data(withJSONObject: fields)
        try Task.checkCancellation()
        let reply = try await client.fetch(call, 65536)
        switch reply.status {
        case 401: throw DNError.signedOut
        case 404: throw DNError.expired
        case 409: throw DeviceConsentError.changed
        case 429: throw DeviceConsentError.throttled
        default: return reply
        }
    }

    /// A nil result means DN requires approval in the browser. Never forward the bearer token.
    func reviewDevice(_ scan: String) async throws -> DeviceConsent? {
        guard let address = serverQRAddress, let page = URL(string: address + "/connect/device"),
              let url = ServerQR.approval(scan, page: page), let fragment = url.fragment else {
            throw DNError.invalidResponse
        }
        let code = String(fragment.dropFirst("code=".count))
        let reply = try await consentCall("request", ["user_code": code])
        if reply.status == 403 { return nil }
        struct Review: Decodable {
            let requestId, userCode, clientName: String
            let deviceName: String?
            let replacesExisting, atLimit: Bool
        }
        guard reply.status == 200 else { throw DNError.invalidResponse }
        let result = try reply.decode(Review.self)
        guard !result.requestId.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              !result.clientName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              result.userCode.filter({ $0 != "-" }) == code.filter({ $0 != "-" }),
              ServerQR.approval(page.absoluteString + "#code=" + result.userCode, page: page) != nil
        else { throw DNError.invalidResponse }
        return DeviceConsent(scope: sessionScope, requestID: result.requestId, code: result.userCode,
                             app: result.clientName, name: result.deviceName,
                             replaces: result.replacesExisting, atLimit: result.atLimit)
    }

    func decideDevice(_ review: DeviceConsent, approve: Bool) async throws {
        guard review.scope == sessionScope, !approve || !review.atLimit else { throw DNError.denied }
        let reply = try await consentCall("decision", [
            "user_code": review.code, "request_id": review.requestID, "approved": approve
        ])
        guard reply.status == 204 else { throw DNError.invalidResponse }
    }
}
