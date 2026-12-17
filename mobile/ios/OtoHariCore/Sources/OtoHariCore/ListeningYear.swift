import Foundation
import CoreFoundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// Match DN's seasonal Home ticket. Library still offers every available year.
public func homeTicketYear(year: Int, month: Int, day: Int) -> Int? {
    if month == 12 { return year }
    return month == 1 && day <= 15 ? year - 1 : nil
}

public struct YearSummary: Equatable, Sendable {
    public let year, plays: Int
    public let state: String
    public var available: Bool { state != "too_few_plays" }
    public var partial: Bool { state == "in_progress" }
    public var label: String { !available ? "Too few plays" : partial ? "So far" : "Complete" }
}

public struct YearRank: Sendable {
    public let title, artist: String
    public let plays: Int
    public let track: Track?
    public let pin: Pin?
    public let minutes: Int?
    public var cover: String? { track?.albumId ?? (pin?.kind == .album ? pin?.key : nil) }
}

public struct ListeningMonth: Sendable {
    public let name: String
    public let plays: Int
    public let artist: String?
    public let partial: Bool
}

public struct YearMetric: Sendable {
    public let label: String
    public let first, second: Int?
    public var difference: Int? {
        guard let first, let second else { return nil }
        return first - second
    }
    init(_ label: String, _ first: Int?, _ second: Int?) {
        self.label = label
        self.first = first
        self.second = second
    }
}

public struct ListeningYear: Sendable {
    public let summary: YearSummary
    public let zone: String
    public let through: String?
    public let minutes: Int?
    public let unknown, artists, days: Int
    public let songs, streak: Int?
    public let streakDates, firstSong, busiestDay, busiestMonth: String?
    public let imports: Bool
    public let topSongs: [YearRank]
    public fileprivate(set) var topArtists: [YearRank]
    public let albums: [YearRank]
    public fileprivate(set) var genres: [YearRank]
    public let estimatedGenres: Bool
    public let months: [ListeningMonth]
    public let newCount: Int?
    public let discoveries: [YearRank]
    public let firstDiscovery: String?

    public var tracks: [Track] {
        guard summary.available else { return [] }
        var seen = Set<String>()
        return topSongs.compactMap(\.track).filter { seen.insert($0.id).inserted }
    }

    public func compare(_ other: ListeningYear) -> [YearMetric] {
        var rows = [YearMetric("Song plays", summary.plays, other.summary.plays)]
        guard summary.available, other.summary.available else { return rows }
        rows.append(YearMetric("Estimated minutes", minutes, other.minutes))
        rows.append(YearMetric("Artists", artists, other.artists))
        rows.append(YearMetric("Listening days", days, other.days))
        rows.append(YearMetric("Longest streak", streak, other.streak))
        let complete = Array(zip(months, other.months).prefix { !$0.0.partial && !$0.1.partial })
        if complete.count < 12, let last = complete.last {
            rows.append(YearMetric("Plays through " + last.0.name,
                complete.reduce(0) { $0 + $1.0.plays }, complete.reduce(0) { $0 + $1.1.plays }))
        }
        return rows
    }
}

private func countOf(_ raw: Any?) -> Int? {
    guard let n = raw as? NSNumber, CFGetTypeID(n) != CFBooleanGetTypeID(),
          let value = Int(exactly: n.doubleValue), (0...9007199254740991).contains(value) else { return nil }
    return value
}
private let monthNames = ["January", "February", "March", "April", "May", "June",
                         "July", "August", "September", "October", "November", "December"]

private extension Dictionary where Key == String, Value == Any {
    func label(_ key: String) -> String {
        String(((self[key] as? String) ?? "").trimmingCharacters(in: .whitespacesAndNewlines).prefix(512))
    }
    func recapID(_ key: String) -> String? {
        guard let id = self[key] as? String, validID(id), id.utf16.count <= 256,
              id.rangeOfCharacter(from: .whitespacesAndNewlines.union(.controlCharacters)
                .union(CharacterSet(charactersIn: "?#"))) == nil else { return nil }
        return id
    }
    var summary: YearSummary? {
        guard let year = countOf(self["year"]), (1...9999).contains(year),
              let plays = countOf(self["plays"]), ["complete", "in_progress", "too_few_plays"].contains(label("state"))
        else { return nil }
        return YearSummary(year: year, plays: plays, state: label("state"))
    }
    func date(_ key: String, _ year: Int) -> String? {
        let value = label(key)
        guard value.range(of: #"^[0-9]{4}-[0-9]{2}-[0-9]{2}$"#, options: .regularExpression) != nil,
              Int(value.prefix(4)) == year, let month = Int(value.dropFirst(5).prefix(2)),
              (1...12).contains(month), let day = Int(value.suffix(2)) else { return nil }
        let leap = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)
        let limit = month == 2 ? (leap ? 29 : 28) : ([4, 6, 9, 11].contains(month) ? 30 : 31)
        return (1...limit).contains(day) ? value : nil
    }
    func ranking(_ key: String, _ kind: Pin.Kind) -> [YearRank] {
        let rows = self[key] as? [Any] ?? []
        return rows.prefix(kind == .genre ? 5 : 10).compactMap { item in
            guard let row = item as? Row, let plays = countOf(row["plays"]), !row.label("name").isEmpty else { return nil }
            let title = row.label("name"), artist = row.label("artist_name"), id = row.recapID("id")
            let local = row["copy"] == nil || row["copy"] is NSNull || row["copy"] as? String == "plays"
            let track = kind == .track && local ? id.map {
                Track(id: $0, title: title, artistName: artist, albumId: row.recapID("album_id") ?? "", albumTitle: row.label("album_name"))
            } : nil
            let pin = kind == .album || kind == .artist ? id.map { Pin(kind, $0, title, artist) } : nil
            return YearRank(title: title, artist: artist, plays: plays, track: track, pin: pin,
                            minutes: countOf(row["listened_ms"]).map { ($0 + 30000) / 60000 })
        }
    }
}

public extension DroppedNeedle.LibrarySession {
    func listeningYears(zone: String = TimeZone.current.identifier) async throws -> [YearSummary]? {
        let call = request("me/year-in-review", query: [.init(name: "zone", value: zone)])
        let reply = try await client.fetch(call, 8_388_608)
        if [404, 405, 501].contains(reply.status) { return nil }
        guard reply.status == 200, let data = try JSONSerialization.jsonObject(with: reply.data) as? Row,
              let years = data["years"] as? [Any] else { throw DNError.invalidResponse }
        var seen = Set<Int>()
        let valid = years.compactMap { ($0 as? Row)?.summary }.filter { seen.insert($0.year).inserted }
        return Array(valid.sorted { $0.year > $1.year }.prefix(50))
    }

    func listeningYear(_ year: Int, zone: String = TimeZone.current.identifier) async throws -> ListeningYear {
        guard (1...9999).contains(year) else { throw DNError.invalidResponse }
        let data = try await read("me/year-in-review/\(year)", query: [.init(name: "zone", value: zone)])
        guard let summary = data.summary, summary.year == year, let ms = countOf(data["listened_ms"]),
              let unknown = countOf(data["plays_without_length"]), let artists = countOf(data["artists"]),
              let days = countOf(data["days_played"]) else { throw DNError.invalidResponse }
        let end = data.date("last_day", year)
        let cutoff = summary.partial ? (end.flatMap { Int($0.dropFirst(5).prefix(2)) } ?? 0) : 12
        let counts = data["months"] as? [Any] ?? []
        let leaders = data["month_artists"] as? [Any] ?? []
        var months = [ListeningMonth]()
        if summary.available && counts.count == 12 {
            for i in 0..<cutoff {
                guard let n = countOf(counts[i]) else { months = []; break }
                let artist = leaders.count == 12 ? (leaders[i] as? Row)?.label("name") : nil
                months.append(ListeningMonth(name: monthNames[i], plays: n, artist: artist,
                                             partial: summary.partial && i + 1 == cutoff))
            }
        }
        let streak = data["longest_streak"] as? Row
        let dates: String? = streak.flatMap {
            guard let from = $0.date("first_day", year), let to = $0.date("last_day", year) else { return nil }
            return from + " – " + to
        }
        let first = (data["first_play"] as? Row).map {
            [$0.label("song"), $0.label("artist")].filter { !$0.isEmpty }.joined(separator: " · ")
        }
        let peak: String? = (data["busiest_day"] as? Row).flatMap {
            guard let date = $0.date("date", year), let n = countOf($0["plays"]) else { return nil }
            return "\(date) · \(n) plays"
        }
        let best: String? = (data["busiest_month"] as? Row).flatMap {
            guard let m = countOf($0["month"]), (1...12).contains(m), let n = countOf($0["plays"]) else { return nil }
            return "\(monthNames[m - 1]) · \(n) plays"
        }
        let new = data["new_artists"] as? Row
        let discovery: String? = (new?["first"] as? Row).flatMap {
            guard let name = ($0["artist"] as? Row)?.label("name"), !name.isEmpty, let date = $0.date("date", year)
            else { return nil }
            return name + " · " + date
        }
        let streakDays = countOf(streak?["days"])
        return ListeningYear(summary: summary, zone: data.label("zone"), through: end,
            minutes: summary.plays > 0 && unknown >= summary.plays ? nil : (ms + 30000) / 60000,
            unknown: unknown, artists: artists, days: days, songs: countOf(data["songs"]),
            streak: streakDays == 0 ? nil : streakDays, streakDates: dates, firstSong: first,
            busiestDay: peak, busiestMonth: best, imports: (data["includes_listens"] as? Bool) == true,
            topSongs: data.ranking("top_songs", .track), topArtists: data.ranking("top_artists", .artist),
            albums: data.ranking("top_albums", .album), genres: data.ranking("top_genres", .genre),
            estimatedGenres: data["top_genres"] == nil, months: months, newCount: countOf(new?["count"]),
            discoveries: new?.ranking("artists", .artist) ?? [], firstDiscovery: discovery)
    }
}

public extension DroppedNeedle.LibrarySession {
    /// Estimate only for old servers, and only from exact file and album matches.
    func yearEstimates(_ review: ListeningYear) async throws -> ListeningYear {
        guard review.estimatedGenres, review.summary.available else { return review }
        var tags = [String: YearRank](), seconds = [String: Double]()
        for track in review.tracks where !track.albumId.isEmpty {
            try Task.checkCancellation()
            let match: Row?
            do { match = try await trackDetails(track) }
            catch DNError.signedOut { throw DNError.signedOut }
            catch { try Task.checkCancellation(); continue }
            guard let row = match, row["album_id"] as? String == track.albumId,
                  let plays = review.topSongs.first(where: { $0.track?.id == track.id })?.plays else { continue }
            let name = row.label("genre").precomposedStringWithCanonicalMapping.split(whereSeparator: { $0.isWhitespace }).joined(separator: " ")
            if !name.isEmpty {
                let key = name.lowercased(), old = tags[key]
                tags[key] = YearRank(title: old?.title ?? name, artist: "", plays: (old?.plays ?? 0) + plays,
                                    track: nil, pin: nil, minutes: nil)
            }
            if let id = row.recapID("artist_id"), let n = row["duration_seconds"] as? NSNumber,
               CFGetTypeID(n) != CFBooleanGetTypeID(), n.doubleValue > 0 {
                seconds[id, default: 0] += n.doubleValue * Double(plays)
            }
        }
        var result = review
        result.genres = Array(tags.values.sorted { a, b in
            a.plays == b.plays ? a.title < b.title : a.plays > b.plays
        }.prefix(5))
        result.topArtists = review.topArtists.map { rank in
            guard rank.minutes == nil, let id = rank.pin?.key, let value = seconds[id],
                  let minutes = Int(exactly: (value / 60).rounded()) else { return rank }
            return YearRank(title: rank.title, artist: rank.artist, plays: rank.plays,
                            track: nil, pin: rank.pin, minutes: minutes)
        }
        return result
    }
}
