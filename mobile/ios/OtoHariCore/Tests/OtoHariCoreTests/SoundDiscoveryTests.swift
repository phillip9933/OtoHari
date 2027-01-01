import XCTest
import Foundation
@testable import OtoHariCore

final class SoundDiscoveryTests: ClientFixture {
    private let status = #"{"enabled":true,"is_indexing":true,"albums_mapped":2}"#
    private let clock = #"{"hourly_plays":[0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,21,22,23],"current_slot":"morning","mixes":[{"slot":"morning","name":"Morning","tracks":[{"album_id":"a","track_id":"x","title":"Demo","place":"yours","playable":true},{"album_id":"a","track_id":"no","title":"Demo","place":"yours","playable":false},{"album_id":"a","track_id":"x","title":"Demo","place":"yours","playable":true}]}]}"#
    private let route = #"{"steps":[{"album_id":"a","track_id":"x","title":"Demo","place":"yours","playable":true},{"album_id":"a","track_id":"y","title":"Demo","place":"yours","playable":true},{"album_id":"a","track_id":"z","title":"Demo","place":"yours","playable":true}]}"#
    private let bad = #"{"steps":[{"album_id":"a","track_id":"x","title":"Demo","place":"yours","playable":true},{"album_id":"a","track_id":"no","title":"Demo","place":"yours","playable":false},{"album_id":"a","track_id":"z","title":"Demo","place":"yours","playable":true}]}"#
    private let other = #"{"steps":[{"album_id":"a","track_id":"y","title":"Demo","place":"yours","playable":true},{"album_id":"a","track_id":"z","title":"Demo","place":"yours","playable":true}]}"#
    private let dots = #"{"album_ids":["b","a"],"xs":[65535,0],"ys":[0,65535],"primary_tags":[255,0],"regions":[]}"#
    private let malformed = #"{"album_ids":["x"],"xs":[-1],"ys":[],"primary_tags":[1]}"#
    private let albums = #"{"album_id":"b","albums":[{"album_id":"a","place":"yours","playable":true,"title":"First","match_pct":82},{"album_id":"d","place":"yours","playable":false,"title":"First","match_pct":82}]}"#
    private let tracks = #"{"tracks":[{"album_id":"a","track_id":"y","title":"Demo","place":"yours","playable":true},{"album_id":"a","track_id":"no","title":"Demo","place":"yours","playable":false},{"album_id":"outside","track_id":"z","title":"Demo","place":"yours","playable":true}]}"#

    func testClockAndLegacy() async throws {
        let api = try await fixture(providers, challenge, token, "missing", status, clock).link(name: "TV") { _ in }
        do { _ = try await api.soundStatus(); XCTFail() } catch {}
        let progress = try await api.soundStatus()
        XCTAssertTrue(progress.indexing)
        let grid = try await api.listeningClock()
        XCTAssertEqual(grid.hours.last, 23)
        XCTAssertEqual(grid.mixes.first?.tracks.map { $0.id }, ["x"])
        XCTAssertTrue(calls.last?.url?.query?.contains("tz=") == true)
        XCTAssertNotNil(benchTrack(["track_id": "old"]))
        XCTAssertNil(benchTrack(["track_id": "new", "playable": false]))
    }

    func testJourneyPreservesEndpointsAndDenials() async throws {
        let api = try await fixture(providers, challenge, token, route, bad, other).link(name: "TV") { _ in }
        let tracks = try await api.sonicJourney(from: "x", to: "z", steps: 3)
        XCTAssertEqual(tracks.tracks.map { $0.id }, ["x", "y", "z"])
        XCTAssertEqual(calls.last?.httpMethod, "POST")
        for end in ["z", "z", "x"] {
            do { _ = try await api.sonicJourney(from: "x", to: end, steps: 3); XCTFail() } catch {}
        }
        XCTAssertEqual(calls.count, 6)
    }

    func testInspectOnlySelectedAndPlayable() async throws {
        let api = try await fixture(providers, challenge, token, dots, albums, tracks, albums, malformed).link(name: "TV") { _ in }
        let map = try await api.albumMap()
        XCTAssertEqual(map.nearby(x: 0, y: 1), ["a", "b"])
        let selection = try await api.inspectAlbums(on: map, x: 0, y: 1)
        XCTAssertEqual(selection.map { $0.pin.key }, ["a"])
        let body = try JSONSerialization.jsonObject(with: XCTUnwrap(calls.last?.httpBody)) as? [String: Any]
        XCTAssertEqual(body?["album_ids"] as? [String], ["a", "b"])
        XCTAssertEqual(body?["view"] as? String, "mine")
        let picked = try await api.mapTracks(["a"])
        XCTAssertEqual(picked.map { $0.id }, ["y"])
        let related = try await api.albumsByEar("b")
        XCTAssertEqual(related.first?.match, 82)
        do { _ = try await api.albumMap(); XCTFail() } catch {}
        do { _ = try await api.mapTracks([]); XCTFail() } catch {}
        XCTAssertEqual(calls.count, 8)
    }
}
