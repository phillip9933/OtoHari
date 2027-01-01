import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

// Only explicit catalog dates qualify. Never infer a release from an artwork caption or a year.
extension Dictionary where Key == String, Value == Any {
    var catalogDate: String? {
        let first = text("first_release_date")
        return first.isEmpty ? self["release_date"] as? String : first
    }
}

func releaseDate(_ value: String?, future: Bool = false) -> String? {
    guard let value, value.utf8.count == 10 || (future && value.utf8.count == 7) else { return nil }
    let day = value.utf8.count == 7 ? value + "-01" : value
    let format = ISO8601DateFormatter()
    format.formatOptions = [.withFullDate]
    format.timeZone = TimeZone(secondsFromGMT: 0)
    guard let date = format.date(from: day), format.string(from: date) == day,
          !future || date > Date() else { return nil }
    return value
}

public enum PickAction: String, CaseIterable, Sendable {
    case request, known = "know_it", notNow = "not_now", artist = "not_artist", pass = "no"

    public var title: InterfaceLabel {
        switch self {
        case .request: return .pickRequest
        case .known: return .pickKnowIt
        case .notNow: return .pickNotNow
        case .artist: return .pickNotArtist
        case .pass: return .pickPass
        }
    }
    public var label: String { AppLanguage.en[title] }
}

private extension WeeklyTab {
    var origin: String? {
        switch self {
        case .week: return "weekly_set"
        case .further: return "dig_further"
        case .later: return "later"
        case .past, .kept: return nil
        }
    }
}

public extension WeeklyAlbum {
    func actions(_ tab: WeeklyTab) -> [PickAction] {
        guard tab.origin != nil, group != nil else { return [] }
        return PickAction.allCases.filter {
            switch $0 {
            case .request: return requestable && local == nil && ["open", "later"].contains(state)
            case .artist: return artistID != nil
            default: return true
            }
        }
    }
}

public struct AnswerChanged: Error {}

public struct DiscoverAnswer: Decodable, Equatable, Sendable {
    public let target, artistName, releaseName: String
    let targetMbid, kind, artistMbid: String
    public let releaseGroupMbid: String
    let expiresAt: Int64?
    let createdAt: Int64
    // Only the endpoint used to read the answer determines its undo route.
    private enum CodingKeys: String, CodingKey {
        case target, artistName, releaseName, targetMbid, kind, artistMbid, releaseGroupMbid, expiresAt, createdAt
    }
    private(set) var legacy = false
    public var title: String {
        let name = target == "artist" ? artistName : releaseName
        return name.isEmpty ? targetMbid : name
    }
    public var label: String? { label(.en) }
    public func label(_ language: AppLanguage) -> String? {
        guard ["album", "artist"].contains(target), let action = PickAction(rawValue: kind), action != .request else { return nil }
        return language[action.title]
    }
}

struct DiscoverLedger {
    let items: [DiscoverAnswer]
    let legacy: Bool
}

extension DroppedNeedle.LibrarySession {
    func feedbackLedger(allowLegacy: Bool) async throws -> DiscoverLedger {
        struct Feed: Decodable { let items: [DiscoverAnswer] }
        struct Ignored: Decodable {
            struct Album: Decodable {
                let releaseGroupMbid, artistMbid, artistName, releaseName: String
                let ignoredAt: Int64
            }
            let items: [Album]
        }
        let reply = try await client.fetch(request("discover/feedback"), 8_388_608)
        if reply.status == 200 { return DiscoverLedger(items: try reply.decode(Feed.self).items, legacy: false) }
        // Only an unsupported read can select the older API. Never retry a write against another route.
        guard allowLegacy, [404, 405].contains(reply.status) else { throw DNError.invalidResponse }
        let old = try await client.fetch(request("discover/queue/ignored"), 8_388_608)
        guard old.status == 200 else { throw DNError.invalidResponse }
        let items = try old.decode(Ignored.self).items.map { item -> DiscoverAnswer in
            guard let group = UUID(uuidString: item.releaseGroupMbid)?.uuidString.lowercased() else { throw DNError.invalidResponse }
            return DiscoverAnswer(target: "album", artistName: item.artistName, releaseName: item.releaseName,
                                  targetMbid: group, kind: "no", artistMbid: item.artistMbid, releaseGroupMbid: group,
                                  expiresAt: nil, createdAt: item.ignoredAt, legacy: true)
        }
        return DiscoverLedger(items: items, legacy: true)
    }
}

public extension DroppedNeedle.LibrarySession {
    func discoverAnswers() async throws -> [DiscoverAnswer] {
        try await feedbackLedger(allowLegacy: false).items
    }

    func undoAnswer(_ answer: DiscoverAnswer) async throws {
        guard answer.label != nil, UUID(uuidString: answer.targetMbid) != nil else { throw DNError.invalidResponse }
        let matches = try await feedbackLedger(allowLegacy: answer.legacy).items.filter { $0.target == answer.target && $0.targetMbid.lowercased() == answer.targetMbid.lowercased() }
        guard matches == [answer] else { throw AnswerChanged() }
        let path = answer.legacy ? "discover/queue/ignored/" : "discover/feedback/" + answer.target + "/"
        var call = request(path + answer.targetMbid)
        call.httpMethod = "DELETE"
        try Task.checkCancellation()
        guard try await client.fetch(call, 65536).status == 204 else { throw DNError.invalidResponse }
    }

    func decide(_ album: WeeklyAlbum, tab: WeeklyTab, action: PickAction) async throws -> String {
        guard album.actions(tab).contains(action), let group = album.group, let origin = tab.origin else { throw DNError.denied }
        var body = ["made_from": origin]
        body["artist_mbid"] = album.artistID
        if action == .request {
            body["musicbrainz_id"] = group
            body["artist"] = album.artist
            body["album"] = album.title
            return try await submitAlbum(group, body, date: album.releaseDate)
        }
        let answers = try await discoverAnswers()
        return try await saveFeedback(group, artistID: album.artistID, artist: album.artist, title: album.title,
                                      origin: origin, action: action, existing: answers)
    }
}

extension DroppedNeedle.LibrarySession {
    func sendFeedback(_ path: String, payload: [String: String]) async throws -> Reply {
        var call = request(path)
        call.httpMethod = "POST"
        call.setValue("application/json", forHTTPHeaderField: "Content-Type")
        call.httpBody = try JSONSerialization.data(withJSONObject: payload)
        try Task.checkCancellation()
        return try await client.fetch(call, 65536)
    }

    func saveFeedback(_ group: String, artistID: String?, artist: String, title: String, origin: String,
                      action: PickAction, existing: [DiscoverAnswer]) async throws -> String {
        var body = ["made_from": origin]
        body["artist_mbid"] = artistID
        let target = action == .artist ? "artist" : "album"
        guard let id = action == .artist ? artistID : group else { throw DNError.denied }
        // DN replaces earlier answers. Never silently overwrite feedback from the web.
        if existing.contains(where: { $0.target == target && $0.targetMbid.lowercased() == id }) {
            throw AnswerChanged()
        }
        body["release_group_mbid"] = group
        body["artist_name"] = artist
        body["release_name"] = title
        body["kind"] = action.rawValue
        let reply = try await sendFeedback("discover/feedback", payload: body)
        guard reply.status == 200 else { throw DNError.invalidResponse }
        let result = try reply.decode(DiscoverAnswer.self)
        guard result.target == target, result.targetMbid.lowercased() == id, result.kind == action.rawValue else {
            throw DNError.invalidResponse
        }
        return "Answer saved"
    }
}

public extension DroppedNeedle.LibrarySession {
    func requestAlbum(_ item: CatalogItem, edition: AlbumEdition?) async throws -> String {
        guard let group = item.group, UUID(uuidString: group) != nil, item.kind == .album,
              item.requestable, !item.requested, !item.artist.isEmpty, !item.title.isEmpty else { throw DNError.denied }
        if let edition {
            let current = try await albumEditions(item)
            guard !current.contains(where: { $0.owned }), current.contains(edition) else { throw DNError.denied }
        }
        var body = ["musicbrainz_id": group, "album": item.title, "artist": item.artist]
        body["release_mbid"] = edition?.release
        return try await submitAlbum(group, body, date: edition?.releaseDate ?? item.releaseDate)
    }

    private func submitAlbum(_ group: String, _ fields: [String: String], date: String?) async throws -> String {
        struct Intake: Decodable { let success: Bool; let musicbrainzId, status: String; let place, scheduledFor: String? }
        var body = fields
        if let future = releaseDate(date, future: true), await supportsDN36() { body["release_date"] = future }
        var call = request("requests/albums")
        call.httpMethod = "POST"
        call.setValue("application/json", forHTTPHeaderField: "Content-Type")
        call.httpBody = try JSONSerialization.data(withJSONObject: body)
        try Task.checkCancellation()
        let reply = try await client.fetch(call, 65536)
        guard reply.status == 202 else { throw DNError.invalidResponse }
        let result = try reply.decode(Intake.self)
        guard result.success, UUID(uuidString: result.musicbrainzId) == UUID(uuidString: group) else { throw DNError.invalidResponse }
        switch result.status {
        case "awaiting_approval": return "Awaiting approval"
        case "imported": return AlbumPlace(rawValue: result.place ?? "")?.receipt("Imported") ?? "Imported"
        case "queued", "pending": return releaseDate(result.scheduledFor).map { "Scheduled for \($0)" } ?? "Requested"
        case "downloading": return "Requested"
        default: throw DNError.invalidResponse
        }
    }
}
