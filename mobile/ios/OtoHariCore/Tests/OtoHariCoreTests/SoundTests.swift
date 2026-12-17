import XCTest
@testable import OtoHariPlayback
@testable import OtoHariCore

final class SoundTests: XCTestCase {
    func testPeakFallbackAndDisabledPresets() {
        XCTAssertEqual(Loudness(trackGain: 6, albumPeak: 0.8).factor(.album), 1.25)
        XCTAssertEqual(Loudness(albumGain: -12).factor(.track), 1)
        XCTAssertEqual(Loudness(trackGain: .nan).factor(.track), 1)
        XCTAssertEqual(SoundSettings.presets.count, 10)
        var sound = SoundSettings(levels: [99] + Array(repeating: 0, count: 9))
        XCTAssertEqual(sound.active, Array(repeating: 0, count: 10))
        sound.enabled = true
        sound.adjust(0, by: 1)
        XCTAssertEqual(sound.active.first, 12)
        sound.adjust(0, by: -1)
        XCTAssertEqual(sound.active.first, 11)
    }

    @MainActor func testReconnectRefetchesCancelledPrefetchAndRetainsCurrentTags() async {
        let cache = LoudnessCache()
        let loaded = expectation(description: "Current tags")
        let fetching = expectation(description: "Pending prefetch")
        let refetched = expectation(description: "New prefetch")
        var pending: CheckedContinuation<Loudness, Never>?
        XCTAssertFalse(cache.lookupEnabled)
        cache.update(current: "one", next: "two", fetch: { id in
            if id == "one" { return Loudness(trackGain: -3) }
            return await withCheckedContinuation { pending = $0; fetching.fulfill() }
        }) { loaded.fulfill() }
        await fulfillment(of: [loaded, fetching], timeout: 2)
        XCTAssertTrue(cache.lookupEnabled)
        cache.cancelRequests()
        XCTAssertFalse(cache.lookupEnabled)
        cache.update(current: "one", next: "two", fetch: { id in
            XCTAssertEqual(id, "two")
            return Loudness(trackGain: -6)
        }) { refetched.fulfill() }
        pending?.resume(returning: Loudness(trackGain: 3))
        await fulfillment(of: [refetched], timeout: 2)
        XCTAssertEqual(cache.value("one").trackGain, -3)
        XCTAssertEqual(cache.value("two").trackGain, -6)
        XCTAssertTrue(cache.lookupEnabled)
    }

    @MainActor func testSkipKeepsPrefetchAndRejectsStaleAnalysis() async {
        let cache = LoudnessCache()
        let calls = expectation(description: "Only two lookups")
        calls.expectedFulfillmentCount = 2
        let ready = expectation(description: "New current song receives its gain")
        var waiting = [String: CheckedContinuation<Loudness, Never>]()
        let fetch: (String) async throws -> Loudness = { id in
            await withCheckedContinuation { continuation in
                waiting[id] = continuation
                calls.fulfill()
            }
        }
        cache.update(current: "one", next: "two", fetch: fetch) { XCTFail("Old callback") }
        await fulfillment(of: [calls], timeout: 2)
        cache.update(current: "two", next: nil, fetch: fetch) { ready.fulfill() }
        waiting["one"]?.resume(returning: Loudness(trackGain: 6))
        waiting["two"]?.resume(returning: Loudness(trackGain: -6))
        await fulfillment(of: [ready], timeout: 2)
        XCTAssertEqual(cache.value("one"), Loudness())
        XCTAssertEqual(cache.value("two").trackGain, -6)
        cache.clear()
        XCTAssertEqual(cache.value("two"), Loudness())
    }
}

extension SoundTests {
    func testManualAutoplayKeepsPauseAndRejectsAReplacedOccurrence() {
        let queue = UUID()
        let song = UUID()
        let skip = RadioAdvance(queue: queue, occurrence: song, manual: true)
        XCTAssertEqual(skip.resume(queue: queue, occurrence: song, playing: false, ended: false), false)
        XCTAssertEqual(skip.resume(queue: queue, occurrence: song, playing: true, ended: false), true)
        XCTAssertNil(skip.resume(queue: UUID(), occurrence: song, playing: true, ended: false))
        XCTAssertNil(skip.resume(queue: queue, occurrence: UUID(), playing: true, ended: false))
        let natural = RadioAdvance(queue: queue, occurrence: song, manual: false)
        XCTAssertEqual(natural.resume(queue: queue, occurrence: song, playing: false, ended: true), true)
        XCTAssertNil(natural.resume(queue: queue, occurrence: song, playing: true, ended: false))
    }

    @MainActor func testAutoplayRetryAfterFailureAndEmptyPlan() async {
        let radio = QueueRadio()
        let song = Track(id: "a", title: "", artistName: "", albumId: "", albumTitle: "")
        let next = Track(id: "b", title: "", artistName: "", albumId: "", albumTitle: "")
        XCTAssertFalse(RadioStatus.finding.canRetry)
        for expected in [RadioStatus.failed, .empty] {
            let response = expectation(description: "Recoverable result")
            radio.start([song], plan: { _ in
                if expected == .failed { throw URLError(.timedOut) }
                return []
            }) { additions, status in
                XCTAssertNil(additions)
                XCTAssertEqual(status, expected)
                XCTAssertTrue(status?.canRetry == true)
                response.fulfill()
            }
            await fulfillment(of: [response], timeout: 2)
        }
        let finished = expectation(description: "One new song")
        radio.start([song], plan: { _ in [next] }) { additions, status in
            XCTAssertNil(status)
            XCTAssertEqual(additions?.map { $0.id }, ["b"])
            finished.fulfill()
        }
        radio.start([song], plan: { _ in XCTFail("Duplicate retry"); return [] }) { _, _ in XCTFail() }
        await fulfillment(of: [finished], timeout: 2)
    }

    @MainActor func testChangedQueueDiscardsLateRadio() async {
        let radio = QueueRadio()
        let song = Track(id: "a", title: "", artistName: "", albumId: "", albumTitle: "")
        let started = expectation(description: "Planning")
        let finished = expectation(description: "Replacement")
        var release: CheckedContinuation<[Track], Never>?
        radio.start([song], plan: { _ in
            await withCheckedContinuation { continuation in
                release = continuation
                started.fulfill()
            }
        }) { _, _ in XCTFail("Cancelled radio resumed playback") }
        await fulfillment(of: [started], timeout: 2)
        radio.cancel()
        release?.resume(returning: [song])
        radio.start([song], plan: { _ in [] }) { additions, status in
            XCTAssertNil(additions)
            XCTAssertEqual(status, .empty)
            finished.fulfill()
        }
        await fulfillment(of: [finished], timeout: 2)
    }
}
