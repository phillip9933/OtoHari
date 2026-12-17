import XCTest
@testable import OtoHariCore
@testable import OtoHariPlayback

final class StationFeedTests: XCTestCase {
    private let song = Track(id: "seed", title: "", artistName: "", albumId: "", albumTitle: "")

    @MainActor private func waitFor(_ ready: () -> Bool) async {
        for _ in 0..<1000 {
            if ready() { return }
            await Task.yield()
        }
        XCTFail("Station task did not reach expected state")
    }

    func testLateStationSongsRespectPlaybackIntent() {
        XCTAssertEqual(StationHandoff.decide(ended: true, resumeOnRefill: true, skip: false, hasNext: true), .play)
        XCTAssertEqual(StationHandoff.decide(ended: true, resumeOnRefill: false, skip: false, hasNext: true), .cue)
        XCTAssertEqual(StationHandoff.decide(ended: true, resumeOnRefill: false, skip: true, hasNext: true), .cue)
        XCTAssertEqual(StationHandoff.decide(ended: true, resumeOnRefill: false, skip: false, hasNext: false), .stay)
        XCTAssertEqual(StationHandoff.decide(ended: true, resumeOnRefill: true, skip: false, hasNext: false), .stop)
        XCTAssertEqual(StationHandoff.decide(ended: false, resumeOnRefill: false, skip: false, hasNext: true), .stay)
        XCTAssertEqual(StationHandoff.decide(ended: false, resumeOnRefill: false, skip: true, hasNext: true), .play)
        XCTAssertEqual(StationHandoff.decide(ended: false, resumeOnRefill: false, skip: true, hasNext: false), .stop)
    }

    func testStationNextRespectsPauseNoMatchesAndEndOfPlayback() {
        for playing in [true, false] {
            XCTAssertEqual(StationHandoff.decide(ended: false, resumeOnRefill: false, skip: false,
                hasNext: true, manualNext: true, playing: playing), playing ? .play : .cue)
            XCTAssertEqual(StationHandoff.decide(ended: false, resumeOnRefill: false, skip: false,
                hasNext: false, manualNext: true, playing: playing), .stay)
            XCTAssertEqual(StationHandoff.decide(ended: true, resumeOnRefill: false, skip: false,
                hasNext: true, manualNext: true, playing: playing), .cue)
        }
    }

    @MainActor func testRepeatedNextJoinsStationRequestForOneOccurrence() async throws {
        let station = Station(radio: try XCTUnwrap(song.soundRadio))
        let feed = StationFeed()
        feed.attach(station)
        var requests = PlaybackRequests()
        let occurrence = UUID()
        var pending: CheckedContinuation<[Track], Never>?
        var calls = 0
        var results = [Bool]()
        func load(_ retry: Bool) {
            if retry { requests.requestNextPage(occurrence: occurrence) }
            feed.request([song], index: 0, vote: nil, retry: retry, plan: { _, _ in
                calls += 1
                return await withCheckedContinuation { pending = $0 }
            }, currentIndex: { 0 }) { _, _ in
                results.append(requests.takeNextPage(occurrence: occurrence, stillLast: true))
            }
        }
        for cancel in [false, true] {
            load(false)
            await waitFor { pending != nil }
            load(true)
            load(true)
            if cancel { requests.cancel() }
            pending?.resume(returning: [song])
            pending = nil
            await waitFor { !feed.waiting }
            XCTAssertFalse(requests.takeNextPage(occurrence: occurrence, stillLast: true))
        }
        XCTAssertEqual(calls, 2)
        XCTAssertEqual(results, [true, false])
    }

    @MainActor func testStaleVoteAndDetachedQueueCannotApply() async throws {
        let feed = StationFeed()
        let station = Station(radio: try XCTUnwrap(song.soundRadio))
        feed.attach(station)
        var index = 0, deliveries = 0, calls = 0
        var pending = [CheckedContinuation<[Track], Never>]()
        func start(_ count: Int, _ vote: StationVote? = nil) {
            feed.request(Array(repeating: song, count: count), index: index, vote: vote, retry: false, plan: { _, _ in
                calls += 1
                return await withCheckedContinuation { pending.append($0) }
            }, currentIndex: { index }) { rows, _ in
                XCTAssertNil(rows)
                deliveries += 1
            }
        }
        start(7)
        XCTAssertFalse(feed.waiting)
        start(6)
        start(6)
        await waitFor { pending.count == 1 }
        XCTAssertEqual(calls, 1)
        start(6, .less)
        await waitFor { pending.count == 2 }
        index = 1
        XCTAssertEqual(pending.count, 2)
        pending.forEach { $0.resume(returning: [song]) }
        pending = []
        await waitFor { !feed.waiting }
        XCTAssertEqual(deliveries, 1)
        XCTAssertEqual(feed.status?.station, station)
        start(6)
        await waitFor { pending.count == 1 }
        feed.attach(nil)
        pending.forEach { $0.resume(returning: [song]) }
        await Task.yield()
        XCTAssertNil(feed.status)
        XCTAssertEqual(deliveries, 1)
    }

    @MainActor func testFailureAndEmptyResultsDoNotSpin() async throws {
        let feed = StationFeed()
        feed.attach(Station(radio: try XCTUnwrap(song.soundRadio)))
        var calls = 0
        func request(_ retry: Bool) {
            feed.request([song], index: 0, vote: nil, retry: retry, plan: { _, _ in
                calls += 1
                if calls == 1 { throw DNError.invalidResponse }
                return []
            }, currentIndex: { 0 }) { _, _ in }
        }
        request(false)
        await waitFor { !feed.waiting }
        XCTAssertEqual(feed.status?.phase, .failed)
        request(false)
        XCTAssertFalse(feed.waiting)
        request(true)
        await waitFor { !feed.waiting }
        XCTAssertEqual(feed.status?.phase, .exhausted)
        request(false)
        XCTAssertFalse(feed.waiting)
        XCTAssertEqual(calls, 2)
    }

    @MainActor func testRestoresOnlyCommittedChoicesAndWaitsWhenExhausted() async throws {
        let feed = StationFeed()
        let radio = Station(radio: try XCTUnwrap(song.soundRadio)).voting("old", .more)
        let exhausted = StationResume(radio, exhausted: true)
        feed.restore(exhausted)
        var pending: CheckedContinuation<[Track], Never>?
        var delivered = 0
        func request(_ vote: StationVote? = nil) {
            feed.request([song], index: 0, vote: vote, retry: false, plan: { _, _ in
                if vote == .less { return await withCheckedContinuation { pending = $0 } }
                return [self.song]
            }, currentIndex: { 0 }) { _, _ in delivered += 1 }
        }
        request()
        XCTAssertFalse(feed.waiting)
        request(.less)
        await waitFor { pending != nil }
        XCTAssertEqual(feed.snapshot, exhausted)
        feed.restore(feed.snapshot)
        pending?.resume(returning: [song])
        await Task.yield()
        XCTAssertEqual(delivered, 0)
        XCTAssertEqual(feed.status?.phase, .exhausted)
        request(.more)
        await waitFor { !feed.waiting }
        XCTAssertEqual(delivered, 1)
        XCTAssertEqual(feed.snapshot, StationResume(radio.voting(song.id, .more), exhausted: false))
        feed.restore(nil)
        XCTAssertNil(feed.snapshot)
    }

    @MainActor func testExpiredFailureRetriesOnResumingNearTail() async throws {
        var now: TimeInterval = 0, calls = 0
        let feed = StationFeed(now: { now })
        feed.restore(StationResume(Station(radio: try XCTUnwrap(song.soundRadio)), exhausted: false))
        func checkTail(_ count: Int) {
            feed.request(Array(repeating: song, count: count), index: 0, vote: nil, retry: false, plan: { _, _ in
                calls += 1
                if calls == 1 { throw CancellationError() }
                return [self.song]
            }, currentIndex: { 0 }) { _, _ in }
        }
        checkTail(1)
        await waitFor { !feed.waiting }
        XCTAssertEqual(feed.status?.phase, .failed)
        now = 59
        checkTail(1)
        XCTAssertFalse(feed.waiting)
        now = 70
        checkTail(7)
        XCTAssertFalse(feed.waiting)
        checkTail(6)
        await waitFor { !feed.waiting }
        XCTAssertEqual(feed.status?.phase, .ready)
        XCTAssertEqual(calls, 2)
    }
}
