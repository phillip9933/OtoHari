import Foundation

public struct ListenerProfile: Sendable {
    public let key: String
    public let offline: Bool
}

/// Never substitute cached profile data for a server rejection, invalid response or cancellation.
public func resolveProfile(fetch: () async throws -> String, cached: () -> String?) async throws -> ListenerProfile {
    do { return ListenerProfile(key: try await fetch(), offline: false) }
    catch let error as URLError {
        guard [.notConnectedToInternet, .cannotFindHost, .cannotConnectToHost, .dnsLookupFailed,
               .networkConnectionLost, .timedOut].contains(error.code),
              let key = cached(), key.hasPrefix("pins.v1."), key.utf8.count == 72,
              key.dropFirst(8).allSatisfy({ $0.isHexDigit && !$0.isUppercase }) else { throw error }
        return ListenerProfile(key: key, offline: true)
    }
}
