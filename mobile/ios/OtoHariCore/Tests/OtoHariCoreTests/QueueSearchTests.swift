import XCTest
@testable import OtoHariCore

final class QueueSearchTests: XCTestCase {
    private var songs: [Track] {
        var track = Track(id: "a", title: "1985", artistName: "Guest", albumId: "b", albumTitle: "Echo")
        track.albumArtistName = "Band"
        return [track, Track(id: "b", title: "#Love", artistName: "Guest", albumId: "c", albumTitle: "Encore"), track]
    }

    func testResultsSurviveAppendingButNotHistoryTrimmingWithRepeatedTracks() async throws {
        let early = try await searchQueue(Array(songs.prefix(2)), query: "#103", windowStart: 100)
        XCTAssertTrue(early.isEmpty)
        for q in ["1985", "#103"] {
            let results = try await searchQueue(songs, query: q, windowStart: 100)
            let hit = try XCTUnwrap(results.last)
            XCTAssertEqual(hit.position, 2)
            XCTAssertTrue(hit.matches(songs + [songs[1]], windowStart: 100))
            XCTAssertFalse(hit.matches(songs, windowStart: 101))
        }
        let invalid = try await searchQueue(songs, query: "#1", windowStart: -1)
        XCTAssertTrue(invalid.isEmpty)
    }

    func testMatchWordsAcrossCreditsAndPreserveOccurrences() async throws {
        let hits = try await searchQueue(songs, query: "  band  GUEST\tECh ")
        XCTAssertEqual(hits.map(\.position), [0, 2])
        XCTAssertTrue(try XCTUnwrap(hits.last).matches(songs))
        XCTAssertFalse(try XCTUnwrap(hits.last).matches(Array(songs.prefix(2))))
        XCTAssertFalse(try XCTUnwrap(hits.first).matches(Array(songs.dropFirst())))
        let blank = try await searchQueue(songs, query: "  ")
        let hash = try await searchQueue(songs, query: "#love")
        XCTAssertTrue(blank.isEmpty)
        XCTAssertEqual(hash.map(\.position), [1])
    }

    func testOneBasedPositionAndNumericTitles() async throws {
        for (q, expected) in ["#3": [2], "1985": [0, 2], "#0": [], "#4": [], "#999999999999999999999": []] {
            let hits = try await searchQueue(songs, query: q)
            XCTAssertEqual(hits.map(\.position), expected)
        }
    }
}
