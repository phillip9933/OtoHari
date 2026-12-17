import XCTest
@testable import OtoHariCore
@testable import OtoHariPlayback

final class QueueCoversTests: ClientFixture {
    func testKeysDoNotCrossAccountsAlbumsOrOfflineMode() throws {
        let first = DroppedNeedle.LibrarySession(client: try fixture(), token: "a", device: "Phone")
        let second = DroppedNeedle.LibrarySession(client: try fixture(), token: "b", device: "Phone")
        let key = try XCTUnwrap(QueueCoverKey(first, album: "A", online: true))
        XCTAssertEqual(key, QueueCoverKey(first, album: "A", online: true))
        XCTAssertNotEqual(key, QueueCoverKey(second, album: "A", online: true))
        XCTAssertNotEqual(key, QueueCoverKey(first, album: "B", online: true))
        XCTAssertNotEqual(key, QueueCoverKey(first, album: "A", online: false))
        XCTAssertNil(QueueCoverKey(first, album: "", online: true))
        XCTAssertNil(QueueCoverKey(first, album: "../A", online: true))
    }

    @MainActor
    func testDecodedCoversAreSharedBoundedAndCleared() async {
        let covers = QueueCovers<String, Int>(capacity: 2)
        var reads = 0
        for id in ["A", "B", "A", "C", "A"] {
            let value = await covers.image(id) { reads += 1; return reads }
            if id == "A" { XCTAssertEqual(value, 1) }
        }
        XCTAssertEqual(reads, 3)
        let evicted = await covers.image("B") { 7 }
        XCTAssertEqual(evicted, 7)
        covers.clear()
        let refreshed = await covers.image("A") { 8 }
        XCTAssertEqual(refreshed, 8)
    }

    @MainActor
    func testCancelledRowCannotReleaseAnotherListenerOrConsumeAnotherSlot() async {
        let covers = QueueCovers<String, Int>(parallelism: 1)
        let started = expectation(description: "A started")
        var release: CheckedContinuation<Void, Never>?
        let first = Task {
            await covers.image("A") {
                await withCheckedContinuation { release = $0; started.fulfill() }
                return Task.isCancelled ? -1 : 1
            }
        }
        await fulfillment(of: [started], timeout: 2)
        let enqueued = expectation(description: "Both additional rows entered the loader")
        enqueued.expectedFulfillmentCount = 2
        let second = Task {
            enqueued.fulfill()
            return await covers.image("A") { 99 }
        }
        let other = Task {
            enqueued.fulfill()
            return await covers.image("B") { release == nil ? 2 : -2 }
        }
        await fulfillment(of: [enqueued], timeout: 2)
        first.cancel()
        release?.resume()
        release = nil
        let results = await [first.value, second.value, other.value]
        XCTAssertEqual(results, [nil, 1, 2])
    }

    @MainActor
    func testLateResultAfterClearCannotPoisonNewRequest() async {
        let covers = QueueCovers<String, Int>()
        let started = expectation(description: "A started")
        var release: CheckedContinuation<Void, Never>?
        let old = Task {
            await covers.image("A") {
                await withCheckedContinuation { release = $0; started.fulfill() }
                return 1
            }
        }
        await fulfillment(of: [started], timeout: 2)
        covers.clear()
        let next = await covers.image("A") { 2 }
        release?.resume()
        let result = await old.value
        XCTAssertNil(result)
        XCTAssertEqual(next, 2)
        let cached = await covers.image("A") { 99 }
        XCTAssertEqual(cached, 2)
    }
}
