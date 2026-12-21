import XCTest
@testable import OtoHariCore

final class QueueRefillTests: XCTestCase {
    private let first = QueueContinuation(cursor: "a", favorites: true, recent: true, source: nil, term: "Rock")
    private let song = Track(id: "1", title: "One", artistName: "Band", albumId: "", albumTitle: "")

    func testTrimmedQueueCountsOnlyRetainedRowsAsLoaded() {
        let window = QueueCount(windowStart: 1948, loaded: 53, next: first)
        XCTAssertEqual(window.position(index: 50, language: .en), "1999 of 2001+ · 53 loaded · From #1949")
        let end = QueueCount(windowStart: 1948, loaded: 53, next: nil)
        XCTAssertEqual(end.position(index: 50, language: .en), "1999 of 2001 · 53 loaded · From #1949")
        XCTAssertEqual(QueueCount(windowStart: 0, loaded: 8, next: first).position(index: 1, language: .en), "2 of 8 loaded")
        XCTAssertEqual(QueueCount(windowStart: 0, loaded: 8, next: nil).position(index: 1, language: .en), "2 of 8")
        let next = QueueContinuation(cursor: "b", favorites: false, recent: false, source: nil, extent: QueueExtent(consumed: 8, total: 500))
        XCTAssertEqual(QueueCount(windowStart: 0, loaded: 8, next: next).position(index: 1, language: .ja), "2 / 500 · 8件読み込み済み")
    }

    func testUnreadableCountDoesNotDiscardQueueOrChangeQuery() throws {
        let state = QueueSnapshot(tracks: [song], index: 0, offsetMs: 2000, repeatMode: 0, next: first)
        let bytes = try XCTUnwrap(state.encoded())
        var object = try XCTUnwrap(JSONSerialization.jsonObject(with: bytes) as? [String: Any])
        var next = try XCTUnwrap(object["next"] as? [String: Any])
        for invalid: Any in ["bad", ["total": "500"], ["consumed": 1, "total": 3.5], ["consumed": 5, "total": 5]] {
            next["extent"] = invalid
            object["next"] = next
            let restored = try XCTUnwrap(QueueSnapshot.decode(try JSONSerialization.data(withJSONObject: object)))
            XCTAssertEqual(restored.next, first)
            XCTAssertEqual(restored.tracks.map(\.id), [song.id])
            XCTAssertEqual(restored.offsetMs, 2000)
        }
        next["cursor"] = false
        object["next"] = next
        XCTAssertNil(QueueSnapshot.decode(try JSONSerialization.data(withJSONObject: object)))
    }

    func testInvalidOrMissingTotalsAllowPlaybackWithoutAnInventedTotal() throws {
        for invalid in ["null", "-1", "0", "1", "false", #""500""#, "9223372036854775807"] {
            let raw = #"{"items":[{"id":"1","title":"First","artist_name":"A","album_title":"Two","album_id":"b"}],"next":"part2","total":\#(invalid)}"#
            let page = try Reply(status: 200, data: Data(raw.utf8)).decode(TrackPage.self)
            XCTAssertNil(page.extent)
            XCTAssertEqual(page.next, "part2")
        }
        let current = try XCTUnwrap(QueueExtent(consumed: 10, total: 500))
        XCTAssertNil(current.appending(QueueExtent(consumed: 1, total: 501)))
        XCTAssertNil(current.appending(QueueExtent(consumed: 490, total: 500)))
        var caption = PlayerTile(.text, 0, 0, 10, 4)
        caption.template = "{position}/{count}"
        let count = QueueCount(windowStart: 0, loaded: 8, next: first)
        XCTAssertEqual(count.label, "8+")
        XCTAssertEqual(caption.caption(title: "", artist: "", album: "", index: 1, count: count.total, moreUnknown: count.unknown), "2/8+")
    }

    @MainActor func testRetryAfterFailurePreservesSourceAndChecksEditsInFlight() async throws {
        var queue = [Track]()
        do {
            _ = try await first.upcomingPage(current: { queue }) { _ in throw DNError.invalidResponse }
            XCTFail("Failed page was treated as the end of the queue")
        } catch DNError.invalidResponse {}
        let other = Track(id: "2", title: "Two", artistName: "Band", albumId: "", albumTitle: "")
        var calls = [QueueContinuation]()
        let page = try await first.upcomingPage(current: { queue }) { request in
            calls.append(request)
            if calls.count == 1 {
                queue = [song, song]
                return TrackPage(items: [song], next: "b")
            }
            return TrackPage(items: [song, other, other], next: "c")
        }
        XCTAssertEqual(calls, [first, first.advanced(to: "b")])
        XCTAssertEqual(queue, [song, song])
        XCTAssertEqual(page.additions, [other])
        XCTAssertEqual(page.next, first.advanced(to: "c"))
    }

    @MainActor func testEmptyPagesPauseAtBudgetAndContinueAtNextCursor() async throws {
        var calls = 0
        let result = try await first.upcomingPage(current: { [] }) { _ in
            calls += 1
            return TrackPage(items: [], next: String(calls))
        }
        XCTAssertEqual(calls, 4)
        XCTAssertTrue(result.additions.isEmpty)
        let request = try XCTUnwrap(result.next)
        XCTAssertEqual(request, first.advanced(to: "4"))
        let last = try await request.upcomingPage(current: { [song] }) { _ in TrackPage(items: [song], next: nil) }
        XCTAssertTrue(last.additions.isEmpty)
        XCTAssertNil(last.next)
    }

    @MainActor func testCursorCycleDoesNotSpin() async throws {
        var calls = 0
        do {
            _ = try await first.upcomingPage(current: { [] }) { _ in
                calls += 1
                return TrackPage(items: [], next: calls == 1 ? "b" : "a")
            }
            XCTFail("Accepted a cycle")
        } catch DNError.invalidResponse {}
        XCTAssertEqual(calls, 2)
    }
}

final class QueueRefillClientTests: ClientFixture {
    @MainActor func testQueryCountAndRestoreSurviveEditsAndOverlappingPages() async throws {
        let one = #"{"id":"1","title":"First","artist_name":"A","album_title":"Two","album_id":"b"}"#
        let two = one.replacingOccurrences(of: #""1""#, with: #""2""#)
        let start = #"{"items":[\#(one)],"next":"second","total":500}"#
        let overlap = #"{"items":[\#(one)],"next":"third","total":500}"#
        let following = #"{"items":[\#(one),\#(two)],"next":"fourth","total":500}"#
        let session = try await fixture(providers, challenge, token, start, overlap, following)
            .link(name: "TV") { _ in }
        let source = BrowseSource(.tracks, query: "Rock")
        let page = try await source.load(session, layout: HomeLayout())
        let initial = try XCTUnwrap(source.continuation(page.next, extent: page.extent))
        XCTAssertEqual(QueueCount(windowStart: 0, loaded: page.tracks.count, next: initial).label, "500")
        let state = QueueSnapshot(tracks: page.tracks + [Track(id: "extra", title: "Local", artistName: "Band", albumId: "", albumTitle: "")], index: 0, offsetMs: 2000, repeatMode: 0, next: initial)
        let restored = try XCTUnwrap(QueueSnapshot.decode(try XCTUnwrap(state.encoded())))
        let cursor = try XCTUnwrap(restored.next)
        XCTAssertEqual(QueueCount(windowStart: 0, loaded: restored.tracks.count, next: cursor).label, "501")
        XCTAssertNil(restored.loadedCopy()?.next)
        let refill = try await cursor.upcomingPage(current: { restored.tracks }) { try await $0.load(session) }
        XCTAssertEqual(refill.additions.map(\.id), ["2"])
        XCTAssertEqual(refill.next?.extent?.remaining, 496)
        XCTAssertEqual(QueueCount(windowStart: 1, loaded: 2, next: refill.next).label, "499")
        XCTAssertEqual(QueueCount(windowStart: 1, loaded: 2, next: nil).label, "3")
        XCTAssertEqual(calls.filter { $0.url?.path.hasSuffix("/library/tracks") == true }.count, 3)
    }

    @MainActor func testRatedHomeRetryRetainsSortAndSkipsAnOverlappingPage() async throws {
        let first = #"{"items":[{"id":"1","title":"First","artist_name":"A","album_title":"Two","album_id":"b"}],"next":"part2"}"#
        let duplicate = first.replacingOccurrences(of: "part2", with: "part3")
        let last = #"{"items":[{"id":"2","title":"Second","artist_name":"A","album_title":"Two","album_id":"b"}]}"#
        let session = try await fixture(providers, challenge, token, first, "missing", duplicate, last)
            .link(name: "TV") { _ in }
        let home = try await session.homePicks([.rated])
        let songs = home.songs(.rated)
        XCTAssertEqual(songs.map(\.id), ["1"])
        let next = try XCTUnwrap(home.continuation(.rated))
        do {
            _ = try await next.upcomingPage(current: { songs }) { try await $0.load(session) }
            XCTFail("The unavailable page should be retryable")
        } catch {}
        let page = try await next.upcomingPage(current: { songs }) { try await $0.load(session) }
        XCTAssertEqual(page.additions.map(\.id), ["2"])
        XCTAssertNil(page.next)
        let urls = calls.dropFirst(4).compactMap { $0.url?.absoluteString }
        XCTAssertEqual(urls.count, 3)
        XCTAssertEqual(urls.first, urls.dropFirst().first)
        XCTAssertTrue(urls.first?.contains("after=part2") == true)
        XCTAssertTrue(urls.last?.contains("after=part3") == true)
        XCTAssertTrue(urls.allSatisfy { $0.contains("rating=4") && $0.contains("sort=date_added") })
    }
}
