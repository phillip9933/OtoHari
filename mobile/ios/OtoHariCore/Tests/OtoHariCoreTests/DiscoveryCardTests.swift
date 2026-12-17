import XCTest
import Foundation
@testable import OtoHariCore

final class DiscoveryCardTests: XCTestCase {
    private func preview(_ items: [Row], key: String = "top_picks") throws -> [DiscoveryCard] {
        let doc: Row = ["sections": [["key": key, "content": ["shape": "picks", "picks": ["items": items]]]]]
        let serialized = try JSONSerialization.data(withJSONObject: doc)
        let parsed = try XCTUnwrap(JSONSerialization.jsonObject(with: serialized) as? Row)
        return try XCTUnwrap(discoverGuides(parsed).first).preview(capacity: 12).cards
    }

    func testMatchesBelongToTheRightCardsWithoutDependingOnMBIDs() throws {
        let album: Row = ["title": "Signals", "artist_name": "The Slow Hours", "in_library": false]
        let rows: [Row] = [
            ["album": album, "match_pct": 94, "reasons": ["Similar artists"]],
            ["album": ["title": "Return Trip", "artist_name": "Another"], "match_pct": 93]
        ]
        let cards = try preview(rows)
        XCTAssertEqual(cards.map(\.recommendationDetail), ["94% match · Similar artists", "93% match"])
        XCTAssertEqual(cards[0].sampleItem?.artist, "The Slow Hours")
        XCTAssertEqual(cards[1].sampleItem?.title, "Return Trip")
        XCTAssertNil(cards[0].guide?.items.first?.recommendation)
        XCTAssertTrue(try preview(rows, key: "other").allSatisfy { $0.recommendationDetail.isEmpty })
    }

    func testInvalidScoresAreNotSynthesizedOrCoerced() throws {
        let invalid: [Any] = [false, true, 94.5, "94", -1, 101, NSNull()]
        let cards = try preview(invalid.map { ["match_pct": $0, "album": ["title": "No score"]] })
        XCTAssertEqual(cards.count, invalid.count)
        XCTAssertTrue(cards.allSatisfy { $0.recommendationDetail.isEmpty })
    }

    func testNoPreviewForOwnedIncompleteOrUncreditedAlbums() throws {
        let cards = try preview([
            ["album": ["title": "Owned", "artist_name": "Band", "in_library": true, "local_id": "a"]],
            ["album": ["title": "Missing ID", "artist_name": "Band", "in_library": true]],
            ["album": ["title": "Missing flag", "artist_name": "Band", "local_id": "a"]],
            ["album": ["title": "Unknown", "artist_name": " "]]
        ])
        XCTAssertEqual(cards.count, 4)
        XCTAssertTrue(cards.allSatisfy { $0.sampleItem == nil })
    }
}
