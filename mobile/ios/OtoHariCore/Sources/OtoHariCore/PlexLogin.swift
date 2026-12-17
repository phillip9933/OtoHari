import Foundation

public enum PlexProblem: Error, LocalizedError {
    case unavailable, invalid, expired, denied, limited
    public var errorDescription: String? {
        switch self {
        case .unavailable: return "Plex sign-in is unavailable. Check your server."
        case .invalid: return "Couldn’t verify the Plex sign-in response."
        case .expired: return "Plex sign-in timed out. Start again."
        case .denied: return "Plex sign-in was declined or expired."
        case .limited: return "Too many attempts. Try again later."
        }
    }
}

private struct PlexStart: Decodable {
    let pinId: Int64
    let pinSecret, authorizeUrl: String

    // Match the entire DN v3 URL, including the fragment. Never allow extra
    // parameters, return targets or a private poll secret in the external link.
    var valid: Bool {
        let page = #"\Ahttps://app\.plex\.tv/auth#\?clientID=[a-zA-Z0-9._~-]{1,128}&code=[a-zA-Z0-9._~-]{1,128}&context%5Bdevice%5D%5Bproduct%5D=DroppedNeedle\z"#
        return pinId > 0 && pinSecret.range(of: #"\A[A-Za-z0-9_-]{32,128}={0,2}\z"#, options: .regularExpression) != nil &&
            authorizeUrl.range(of: page, options: .regularExpression) != nil &&
            !authorizeUrl.contains(pinSecret.trimmingCharacters(in: CharacterSet(charactersIn: "=")))
    }
}

private struct PlexClaim: Encodable {
    let pin_id: Int64
    let pin_secret: String
    let transport = "bearer"
}

private struct PlexResult: Decodable {
    struct User: Decodable { let id: String }
    let completed: Bool
    let user: User?
    let token: String?
}

private extension Reply {
    func plexBody<T: Decodable>(_ type: T.Type) throws -> T {
        switch status {
        case 200:
            guard let value = try? decode(type) else { throw PlexProblem.invalid }
            return value
        case 401, 403: throw PlexProblem.denied
        case 429: throw PlexProblem.limited
        default: throw PlexProblem.unavailable
        }
    }
}

/// Only DN receives the PIN proof. A cancelled or expired attempt cannot publish a session.
func plexLogin(address: String, now: () -> TimeInterval, wait: (UInt64) async throws -> Void,
               show: @MainActor (Approval) -> Void, post: (Data?) async throws -> Reply) async throws -> String {
    let start = try await post(nil).plexBody(PlexStart.self)
    try Task.checkCancellation()
    guard start.valid else { throw PlexProblem.invalid }
    let claim = try JSONEncoder().encode(PlexClaim(pin_id: start.pinId, pin_secret: start.pinSecret))
    let deadline = now() + 300
    await show(Approval(code: "", address: address, qr: start.authorizeUrl))
    var interval: UInt64 = 3
    while now() < deadline {
        try await wait(min(interval, UInt64(max(1, (deadline - now()).rounded(.up)))))
        try Task.checkCancellation()
        guard now() < deadline else { break }
        let response = try await post(claim)
        try Task.checkCancellation()
        guard now() < deadline else { break }
        if response.status == 429 {
            interval = min(30, interval + 5)
            continue
        }
        let result = try response.plexBody(PlexResult.self)
        guard result.completed else {
            guard result.token == nil, result.user == nil else { throw PlexProblem.invalid }
            continue
        }
        guard let user = result.user, !user.id.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              let token = result.token, token != start.pinSecret, (1...8192).contains(token.utf8.count),
              token.utf8.allSatisfy({ (33...126).contains($0) }) else { throw PlexProblem.invalid }
        return token
    }
    throw PlexProblem.expired
}
