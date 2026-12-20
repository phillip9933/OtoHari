import XCTest
@testable import OtoHariCore

final class PinnedRadioTests: XCTestCase {
    func testRadioRequestIncludesExcludedStationTracks() throws {
        let pin = Pin(.radio, "album:rg-123", "Seed Album", "Library radio")
        let req = try pin.radioRequest(excludeTrackIDs: ["t1", "t2", "t1", ""])
        XCTAssertEqual(req["seed_type"] as? String, "album")
        XCTAssertEqual(req["seed_id"] as? String, "rg-123")
        let history = try XCTUnwrap(req["station_tracks"] as? [[String: String]])
        XCTAssertEqual(history, [["local_track_id": "t1"], ["local_track_id": "t2"]])

        let clean = try pin.radioRequest()
        XCTAssertNil(clean["station_tracks"])
    }
}
