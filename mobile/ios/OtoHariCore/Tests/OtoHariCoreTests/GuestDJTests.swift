import XCTest
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import OtoHariCore
import OtoHariPlayback

private final class FailingOfflineTransport: @unchecked Sendable {
    private let lock = NSLock()
    private(set) var callCount = 0

    func reject(_ request: URLRequest) throws -> Reply {
        lock.withLock { callCount += 1 }
        XCTFail("Unexpected network request in offline Guest DJ mode: \(request.url?.absoluteString ?? "<nil>")")
        throw URLError(.notConnectedToInternet)
    }
}

final class GuestDJTests: XCTestCase {
    func testMixLanguageNeverChangesSavedModeKeys() {
        let modes = GuestDJMode.allCases
        XCTAssertEqual(modes.map(\.rawValue), ["off", "twofer", "stretch", "deepCuts", "artistMix", "offlineLocal", "bridge", "freeze", "scout"])
        for language in AppLanguage.allCases {
            XCTAssertEqual(Set(modes.map { $0.title(in: language) }).count, modes.count)
            for mode in modes {
                XCTAssertFalse(mode.title(in: language).isEmpty)
                XCTAssertFalse(mode.subtitle(in: language).isEmpty)
                XCTAssertEqual(GuestDJMode(rawValue: mode.rawValue), mode)
                if language != .en {
                    XCTAssertNotEqual(mode.title, mode.title(in: language))
                    XCTAssertNotEqual(mode.subtitle, mode.subtitle(in: language))
                }
            }
        }
    }


    private func track(
        _ id: String,
        artist: String = "Artist A",
        artistID: String? = nil,
        album: String = "Album 1",
        genre: String? = nil,
        recording: String? = nil
    ) -> Track {
        var song = Track(id: id, title: "Title \(id)", artistName: artist, albumId: album, albumTitle: "Title \(album)")
        song.artistId = artistID
        var row = [String: Any]()
        if let genre { row["genre"] = genre }
        if let recording { row["recording_mbid"] = recording }
        if !row.isEmpty { song.seed = RadioSeed(row) }
        return song
    }

    private let queueID = UUID(), occurrence = UUID()

    private func boundary(
        _ queue: [Track], order: UpcomingOrder? = nil, index: Int = 0,
        mode: GuestDJMode = .stretch, occurrence: UUID? = nil, queueID: UUID? = nil,
        repeatMode: Int = 0, paging: Bool = false, injected: Set<String> = [], offlineOnly: Bool = false
    ) -> GuestDJBoundary? {
        GuestDJBoundary(mode: mode, queueID: queueID ?? self.queueID, occurrence: occurrence ?? self.occurrence,
                        queue: queue, index: index, order: order ?? UpcomingOrder(count: queue.count),
                        injected: injected, repeatMode: repeatMode, canPageForward: paging, offlineOnly: offlineOnly)
    }

    func testQueueMixLeavesAlbumRunsAndExplicitPicksIntact() {
        var first = track("one"), second = track("two"), disc = track("disc")
        first.trackNumber = 8
        second.trackNumber = 9
        disc.trackNumber = 1
        disc.discNumber = 2
        let other = track("three", album: "Other")
        let tracks = [first, second, other]
        for mode in GuestDJMode.allCases where mode.isActive {
            XCTAssertNil(boundary(tracks, mode: mode))
            XCTAssertNil(boundary([first, disc], mode: mode))
            XCTAssertNotNil(boundary(tracks, index: 1, mode: mode))
        }
        var shuffled = UpcomingOrder(count: 3)
        _ = shuffled.toggle(0) { $0 }
        XCTAssertNotNil(boundary(tracks, order: shuffled))
        let separated = [first, other, second]
        var manual = UpcomingOrder(count: 2)
        manual.insert(at: 1, count: 1, playNext: true)
        XCTAssertNil(boundary(separated, order: manual))
        var moved = manual
        moved.move(from: 1, to: 2)
        XCTAssertNil(boundary(separated, order: moved))
        var fixed = UpcomingOrder(count: 3)
        fixed.move(from: 2, to: 1)
        XCTAssertNil(boundary(separated, order: fixed))
        manual.consume(through: 1)
        XCTAssertNotNil(boundary(separated, order: manual, index: 1))
    }

    func testQueueMixRequiresSameOccurrenceAndNextSongAfterLookup() throws {
        let songs = [track("one"), track("two", album: "Other")]
        let origin = try XCTUnwrap(boundary(songs))
        XCTAssertNil(boundary(songs, index: -1))
        XCTAssertNil(boundary(songs, order: UpcomingOrder(count: 1)))
        XCTAssertNil(boundary(songs, mode: .off))
        XCTAssertNil(boundary(songs, repeatMode: 1))
        XCTAssertNil(boundary(songs, index: 1, paging: true))
        XCTAssertNotNil(boundary(songs, index: 1))
        XCTAssertNil(boundary(songs, injected: ["one"]))
        XCTAssertNil(boundary(songs, injected: ["two"]))
        XCTAssertNil(boundary([songs[0], songs[0]]))
        XCTAssertNotEqual(origin, boundary(songs, occurrence: UUID()))
        XCTAssertNotEqual(origin, boundary(songs, queueID: UUID()))
        XCTAssertNotEqual(origin, boundary(songs, mode: .twofer))
        XCTAssertNotEqual(origin, boundary(songs, offlineOnly: true))
        XCTAssertNotEqual(origin, boundary(songs, repeatMode: 2))
        XCTAssertNotEqual(origin, boundary([songs[0], track("late")]))
        XCTAssertEqual(origin, boundary(songs + [track("page")]))
    }

    func testQueueMixFiltersNewlyPagedRecordingsAndFitsTheQueueLimit() throws {
        let recording = "22222222-2222-4222-8222-222222222222"
        let tracks = [track("a"), track("b", album: "Other")]
        let origin = try XCTUnwrap(boundary(tracks))
        let page = tracks + (0..<120).map { track("p\($0)") } + [track("original", recording: recording)]
        let planned = [track("p100"), track("other-file", recording: recording), track("ok"), track("ok")]
        XCTAssertEqual(origin.available(planned, in: page).map(\.id), ["ok"])
        let full = [tracks[0]] + Array(repeating: tracks[1], count: QueueSnapshot.restoreLimit - 1)
        XCTAssertNil(boundary(full))
        XCTAssertEqual(origin.available([track("c"), track("d")], in: Array(full.dropLast())).map(\.id), ["c"])
    }

    func testQueueMixLabelsKeepExistingCommandIDs() {
        let titles = ["Off", "Artist Pairs", "Similar Sounds", "Overlooked Tracks", "Related Artists", "Offline Picks",
                      "Bridge", "Freeze", "Scout"]
        XCTAssertEqual(GuestDJMode.allCases.map(\.title), titles)
        XCTAssertEqual(GuestDJMode.allCases.map(\.shortLabel), titles)
        XCTAssertEqual(GuestDJMode.allCases.map(\.rawValue), ["off", "twofer", "stretch", "deepCuts", "artistMix", "offlineLocal",
                                                            "bridge", "freeze", "scout"])
        XCTAssertEqual(CarPlayButtonKind.guestDJ(mode: .offlineLocal, active: true, enabled: true).accessibilityLabel,
                       "Queue Mix, Offline Picks")
        XCTAssertEqual(CarPlayButtonKind.guestDJ(mode: .offlineLocal, active: false, enabled: true).accessibilityLabel,
                       "Start Queue Mix")
        let languages: [AppLanguage] = [.en, .fr, .es, .de, .it, .ja]
        XCTAssertEqual(languages.map { $0[.menuTabMix] }, ["Mix", "Mix", "Mezcla", "Mix", "Mix", "ミックス"])
    }

    func testNoMixInterruptsConsecutiveAlbumTracks() {
        var current = track("one")
        current.trackNumber = 1
        var next = track("two")
        next.trackNumber = 2
        for mode in GuestDJMode.allCases where mode.isActive {
            XCTAssertFalse(mode.allowsBoundary(current, next: next))
            XCTAssertTrue(mode.allowsBoundary(current, next: track("other", album: "Elsewhere")))
        }
        XCTAssertTrue(GuestDJMode.stretch.allowsBoundary(current, next: next, shuffled: true))
        XCTAssertFalse(GuestDJMode.bridge.allowsBoundary(current, next: nil))
    }

    func testBridgeGuardAndSelection() async throws {
        let client = try DroppedNeedle(address: "https://music.example/dn", clientID: "otohari", fetch: { call, _ in
            XCTAssertEqual(call.url?.path, "/dn/api/v3/sound/dj/picks")
            XCTAssertEqual(call.httpMethod, "POST")
            let body = try XCTUnwrap(try JSONSerialization.jsonObject(with: XCTUnwrap(call.httpBody)) as? Row)
            XCTAssertEqual(body.text("mode"), "bridge")
            XCTAssertEqual(body.text("view"), "mine")
            XCTAssertEqual(body.text("current_track_id"), "here")
            XCTAssertEqual(body.text("next_track_id"), "there")
            XCTAssertEqual(body["include_previews"] as? Bool, false)
            XCTAssertEqual((body["exclude_track_ids"] as? [String])?.count, 200)
            XCTAssertEqual(body["limit"] as? Int, 3)
            func pick(_ id: String, _ kind: String = "local", _ playable: Any = true) -> Row {
                ["kind": kind, "track": ["track_id": id, "title": "T", "album_id": "A",
                                         "place": "yours", "playable": playable]]
            }
            let rows = [pick("here"), pick("there"), pick("q201"), pick("one"), pick("one"),
                        pick("denied", "local", false), pick("malformed", "local", 1),
                        pick("sample", "discover_preview"), pick("external", "discover_youtube"), pick("two")]
            return Reply(status: 200, data: try JSONSerialization.data(withJSONObject: ["mode": "bridge", "picks": rows]))
        }, now: { 0 }, wait: { _ in })
        let session = DroppedNeedle.LibrarySession(client: client, token: "token", device: "Phone")
        func bridge(_ next: Track?) async throws -> [String]? {
            try await session.guestDJServerPicks(mode: .bridge, current: track("here"), next: next, anchor: nil,
                                                 excluded: (0...210).map { "q\($0)" })?.map(\.id)
        }
        let missing = try await bridge(nil)
        let same = try await bridge(track("same"))
        let next = track("there", album: "Other")
        let accepted = try await bridge(next)
        session.policy.offlineOnly = true
        let offline = try await bridge(next)
        XCTAssertEqual(missing, [])
        XCTAssertEqual(same, [])
        XCTAssertEqual(accepted, ["one", "two"])
        XCTAssertEqual(offline, [])
    }

    func testServerMixKeepsOldServersAndRespectsEmptySelectionsAndAccess() async throws {
        let client = try DroppedNeedle(address: "https://music.example", clientID: "otohari", fetch: { call, _ in
            if call.url?.path.hasSuffix("/me") == true {
                return Reply(status: 200, data: Data(#"{"id":"u","role":"trusted","library_mode":"own","adds_need_approval":false}"#.utf8))
            }
            let body = try XCTUnwrap(try JSONSerialization.jsonObject(with: XCTUnwrap(call.httpBody)) as? Row)
            switch body.text("mode") {
            case "deep_cut": return Reply(status: 404, data: Data())
            case "lineage": return Reply(status: 200, data: Data(#"{"mode":"lineage","picks":[]}"#.utf8))
            case "freeze":
                XCTAssertEqual(body.text("anchor_track_id"), "first")
                return Reply(status: 403, data: Data())
            case "scout":
                XCTAssertEqual(body.text("view"), "server")
                let document = #"""
                {"mode":"scout","picks":[{"kind":"server_track","track":{
                    "track_id":"new","title":"T","album_id":"A","place":"on_server","playable":true}}]}
                """#
                return Reply(status: 200, data: Data(document.utf8))
            default: throw DNError.invalidResponse
            }
        }, now: { 0 }, wait: { _ in })
        let session = DroppedNeedle.LibrarySession(client: client, token: "token", device: "Phone")
        func pick(_ mode: GuestDJMode) async throws -> [String]? {
            try await session.guestDJServerPicks(mode: mode, current: track("current"), next: nil,
                                                 anchor: "first", excluded: [])?.map(\.id)
        }
        let old = try await pick(.deepCuts)
        let local = try await pick(.stretch)
        let empty = try await pick(.artistMix)
        let denied = try await pick(.freeze)
        let unknown = try await pick(.scout)
        _ = try await session.refreshAccess()
        let allowed = try await pick(.scout)
        XCTAssertNil(old)
        XCTAssertNil(local)
        XCTAssertEqual(empty, [])
        XCTAssertEqual(denied, [])
        XCTAssertEqual(unknown, [])
        XCTAssertEqual(allowed, ["new"])
    }

    func testModeMetadataAndCodableRoundTrip() throws {
        XCTAssertEqual(GuestDJMode.allCases.count, 9)
        XCTAssertFalse(GuestDJMode.off.isActive)
        XCTAssertFalse(GuestDJMode.off.requiresNetwork)
        XCTAssertFalse(GuestDJMode.offlineLocal.requiresNetwork)
        XCTAssertTrue(GuestDJMode.offlineLocal.isActive)
        for mode in [GuestDJMode.twofer, .stretch, .deepCuts, .artistMix] {
            XCTAssertTrue(mode.isActive)
            XCTAssertTrue(mode.requiresNetwork)
        }
        for mode in GuestDJMode.allCases {
            XCTAssertEqual(mode.id, mode.rawValue)
            let data = try JSONEncoder().encode(mode)
            let decoded = try JSONDecoder().decode(GuestDJMode.self, from: data)
            XCTAssertEqual(decoded, mode)
        }
    }

    func testOffModeInsertsNothing() {
        let current = track("t1", artist: "Slowdive", genre: "Shoegaze")
        let candidates = GuestDJCandidates(
            sameArtist: [track("t2", artist: "Slowdive")],
            similar: [track("t3", artist: "Lush")],
            deepCuts: [track("t4", artist: "Slowdive")],
            relatedArtists: [track("t5", artist: "Ride")],
            localLibrary: DownloadedLibrary([track("t6", artist: "Slowdive")], index: nil, feedback: FeedbackLedger())
        )
        let picks = GuestDJPlanner.plan(GuestDJContext(mode: .off, current: current), candidates: candidates)
        XCTAssertTrue(picks.isEmpty)
    }

    func testTwoferPicksSameArtistAndSkipsWhenNextIsAlreadySameArtistOrInjected() {
        let current = track("a1", artist: "Portishead", artistID: "art-portishead")
        let otherArtist = track("b1", artist: "Massive Attack", artistID: "art-ma")
        let secondSame = track("a2", artist: "Portishead", artistID: "art-portishead")
        let thirdSame = track("a3", artist: "Portishead", artistID: "art-portishead")

        let picks = GuestDJPlanner.plan(
            GuestDJContext(mode: .twofer, current: current, upcoming: [otherArtist]),
            candidates: GuestDJCandidates(sameArtist: [otherArtist, secondSame, thirdSame])
        )
        XCTAssertEqual(picks.map(\.id), ["a2"])

        // Already followed by same artist in upcoming queue -> don't queue a third.
        let skippedUpcoming = GuestDJPlanner.plan(
            GuestDJContext(mode: .twofer, current: current, upcoming: [secondSame, otherArtist]),
            candidates: GuestDJCandidates(sameArtist: [thirdSame])
        )
        XCTAssertTrue(skippedUpcoming.isEmpty)

        // Current track itself was injected by Guest DJ -> don't chain infinitely.
        let skippedInjected = GuestDJPlanner.plan(
            GuestDJContext(mode: .twofer, current: secondSame, upcoming: [otherArtist], injectedIDs: ["a2"]),
            candidates: GuestDJCandidates(sameArtist: [thirdSame])
        )
        XCTAssertTrue(skippedInjected.isEmpty)
    }

    func testStretchWeavesOneToTwoSimilarTracksAndDeduplicates() {
        let current = track("s1", artist: "Boards of Canada")
        let queued = track("q1", artist: "Aphex Twin")
        let history = track("h1", artist: "Autechre")
        let injected = track("inj1", artist: "Tycho")
        let sim1 = track("sim1", artist: "Four Tet")
        let sim2 = track("sim2", artist: "Bonobo")
        let sim3 = track("sim3", artist: "Caribou")

        let picks = GuestDJPlanner.plan(
            GuestDJContext(
                mode: .stretch,
                current: current,
                upcoming: [queued],
                historyIDs: [history.id],
                injectedIDs: [injected.id]
            ),
            candidates: GuestDJCandidates(similar: [current, queued, history, injected, sim1, sim2, sim3])
        )
        XCTAssertEqual(picks.map(\.id), ["sim1", "sim2"])
    }

    func testDeepCutsAvoidsRecentlyPlayedTopPlayedAndRatedTracks() throws {
        let current = track("dc0", artist: "Stereolab", genre: "Krautrock")
        let recentTopHit = track("dc-hit", artist: "Stereolab", genre: "Krautrock")
        let ratedFavorite = track("dc-fav", artist: "Stereolab", genre: "Krautrock")
        let unplayedDeepCut = track("dc-deep", artist: "Stereolab", genre: "Krautrock")
        let wrongArtistWrongGenre = track("dc-other", artist: "Daft Punk", genre: "House")

        let ledger = try FeedbackLedger()
            .editing(ratedFavorite.id, .rating, 5)
            .editing(ratedFavorite.id, .favorite, 1)
        let library = DownloadedLibrary([recentTopHit, ratedFavorite, unplayedDeepCut], index: nil, feedback: ledger, played: [recentTopHit.id])

        let picks = GuestDJPlanner.plan(
            GuestDJContext(mode: .deepCuts, current: current),
            candidates: GuestDJCandidates(
                deepCuts: [wrongArtistWrongGenre, recentTopHit, ratedFavorite, unplayedDeepCut],
                playCounts: [recentTopHit.id: 42, ratedFavorite.id: 15, unplayedDeepCut.id: 0],
                ratings: [ratedFavorite.id: 5, unplayedDeepCut.id: 0],
                favorites: [ratedFavorite.id],
                recentlyPlayedIDs: [recentTopHit.id],
                localLibrary: library
            )
        )
        XCTAssertEqual(picks.map(\.id), ["dc-deep"])
    }

    func testArtistMixBlendsCurrentArtistAndRelatedArtists() {
        let current = track("am0", artist: "Broadcast", artistID: "art-broadcast")
        let same1 = track("am-same1", artist: "Broadcast", artistID: "art-broadcast")
        let rel1 = track("am-rel1", artist: "Stereolab", artistID: "art-stereolab")
        let rel2 = track("am-rel2", artist: "Pram", artistID: "art-pram")

        let picks = GuestDJPlanner.plan(
            GuestDJContext(mode: .artistMix, current: current, upcoming: [track("next", artist: "Air")]),
            candidates: GuestDJCandidates(
                sameArtist: [current, same1],
                relatedArtists: [rel1, rel2]
            )
        )
        XCTAssertEqual(picks.map(\.id), ["am-rel1", "am-same1"])
    }

    func testOfflineLocalUsesOnlyDownloadedTracksAndZeroNetworkCalls() async throws {
        let current = track("loc0", artist: "Cocteau Twins", album: "alb1", genre: "Dream Pop")
        let onlineOnlyTrack = track("online-1", artist: "Cocteau Twins", album: "alb2", genre: "Dream Pop")
        let recentLocal = track("loc-recent", artist: "Cocteau Twins", album: "alb2", genre: "Dream Pop")
        let freshLocal = track("loc-fresh", artist: "Cocteau Twins", album: "alb3", genre: "Dream Pop")

        let localLib = DownloadedLibrary(
            [current, recentLocal, freshLocal],
            index: nil,
            feedback: FeedbackLedger(),
            played: [recentLocal.id]
        )

        let picks = GuestDJPlanner.plan(
            GuestDJContext(mode: .offlineLocal, current: current, offlineOnly: true),
            candidates: GuestDJCandidates(
                sameArtist: [onlineOnlyTrack],
                similar: [onlineOnlyTrack],
                deepCuts: [onlineOnlyTrack],
                relatedArtists: [onlineOnlyTrack],
                localLibrary: localLib
            )
        )
        XCTAssertEqual(picks.map(\.id), ["loc-fresh"])
        XCTAssertFalse(picks.contains(where: { $0.id == onlineOnlyTrack.id }))

        // Verify session.guestDJCandidates performs zero network requests for .offlineLocal or offlineOnly.
        let transport = FailingOfflineTransport()
        let client = try DroppedNeedle(address: "https://music.example/dn", clientID: "otohari", fetch: { req, _ in
            try transport.reject(req)
        }, now: { 0 }, wait: { _ in })
        let session = DroppedNeedle.LibrarySession(client: client, token: "token", device: "Phone")

        let offlineLocalCandidates = try await session.guestDJCandidates(for: current, mode: .offlineLocal)
        XCTAssertTrue(offlineLocalCandidates.sameArtist.isEmpty)
        XCTAssertEqual(transport.callCount, 0)

        session.policy.offlineOnly = true
        let offlineFallbackCandidates = try await session.guestDJCandidates(for: current, mode: .twofer)
        XCTAssertTrue(offlineFallbackCandidates.sameArtist.isEmpty)
        XCTAssertEqual(transport.callCount, 0)
    }

    func testAlreadyQueuedAndDuplicateRecordingsAreNeverDuplicated() {
        let recID = "11111111-1111-4111-8111-111111111111"
        let current = track("q0", artist: "Artist", genre: "Ambient", recording: "22222222-2222-4222-8222-222222222222")
        let queued = track("q1", artist: "Other", recording: recID)
        let dupRecording = track("sim-dup-rec", artist: "Other", recording: recID)
        let freshSimilar = track("sim-fresh", artist: "Ambient B")

        for mode in [GuestDJMode.twofer, .stretch, .deepCuts, .artistMix, .offlineLocal] {
            let picks = GuestDJPlanner.plan(
                GuestDJContext(mode: mode, current: current, upcoming: [queued], historyIDs: ["hist"], injectedIDs: ["inj"]),
                candidates: GuestDJCandidates(
                    sameArtist: [current, queued, dupRecording],
                    similar: [current, queued, dupRecording, freshSimilar],
                    deepCuts: [current, queued, dupRecording],
                    relatedArtists: [current, queued, dupRecording],
                    localLibrary: DownloadedLibrary([current, queued, dupRecording], index: nil, feedback: FeedbackLedger())
                )
            )
            let ids = picks.map(\.id)
            XCTAssertFalse(ids.contains(current.id))
            XCTAssertFalse(ids.contains(queued.id))
            XCTAssertFalse(ids.contains(dupRecording.id))
            XCTAssertFalse(ids.contains("hist"))
            XCTAssertFalse(ids.contains("inj"))
            XCTAssertEqual(Set(ids).count, ids.count)
        }
    }
}
