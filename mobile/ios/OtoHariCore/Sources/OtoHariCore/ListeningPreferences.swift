import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

public enum PlayVisibility: String, Codable, CaseIterable, Sendable {
    case offline, hidden = "track_hidden", full
    public var title: String {
        switch self {
        case .offline: return "Show me as offline"
        case .hidden: return "Show that I’m listening"
        case .full: return "Show track and artist"
        }
    }
}

public enum DiscoverySource: String, Codable, CaseIterable, Sendable {
    case listenBrainz = "listenbrainz", lastFM = "lastfm"
    public var title: String { self == .listenBrainz ? "ListenBrainz" : "Last.fm" }
}

public enum ListeningOption: String, CaseIterable, Sendable {
    case lastFM = "scrobble_to_lastfm"
    case listenBrainz = "scrobble_to_listenbrainz"
    case navidrome = "navidrome_handles_external_scrobbles"
    case year = "year_review_include_listens"
    case mix = "auto_request_personal_mix"

    public var title: String {
        switch self {
        case .lastFM: return "Scrobble to Last.fm"
        case .listenBrainz: return "Scrobble to ListenBrainz"
        case .navidrome: return "Let Navidrome forward its own scrobbles"
        case .year: return "Include imported ListenBrainz listens in Your Year"
        case .mix: return "Automatically request my personal mix"
        }
    }
}

private let sourceKey = "primary_music_source"
private let visibilityKey = "now_playing_visibility"
private let listeningPath = "me/scrobble-preferences"

/// Missing values are unsupported, never implicit consent or an editable false.
public struct ListeningPreferences: Equatable, Decodable, Sendable {
    public var source: DiscoverySource?
    public var visibility: PlayVisibility?
    public var flags: [ListeningOption: Bool]
    public let approval: String?
    public let customScrobbling: Bool?

    public init(from decoder: Decoder) throws {
        let row = try decoder.container(keyedBy: Key.self)
        source = try? row.decode(DiscoverySource.self, forKey: Key(sourceKey))
        visibility = try? row.decode(PlayVisibility.self, forKey: Key(visibilityKey))
        customScrobbling = try? row.decode(Bool.self, forKey: Key("scrobble_to_servers"))
        flags = [:]
        for option in ListeningOption.allCases {
            flags[option] = try? row.decode(Bool.self, forKey: Key(option.rawValue))
        }
        let state = try? row.decode(String.self, forKey: Key("auto_request_state"))
        approval = state.flatMap { ["pending", "approved", "rejected", "revoked"].contains($0) ? $0 : nil }
    }

    private struct Key: CodingKey {
        let stringValue: String
        var intValue: Int? { nil }
        init(_ name: String) { stringValue = name }
        init?(stringValue: String) { self.init(stringValue) }
        init?(intValue: Int) { return nil }
    }

    fileprivate func patch(_ draft: Self) throws -> Data {
        guard flags.keys == draft.flags.keys, (visibility == nil) == (draft.visibility == nil),
              (source == nil) == (draft.source == nil), approval == draft.approval else { throw DNError.invalidResponse }
        var body = Row()
        if source != draft.source { body[sourceKey] = draft.source?.rawValue }
        if visibility != draft.visibility { body[visibilityKey] = draft.visibility?.rawValue }
        for (key, value) in draft.flags where flags[key] != value { body[key.rawValue] = value }
        return try JSONSerialization.data(withJSONObject: body)
    }

    fileprivate static func read(_ reply: Reply) throws -> Self? {
        guard reply.status == 200 else { throw DNError.invalidResponse }
        let value = try JSONDecoder().decode(Self.self, from: reply.data)
        return value.customScrobbling == nil && value.source == nil && value.visibility == nil && value.flags.isEmpty ? nil : value
    }
}

public extension DroppedNeedle.LibrarySession {
    func listeningPreferences() async throws -> ListeningPreferences? {
        let reply = try await client.fetch(request(listeningPath), 65536)
        if [404, 405, 501].contains(reply.status) { return nil }
        return try ListeningPreferences.read(reply)
    }

    func saveListeningPreferences(_ original: ListeningPreferences, draft: ListeningPreferences) async throws {
        guard original != draft else { return }
        var call = request(listeningPath)
        call.httpMethod = "PUT"
        call.setValue("application/json", forHTTPHeaderField: "Content-Type")
        call.httpBody = try original.patch(draft)
        guard let current = try await listeningPreferences(), current.source == original.source,
              current.flags == original.flags, current.visibility == original.visibility,
              current.approval == original.approval else { throw AnswerChanged() }
        try Task.checkCancellation()
        let reply = try await client.fetch(call, 65536)
        if [409, 412].contains(reply.status) { throw AnswerChanged() }
        // Auto-request approval may change as a result of the save.
        guard let saved = try ListeningPreferences.read(reply), saved.visibility == draft.visibility,
              saved.flags == draft.flags, saved.source == draft.source else { throw DNError.invalidResponse }
    }

    func refreshPersonalMix() async throws -> PersonalMixRefresh {
        var call = request("requests/personal-mix/refresh")
        call.httpMethod = "POST"
        let reply = try await client.fetch(call, 65536)
        switch reply.status {
        case 400: return .unlinked
        case 404, 405, 501: return .unsupported
        case 200:
            struct Refresh: Decodable { let status: String }
            switch try reply.decode(Refresh.self).status {
            case "started": return .started
            case "already_running": return .running
            default: throw DNError.invalidResponse
            }
        default: throw DNError.invalidResponse
        }
    }
}

public enum PersonalMixRefresh: String, Sendable {
    case started = "Refreshing your personal mix in the background."
    case running = "A mix refresh is already running."
    case unlinked = "Connect ListenBrainz in DroppedNeedle to refresh your personal mix."
    case unsupported = "This server doesn’t support personal mix refresh."
}
