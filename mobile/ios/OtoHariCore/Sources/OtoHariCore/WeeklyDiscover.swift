import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

public enum WeeklyTab: String, CaseIterable, Sendable {
    case week = "This week", further = "Dig further", later = "Later", past = "Past weeks", kept = "Kept picks"

    public var title: InterfaceLabel {
        switch self {
        case .week: return .thisWeek
        case .further: return .digFurther
        case .later: return .later
        case .past: return .pastWeeks
        case .kept: return .keptPicks
        }
    }

    var endpoint: (String, Int) {
        switch self {
        case .week: return ("week", 0)
        case .further: return ("week/more", 20)
        case .later: return ("later", 40)
        case .past, .kept: return ("weeks", 8)
        }
    }
}

public enum PastAnswer: String, CaseIterable, Sendable {
    case all, kept, later, passed, known, open
    public var title: InterfaceLabel {
        switch self {
        case .all: return .allAnswers
        case .kept: return .pickKept
        case .later: return .later
        case .passed: return .pickPassed
        case .known: return .pickKnown
        case .open: return .pickOpen
        }
    }
    public var label: String { AppLanguage.en[title] }

    func includes(_ state: String) -> Bool {
        switch self {
        case .all: return true
        case .kept: return ["asked", "awaiting_approval", "refused", "failed", "arrived"].contains(state)
        case .passed: return ["no", "not_now", "not_artist"].contains(state)
        default: return state == rawValue
        }
    }
}

public struct PastFilter: Equatable, Sendable {
    public var query: String
    public var answer: PastAnswer
    public init(query: String = "", answer: PastAnswer = .all) {
        self.query = query
        self.answer = answer
    }
    var term: String { query.trimmingCharacters(in: .whitespacesAndNewlines) }
    public var valid: Bool { term.isEmpty || QuickMusic.searchTerm(query) != nil }
    public var label: String { label(.en) }
    public func label(_ language: AppLanguage) -> String {
        term.isEmpty ? language[answer.title] : language[answer.title] + " · " + term
    }
}

public struct WeeklyAlbum: Sendable {
    public let title, artist: String
    public let group: String?
    let artistID: String?
    public let local: Pin?
    public let reason, heading: String
    var state: String
    let requestable: Bool
    public let weekly: Bool
    public let plays: Int?
    // DN's artist_id on an AlbumRef is a MusicBrainz ID, never a library key.
    public var catalogArtist: CatalogArtist? {
        guard let artistID else { return nil }
        return CatalogArtist(id: artistID, name: artist.trimmingCharacters(in: .whitespacesAndNewlines), detail: "", local: nil)
    }
    public var playable: Bool { local != nil || (state == "arrived" && group != nil) }
    public var saved: Bool { state == "later" }
    public var canSave: Bool { group != nil && state == "open" && local == nil }
    public var status: String { status(.en) }
    public func status(_ language: AppLanguage) -> String {
        let answer: InterfaceLabel?
        switch state {
        case "asked": answer = .pickRequested
        case "awaiting_approval": answer = .pickPending
        case "refused": answer = .pickRefused
        case "failed": answer = .pickFailed
        case "arrived": answer = .pickArrived
        case "later": answer = .pickSaved
        case "no": answer = .pickPassed
        case "known": answer = .pickAlreadyKnown
        case "not_now": answer = .pickNotNow
        case "not_artist": answer = .pickNotArtist
        default: answer = nil
        }
        let count = plays.map {
            $0 == 1 ? language[.singleListen] : language[.listenCount].replacingOccurrences(of: "{count}", with: String($0))
        }
        return [answer.map { language[$0] }, count].compactMap { $0 }.joined(separator: " · ")
    }

    init?(_ row: Row, tab: WeeklyTab, heading: String = "") {
        let album = row.row("album")
        title = album.text("title").trimmingCharacters(in: .whitespacesAndNewlines)
        guard !title.isEmpty else { return nil }
        artist = album.text("artist_name")
        group = UUID(uuidString: album.text("musicbrainz_id"))?.uuidString.lowercased()
        artistID = UUID(uuidString: album.text("artist_id"))?.uuidString.lowercased()
        if album["in_library"] as? Bool == true, let id = album.local("local_id") {
            local = Pin(.album, id, title, artist, radioID: group)
        } else { local = nil }
        reason = row.row("reason").text("line")
        requestable = album["requested"] as? Bool == false && album["in_library"] as? Bool == false
        self.heading = heading
        plays = (row["plays"] as? Int).flatMap { $0 >= 0 ? $0 : nil }
        weekly = tab == .week
        if tab == .later { state = "later" }
        else if !row.text("state").isEmpty { state = row.text("state") }
        else if album["requested"] as? Bool == true { state = "asked" }
        else { state = tab == .further ? "open" : "" }
    }
}

// A one-card "Next Discover pick" is not a full weekly set.
func weekSummary(_ language: AppLanguage, answered: Int?, total: Int, note: String) -> String {
    guard let answered, total > 0 else { return note }
    let progress = language[.weekAnswered].replacingOccurrences(of: "{count}", with: "\(answered)/\(total)")
    return note.isEmpty ? progress : progress + " · " + note
}

public struct WeeklyPage: Sendable {
    public let albums: [WeeklyAlbum]
    public let note: String
    public let next: String?
    /// Refresh the selected album by release group or library ID before presenting its actions.
    public func selected(_ pick: WeeklyAlbum) -> WeeklyPage {
        let match = albums.first { candidate in
            guard candidate.heading == pick.heading else { return false }
            if let group = pick.group { return candidate.group == group }
            if let local = pick.local { return candidate.local?.id == local.id }
            return candidate.group == nil && candidate.local == nil && candidate.title == pick.title && candidate.artist == pick.artist
        }
        guard let match else {
            return WeeklyPage(albums: [], note: "This pick has changed. Open the full list to see current picks.", next: nil)
        }
        return WeeklyPage(albums: [match], note: "", next: nil)
    }

    public func afterLater(_ tab: WeeklyTab, group: String, saved: Bool) -> WeeklyPage {
        let updated = albums.compactMap { entry -> WeeklyAlbum? in
            var item = entry
            guard item.group == group else { return item }
            if !saved && tab == .later { return nil }
            if saved && item.canSave { item.state = "later" }
            else if !saved && item.saved { item.state = "open" }
            return item
        }
        return WeeklyPage(albums: updated, note: note, next: next)
    }

    // Count each pick once even when its saved state and a local receipt overlap.
    public func answered(_ receipts: Set<String>) -> Int {
        albums.filter { (!$0.state.isEmpty && $0.state != "open") || $0.group.map(receipts.contains) == true }.count
    }

    public func summary(_ language: AppLanguage, receipts: Set<String>) -> String {
        weekSummary(language, answered: answered(receipts), total: albums.count, note: note)
    }

    public func appending(_ page: WeeklyPage) -> WeeklyPage {
        WeeklyPage(albums: albums + page.albums, note: note, next: page.next)
    }
}

// DN v3 uses Unix milliseconds. Retain second-based dates from older responses.
func weeklyDate(_ value: Any?) -> String {
    guard let stamp = value as? Double, (1...253402300799999).contains(stamp) else { return "" }
    let seconds = stamp < 100_000_000_000 ? stamp : stamp / 1000
    return DateFormatter.localizedString(from: Date(timeIntervalSince1970: seconds), dateStyle: .medium, timeStyle: .none)
}

public extension DroppedNeedle.LibrarySession {
    // Match only on selection. A request by itself does not imply ownership.
    func weeklyPin(_ album: WeeklyAlbum) async throws -> Pin {
        if let local = album.local { return local }
        guard album.playable, let group = album.group else { throw DNError.invalidResponse }
        let id = try await matchedAlbumID(group)
        return Pin(.album, id, album.title, album.artist, radioID: group)
    }

    /// Avoid inserting partial albums when a page fails, repeats or belongs to another release.
    func weeklyTracks(_ album: WeeklyAlbum) async throws -> [Track] {
        let pin = try await weeklyPin(album)
        var songs = [Track]()
        var cursor: String?
        var seen = Set<String>()
        for _ in 0..<10 {
            try Task.checkCancellation()
            let page = try await tracks(favorites: false, cursor: cursor, source: pin, limit: 100)
            guard !page.items.isEmpty, page.items.allSatisfy({ $0.albumId == pin.key }) else { throw DNError.invalidResponse }
            songs += page.items
            guard let next = page.next else { return songs }
            guard seen.insert(next).inserted else { throw DNError.invalidResponse }
            cursor = next
        }
        throw DNError.invalidResponse
    }

    func weekly(_ tab: WeeklyTab, cursor: String? = nil, filter: PastFilter = PastFilter(),
                language: AppLanguage = .en) async throws -> WeeklyPage {
        let (path, limit) = tab.endpoint
        var params = [URLQueryItem]()
        let history = tab == .past || tab == .kept
        let answer = tab == .kept ? PastAnswer.kept : filter.answer
        if history {
            guard filter.valid else { throw DNError.invalidResponse }
            if answer != .all { params.append(.init(name: "state", value: answer.rawValue)) }
            if !filter.term.isEmpty { params.append(.init(name: "q", value: filter.term)) }
        }
        if limit > 0 { params.append(.init(name: "limit", value: String(limit))) }
        if let cursor { params.append(.init(name: "cursor", value: cursor)) }
        let data = try await read("discover/" + path, query: params)
        if tab == .week {
            guard let status = data["status"] as? String else { throw DNError.invalidResponse }
            let set = data.row("set")
            let next = weeklyDate(set["next_set_at"])
            let message = ["being_set_out": "Your weekly picks are being prepared.",
                           "reading_history": "DroppedNeedle is reading your listening history.",
                           "kept_last_week": "Showing the previous set while new picks are prepared.",
                           "nothing_yet": "No weekly picks yet."][status] ?? ""
            let note = [message, set.text("short_line"), next.isEmpty ? "" : "Next set " + next]
                .filter { !$0.isEmpty }.joined(separator: " · ")
            return WeeklyPage(albums: set.rows("picks").compactMap { WeeklyAlbum($0, tab: tab) }, note: note, next: nil)
        }
        guard let rows = data["items"] as? [Row] else { throw DNError.invalidResponse }
        let albums: [WeeklyAlbum]
        if history {
            albums = rows.flatMap { week -> [WeeklyAlbum] in
                let date = weeklyDate(week["week_start_at"])
                return week.rows("picks").compactMap { WeeklyAlbum($0, tab: tab, heading: date) }.filter { answer.includes($0.state) }
            }
        } else { albums = rows.compactMap { WeeklyAlbum($0, tab: tab) } }
        let next = data.text("next_cursor")
        let record = data.row("record")
        var note = ""
        if history, let picked = record["picked"] as? Int, picked >= 0,
           let sampled = record["sampled"] as? Int, (0...picked).contains(sampled),
           let kept = record.row("answers")["kept"] as? Int, (0...picked).contains(kept) {
            note = language[.allWeeksSummary].replacingOccurrences(of: "{picked}", with: String(picked))
                .replacingOccurrences(of: "{sampled}", with: String(sampled)).replacingOccurrences(of: "{kept}", with: String(kept))
        }
        return WeeklyPage(albums: albums, note: note, next: next.isEmpty || next == cursor ? nil : next)
    }

    func pickReason(_ album: WeeklyAlbum) async throws -> PickReason {
        guard let id = album.group else { throw DNError.invalidResponse }
        return try await pickReason(id)
    }

    func pickReason(_ pick: Recommendation) async throws -> PickReason {
        try await pickReason(pick.group)
    }

    private func pickReason(_ id: String) async throws -> PickReason {
        guard UUID(uuidString: id) != nil else { throw DNError.invalidResponse }
        let data = try await read("discover/picks/" + id + "/why")
        guard data.text("release_group_mbid").lowercased() == id else { throw DNError.invalidResponse }
        let seeds = data.rows("seeds").map { $0.text("name") }.filter { !$0.isEmpty }.prefix(5)
        let found = ["co_listening": "Listeners with similar taste", "source_pick": "Source recommendation",
                     "band_link": "Related artists", "sound": "Similar sound"][data.text("found_by")] ?? ""
        let text = [found, data.row("reason").text("line"), seeds.joined(separator: ", ")]
            .filter { !$0.isEmpty }.joined(separator: " · ")
        var seen = Set<String>()
        let artists = data.rows("seeds").compactMap(TasteArtist.init).filter { seen.insert($0.id).inserted }
        return PickReason(text: text.isEmpty ? "No more details available." : text, seeds: artists)
    }

    func setLater(_ album: WeeklyAlbum, saved: Bool) async throws {
        guard let id = album.group, saved ? album.canSave : album.saved else { throw DNError.denied }
        var call = request("discover/later/" + id)
        call.httpMethod = saved ? "PUT" : "DELETE"
        if saved {
            var payload = ["title": album.title, "artist_name": album.artist]
            payload["artist_mbid"] = album.artistID
            call.httpBody = try JSONSerialization.data(withJSONObject: payload)
            call.setValue("application/json", forHTTPHeaderField: "Content-Type")
        }
        try Task.checkCancellation()
        guard try await client.fetch(call, 65536).status == 204 else { throw DNError.invalidResponse }
    }
}
