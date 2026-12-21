import XCTest
@testable import OtoHariCore
@testable import OtoHariPlayback

final class PlayerHandoffPlaybackTests: XCTestCase {
    func testOptInIsLocalAndNameLimitUsesWholeUTF8Characters() throws {
        let preference = HandoffPreference(name: "Apple TV")
        XCTAssertFalse(preference.enabled)
        XCTAssertEqual(try JSONDecoder().decode(HandoffPreference.self, from: JSONEncoder().encode(preference)), preference)
        let name = String(repeating: "音", count: 20)
        XCTAssertEqual(HandoffPreference.validName("  " + name), name)
        XCTAssertNil(HandoffPreference.validName(name + "!"))
        XCTAssertNil(HandoffPreference.validName("\n  "))
        XCTAssertNil(HandoffPreference.validName("Room\n2"))
    }

    func testOnlyTransfersHaveDestinationsAndMoveTargetsSource() throws {
        func route(_ action: HandoffAction, move: Bool = false) -> HandoffRoute? {
            HandoffRoute(local: "this", peer: "other", action: action, moveThere: move)
        }
        let outgoing = try XCTUnwrap(route(.transfer, move: true))
        XCTAssertEqual(outgoing.target, "this")
        XCTAssertEqual(outgoing.destination, "other")
        let incoming = try XCTUnwrap(route(.transfer))
        XCTAssertEqual(incoming.target, "other")
        XCTAssertEqual(incoming.destination, "this")
        for action in [HandoffAction.pause, .play, .next, .previous] {
            let request = try XCTUnwrap(route(action))
            XCTAssertEqual(request.target, "other")
            XCTAssertNil(request.destination)
            XCTAssertNil(route(action, move: true))
        }
        XCTAssertNil(HandoffRoute(local: "this", peer: "THIS", action: .transfer, moveThere: false))
    }

    func testReceiptsSurviveRetryAndBoundReplayHistory() {
        var history = HandoffReceipts()
        let first = HandoffReceipt(id: UUID().uuidString)
        XCTAssertFalse(history.replay(first.id))
        history.remember(first)
        XCTAssertEqual(history.pending, first)
        history.acknowledged()
        XCTAssertNil(history.pending)
        let second = HandoffReceipt(id: UUID().uuidString, error: "Busy")
        history.remember(second)
        history.acknowledged()
        XCTAssertTrue(history.replay(first.id.lowercased()))
        XCTAssertEqual(history.pending, first)
        XCTAssertTrue(history.replay(second.id))
        XCTAssertEqual(history.pending, second)
        for _ in 0..<31 { history.remember(HandoffReceipt(id: UUID().uuidString)) }
        XCTAssertFalse(history.replay(first.id))
        XCTAssertTrue(history.replay(second.id))
    }

    func testOnlyLatestTransferRetainsQueueForReplay() throws {
        let song = try Track.earlierDownload(["id":"local", "title":"Song", "artist":"Artist", "album":"Album"])
        let snapshot = QueueSnapshot(tracks: [song], index: 0, offsetMs: 2000, repeatMode: 0, next: nil)
        let queue = try XCTUnwrap(HandoffQueue.capture(snapshot, playing: false))
        let first = HandoffReceipt(id: UUID().uuidString, queue: queue)
        let next = HandoffReceipt(id: UUID().uuidString, queue: queue)
        var history = HandoffReceipts()
        history.remember(first)
        history.remember(next)
        XCTAssertTrue(history.replay(first.id))
        XCTAssertNil(history.pending?.queue)
        XCTAssertNotNil(history.pending?.error)
        XCTAssertTrue(history.replay(next.id))
        XCTAssertEqual(history.pending?.queue, queue)
    }
}
