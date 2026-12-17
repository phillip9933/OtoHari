import XCTest
@testable import OtoHariCore

final class QueueRefillTests: XCTestCase {
    private let first = QueueContinuation(cursor: "a", favorites: true, recent: true, source: nil, term: "Rock")
    private let song = Track(id: "1", title: "One", artistName: "Band", albumId: "", albumTitle: "")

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
