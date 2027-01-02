import XCTest
@testable import OtoHariCore

private let review = #"""
{"year":2025,"state":"complete","plays":45,"plays_without_length":1,
 "listened_ms":91000,"artists":3,"days_played":5,"last_day":"2025-12-31",
 "months":[2,4,7,1,1,1,1,1,1,1,1,24],"top_artists":[{"id":"band","name":"Band","plays":5}],
 "top_songs":[{"name":"Lost","id":"other","copy":"missing","plays":6},
 {"name":"Song","id":"file","copy":"plays","artist_name":"Band","album_id":"album","plays":5},
 {"name":"Repeat","id":"file","plays":4},{"name":"Remote","plays":3},
 {"name":"Invalid","id":"bad?id","plays":1}]}
"""#
private let draft = "Your Year 2025 [OH-12345678-abcd]"
private let snapshot = #"""
{"id":"p","name":"\#(draft)","is_owner":true,"can_edit":true,"is_redacted":false,
 "is_public":false,"is_shared":false,"kind":"own","source_ref":"otohari-year:2025","track_count":1,
 "tracks":[{"id":"r","position":0,"track_name":"Song","artist_name":"Band","album_name":"Album",
 "source_type":"local","track_source_id":"file"}]}
"""#

final class ListeningYearClientTests: ClientFixture {
    func testHomeTicketUsesTheLocalSeason() {
        XCTAssertNil(homeTicketYear(year: 2026, month: 11, day: 30))
        XCTAssertEqual(homeTicketYear(year: 2026, month: 12, day: 1), 2026)
        XCTAssertEqual(homeTicketYear(year: 2026, month: 12, day: 31), 2026)
        XCTAssertNil(homeTicketYear(year: 2027, month: 1, day: 1))
        for month in 1...11 { XCTAssertNil(homeTicketYear(year: 2027, month: month, day: 15)) }
        XCTAssertEqual(homeTicketYear(year: 2027, month: 12, day: 1), 2027)
    }

    func testIndexIsScopedOrderedAndToleratesOlderServers() async throws {
        let docs = #"""
        {"years":[{"year":2023,"plays":0,"state":"too_few_plays"},
            {"year":2025,"plays":7,"state":"in_progress"},{"year":2024,"plays":true,"state":"complete"},
            {"year":2025,"plays":1,"state":"complete"}]}
        """#
        let api = try await fixture(providers, challenge, token, "missing", docs).link(name: "TV") { _ in }
        let unsupported = try await api.listeningYears()
        XCTAssertNil(unsupported)
        let years = try await api.listeningYears(zone: "Asia/Tokyo")
        XCTAssertEqual(years?.map(\.year), [2025,2023])
        XCTAssertEqual(years?.first?.partial, true)
        XCTAssertEqual(years?.last?.available, false)
        let url = try XCTUnwrap(calls.last?.url)
        XCTAssertEqual(url.path, "/dn/api/v3/me/year-in-review")
        XCTAssertEqual(URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems?.first?.value, "Asia/Tokyo")
    }

    func testPartialComparisonDoesNotCountFutureOrIncompleteMonths() async throws {
        let partial = review.replacingOccurrences(of: "2025", with: "2026").replacingOccurrences(of: "complete", with: "in_progress")
            .replacingOccurrences(of: "12-31", with: "03-10").replacingOccurrences(of: "[2,4", with: "[4,5")
            .replacingOccurrences(of: "length\":1", with: "length\":45")
        let api = try await fixture(providers, challenge, token, review, partial, review.replacingOccurrences(of: "complete", with: "too_few_plays"),
            partial.replacingOccurrences(of: "03-10", with: "02-30"), review).link(name: "TV") { _ in }
        let full = try await api.listeningYear(2025)
        XCTAssertEqual(full.minutes, 2)
        let current = try await api.listeningYear(2026)
        XCTAssertNil(current.minutes)
        XCTAssertEqual(current.months.count, 3)
        XCTAssertEqual(current.months.last?.partial, true)
        XCTAssertEqual(current.compare(full).last?.label, "Plays through February")
        XCTAssertEqual(current.compare(full).last?.difference, 3)
        let sparse = try await api.listeningYear(2025)
        XCTAssertTrue(sparse.tracks.isEmpty)
        XCTAssertEqual(sparse.compare(full).count, 1)
        let invalid = try await api.listeningYear(2026)
        XCTAssertTrue(invalid.months.isEmpty)
        do { _ = try await api.listeningYear(2024); XCTFail() } catch DNError.invalidResponse {}
    }

    func testRecapEstimatesRequireExactMatchesAndPreserveEmptyGenres() async throws {
        let page = #"{"items":[{"id":"file","artist_id":"band","album_id":"album","genre":"Art   Pop","duration_seconds":120}]}"#
        let api = try await fixture(providers, challenge, token, review, page, page.replacingOccurrences(of: "album\"", with: "other\""),
            String(review.dropLast()) + #","top_genres":[]}"#).link(name: "TV") { _ in }
        let year = try await api.listeningYear(2025)
        XCTAssertEqual(year.tracks.map(\.id), ["file"])
        let value = try await api.yearEstimates(year)
        XCTAssertEqual(value.genres.first?.title, "Art Pop")
        XCTAssertEqual(value.genres.first?.plays, 5)
        XCTAssertEqual(value.topArtists.first?.minutes, 10)
        let wrong = try await api.yearEstimates(year)
        XCTAssertTrue(wrong.genres.isEmpty)
        let empty = try await api.yearEstimates(api.listeningYear(2025))
        XCTAssertTrue(empty.genres.isEmpty)
        XCTAssertEqual(calls.count, 7)
    }

    func testYearSaveResumesAfterLostAppendAndReusesFinishedPlaylist() async throws {
        let blank = snapshot.components(separatedBy: "\"track_count\"")[0] + #""track_count":0,"tracks":[]}"#
        let done = snapshot.replacingOccurrences(of: draft, with: "Your Year 2025")
        let api = try await fixture(providers, challenge, token, review, #"{"playlists":[]}"#, blank, blank, "missing",
            #"{"playlists":[\#(snapshot)]}"#, snapshot, done, #"{"playlists":[\#(done)]}"#).link(name: "TV") { _ in }
        let year = try await api.listeningYear(2025)
        do { _ = try await api.saveYear(year, draft: draft); XCTFail() } catch DNError.invalidResponse {}
        let resumed = try await api.saveYear(year, draft: draft)
        let existing = try await api.saveYear(year, draft: draft)
        XCTAssertEqual(resumed.key, "p")
        XCTAssertEqual(existing.title, "Your Year 2025")
        XCTAssertEqual(calls.dropFirst(3).compactMap(\.httpMethod).filter { $0 != "GET" }, ["POST","POST","PUT"])
        XCTAssertEqual(calls[7].url?.path, "/dn/api/v3/playlists/p/tracks")
        let body = try JSONSerialization.jsonObject(with: XCTUnwrap(calls[7].httpBody)) as? [String: [[String: Any]]]
        XCTAssertEqual(body?["tracks"]?.first?["track_source_id"] as? String, "file")
    }

    func testOtherYearDraftAndSharedOrChangedPlaylistsCannotBeOverwritten() async throws {
        let row = #"{"playlists":[\#(snapshot)]}"#
        let api = try await fixture(providers, challenge, token, review, row.replacingOccurrences(of: "abcd", with: "dcba"), row,
            snapshot.replacingOccurrences(of: "shared\":false", with: "shared\":true"), row,
            snapshot.replacingOccurrences(of: "\"file\"", with: "\"other\"")).link(name: "TV") { _ in }
        let year = try await api.listeningYear(2025)
        for _ in 0..<3 {
            do { _ = try await api.saveYear(year, draft: draft); XCTFail() } catch is PlaylistChanged {}
        }
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
    }
}
