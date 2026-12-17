import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

public enum AlbumFlameSetting: String, CaseIterable, Sendable {
    case off, standouts, all
    public var title: String {
        switch self {
        case .off: return "Off"
        case .standouts: return "Album standouts"
        case .all: return "All flames"
        }
    }
}

private let appearancePath = "me/appearance"

private extension Reply {
    func flameSetting() throws -> AlbumFlameSetting? {
        struct Appearance: Decodable { let trackPopularityFlames: String? }
        guard status == 200 else { throw DNError.invalidResponse }
        return try decode(Appearance.self).trackPopularityFlames.flatMap(AlbumFlameSetting.init(rawValue:))
    }
}

public extension DroppedNeedle.LibrarySession {
    func albumFlameSetting() async throws -> AlbumFlameSetting? {
        let reply = try await client.fetch(request(appearancePath), 65536)
        if [404, 405, 501].contains(reply.status) { return nil }
        return try reply.flameSetting()
    }

    func saveAlbumFlameSetting(_ original: AlbumFlameSetting, next: AlbumFlameSetting) async throws {
        guard original != next else { return }
        guard try await albumFlameSetting() == original else { throw AnswerChanged() }
        try Task.checkCancellation()
        var call = request(appearancePath)
        call.httpMethod = "PUT"
        call.setValue("application/json", forHTTPHeaderField: "Content-Type")
        call.httpBody = try JSONEncoder().encode(["track_popularity_flames": next.rawValue])
        let reply = try await client.fetch(call, 65536)
        if [409, 412].contains(reply.status) { throw AnswerChanged() }
        guard try reply.flameSetting() == next else { throw DNError.invalidResponse }
    }
}
