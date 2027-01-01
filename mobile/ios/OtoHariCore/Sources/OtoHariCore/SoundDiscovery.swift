import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

public struct SoundAlbum: Sendable {
    public let pin: Pin
    public let match: Int?
    public let tags: [String]
}

public struct ClockMix: Sendable {
    public let name: String
    public let current: Bool
    public let tracks: [Track]
}

public struct ListeningClock: Sendable {
    public let hours: [Int]
    public let mixes: [ClockMix]
    public let reason: InterfaceLabel?
}

public struct SonicRoute: Sendable {
    public let tracks: [Track]
    public let smoothness: [Int?]
    public let weakest: Int?
}

public struct SoundPoint: Sendable {
    public let album: String
    public let x, y: Double
    public let tag: Int
}

public struct SoundRegion: Sendable {
    public let label: String
    public let x, y: Double
}

public struct AlbumMap: Sendable {
    public let points: [SoundPoint]
    public let regions: [SoundRegion]

    public func nearby(x: Double, y: Double) -> [String] {
        var best = [(distance: Double, album: String)]()
        for point in points {
            let dx = point.x - x, dy = point.y - y
            let score = dx * dx + dy * dy
            if best.count == 12 && best[11].distance <= score { continue }
            let index = best.firstIndex { $0.distance > score } ?? best.count
            best.insert((score, point.album), at: index)
            if best.count > 12 { best.removeLast() }
        }
        return best.map { $0.album }
    }
}

private func soundAlbums(_ doc: Row) -> [SoundAlbum] {
    var seen = Set<String>()
    return doc.rows("albums").compactMap { row in
        guard let id = row.local("album_id"), !row.text("title").isEmpty, soundBool(row["playable"]),
              ["yours", "on_server"].contains(row.text("place")), seen.insert(id).inserted else { return nil }
        let tags = row["top_tags"] as? [String] ?? []
        return SoundAlbum(pin: Pin(.album, id, row.text("title"), row.text("artist_name")),
                          match: requestCount(row["match_pct"]).flatMap { $0 <= 100 ? $0 : nil },
                          tags: Array(tags.prefix(3)))
    }
}

private func playableRows(_ doc: Row) -> [Track] {
    var seen = Set<String>()
    return doc.rows("tracks").compactMap(playableSoundTrack).filter { seen.insert($0.id).inserted }
}

private func coordinate(_ value: Any?) throws -> Double {
    guard let v = requestCount(value), v <= 65535 else { throw DNError.invalidResponse }
    return Double(v) / 65535
}

private func mapSelection(_ ids: [String]) throws -> Row {
    guard (1...20).contains(ids.count), ids.allSatisfy(validID), Set(ids).count == ids.count else {
        throw DNError.invalidResponse
    }
    return ["album_ids": ids]
}

public extension DroppedNeedle.LibrarySession {
    func albumsByEar(_ id: String, place: AlbumPlace? = nil) async throws -> [SoundAlbum] {
        guard !offlineOnly, validID(id) else { throw DNError.denied }
        let view = place == .server && libraryAccess?.restricted == false ? "server" : "mine"
        let doc = try await read("library/albums/" + id + "/similar-by-ear",
                                 query: [URLQueryItem(name: "view", value: view), URLQueryItem(name: "limit", value: "6")])
        guard doc.local("album_id") == id else { throw DNError.invalidResponse }
        return Array(soundAlbums(doc).filter { $0.pin.key != id }.prefix(6))
    }

    func listeningClock() async throws -> ListeningClock {
        guard !offlineOnly else { throw DNError.denied }
        let doc = try await read("sound/clock", query: [URLQueryItem(name: "tz", value: TimeZone.current.identifier)])
        guard let bins = doc["hourly_plays"] as? [Any], bins.count == 24,
              let rows = doc["mixes"] as? [Row], !doc.text("current_slot").isEmpty else { throw DNError.invalidResponse }
        let hours = bins.compactMap(requestCount)
        guard hours.count == 24 else { throw DNError.invalidResponse }
        let mixes = rows.compactMap { row -> ClockMix? in
            let tracks = playableRows(row)
            guard !tracks.isEmpty, !row.text("name").isEmpty else { return nil }
            return ClockMix(name: row.text("name"), current: row.text("slot") == doc.text("current_slot"), tracks: tracks)
        }
        let reason: InterfaceLabel?
        switch doc.row("status").text("state") {
        case "collecting": reason = .earCollect
        case "steady": reason = .earSteady
        default: reason = nil
        }
        return ListeningClock(hours: hours, mixes: mixes.sorted { $0.current && !$1.current }, reason: reason)
    }

    private func soundPost(_ path: String, _ body: Row) async throws -> Row {
        guard !offlineOnly else { throw DNError.denied }
        var call = request("sound/" + path)
        call.httpMethod = "POST"
        call.setValue("application/json", forHTTPHeaderField: "Content-Type")
        call.httpBody = try JSONSerialization.data(withJSONObject: body.merging(["view": "mine"]) { _, new in new })
        try Task.checkCancellation()
        let reply = try await client.fetch(call, 8_388_608)
        guard reply.status == 200, let doc = try JSONSerialization.jsonObject(with: reply.data) as? Row else {
            throw SoundUnavailable.noData
        }
        return doc
    }

    func sonicJourney(from: String, to: String, steps: Int) async throws -> SonicRoute {
        guard validID(from), validID(to), from != to, (3...30).contains(steps) else { throw DNError.invalidResponse }
        let doc = try await soundPost("journey", ["from_track_id": from, "to_track_id": to, "steps": steps])
        guard let rows = doc["steps"] as? [Row], (2...30).contains(rows.count) else { throw SoundUnavailable.noData }
        let tracks = rows.compactMap(playableSoundTrack)
        guard tracks.first?.id == from, tracks.last?.id == to, Set(tracks.map { $0.id }).count == rows.count else {
            throw SoundUnavailable.noData
        }
        let scores = rows.indices.map { index -> Int? in
            guard index > 0, let value = requestCount(rows[index]["smoothness_pct"]), value <= 100 else { return nil }
            return value
        }
        let weakest = requestCount(doc["weakest_hop_index"]).flatMap { (1..<tracks.count).contains($0) ? $0 : nil }
        return SonicRoute(tracks: tracks, smoothness: scores, weakest: weakest)
    }

    func albumMap() async throws -> AlbumMap {
        guard !offlineOnly else { throw DNError.denied }
        let doc = try await read("sound/map", query: [URLQueryItem(name: "view", value: "mine")])
        guard let ids = doc["album_ids"] as? [String], ids.count <= 100_000,
              let xs = doc["xs"] as? [Any], let ys = doc["ys"] as? [Any], let tags = doc["primary_tags"] as? [Any],
              xs.count == ids.count, ys.count == ids.count, tags.count == ids.count else { throw DNError.invalidResponse }
        var seen = Set<String>()
        let points = try ids.indices.map { i -> SoundPoint in
            if i.isMultiple(of: 512) { try Task.checkCancellation() }
            guard validID(ids[i]), seen.insert(ids[i]).inserted, let tag = requestCount(tags[i]), tag <= 255 else {
                throw DNError.invalidResponse
            }
            return try SoundPoint(album: ids[i], x: coordinate(xs[i]), y: coordinate(ys[i]), tag: tag)
        }
        let regions = try doc.rows("regions").prefix(32).map {
            try SoundRegion(label: $0.text("label"), x: coordinate($0["x"]), y: coordinate($0["y"]))
        }
        return AlbumMap(points: points, regions: regions)
    }

    // Resolve the neighbourhood outside the view's main actor, including very large libraries.
    func inspectAlbums(on map: AlbumMap, x: Double, y: Double) async throws -> [SoundAlbum] {
        try Task.checkCancellation()
        let nearest = map.nearby(x: x, y: y)
        try Task.checkCancellation()
        return try await inspectAlbums(nearest)
    }

    func inspectAlbums(_ ids: [String]) async throws -> [SoundAlbum] {
        let doc = try await soundPost("map/inspect", mapSelection(ids))
        let albums = soundAlbums(doc)
        return ids.compactMap { id in albums.first { $0.pin.key == id } }
    }

    func mapTracks(_ ids: [String]) async throws -> [Track] {
        var body = try mapSelection(ids)
        body["shuffle"] = true
        body["limit"] = 100
        let doc = try await soundPost("map/tracks", body)
        return Array(playableRows(doc).filter { ids.contains($0.albumId) }.prefix(100))
    }
}
