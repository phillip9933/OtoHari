import XCTest
@testable import OtoHariCore
@testable import OtoHariPlayback

final class QueueCacheTests: XCTestCase {
    func testRapidEditsKeepLastUndoWithoutCrossingReadOrDeletion() throws {
        let song = Track(id: "a", title: "Song", artistName: "Artist", albumId: "", albumTitle: "")
        func state(_ at: Int64) -> QueueSnapshot {
            QueueSnapshot(tracks: [song], index: 0, offsetMs: at, repeatMode: 0, next: nil)
        }
        let writes = CheckpointWrites()
        let load = try XCTUnwrap(writes.offer(QueueRecovery(current: state(0), previous: nil)))
        for offset in 1...100 {
            XCTAssertNil(writes.offer(QueueRecovery(current: state(Int64(offset)), previous: state(0))))
        }
        writes.barrier()
        let after = try XCTUnwrap(writes.offer(QueueRecovery(current: state(101), previous: nil)))
        let first = load()
        XCTAssertEqual(first.current, state(100))
        XCTAssertEqual(first.previous, state(0))
        XCTAssertNil(writes.offer(QueueRecovery(current: state(102), previous: nil)))
        XCTAssertEqual(after().current, state(102))
        XCTAssertNotNil(writes.offer(QueueRecovery(current: state(103), previous: nil)))
    }

    func testCacheIsScopedAndDeletionFollowsPendingWrites() async throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        XCTAssertNil(QueueCache(owner: "../invalid", directory: directory))
        let a = try XCTUnwrap(QueueCache(owner: String(repeating: "a", count: 64), directory: directory))
        let b = try XCTUnwrap(QueueCache(owner: String(repeating: "b", count: 64), directory: directory))
        let song = Track(id: "one", title: "One", artistName: "", albumId: "", albumTitle: "")
        let snapshot = QueueSnapshot(tracks: [song], index: 0, offsetMs: 1400, repeatMode: 0, next: nil,
            station: StationResume(Station(radio: try XCTUnwrap(song.soundRadio)), exhausted: false))
        a.save(snapshot)
        let first = await a.load()
        let other = await b.load()
        XCTAssertEqual(first?.current, snapshot)
        XCTAssertNil(first?.previous)
        let prior = QueueSnapshot(tracks: [song, song], index: 1, offsetMs: 7250, repeatMode: 2, next: nil)
        a.save(snapshot, previous: prior)
        let both = await a.load()
        XCTAssertEqual(both?.current, snapshot)
        XCTAssertEqual(both?.previous, prior)
        let broken = try XCTUnwrap(snapshot.encoded()) + Data("\n{".utf8)
        XCTAssertNil(QueueRecovery.decode(broken)?.previous)
        XCTAssertEqual(QueueRecovery.decode(broken)?.current, snapshot)
        XCTAssertNil(QueueRecovery.decode(Data()))
        a.save(prior, previous: snapshot)
        let swapped = await a.load()
        XCTAssertEqual(swapped?.current, prior)
        XCTAssertEqual(swapped?.previous, snapshot)
        XCTAssertNil(other)
        a.save(snapshot)
        a.save(nil)
        let afterSignOut = await a.load()
        XCTAssertNil(afterSignOut)
    }
}

extension QueueCacheTests {
    func testMigratingQueueKeepsUndoAndLeavesOtherListenersAlone() async throws {
        let base = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: base) }
        let old = base.appendingPathComponent("Caches")
        let new = base.appendingPathComponent("Support/Queues")
        let owner = String(repeating: "a", count: 64)
        let other = String(repeating: "b", count: 64)
        let source = try XCTUnwrap(QueueCache(owner: owner, directory: old))
        let neighbor = try XCTUnwrap(QueueCache(owner: other, directory: old))
        let song = Track(id: "one", title: "First", artistName: "", albumId: "", albumTitle: "")
        let now = QueueSnapshot(tracks: [song, song], index: 1, offsetMs: 18800, repeatMode: 2, next: nil)
        let prior = QueueSnapshot(tracks: [song], index: 0, offsetMs: 7900, repeatMode: 0, next: nil)
        source.save(now, previous: prior)
        neighbor.save(prior)
        let target = try XCTUnwrap(QueueCache(owner: owner, directory: new, legacyDirectory: old))
        let migrated = await target.load()
        XCTAssertEqual(migrated?.current, now)
        XCTAssertEqual(migrated?.previous, prior)
        let removed = await source.load()
        let isolated = await neighbor.load()
        XCTAssertNil(removed)
        XCTAssertEqual(isolated?.current, prior)
        let reopened = try XCTUnwrap(QueueCache(owner: owner, directory: new))
        let saved = await reopened.load()
        XCTAssertEqual(saved?.current, now)
        XCTAssertEqual(saved?.previous, prior)
        source.save(prior)
        let current = await target.load()
        XCTAssertEqual(current?.current, now)
        source.save(prior)
        target.save(prior)
        target.save(nil)
        let both = await target.load()
        let original = await source.load()
        XCTAssertNil(both)
        XCTAssertNil(original)
    }

    func testUnreadableCurrentQueueDoesNotRollBackAndSignOutClearsBoth() async throws {
        let base = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: base) }
        let old = base.appendingPathComponent("Caches")
        let owner = String(repeating: "d", count: 64)
        let file = base.appendingPathComponent("queue-" + owner)
        try FileManager.default.createDirectory(at: old, withIntermediateDirectories: true)
        let invalid = Data("unknown format".utf8)
        try invalid.write(to: file)
        let source = try XCTUnwrap(QueueCache(owner: owner, directory: old))
        let song = Track(id: "one", title: "First", artistName: "", albumId: "", albumTitle: "")
        source.save(QueueSnapshot(tracks: [song], index: 0, offsetMs: 800, repeatMode: 0, next: nil))
        let current = try XCTUnwrap(QueueCache(owner: owner, directory: base, legacyDirectory: old))
        let restored = await current.load()
        XCTAssertNil(restored)
        XCTAssertEqual(try Data(contentsOf: file), invalid)
        current.save(nil)
        let oldQueue = await source.load()
        XCTAssertNil(oldQueue)
        XCTAssertFalse(FileManager.default.fileExists(atPath: file.path))
    }
}
