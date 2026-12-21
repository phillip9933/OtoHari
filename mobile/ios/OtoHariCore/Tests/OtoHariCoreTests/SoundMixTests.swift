import XCTest
@testable import OtoHariCore
@testable import OtoHariPlayback

final class SoundMixTests: XCTestCase {
    private func song(_ id: String, _ artist: String = "Band", _ album: String? = nil, _ title: String = "Live") -> Track {
        Track(id: id, title: id, artistName: artist, albumId: album ?? id, albumTitle: title)
    }

    func testAddThreeSkipsAlreadyQueuedAndDuplicateMatchesBeforeCounting() {
        let queue = [song("1"), song("2"), song("3")]
        let matches = queue + [song("4"), song("4"), song("5"), song("6"), song("7")]
        XCTAssertEqual(unqueuedMixTracks(matches, queue: queue, limit: 3).map(\.id), ["4", "5", "6"])
        XCTAssertEqual(unqueuedMixTracks(matches, queue: queue).count, 4)
    }

    func testPatternsRespectOrderAndPriorPicks() async throws {
        let seed = song("s")
        let rows = [seed, song("1"), song("2", " band "), song("3", "B"), song("4", "B"), song("5", "C"), song("3")]
        let cases: [(SoundPattern, String)] = [(.close, "12345"), (.artists, "13524"), (.detour, "345"), (.contrast, "15243")]
        for (pattern, expected) in cases {
            let result = try await neighbours(pattern, seed: seed, queue: []) { _ in rows }
            XCTAssertEqual(result.map { $0.id }.joined(), expected)
        }
        let more = try await neighbours(.contrast, seed: seed, queue: [seed, song("1")]) { _ in rows }
        XCTAssertEqual(more.map { $0.id }.joined(), "5243")
        let albums = try await neighbours(.albums, seed: seed, queue: [song("q", "Ａrtist", "")]) { _ in
            [song("1", "Band", "s"), song("2"), song("3", "Band", ""),
             song("4", "artist"), song("5", "Artist", "other", "New")]
        }
        XCTAssertEqual(albums.map { $0.id }, ["2", "5"])
    }

    func testTrailFollowsEveryThirdSongAndStopsAtFourHops() async throws {
        var anchors = [String]()
        let tracks = try await neighbours(.trail, seed: song("s"), queue: []) { id in
            anchors.append(id)
            return (1...20).map { song(String($0)) }
        }
        XCTAssertEqual(anchors, ["s", "3", "6", "9"])
        XCTAssertEqual(Set(tracks.map { $0.id }).count, 12)
    }

    func testNewDjModesSupportTwofersDeepCutsAndSlowDrift() async throws {
        let seed = song("s")
        let pool = [
            song("1", "A"), song("2", "A"), song("3", "A"),
            song("4", "B"), song("5", "B"), song("6", "C")
        ]
        let twofers = try await neighbours(.twofer, seed: seed, queue: []) { _ in pool }
        XCTAssertEqual(twofers.map(\.id), ["1", "2", "4", "5", "6", "3"])

        let deepPool = (1...15).map { song(String($0)) }
        let deep = try await neighbours(.deepCuts, seed: seed, queue: []) { _ in deepPool }
        XCTAssertEqual(deep.map(\.id), (6...15).map(String.init))
        let smallDeep = try await neighbours(.deepCuts, seed: seed, queue: []) { _ in [song("1"), song("2"), song("3")] }
        XCTAssertEqual(smallDeep.map(\.id), ["1", "2", "3"])

        var driftAnchors = [String]()
        let drifted = try await neighbours(.drift, seed: seed, queue: []) { id in
            driftAnchors.append(id)
            return (1...10).map { song(String($0)) }
        }
        XCTAssertEqual(driftAnchors, ["s", "1", "2", "3", "4", "5"])
        XCTAssertEqual(drifted.map(\.id), ["1", "2", "3", "4", "5", "6"])
    }

    func testVoteHistoryIsBoundedAndReversible() throws {
        var station = Station(radio: try XCTUnwrap(song("s").soundRadio))
        for n in 0...50 { station = station.voting(String(n), .more) }
        XCTAssertEqual(station.more.count, 50)
        XCTAssertEqual(station.more.first, "1")
        station = station.voting("50", .less)
        XCTAssertEqual(station.less, ["50"])
        XCTAssertFalse(station.more.contains("50"))
        let request = try station.request((1...501).map { song(String($0)) })
        let tracks = try XCTUnwrap(request["station_tracks"] as? [Row])
        XCTAssertEqual(tracks.count, 500)
        XCTAssertEqual(tracks.first?["local_track_id"] as? String, "2")
    }
}
