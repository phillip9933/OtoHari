import Foundation
import CoreFoundation

public func queueInsertion(size: Int, current: Int, playNext: Bool) -> Int? {
    guard current >= 0, current < size else { return nil }
    return playNext ? current + 1 : size
}

private struct Ratings: Decodable { let tracks: [String: Int] }
private struct Preference: Decodable {
    let kind, itemId: String
    let rating: Int?
    let favorited: Bool?
}

public extension DroppedNeedle.LibrarySession {
    internal func feedback(_ path: String, _ body: Row, for track: String? = nil, limit: Int = 65536) async throws -> Reply {
        if let track, !validID(track) { throw DNError.invalidResponse }
        var call = request(path + (track.map { "/track/" + $0 } ?? ""))
        call.httpMethod = track == nil ? "POST" : "PUT"
        call.setValue("application/json", forHTTPHeaderField: "Content-Type")
        call.httpBody = try JSONSerialization.data(withJSONObject: body)
        let reply = try await client.fetch(call, limit)
        if track != nil, (400...499).contains(reply.status), ![401, 408, 425, 429].contains(reply.status) {
            throw FeedbackRejected()
        }
        guard reply.status == 200 else { throw DNError.invalidResponse }
        return reply
    }

    func rating(_ track: Track) async throws -> Int {
        try await ratings([track])[track.id] ?? 0
    }

    func ratings(_ tracks: [Track]) async throws -> [String: Int] {
        let ids = tracks.map { $0.id }
        guard ids.allSatisfy(validID) else { throw DNError.invalidResponse }
        var result = [String: Int]()
        for offset in stride(from: 0, to: ids.count, by: 1000) {
            try Task.checkCancellation()
            let batch = Array(ids[offset...].prefix(1000))
            let reply = try await feedback("ratings/lookup", ["track_ids": batch])
            // Track IDs are opaque. Never apply keyDecodingStrategy to them.
            let rows = try JSONDecoder().decode(Ratings.self, from: reply.data).tracks
            for id in batch {
                let value = rows[id] ?? 0
                guard (0...5).contains(value) else { throw DNError.invalidResponse }
                result[id] = value
            }
        }
        return result
    }

    func rate(_ track: Track, stars: Int) async throws -> Int { try await rate(track.id, stars: stars) }
    private func rate(_ track: String, stars: Int) async throws -> Int {
        guard (0...5).contains(stars) else { throw DNError.invalidResponse }
        let result = try await feedback("ratings", ["rating": stars], for: track).decode(Preference.self)
        guard result.kind == "track", validID(result.itemId), let value = result.rating, (0...5).contains(value)
        else { throw DNError.invalidResponse }
        return value
    }

    // An unmatched row or an older server without the flag means unknown, never false.
    internal func trackDetails(_ track: Track, constrainAlbum: Bool = true, recoverMetadata: Bool = false) async throws -> Row? {
        guard validID(track.id) else { throw DNError.invalidResponse }
        var query = [URLQueryItem(name: "limit", value: "40")]
        if constrainAlbum, !track.albumId.isEmpty {
            guard validID(track.albumId) else { throw DNError.invalidResponse }
            query.append(.init(name: "album_id", value: track.albumId))
        }
        let title = track.title.trimmingCharacters(in: .whitespacesAndNewlines)
        if !title.isEmpty { query.append(.init(name: "q", value: String(title.prefix(96)))) }
        guard query.count > 1 else { return nil }
        // Imported playlist titles and album IDs may be stale. Relax only one
        // constraint per fallback and always require one exact file ID.
        var queries = [query]
        if recoverMetadata && query.count == 3 {
            queries.append(query.filter { $0.name != "q" })
            queries.append(query.filter { $0.name != "album_id" })
        }
        // Shared playlist tracks can be playable outside the personal library.
        let scope = libraryAccess == nil ? [] : [URLQueryItem(name: "view", value: AlbumView.server.rawValue)]
        for terms in queries {
            try Task.checkCancellation()
            let page = try await read("library/tracks", query: terms + scope)
            guard let rows = page["items"] as? [Row], rows.count <= 40 else { throw DNError.invalidResponse }
            let matches = rows.filter { $0["id"] as? String == track.id }
            if !matches.isEmpty { return matches.count == 1 ? matches.first : nil }
        }
        return nil
    }

    func favoriteStatus(_ track: Track) async throws -> Bool? {
        guard let row = try await trackDetails(track, recoverMetadata: true), let raw = row["favorite"] as? NSNumber,
              CFGetTypeID(raw) == CFBooleanGetTypeID() else { return nil }
        return raw.boolValue
    }

    func favorite(_ track: Track, enabled: Bool) async throws -> Bool { try await favorite(track.id, enabled: enabled) }

    func sendEdit(_ edit: SongEdit) async throws -> Bool {
        do {
            switch edit.field {
            case .favorite: return try await favorite(edit.id, enabled: edit.value == 1) == (edit.value == 1)
            case .rating: return try await rate(edit.id, stars: edit.value) == edit.value
            }
        } catch is FeedbackRejected { return false }
    }

    private func favorite(_ track: String, enabled: Bool) async throws -> Bool {
        let result = try await feedback("favorites", ["favorited": enabled], for: track).decode(Preference.self)
        guard result.kind == "track", validID(result.itemId), let value = result.favorited
        else { throw DNError.invalidResponse }
        return value
    }
}

public struct LyricLine: Codable, Sendable, Equatable {
    public let text: String
    public let start: Double?
    // Optional so older downloaded lyric sheets remain decodable.
    var end: Double?
    package var words: [LyricPhrase]?

    private static func time(_ value: Any?) -> Double? {
        guard let number = value as? NSNumber, CFGetTypeID(number) != CFBooleanGetTypeID(),
              (0...86400).contains(number.doubleValue) else { return nil }
        return number.doubleValue
    }

    // A malformed cue must not replace the original text. DN joins parts
    // with a space, and each part has its own (possibly overlapping) clock.
    private static func timedWords(_ line: Row, text: String) -> [LyricPhrase]? {
        let parts = line.rows("cue_lines")
        guard !parts.isEmpty else { return nil }
        var result = [LyricPhrase]()
        for part in parts {
            let words = part.rows("words")
            guard !words.isEmpty else { return nil }
            if !result.isEmpty { result.append(LyricPhrase(text: " ", start: nil, end: nil)) }
            var previous = 0.0
            var content = ""
            for word in words {
                guard let chunk = word["text"] as? String,
                      let start = time(word["start_seconds"]), let end = time(word["end_seconds"]),
                      start >= previous, end >= start else { return nil }
                previous = end
                content.append(chunk)
                result.append(LyricPhrase(text: chunk, start: start, end: end))
            }
            guard content == part.text("text") else { return nil }
        }
        return result.map(\.text).joined() == text ? result : nil
    }

    public static func decoded(_ bytes: Data) throws -> [LyricLine] {
        guard let data = try JSONSerialization.jsonObject(with: bytes) as? Row else { throw DNError.invalidResponse }
        let lines = data.rows("lines").compactMap { line -> LyricLine? in
            let text = line.text("text")
            guard !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
            let words = timedWords(line, text: text)
            let start = time(line["start_seconds"]) ?? words?.first?.start
            let end = time(line["end_seconds"]).flatMap { $0 > (start ?? .infinity) ? $0 : nil }
            return LyricLine(text: text, start: start, end: end, words: words)
        }
        return lines.isEmpty ? data.text("text").split(whereSeparator: \.isNewline).map {
            LyricLine(text: String($0), start: nil)
        } : lines
    }
}

public extension DroppedNeedle.LibrarySession {
    func lyrics(_ track: Track, refresh: Bool = false, cache: Bool = true) async throws -> [LyricLine] {
        guard validID(track.id) else { throw DNError.invalidResponse }
        let path = "library/tracks/" + track.id + "/lyrics"
        func fetch() async throws -> Reply {
            var call = request(path)
            if refresh { call.setValue("no-cache", forHTTPHeaderField: "Cache-Control") }
            let result = try await client.fetch(call, 8_388_608)
            // Only a 404 means missing. A malformed refresh must not replace saved lyrics.
            if refresh, result.status == 200, try LyricLine.decoded(result.data).isEmpty {
                throw DNError.invalidResponse
            }
            return result
        }
        let reply: Reply
        if cache {
            // Recheck pre-word-timing responses once online, keeping the old offline fallback.
            reply = try await viewed(.lyrics, path, refresh: refresh, version: 1, fetch: fetch)
        } else { reply = try await fetch() }
        if reply.status == 404 { return [] }
        guard reply.status == 200 else { throw DNError.invalidResponse }
        return try LyricLine.decoded(reply.data)
    }
}

/// Never reorder the played prefix, including the current occurrence.
public func movingUpcoming(_ tracks: [Track], current: Int, from: Int, to: Int) -> [Track]? {
    guard tracks.indices.contains(current), from != to, from > current, to > current,
          tracks.indices.contains(from), tracks.indices.contains(to) else { return nil }
    var result = tracks
    let song = result.remove(at: from)
    result.insert(song, at: to)
    return result
}
