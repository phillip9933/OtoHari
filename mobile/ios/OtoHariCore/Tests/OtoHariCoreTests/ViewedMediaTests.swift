import XCTest
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import OtoHariCore

final class ViewedMediaTests: XCTestCase {
    private let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
    private let gif = Data("GIF89a012345".utf8)
    private let text = Data(#"{"text":"hello"}"#.utf8)
    private let song = Track(id: "private-track", title: "Song", artistName: "", albumId: "a", albumTitle: "")
    private var requests = 0
    private final class Clock: @unchecked Sendable { var value: Int64 = 123 }
    private let clock = Clock()

    private func cache(_ location: URL? = nil) -> ViewedMedia {
        ViewedMedia(directory: location ?? root, digest: { key in
            // Stable, distinct fixture keys even on test hosts without CryptoKit.
            key.utf8.prefix(32).map { String(format: "%02x", $0) }.joined().padding(toLength: 64, withPad: "0", startingAt: 0)
        }, now: { [clock] in clock.value })
    }

    private func account(_ store: ViewedMedia, fetch: @escaping () throws -> Reply) throws -> DroppedNeedle.LibrarySession {
        let client = try DroppedNeedle(address: "https://music.example/dn", clientID: "client", fetch: { _, _ in
            self.requests += 1
            return try fetch()
        }, now: { 0 }, wait: { _ in })
        let session = DroppedNeedle.LibrarySession(client: client, token: "test", device: "TV")
        session.policy.viewedMedia = store
        return session
    }

    override func tearDown() async throws { await cache().forget() }

    func testAlbumVersionsReplaceOnlyTheChangedCoverAndRetainOfflineAccess() async throws {
        var version = "42"
        var versions: [String?] = []
        let store = cache()
        let client = try DroppedNeedle(address: "https://music.example/dn", clientID: "client", fetch: { request, _ in
            let url = try XCTUnwrap(request.url)
            if url.path.hasSuffix("/library/albums") {
                let rows = #"{"items":[{"id":"a","cover_version":\#(version)},{"id":"other","cover_version":"bad"}]}"#
                return Reply(status: 200, data: Data(rows.utf8))
            }
            XCTAssertEqual(url.path, "/dn/api/v3/covers/album/a")
            let query = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []
            XCTAssertEqual(query.first { $0.name == "size" }?.value, "500")
            versions.append(query.first { $0.name == "v" }?.value)
            return Reply(status: 200, data: self.gif + Data([UInt8(versions.count)]))
        }, now: { 0 }, wait: { _ in })
        let api = DroppedNeedle.LibrarySession(client: client, token: "test", device: "TV")
        api.policy.viewedMedia = store
        _ = try await api.cover(albumId: "a") // DN 3.5
        _ = try await api.read("library/albums")
        XCTAssertNil(api.coverVersion("other"))
        let first = try await api.cover(albumId: "a")
        let same = try await api.cover(song)
        XCTAssertEqual(first, same)
        version = "9007199254740993"
        _ = try await api.read("library/albums")
        let latest = try await api.cover(song)
        XCTAssertNotEqual(first, latest)
        XCTAssertEqual(versions, [nil, "42", version])
        let cached = await api.cachedArtwork("a", artist: nil, tile: nil)
        XCTAssertEqual(cached, latest)
        let usage = await store.usage(.artwork)
        XCTAssertEqual(usage.count, 1)
    }

    func testRechecksUnversionedLyricCacheOnce() async throws {
        let store = cache()
        let ticket = await store.lookup(.lyrics, "library/tracks/private-track/lyrics")!
        await store.store(ticket, text)
        let api = try account(store) { Reply(status: 200, data: Data(#"{"text":"updated"}"#.utf8)) }
        for _ in 0..<2 {
            let lines = try await api.lyrics(song)
            XCTAssertEqual(lines.first?.text, "updated")
        }
        XCTAssertEqual(requests, 1)
    }

    func testArchiveRefreshChecksAdminAndAlbumThenReplacesOnlyOneCachedImage() async throws {
        let group = "11111111-1111-4111-8111-111111111111"
        let record = #"{"id":"a","release_group_mbid":"\#(group)"}"#
        let admin = #"{"id":"u","role":"admin"}"#
        let user = #"{"id":"u","role":"trusted"}"#
        let digest = String(repeating: "a", count: 64)
        let outcome = #"{"outcome":"found","has_local_art":true,"prefer_local_cover_art":true,"cover_hash":"\#(digest)"}"#
        let images = ["GIF89a012345", "GIF89a678912", "GIF89a567890"]
        let replies = [images[0], images[1], record, user, admin, user, admin, record.replacingOccurrences(of: group, with: ""),
                       admin, record, outcome, images[2]]
        var calls = [URLRequest]()
        let client = try DroppedNeedle(address: "https://music.example/dn", clientID: "client", fetch: { request, _ in
            calls.append(request)
            return Reply(status: 200, data: Data(replies[calls.count - 1].utf8))
        }, now: { 0 }, wait: { _ in })
        let api = DroppedNeedle.LibrarySession(client: client, token: "test", device: "TV")
        api.policy.viewedMedia = cache()
        _ = try await api.cover(albumId: "a")
        _ = try await api.cover(albumId: "b")
        let pin = Pin(.album, "a", "Record")
        let profile = try await api.albumProfile(pin)
        let none = try await api.albumCoverTarget(pin, profile: profile)
        XCTAssertNil(none)
        let choice = try await api.albumCoverTarget(pin, profile: profile)
        let target = try XCTUnwrap(choice)
        for _ in 0..<2 {
            do { _ = try await api.refreshAlbumCover(target); XCTFail() } catch is RequestChanged {}
        }
        XCTAssertTrue(calls.allSatisfy { $0.httpMethod == "GET" })
        let result = try await api.refreshAlbumCover(target)
        XCTAssertTrue(result.contains("prefers local artwork"))
        let posts = calls.filter { $0.httpMethod == "POST" }
        XCTAssertEqual(posts.count, 1)
        XCTAssertEqual(posts.first?.url?.path, "/dn/api/v3/covers/refresh")
        XCTAssertEqual(posts.first?.httpBody, Data(#"{"local_album_id":"a"}"#.utf8))
        XCTAssertEqual(calls.last?.value(forHTTPHeaderField: "Cache-Control"), "no-cache")
        let refreshed = await api.cachedArtwork("a", artist: nil, tile: nil)
        let other = await api.cachedArtwork("b", artist: nil, tile: nil)
        XCTAssertEqual(refreshed, Data(images[2].utf8))
        XCTAssertEqual(other, Data(images[1].utf8))
    }

    func testResolvedPlaylistArtIsAvailableOfflineByTrackIDOnly() async throws {
        let song = Track(id: "file", title: "Song", artistName: "", albumId: "", albumTitle: "")
        let api = try account(cache()) {
            if self.requests == 1 {
                return Reply(status: 200, data: Data(#"{"items":[{"id":"file","album_id":"known"}]}"#.utf8))
            }
            return Reply(status: 200, data: self.gif)
        }
        let result = try await api.cover(song)
        XCTAssertEqual(result, gif)
        let offline = try account(cache()) { throw DNError.invalidResponse }
        offline.policy.offlineOnly = true
        let other = Track(id: "other", title: "Song", artistName: "", albumId: "", albumTitle: "")
        let hit = try await offline.cover(song)
        let miss = try await offline.cover(other)
        XCTAssertEqual(hit, gif)
        XCTAssertNil(miss)
        XCTAssertEqual(requests, 2)
    }

    func testArtworkAcrossRestartWithLivePlaylistChecks() async throws {
        let session = try account(cache()) { Reply(status: 200, data: self.gif) }
        let first = try await session.cover(song)
        let second = try await session.artwork("album:a")
        XCTAssertEqual(first, gif)
        XCTAssertEqual(first, second)
        XCTAssertEqual(requests, 1)
        _ = try await session.artwork("playlist:one")
        _ = try await session.artwork("playlist:one")
        XCTAssertEqual(requests, 3)
        let restored = try account(cache()) { throw DNError.invalidResponse }
        restored.policy.offlineOnly = true
        let offline = try await restored.cover(song)
        XCTAssertEqual(offline, gif)
        let other = try account(cache(root.appendingPathComponent("other"))) { throw DNError.invalidResponse }
        let miss = await other.cachedArtwork("a", artist: nil, tile: nil)
        XCTAssertNil(miss)
    }

    func testClearDisableAndSignOutFenceLateResponses() async throws {
        let store = cache()
        let old = await store.lookup(.lyrics, "a")!
        let art = await store.lookup(.artwork, "b")!
        await store.store(art, gif)
        try await store.configure(.lyrics, limitMiB: 8, clear: true)
        await store.store(old, text)
        let empty = await store.usage(.lyrics)
        let kept = await store.usage(.artwork)
        XCTAssertEqual(empty.count, 0)
        XCTAssertEqual(kept.count, 1)
        try await store.configure(.lyrics, limitMiB: 0)
        let disabled = await cache().lookup(.lyrics, "a")
        XCTAssertNil(disabled)
        await store.forget()
        await store.store(art, gif)
        XCTAssertFalse(FileManager.default.fileExists(atPath: root.path))
    }

    func testLimitsEvictLeastRecentlyReadAndRejectInvalidData() async throws {
        let store = cache()
        let bad = await store.lookup(.artwork, "bad")!
        await store.store(bad, Data("<html>not an image</html>".utf8))
        let usage = await store.usage(.artwork)
        XCTAssertEqual(usage.count, 0)
        let large = Data(("{\"text\":\"" + String(repeating: "x", count: 490000) + "\"}").utf8)
        for id in 1...5 {
            let entry = await store.lookup(.lyrics, String(id))!
            await store.store(entry, large)
        }
        _ = await store.lookup(.lyrics, "1")
        try await store.configure(.lyrics, limitMiB: 2)
        let reduced = await store.usage(.lyrics)
        let evicted = await store.lookup(.lyrics, "2")
        let kept = await store.lookup(.lyrics, "1")
        XCTAssertEqual(reduced.count, 4)
        XCTAssertNil(evicted?.data)
        XCTAssertEqual(kept?.data, large)
    }

    func testRefreshWinsAgainstLateSuccessAndLateDeletion() async throws {
        let store = cache()
        let old = await store.lookup(.lyrics, "a")!
        let latest = await store.lookup(.lyrics, "a")!
        await store.store(latest, text)
        await store.store(old, nil)
        let current = await store.lookup(.lyrics, "a")!
        XCTAssertEqual(current.data, text)
        let deletion = await store.lookup(.lyrics, "a")!
        await store.store(deletion, nil)
        await store.store(current, text)
        let usage = await store.usage(.lyrics)
        XCTAssertEqual(usage.count, 0)
    }

    func testRefreshReportsFailureWithoutEvictingPreviousLyrics() async throws {
        let store = cache()
        var fetch: () throws -> Reply = { Reply(status: 200, data: self.text) }
        let session = try account(store) { try fetch() }
        _ = try await session.lyrics(song)
        let failures: [() throws -> Reply] = [
            { throw URLError(.timedOut) },
            { Reply(status: 503, data: Data()) },
            { Reply(status: 200, data: Data(#"{"text":null,"lines":[]}"#.utf8)) }
        ]
        for failure in failures {
            fetch = failure
            do { _ = try await session.lyrics(song, refresh: true); XCTFail("Expected refresh failure") }
            catch {}
            let previous = try await session.lyrics(song)
            XCTAssertEqual(previous.first?.text, "hello")
        }
        fetch = { Reply(status: 200, data: Data(#"{"text":"Corrected"}"#.utf8)) }
        let updated = try await session.lyrics(song, refresh: true)
        XCTAssertEqual(updated.first?.text, "Corrected")
        let saved = try await session.lyrics(song)
        XCTAssertEqual(saved.first?.text, "Corrected")
        XCTAssertEqual(requests, 5)
    }

    func testStaleFallbackNeverMasksExpiryOrDeletion() async throws {
        let store = cache()
        var fetch: () throws -> Reply = { Reply(status: 200, data: self.text) }
        let session = try account(store) { try fetch() }
        _ = try await session.lyrics(song)
        clock.value += 604799
        _ = try await session.lyrics(song)
        XCTAssertEqual(requests, 1)
        clock.value += 1
        fetch = { throw URLError(.notConnectedToInternet) }
        let stale = try await session.lyrics(song)
        XCTAssertEqual(stale.first?.text, "hello")
        XCTAssertEqual(requests, 2)
        session.policy.offlineOnly = true
        _ = try await session.lyrics(song)
        XCTAssertEqual(requests, 2)
        session.policy.offlineOnly = false
        fetch = { throw DNError.signedOut }
        do { _ = try await session.lyrics(song); XCTFail() } catch DNError.signedOut {}
        fetch = { Reply(status: 200, data: Data(#"{"text":"new"}"#.utf8)) }
        let changed = try await session.lyrics(song)
        XCTAssertEqual(changed.first?.text, "new")
        fetch = { Reply(status: 404, data: Data()) }
        let missing = try await session.lyrics(song, refresh: true)
        XCTAssertTrue(missing.isEmpty)
        let usage = await store.usage(.lyrics)
        XCTAssertEqual(usage.count, 0)
    }
}
