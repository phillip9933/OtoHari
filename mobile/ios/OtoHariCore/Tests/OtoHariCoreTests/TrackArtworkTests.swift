import XCTest
@testable import OtoHariCore

final class TrackArtworkTests: ClientFixture {
    private func playlist(_ url: String, id: String = "file", album: String = "") throws -> Track {
        let row: Row = ["track_source_id": id, "source_type": "local", "track_name": "A + B",
                        "artist_name": "Band", "album_id": album, "cover_url": url]
        return try XCTUnwrap(playlistTracks(["tracks": [row]]).first)
    }

    func testOlderDNAlbumRouteIsLearnedPerSessionForGridPlayerAndTiles() async throws {
        let client = try DroppedNeedle(address: server, clientID: "otohari", fetch: { request, limit in
            self.calls.append(request)
            XCTAssertEqual(limit, 4_194_304)
            XCTAssertEqual(request.url?.query, "size=500")
            XCTAssertEqual(request.value(forHTTPHeaderField: "Authorization"), "Bearer test")
            if self.calls.count == 1 {
                return Reply(status: 404, data: Data(#"{"error":{"code":"NOT_FOUND","message":"Not found"}}"#.utf8))
            }
            return Reply(status: 200, data: Data("cover".utf8))
        }, now: { 0 }, wait: { _ in })
        let api = DroppedNeedle.LibrarySession(client: client, token: "test", device: "iPad")
        let grid = try await api.cover(albumId: "a")
        let player = try await api.cover(playlist("/api/v3/library/albums/b/artwork"))
        let tile = try await api.artwork("album:c")
        let other = DroppedNeedle.LibrarySession(client: client, token: "test", device: "iPhone")
        let modern = try await other.cover(albumId: "d")
        for data in [grid, player, tile, modern] { XCTAssertEqual(data, Data("cover".utf8)) }
        XCTAssertEqual(calls.compactMap { $0.url?.path }, [
            "/dn/api/v3/covers/album/a", "/dn/api/v3/library/albums/a/artwork",
            "/dn/api/v3/library/albums/b/artwork", "/dn/api/v3/library/albums/c/artwork", "/dn/api/v3/covers/album/d"
        ])
    }

    func testGridAndPlayerRecoverGroupArtworkAfterPlainAndProxyMisses() async throws {
        let group = "383c844b-b9f4-4e32-9a30-3f3c47d0e23a"
        let client = try DroppedNeedle(address: server, clientID: "otohari", fetch: { request, limit in
            self.calls.append(request)
            XCTAssertEqual(request.url?.query, "size=500")
            XCTAssertEqual(limit, 4_194_304)
            if request.url?.path == "/dn/api/v3/covers/release-group/" + group {
                return Reply(status: 200, data: Data("art".utf8))
            }
            return Reply(status: 404, data: Data("<html>missing</html>".utf8))
        }, now: { 0 }, wait: { _ in })
        let api = DroppedNeedle.LibrarySession(client: client, token: "test", device: "Phone")
        var song = try playlist("", album: "a")
        song.seed = RadioSeed(["release_group_mbid": group])
        let grid = try await api.cover(albumId: "a", cache: true, group: group)
        let player = try await api.cover(song)
        let invalid = try await api.cover(albumId: "b", cache: true, group: "../escape")
        XCTAssertEqual(grid, Data("art".utf8))
        XCTAssertEqual(player, grid)
        XCTAssertNil(invalid)
        XCTAssertEqual(calls.count, 8)
        XCTAssertTrue(calls.allSatisfy { $0.url?.host == "music.example" })
    }

    func testAlbumGridRetriesWarmingOnceButNotMissingOrDenied() async throws {
        var replies = [404, 404, 403, 202, 200]
        let client = try DroppedNeedle(address: server, clientID: "otohari", fetch: { request, _ in
            XCTAssertEqual(request.url?.path, replies.count == 4 ? "/dn/api/v3/library/albums/a/artwork" : "/dn/api/v3/covers/album/a")
            guard !replies.isEmpty else { throw DNError.invalidResponse }
            let status = replies.removeFirst()
            return Reply(status: status, data: status == 200 ? Data("ok".utf8) : Data())
        }, now: { 0 }, wait: { _ in })
        let api = DroppedNeedle.LibrarySession(client: client, token: "test", device: "iPad")
        for _ in 0..<2 {
            let missing = try await api.cover(albumId: "a")
            XCTAssertNil(missing)
        }
        let loaded = try await api.cover(albumId: "a")
        XCTAssertEqual(loaded, Data("ok".utf8))
        XCTAssertTrue(replies.isEmpty)
    }

    func testCanonicalPlaylistCoverSurvivesQueueAndPlaylistAddWithoutInventingAnAlbum() async throws {
        let cases = [("covers/album/alb", "covers/album/alb"), ("library/albums/alb/artwork", "covers/album/alb"),
                     ("covers/release-group/rg", "covers/release-group/rg"), ("covers/release/r", "covers/release/r")]
        let session = DroppedNeedle.LibrarySession(client: try fixture("a", "b", "c", "d"), token: "test", device: "TV")
        for (input, output) in cases {
            let song = try playlist("/api/v3/" + input + "?v=discard&token=private")
            XCTAssertEqual(song.albumId, "")
            XCTAssertNil(song.albumPin)
            let posted = try song.playlistInput()
            XCTAssertNil(posted["album_id"])
            XCTAssertEqual(posted["cover_url"] as? String, "/api/v3/" + output)
            let queue = QueueSnapshot(tracks: [song], index: 0, offsetMs: 0, repeatMode: 0, next: nil)
            let data = try XCTUnwrap(queue.recoveryData())
            XCTAssertFalse(String(decoding: data, as: UTF8.self).contains("private"))
            let restored = try XCTUnwrap(QueueSnapshot.decode(data)?.tracks.first)
            XCTAssertEqual(restored, song)
            _ = try await session.cover(restored)
            XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/" + output)
            XCTAssertEqual(calls.last?.url?.query, "size=500")
        }
        XCTAssertEqual(calls.count, 4)
        let local = Track(id: "file", title: "Song", artistName: "Band", albumId: "album", albumTitle: "Record")
        XCTAssertEqual(try local.playlistInput()["cover_url"] as? String, "/api/v3/covers/album/album")
    }

    func testMissingAndUntrustedCoversResolveOnlyExactFileIDWithOneBoundedLookup() async throws {
        let bad = ["https://external.example/api/v3/covers/album/1", "//host/art", "/api/v3/covers/album/../a",
                   "/api/v3/covers/album/%2f", "/api/v3/playlists/a/cover", "/api/v3/covers/release-group/"]
        for input in bad {
            let song = try playlist(input)
            XCTAssertEqual(song.artworkKey, "track:file")
            XCTAssertNil(try song.playlistInput()["cover_url"])
        }
        let page = #"{"items":[{"id":"other","album_id":"bad"},{"id":"file","album_id":"found"}]}"#
        let ambiguous = #"{"items":[{"id":"file","album_id":"a"},{"id":"file","album_id":"b"}]}"#
        let api = DroppedNeedle.LibrarySession(client: try fixture(page, "art", ambiguous, page), token: "test", device: "Phone")
        let song = try playlist(bad[0])
        let another = try playlist("", id: "another")
        XCTAssertNotEqual(song.artworkKey, another.artworkKey)
        XCTAssertTrue(calls.isEmpty)
        let result = try await api.cover(song)
        XCTAssertEqual(result, Data("art".utf8))
        let duplicate = try await api.cover(song)
        let missing = try await api.cover(another)
        XCTAssertNil(duplicate)
        XCTAssertNil(missing)
        XCTAssertEqual(calls.compactMap { $0.url?.path }, ["/dn/api/v3/library/tracks", "/dn/api/v3/covers/album/found",
                                                        "/dn/api/v3/library/tracks", "/dn/api/v3/library/tracks"])
        XCTAssertTrue(calls.allSatisfy { $0.url?.host == "music.example" })
        XCTAssertTrue(calls.first?.url?.query?.contains("limit=40") == true)
    }

    func testStalePlaylistCoverTriesAlbumThenLooksUpExactTrackWithoutStaleAlbumFilter() async throws {
        let song = try playlist("/api/v3/covers/release/r", album: "old")
        let page = #"{"items":[{"id":"file","album_id":"new"}]}"#
        let api = DroppedNeedle.LibrarySession(client: try fixture("missing", "missing", "missing", page, "new-art"), token: "test", device: "Phone")
        let data = try await api.cover(song)
        XCTAssertEqual(data, Data("new-art".utf8))
        XCTAssertEqual(calls.compactMap { $0.url?.path }, ["/dn/api/v3/covers/release/r", "/dn/api/v3/covers/album/old",
                                                        "/dn/api/v3/library/albums/old/artwork",
                                                        "/dn/api/v3/library/tracks", "/dn/api/v3/covers/album/new"])
        XCTAssertFalse(calls.dropFirst(3).first?.url?.query?.contains("album_id") == true)
        XCTAssertEqual(song.albumId, "old")
    }

    func testWarmingRetriesOnceWithoutSearchingTheLibrary() async throws {
        var count = 0
        let client = try DroppedNeedle(address: server, clientID: "otohari", fetch: { call, _ in
            count += 1
            XCTAssertEqual(call.url?.path, "/dn/api/v3/covers/release/r")
            return Reply(status: 202, data: Data())
        }, now: { 0 }, wait: { _ in })
        let api = DroppedNeedle.LibrarySession(client: client, token: "test", device: "TV")
        let data = try await api.cover(playlist("/api/v3/covers/release/r"))
        XCTAssertNil(data)
        XCTAssertEqual(count, 2)
    }
}
