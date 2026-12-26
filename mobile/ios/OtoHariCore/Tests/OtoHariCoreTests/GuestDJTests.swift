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

    func testQueueMixLabelsKeepExistingCommandIDs() {
        let titles = ["Off", "Artist Pairs", "Similar Sounds", "Overlooked Tracks", "Related Artists", "Offline Picks"]
        XCTAssertEqual(GuestDJMode.allCases.map(\.title), titles)
        XCTAssertEqual(GuestDJMode.allCases.map(\.shortLabel), titles)
        XCTAssertEqual(GuestDJMode.allCases.map(\.rawValue), ["off", "twofer", "stretch", "deepCuts", "artistMix", "offlineLocal"])
        XCTAssertEqual(CarPlayButtonKind.guestDJ(mode: .offlineLocal, active: true, enabled: true).accessibilityLabel,
                       "Queue Mix, Offline Picks")
        XCTAssertEqual(CarPlayButtonKind.guestDJ(mode: .offlineLocal, active: false, enabled: true).accessibilityLabel,
                       "Start Queue Mix")
        let languages: [AppLanguage] = [.en, .fr, .es, .de, .it, .ja]
        XCTAssertEqual(languages.map { $0[.menuTabMix] }, ["Mix", "Mix", "Mezcla", "Mix", "Mix", "ミックス"])
    }

    func testModeMetadataAndCodableRoundTrip() throws {
        XCTAssertEqual(GuestDJMode.allCases.count, 6)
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
