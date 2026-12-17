import XCTest
@testable import OtoHariCore

final class SavedQueuesTests: XCTestCase {
    private let song = Track(id: "a", title: "Song", artistName: "Singer", albumId: "id", albumTitle: "Album")
    private let owner = "pins.v1." + String(repeating: "a", count: 64)

    func testJamReviewReadsSavedPositionWithoutRewritingAndRefusesStaleChoice() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let store = try XCTUnwrap(SavedQueues(owner: owner, root: root))
        let state = QueueSnapshot(tracks: [song, song, song], index: 1, offsetMs: 4000, repeatMode: 0, next: nil)
        let item = try await store.save("Evening", queue: state)
        let review = try await store.jamSource(item)
        XCTAssertEqual(review.name, "Evening")
        XCTAssertEqual(review.count, 2)
        XCTAssertEqual(review.queue, state)
        let unchanged = try await store.load(item.id)
        XCTAssertEqual(unchanged, state)
        _ = try await store.rename(item.id, name: "Morning")
        do { _ = try await store.jamSource(item); XCTFail() } catch JamSourceError.invalidQueue {}
        let large = QueueSnapshot(tracks: Array(repeating: song, count: 501), index: 1, offsetMs: 0, repeatMode: 0, next: nil)
        let big = try await store.save("Long queue", queue: large)
        do { _ = try await store.jamSource(big); XCTFail() } catch JamSourceError.invalidQueue {}
    }

    func testCurrentQueueComesFirstByIdentityEvenWithDuplicateNames() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let store = try XCTUnwrap(SavedQueues(owner: owner, root: root))
        let state = QueueSnapshot(tracks: [song, song], index: 1, offsetMs: 4000, repeatMode: 0, next: nil)
        _ = try await store.save("A", queue: state)
        _ = try await store.save("Mix", queue: state)
        _ = try await store.save("Mix", queue: state)
        let sorted = try await store.list()
        let current = try XCTUnwrap(sorted.last)
        let selected = try await store.list(currentID: current.id)
        XCTAssertEqual(selected, [current] + sorted.dropLast())
        let unchanged = try await store.list()
        XCTAssertEqual(unchanged, sorted)
        try await store.remove(current.id)
        let stale = try await store.list(currentID: current.id)
        XCTAssertEqual(stale, Array(sorted.dropLast()))
    }

    func testScopedOrderedSnapshotsAndRenames() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let store = try XCTUnwrap(SavedQueues(owner: owner, root: root))
        let other = try XCTUnwrap(SavedQueues(owner: String(repeating: "b", count: 64), root: root))
        let state = QueueSnapshot(tracks: [song, song], index: 1, offsetMs: 42700, repeatMode: 2, next: nil)
        let item = try await store.save("  Late / night  ", queue: state)
        XCTAssertEqual(item.name, "Late / night")
        XCTAssertEqual(item.count, 2)
        let unrelated = try await other.list()
        XCTAssertTrue(unrelated.isEmpty)
        let second = try await store.save("早朝", queue: state)
        let first = try await store.rename(item.id, name: "After dark")
        do { _ = try await store.rename(item.id, name: "  "); XCTFail() } catch {}
        let rows = try await store.list()
        XCTAssertEqual(rows, [first, second])
        let reopened = try XCTUnwrap(SavedQueues(owner: owner, root: root))
        let header = try await reopened.info(item.id)
        XCTAssertEqual(header, first)
        do { _ = try await other.info(item.id); XCTFail() } catch {}
        let loaded = try await reopened.load(item.id)
        XCTAssertEqual(loaded, state)
        try await store.remove(first.id)
        do { _ = try await store.info(first.id); XCTFail() } catch {}
        let remaining = try await store.list()
        XCTAssertEqual(remaining, [second])
        do { _ = try await store.load(first.id); XCTFail() } catch {}
    }

    func testLoadedCopyKeepsOccurrencesAndPicksWithoutSavingTheCursorOrSourceName() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let store = try XCTUnwrap(SavedQueues(owner: owner, root: root))
        var order = UpcomingOrder(count: 4)
        XCTAssertNotNil(order.toggle(1))
        order.insert(at: 2, count: 1, playNext: true)
        let next = QueueContinuation(cursor: "after", favorites: false, recent: true, source: nil)
        let live = QueueSnapshot(tracks: Array(repeating: song, count: 5), index: 1, offsetMs: 42700,
                                 repeatMode: 2, next: next, order: order, savedID: UUID())
        let copy = try XCTUnwrap(live.loadedCopy())
        let item = try await store.save("Loaded", queue: copy)
        let loaded = try await store.load(item.id)
        XCTAssertEqual(loaded, QueueSnapshot(tracks: live.tracks, index: 1, offsetMs: 42700,
                                             repeatMode: 2, next: nil, order: order))
        XCTAssertEqual(loaded.order?.picked(2), true)
        XCTAssertEqual(live.next, next)
        XCTAssertFalse(live.canShareOnDN)
        XCTAssertNil(QueueSnapshot(tracks: [song], index: -1, offsetMs: 0, repeatMode: 0, next: next).loadedCopy())
    }

    func testRejectsTruncatedAndPartialQueues() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        XCTAssertNil(SavedQueues(owner: "../wrong", root: root))
        let store = try XCTUnwrap(SavedQueues(owner: owner, root: root))
        let next = QueueContinuation(cursor: "after", favorites: false, recent: true, source: nil)
        let partial = QueueSnapshot(tracks: [song], index: 0, offsetMs: 0, repeatMode: 0, next: next)
        do { _ = try await store.save("Partial", queue: partial); XCTFail() } catch {}
        let state = QueueSnapshot(tracks: Array(repeating: song, count: 10000), index: 3, offsetMs: 1, repeatMode: 0, next: nil)
        XCTAssertEqual(state, QueueSnapshot.decode(try XCTUnwrap(state.recoveryData())))
        let excess = QueueSnapshot(tracks: state.tracks + [song], index: 3, offsetMs: 1, repeatMode: 0, next: nil)
        XCTAssertNil(excess.loadedCopy())
        XCTAssertNil(excess.recoveryData())
        do { _ = try await store.save("Excess", queue: excess); XCTFail() } catch {}
        let item = try await store.save("Full", queue: state)
        let loaded = try await store.load(item.id)
        XCTAssertEqual(loaded, state)
        let file = root.appendingPathComponent("saved-queues-" + String(repeating: "a", count: 64))
            .appendingPathComponent(item.id.uuidString + ".ohq")
        try Data([0]).write(to: file)
        let rows = try await store.list()
        XCTAssertTrue(rows.isEmpty)
        do { _ = try await store.load(item.id); XCTFail() } catch {}
    }
}
