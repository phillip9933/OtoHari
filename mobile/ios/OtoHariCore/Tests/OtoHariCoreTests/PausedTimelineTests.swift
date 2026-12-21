import XCTest
import Foundation
@testable import OtoHariCore
@testable import OtoHariPlayback

final class PausedTimelineTests: XCTestCase {
    private func queue() -> QueueSnapshot {
        let song = Track(id: "t", title: "A", artistName: "B", albumId: "", albumTitle: "", durationSeconds: 12)
        return QueueSnapshot(tracks: [song, song], index: 1, offsetMs: 2000, repeatMode: 0, next: nil)
    }

    func testLargePageWindowKeepsShuffleAndPicks() throws {
        var order = UpcomingOrder(count: 1999)
        order.insert(at: 1998, count: 1, playNext: true)
        _ = try XCTUnwrap(order.toggle(1996) { Array($0.reversed()) })
        XCTAssertEqual(order.trimHistory(current: 1996, adding: 0, windowStart: 0, repeatAll: false), 0)
        XCTAssertEqual(order.trimHistory(current: 1996, adding: 1, windowStart: 0, repeatAll: true), 0)
        XCTAssertEqual(order.trimHistory(current: 1996, adding: 1, windowStart: 0, repeatAll: false), 1946)
        XCTAssertTrue(order.shuffled && order.picked(52))
        XCTAssertEqual(Array(try XCTUnwrap(order.toggle(50)).suffix(3)), [53, 52, 51])
        XCTAssertEqual(order.trimHistory(current: 53, adding: 1, windowStart: 1946, repeatAll: false), 3)
        var small = UpcomingOrder(count: 1900)
        XCTAssertEqual(small.trimHistory(current: 1899, adding: 100, windowStart: 0, repeatAll: false), 0)
    }

    func testAbsoluteQueuePositionsSurviveRecoveryAndLocalCopiesRestart() async throws {
        let live = QueueSnapshot(tracks: queue().tracks, index: 1, offsetMs: 2400, repeatMode: 0, next: nil, windowStart: 13000)
        let data = try XCTUnwrap(live.recoveryData())
        XCTAssertEqual(QueueSnapshot.decode(data), live)
        XCTAssertFalse(live.canShareOnDN)
        XCTAssertNil(live.encoded(named: true))
        XCTAssertEqual(live.loadedCopy()?.windowStart, 0)
        XCTAssertEqual(live.downloaded(["t"])?.windowStart, 0)
        var json = try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String: Any])
        json["windowStart"] = -1
        XCTAssertNil(QueueSnapshot.decode(try JSONSerialization.data(withJSONObject: json)))
        json["windowStart"] = nil
        XCTAssertEqual(QueueSnapshot.decode(try JSONSerialization.data(withJSONObject: json))?.windowStart, 0)
        let hit = try await searchQueue(live.tracks, query: "#13002", windowStart: live.windowStart)
        XCTAssertEqual(hit.map(\.position), [1])
        let old = try await searchQueue(live.tracks, query: "#1", windowStart: live.windowStart)
        XCTAssertTrue(old.isEmpty)
        let moves = MoveRange(number: 3, first: 2, last: 4).shifted(13000)
        XCTAssertTrue(moves.startsAfterCurrent)
        let all = MoveRange(number: 3, first: 1, last: 4).shifted(13000)
        XCTAssertFalse(all.startsAfterCurrent)
        XCTAssertEqual(all.index("13001"), 0)
        XCTAssertEqual(moves.index("13002"), 1)
        XCTAssertEqual(moves.displayedPosition(1), 13002)
        XCTAssertEqual(moves.step("13002", by: 2), "13004")
        XCTAssertNil(moves.index("13003"))
    }

    func testScrubUsesLocalRailAndPreservesPreviewTime() throws {
        for x in [0.0, 6, 83, 160, 237, 314, 320] {
            let value = try XCTUnwrap(RailScrub(touch: x, railWidth: 320, length: 216))
            XCTAssertEqual(value.fraction, min(1, max(0, (x - 6) / 308)), accuracy: 0.0001)
        }
        XCTAssertNil(RailScrub(touch: 5, railWidth: 12, length: 216))
        let middle = try XCTUnwrap(RailScrub(x: 160, width: 320, length: 216))
        XCTAssertEqual(middle.seconds, 108)
        XCTAssertEqual(middle.fraction, 0.5)
        XCTAssertEqual(RailScrub(x: 75, width: 100, length: middle.length)?.seconds, 162)
        XCTAssertEqual(RailScrub(x: -1, width: 320, length: 216)?.seconds, 0)
        XCTAssertEqual(RailScrub(x: 330, width: 320, length: 216)?.seconds, 215.999)
        XCTAssertNil(RailScrub(x: .nan, width: 320, length: 216))
        XCTAssertNil(RailScrub(x: 1, width: 0, length: 216))
        XCTAssertNil(RailScrub(x: 1, width: 320, length: .infinity))
    }

    func testTVSeekBeforePlayRetainsOccurrenceAndNewPositionInSnapshot() throws {
        let original = queue()
        let data = try XCTUnwrap(original.encoded())
        let saved = try XCTUnwrap(QueueSnapshot.decode(data))
        let timeline = PausedTimeline(track: saved.tracks[saved.index], offset: Double(saved.offsetMs) / 1000)
        XCTAssertEqual(timeline.duration, 12)
        XCTAssertEqual(timeline.progress, 2.0 / 12.0, accuracy: 0.0001)
        let occurrence = UUID()
        let picker = try XCTUnwrap(SeekPreview(id: occurrence, start: timeline.position, length: timeline.duration))
        let target = picker.move(picker.initial, forward: true, large: false)
        XCTAssertNil(picker.commit(target, current: UUID(), length: timeline.duration))
        let chosen = try XCTUnwrap(picker.commit(target, current: occurrence, length: timeline.duration))
        let offset = try XCTUnwrap(timeline.seek(chosen))
        let updated = QueueSnapshot(tracks: saved.tracks, index: saved.index, offsetMs: Int64(1000 * offset),
                                    repeatMode: 0, next: nil)
        let decoded = QueueSnapshot.decode(try XCTUnwrap(updated.encoded()))
        XCTAssertEqual(decoded?.index, 1)
        XCTAssertEqual(decoded?.offsetMs, 7000)
        XCTAssertEqual(saved, original)
    }

    func testBadDurationsNeverCreateSeekControlsOrLoseOldOffsets() {
        for value: Double? in [nil, 0, -.infinity, .nan, .infinity, 604801] {
            var song = queue().tracks[0]
            song.durationSeconds = value
            let timeline = PausedTimeline(track: song, offset: 25)
            XCTAssertEqual(timeline.position, 25)
            XCTAssertEqual(timeline.duration, 0)
            XCTAssertEqual(timeline.progress, 0)
            XCTAssertNil(timeline.seek(10))
        }
    }

    func testOnlyNewSeeksAreBoundedByTheTag() throws {
        let timeline = PausedTimeline(track: queue().tracks.first, offset: 12.25)
        XCTAssertEqual(timeline.position, 12.25)
        XCTAssertEqual(timeline.progress, 1)
        XCTAssertEqual(timeline.seek(-5), 0)
        XCTAssertNil(timeline.seek(.nan))
        XCTAssertEqual(try XCTUnwrap(timeline.seek(19)), 11.999, accuracy: 0.00001)
    }

    #if canImport(AVFoundation)
    @MainActor func testEarlyPageKeepsPausedOccurrenceAndLocalCopySeparate() async throws {
        let client = try DroppedNeedle(address: "https://example.invalid/dn", clientID: "otohari-tv",
            fetch: { request, _ in
                XCTAssertTrue(request.url?.query?.contains("after=page-two") == true)
                let body = #"{"items":[{"id":"2","title":"Next song","artist_name":"Band","album_id":"record02","album_title":"Record","duration_seconds":12}]}"#
                return Reply(status: 200, data: Data(body.utf8))
            }, now: { 0 }, wait: { _ in })
        let account = DroppedNeedle.LibrarySession(client: client, token: "fixture", device: "tv")
        let player = LibraryPlayer()
        defer { player.stop() }
        let songs = Array(repeating: queue().tracks[0], count: 8)
        let next = QueueContinuation(cursor: "page-two", favorites: true, recent: false, source: nil)
        let state = QueueSnapshot(tracks: songs, index: 1, offsetMs: 2400, repeatMode: 0, next: next)
        player.load(QueueName(id: UUID(), name: "Earlier", count: 8), state: state, session: account)
        let copy = try XCTUnwrap(player.loadedSnapshot())
        XCTAssertNil(copy.next)
        XCTAssertNil(copy.savedID)
        XCTAssertNil(player.accountSnapshot())
        XCTAssertTrue(player.hasMoreSongs)
        player.loadMoreSongs(origin: UUID())
        XCTAssertNil(player.queueRefill)
        player.loadMoreSongs(origin: player.queueID)
        player.loadMoreSongs(origin: player.queueID)
        for _ in 0..<100 where player.queueRefill == .loading { try await Task.sleep(nanoseconds: 10_000_000) }
        XCTAssertFalse(player.hasMoreSongs)
        XCTAssertEqual(player.queue.count, 9)
        XCTAssertEqual(copy.tracks.count, 8)
        XCTAssertEqual(player.index, 1)
        XCTAssertEqual(player.snapshot()?.offsetMs, 2400)
        XCTAssertFalse(player.playing)

        let large = QueueSnapshot(tracks: Array(repeating: songs[0], count: 2000), index: 1998,
                                  offsetMs: 2400, repeatMode: 0, next: next)
        player.load(QueueName(id: UUID(), name: "Large", count: 2000), state: large, session: account)
        let token = player.occurrence
        player.loadMoreSongs(origin: player.queueID)
        for _ in 0..<100 where player.queueRefill == .loading { try await Task.sleep(nanoseconds: 10_000_000) }
        XCTAssertEqual(player.windowStart, 1948)
        XCTAssertEqual(player.index, 50)
        XCTAssertEqual(player.queue.count, 53)
        XCTAssertEqual(player.occurrence, token)
        XCTAssertEqual(player.loadedSnapshot()?.offsetMs, 2400)
        XCTAssertNil(player.accountSnapshot())
        XCTAssertFalse(player.playing)
    }

    @MainActor func testTransportSkipAndSeekStayPausedUntilPlay() async throws {
        let client = try DroppedNeedle(address: "https://example.invalid/dn", clientID: "otohari-tv",
            fetch: { _, _ in XCTFail("Unexpected request before Play"); throw DNError.invalidResponse },
            now: { 0 }, wait: { _ in })
        let account = DroppedNeedle.LibrarySession(client: client, token: "fixture", device: "tv")
        let player = LibraryPlayer()
        defer { player.stop() }
        player.load(QueueName(id: UUID(), name: "Test", count: 2), state: queue(), session: account)
        XCTAssertEqual(player.elapsed, "0:02 / 0:12")
        XCTAssertTrue(player.canSeek)
        player.seek(by: 5)
        XCTAssertEqual(player.progress, 7.0 / 12.0, accuracy: 0.00001)
        XCTAssertEqual(player.snapshot()?.offsetMs, 7000)
        let occurrence = player.occurrence
        player.previous()
        XCTAssertEqual(player.index, 1)
        XCTAssertEqual(player.snapshot()?.offsetMs, 0)
        XCTAssertEqual(player.occurrence, occurrence)
        XCTAssertFalse(player.playing)
        player.previous()
        XCTAssertEqual(player.index, 0)
        XCTAssertNotEqual(player.occurrence, occurrence)
        XCTAssertFalse(player.playing)
        player.next()
        XCTAssertEqual(player.index, 1)
        XCTAssertFalse(player.playing)
        XCTAssertTrue(player.canSeek)
        XCTAssertEqual(player.elapsed, "0:00 / 0:12")
        player.seek(to: 7, for: occurrence)
        XCTAssertEqual(player.position, 0)
        player.seek(to: 7, for: player.occurrence)
        XCTAssertEqual(player.position, 7)
        player.previousTrack()
        XCTAssertEqual(player.index, 0)
        XCTAssertFalse(player.playing)
    }
    #endif
}
