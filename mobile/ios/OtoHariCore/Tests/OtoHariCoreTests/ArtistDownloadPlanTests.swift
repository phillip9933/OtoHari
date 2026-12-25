import XCTest
import Foundation
@testable import OtoHariCore

final class ArtistDownloadPlanTests: XCTestCase {
    private func makeTracks(count: Int) -> [Track] {
        (1...count).map { index in
            Track(
                id: "track-\(index)",
                title: "Song \(index)",
                artistName: "The Test Band",
                albumId: "album-\((index - 1) / 5 + 1)",
                albumTitle: "Record \((index - 1) / 5 + 1)"
            )
        }
    }

    func testFullDiscographyPreservesOrderAndDeduplicatesByID() {
        let base = makeTracks(count: 5)
        let duplicated = [base[0], base[1], base[0], base[2], base[1], base[3], base[4]]

        let selected = ArtistDownloadPlan.select(tracks: duplicated, mode: .fullDiscography)

        XCTAssertEqual(selected.map(\.id), ["track-1", "track-2", "track-3", "track-4", "track-5"])
    }

    func testTopTracksRespectsLimitAndRankedOrder() {
        let tracks = makeTracks(count: 30)

        let top20 = ArtistDownloadPlan.select(tracks: tracks, mode: .topTracks(limit: 20))
        XCTAssertEqual(top20.count, 20)
        XCTAssertEqual(top20.map(\.id), (1...20).map { "track-\($0)" })

        let allWhenFewer = ArtistDownloadPlan.select(tracks: makeTracks(count: 8), mode: .topTracks(limit: 20))
        XCTAssertEqual(allWhenFewer.count, 8)

        let zeroLimit = ArtistDownloadPlan.select(tracks: tracks, mode: .topTracks(limit: 0))
        XCTAssertTrue(zeroLimit.isEmpty)

        let negativeLimit = ArtistDownloadPlan.select(tracks: tracks, mode: .topTracks(limit: -5))
        XCTAssertTrue(negativeLimit.isEmpty)
    }

    func testShuffledMixIsDeterministicForSeedAndRespectsLimit() {
        let tracks = makeTracks(count: 40)

        let first = ArtistDownloadPlan.select(tracks: tracks, mode: .shuffledMix(limit: 25), seed: 42)
        let second = ArtistDownloadPlan.select(tracks: tracks, mode: .shuffledMix(limit: 25), seed: 42)
        let differentSeed = ArtistDownloadPlan.select(tracks: tracks, mode: .shuffledMix(limit: 25), seed: 999)

        XCTAssertEqual(first.count, 25)
        XCTAssertEqual(Set(first.map(\.id)).count, 25)
        XCTAssertEqual(first, second)
        XCTAssertNotEqual(first.map(\.id), differentSeed.map(\.id))
        XCTAssertNotEqual(first.map(\.id), Array(tracks.prefix(25)).map(\.id))
    }

    func testShuffledMixHandlesSmallEmptyAndZeroLimits() {
        let empty = ArtistDownloadPlan.select(tracks: [], mode: .shuffledMix(limit: 25), seed: 7)
        XCTAssertTrue(empty.isEmpty)

        let zero = ArtistDownloadPlan.select(tracks: makeTracks(count: 10), mode: .shuffledMix(limit: 0), seed: 7)
        XCTAssertTrue(zero.isEmpty)

        let small = makeTracks(count: 6)
        let mixedSmall = ArtistDownloadPlan.select(tracks: small, mode: .shuffledMix(limit: 25), seed: 7)
        XCTAssertEqual(mixedSmall.count, 6)
        XCTAssertEqual(Set(mixedSmall.map(\.id)), Set(small.map(\.id)))
    }

    func testModeMetadataAndCodableRoundTrip() throws {
        XCTAssertEqual(
            ArtistDownloadMode.allPresets,
            [.fullDiscography, .topTracks(limit: 20), .shuffledMix(limit: 25)]
        )
        XCTAssertEqual(ArtistDownloadMode.fullDiscography.title, "Full discography")
        XCTAssertEqual(ArtistDownloadMode.topTracks(limit: 20).title, "Top 20 tracks")
        XCTAssertEqual(ArtistDownloadMode.shuffledMix(limit: 25).title, "Shuffled 25-track mix")

        for mode in ArtistDownloadMode.allPresets {
            let encoded = try JSONEncoder().encode(mode)
            let decoded = try JSONDecoder().decode(ArtistDownloadMode.self, from: encoded)
            XCTAssertEqual(decoded, mode)
        }
    }
}
