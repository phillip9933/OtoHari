import XCTest
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import OtoHariCore

final class ArtistArtworkSyncTests: XCTestCase {
    private let cache = ViewedMedia(
        directory: FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true),
        digest: { key in
            key.utf8.prefix(32).map { String(format: "%02x", $0) }.joined().padding(toLength: 64, withPad: "0", startingAt: 0)
        }
    )
    private let gif = Data("GIF89a012345".utf8)
    private let single = Reply(status: 200, data: Data(#"{"total":1,"items":[{"id":"a"}]}"#.utf8))

    override func tearDown() async throws { await cache.forget() }

    private func account(_ fetch: @escaping (URLRequest) async throws -> Reply) throws -> DroppedNeedle.LibrarySession {
        let client = try DroppedNeedle(address: "https://music.example/dn", clientID: "client",
                                       fetch: { call, _ in try await fetch(call) }, now: { 0 }, wait: { _ in })
        let session = DroppedNeedle.LibrarySession(client: client, token: "test", device: "phone")
        session.policy.viewedMedia = cache
        return session
    }

    func testPagesRefreshFreshImagesAndFallbackToMosaicsForMissingOrPendingPhotos() async throws {
        let first = "11111111-1111-4111-8111-111111111111"
        let second = "22222222-2222-4222-8222-222222222222"
        let third = "33333333-3333-4333-8333-333333333333"
        let page = #"{"total":4,"items":[{"id":"a","artist_mbid":"\#(first)"},{"id":"b","art_missing":true},{"id":"c","art_missing":true,"artist_mbid":"\#(second)"}],"next":"p+/"}"#
        let end = #"{"total":4,"items":[{"id":"d","artist_mbid":"\#(third)"}]}"#
        let stale = await cache.lookup(.artwork, "library/artists/a/artwork")
        await cache.store(try XCTUnwrap(stale), Data("GIF89a654321".utf8))
        var calls = [String]()
        let api = try account { [gif] request in
            let url = try XCTUnwrap(request.url)
            calls.append(url.path)
            if url.path == "/dn/api/v3/library/artists" {
                XCTAssertEqual(url.query, calls.count == 1 ? "limit=100" : "limit=100&after=p%2B/")
                return Reply(status: 200, data: Data((calls.count == 1 ? page : end).utf8))
            }
            XCTAssertEqual(request.value(forHTTPHeaderField: "Cache-Control"), "no-cache")
            XCTAssertEqual(url.query, "size=500")
            if url.path.hasSuffix(first) { return Reply(status: 202, data: Data()) }
            if url.path.hasSuffix(third) { return Reply(status: 404, data: Data()) }
            return Reply(status: 200, data: gif)
        }
        let result = try await api.syncArtistArtwork(cache: cache) { counts in
            XCTAssertEqual(counts.total, 4)
            XCTAssertLessThanOrEqual(counts.updated, counts.checked)
        }
        XCTAssertEqual(result.checked, 4)
        XCTAssertEqual(result.updated, 3)
        XCTAssertEqual(calls, ["library/artists", "covers/artist/" + first, "library/artists/a/artwork",
                               "library/artists/c/artwork", "library/artists", "covers/artist/" + third,
                               "library/artists/d/artwork"].map { "/dn/api/v3/" + $0 })
        api.policy.offlineOnly = true
        let local = await api.cachedArtwork("", artist: Pin(.artist, "a", "Artist", radioID: first), tile: nil)
        XCTAssertEqual(local, gif)
    }

    func testDisabledOfflineOrSwitchedCacheNeverRequestsArtists() async throws {
        let api = try account { _ in XCTFail(); throw DNError.invalidResponse }
        try await cache.configure(.artwork, limitMiB: 0)
        do { _ = try await api.syncArtistArtwork(cache: cache) { _ in }; XCTFail() }
        catch ArtistArtworkError.cacheDisabled {}
        try await cache.configure(.artwork, limitMiB: 32)
        api.policy.offlineOnly = true
        do { _ = try await api.syncArtistArtwork(cache: cache) { _ in }; XCTFail() }
        catch ArtistArtworkError.offline {}
        api.policy.offlineOnly = false
        api.policy.viewedMedia = nil
        do { _ = try await api.syncArtistArtwork(cache: cache) { _ in }; XCTFail() }
        catch ArtistArtworkError.cacheChanged {}
    }

    func testClearMidRequestPreventsRepopulation() async throws {
        let api = try account { [single, cache, gif] request in
            if request.url?.lastPathComponent == "artists" { return single }
            try await cache.configure(.artwork, limitMiB: 32, clear: true)
            return Reply(status: 200, data: gif)
        }
        do { _ = try await api.syncArtistArtwork(cache: cache) { _ in }; XCTFail() }
        catch ArtistArtworkError.cacheChanged {}
        let usage = await cache.usage(.artwork)
        XCTAssertEqual(usage.count, 0)
    }

    func testCancellationWhileLoadingArtworkDiscardsResponse() async throws {
        let api = try account { [single, gif] request in
            if request.url?.lastPathComponent == "artists" { return single }
            withUnsafeCurrentTask { $0?.cancel() }
            return Reply(status: 200, data: gif)
        }
        let task = Task { [cache] in try await api.syncArtistArtwork(cache: cache) { _ in } }
        do { _ = try await task.value; XCTFail() } catch is CancellationError {}
        let usage = await cache.usage(.artwork)
        XCTAssertEqual(usage.count, 0)
    }

    func testRepeatedCursorStopsPagingAndExpiredSessionIsReported() async throws {
        var visits = 0
        let api = try account { _ in
            visits += 1
            return Reply(status: 200, data: Data(#"{"total":3,"items":[{"id":"a","art_missing":true}],"next":"same"}"#.utf8))
        }
        do { _ = try await api.syncArtistArtwork(cache: cache) { _ in }; XCTFail() }
        catch ArtistArtworkError.repeatedPage {}
        XCTAssertEqual(visits, 2)
        let expired = try account { [single] request in
            request.url?.lastPathComponent == "artists" ? single : Reply(status: 401, data: Data())
        }
        do { _ = try await expired.syncArtistArtwork(cache: cache) { _ in }; XCTFail() }
        catch DNError.signedOut {}
    }
}
