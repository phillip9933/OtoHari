import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

public enum SetDay: String, CaseIterable, Codable, Sendable {
    case monday, tuesday, wednesday, thursday, friday, saturday, sunday
}

public enum PickDepth: String, CaseIterable, Codable, Sendable {
    case familiar = "home_ground", balanced = "next_door", adventurous = "far_out"
    public var label: String { rawValue.replacingOccurrences(of: "_", with: " ").capitalized }
    public var explanation: String {
        switch self {
        case .familiar: return "Lean toward familiar, more widely played artists."
        case .balanced: return "Balance familiar sounds and new artists."
        case .adventurous: return "Explore artists fewer people play."
        }
    }
}

public struct DiscoverPreferences: Codable, Equatable, Sendable {
    public var day: SetDay
    public var depth: PickDepth
    public var playlists: Bool
    private enum CodingKeys: String, CodingKey {
        case day = "set_day", depth, playlists = "app_playlists"
    }

    fileprivate static func read(_ reply: Reply) throws -> Self? {
        guard reply.status == 200, let row = try JSONSerialization.jsonObject(with: reply.data) as? Row
        else { throw DNError.invalidResponse }
        guard Set(row.keys) == ["set_day", "depth", "app_playlists"] else { return nil }
        return try? JSONDecoder().decode(Self.self, from: reply.data)
    }
}

public extension DroppedNeedle.LibrarySession {
    func discoverPreferences() async throws -> DiscoverPreferences? {
        let reply = try await client.fetch(request("discover/prefs"), 65536)
        if [404, 405, 501].contains(reply.status) { return nil }
        return try DiscoverPreferences.read(reply)
    }

    func saveDiscoverPreferences(_ original: DiscoverPreferences, draft: DiscoverPreferences) async throws {
        if draft == original { return }
        guard try await discoverPreferences() == original else { throw AnswerChanged() }
        var call = request("discover/prefs")
        call.httpMethod = "PUT"
        call.setValue("application/json", forHTTPHeaderField: "Content-Type")
        call.httpBody = try JSONEncoder().encode(draft)
        try Task.checkCancellation()
        let reply = try await client.fetch(call, 65536)
        guard try DiscoverPreferences.read(reply) == draft else { throw DNError.invalidResponse }
    }
}
