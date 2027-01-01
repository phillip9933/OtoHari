import XCTest
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import OtoHariCore

private let songURL = "https://music.apple.com/jp/song/407"
private let sharedText = "Private caption https://music.apple.com/JP/album/a/201?i=407&share=secret#test"
private let songResults = #"{"link":"read","tracks":[{"kind":"track","in_library":true,"id":"track01","title":"Here","artist":"Band","track":{"album_id":"album01","album_title":"Disc","duration_seconds":162}},{"kind":"track","in_library":true,"id":"other","title":"Here","artist":"Band","remote_track":{},"track":{"album_id":"album01","album_title":"Disc","duration_seconds":162}},{"kind":"track","in_library":false,"requested":false,"title":"Missing","artist":"Band","musicbrainz_id":"12345678-1234-4234-8234-123456789012","remote_track":{"album_title":"Disc","duration_seconds":129}}]}"#
private let emptyPlaylist = #"{"id":"p","name":"Mix","is_owner":true,"can_edit":true,"is_redacted":false,"kind":"own","updated_at":99,"track_count":0,"tracks":[]}"#
private let missingEntry = #"{"id":"p","name":"Mix","is_owner":true,"can_edit":true,"is_redacted":false,"kind":"own","updated_at":99,"track_count":1,"tracks":[{"id":"r","position":0,"track_name":"Missing","artist_name":"Band","album_name":"Disc","source_type":"","recording_mbid":"12345678-1234-4234-8234-123456789012"}]}"#

final class SongLinkClientTests: ClientFixture {
    func testShortSpotifyCodeGoesToDNWithoutTracking() {
        let link = "https://spotify.link/hRkBrwub9xb"
        XCTAssertEqual(SongLink.extract("Track " + link + "?si=private#ref"), link)
        for bad in [link + "/other", link + "%2F", "https://spotify.link.evil/abc",
                    "https://spotify.link/../abc", "https://spotify.link/" + String(repeating: "x", count: 41)] {
            XCTAssertNil(SongLink.extract(bad))
        }
    }

    func testOnlyExactNewDailyMixRecordingsCanBeRequestedByTheOriginalSession() async throws {
        let daily = """
        {"sections":[{"key":"daily_mixes","content":{"shape":"mixes","mixes":[{"name":"Morning","id":"slot","tracks":[
            {"kind":"new","title":"Away","artist_name":"Band","recording_mbid":"11111111-1111-4111-8111-111111111111","artist_mbid":"33333333-3333-4333-8333-333333333333","album":{"musicbrainz_id":"22222222-2222-4222-8222-222222222222","title":"Rare"}},
            {"kind":"new","title":"Alias","artist_name":"Band","recording_mbid":"44444444-4444-4444-8444-444444444444"},
            {"kind":"artist","title":"Owned","artist_name":"Band","local_track_id":"track1","recording_mbid":"44444444-4444-4444-8444-444444444444"},
            {"kind":"new","title":"Invalid","artist_name":"Band","recording_mbid":"invalid"},
            {"title":"Old","artist_name":"Band","recording_mbid":"12345678-1234-4234-8234-123456789012"},
            {"kind":"new","title":"Pending","artist_name":"Band","recording_mbid":"12345678-1234-4234-8234-123456789012","album":{"requested":true}},
            {"kind":"new","title":"Bad file","artist_name":"Band","recording_mbid":"12345678-1234-4234-8234-123456789012","local_track_id":42}
        ]}]}}]}
        """
        let api = try DroppedNeedle(address: "https://music.example/dn", clientID: "otohari", fetch: { request, _ in
            self.calls.append(request)
            if request.url?.path == "/dn/api/v3/requests/tracks" {
                return Reply(status: 202, data: Data(#"{"status":"awaiting_approval"}"#.utf8))
            }
            return Reply(status: 200, data: Data(daily.utf8))
        }, now: { 0 }, wait: { _ in })
        let account = DroppedNeedle.LibrarySession(client: api, token: "test", device: "Phone")
        let other = DroppedNeedle.LibrarySession(client: api, token: "test", device: "Phone")
        let home = try await account.homePicks([.mixes])
        let catalog = try await account.discover()
        let doc = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(daily.utf8)) as? Row)
        let board = try await account.discoverPage(doc, includeDeck: false)
        for row in [home.picks.first, catalog.first, board.picks.first] {
            let page = try XCTUnwrap(row?.mix)
            XCTAssertEqual(page.tracks.map(\.id), ["track1"])
            XCTAssertEqual(page.entries.compactMap { $0.request?.title }, ["Away"])
        }
        XCTAssertTrue(try XCTUnwrap(discoverRows(doc).first?.mix).entries.allSatisfy { $0.request == nil })
        let song = try XCTUnwrap(catalog.first?.mix?.entries.first?.request)
        do { _ = try await other.requestRecording(song); XCTFail() } catch DNError.denied {}
        let receipt = try await account.requestRecording(song)
        XCTAssertEqual(receipt, "Awaiting approval")
        XCTAssertEqual(calls.count, 3)
        let body = try XCTUnwrap(calls.last?.httpBody)
        let row = try XCTUnwrap(JSONSerialization.jsonObject(with: body) as? Row)
        XCTAssertEqual(row["recording_mbid"] as? String, "11111111-1111-4111-8111-111111111111")
        XCTAssertEqual(row["release_group_mbid"] as? String, "22222222-2222-4222-8222-222222222222")
        XCTAssertEqual(row["artist_mbid"] as? String, "33333333-3333-4333-8333-333333333333")
        XCTAssertNil(row["release_mbid"])
        XCTAssertNil(row["duration_seconds"])
    }

    func testShareSongUsesSingleValidatedAddress() throws {
        let file = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: file) }
        let url = "https://open.spotify.com/track/1234567890123456789012"
        try SharedSongInbox.save(url + "?si=remove", to: file)
        XCTAssertEqual(try SharedSongInbox.take(from: file), url)
        XCTAssertNil(try SharedSongInbox.take(from: file))
        XCTAssertThrowsError(try SharedSongInbox.save("https://example.com", to: file))
        try Data(repeating: 65, count: 8193).write(to: file)
        XCTAssertNil(try SharedSongInbox.take(from: file))
    }

    func testSharedSongRepresentationsApplyTheSameValidation() throws {
        let address = try XCTUnwrap(URL(string: songURL + "?secret=private"))
        XCTAssertEqual(SharedSongInbox.address(for: address as NSURL), songURL)
        XCTAssertEqual(SharedSongInbox.address(for: sharedText as NSString), songURL)
        XCTAssertEqual(SharedSongInbox.address(for: NSAttributedString(string: sharedText)), songURL)
        XCTAssertEqual(SharedSongInbox.address(for: Data(sharedText.utf8) as NSData), songURL)
        XCTAssertNil(SharedSongInbox.address(for: URL(fileURLWithPath: "/tmp/some-file")))
        XCTAssertNil(SharedSongInbox.address(for: Data([0xFF, 0x80])))
        XCTAssertNil(SharedSongInbox.address(for: Data((songURL + " " + String(repeating: "a", count: 8192)).utf8)))
        XCTAssertNil(SharedSongInbox.address(for: nil))
    }

    func testSigningOutDiscardsOnlyThePendingSong() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        let file = directory.appendingPathComponent("shared-song.txt")
        let other = directory.appendingPathComponent("unrelated.txt")
        try Data("unrelated".utf8).write(to: other)
        try SharedSongInbox.save(sharedText, to: file)
        SharedSongInbox.discard(from: file)
        SharedSongInbox.discard(from: file)
        XCTAssertNil(try SharedSongInbox.take(from: file))
        XCTAssertEqual(try Data(contentsOf: other), Data("unrelated".utf8))
        try SharedSongInbox.save("https://song.link/i/42", to: file)
        XCTAssertEqual(try SharedSongInbox.take(from: file), "https://song.link/i/42")
    }

    func testCanonicalSongAddressesOnly() {
        let spotify = "1a2B3c4D5e6F7g8H9i0JkL"
        XCTAssertEqual(SongLink.extract(sharedText), songURL)
        XCTAssertEqual(SongLink.extract("spotify:track:" + spotify), "spotify:track:" + spotify)
        XCTAssertEqual(SongLink.extract("https://open.spotify.com/intl-de/track/" + spotify + "?si=secret"),
                       "https://open.spotify.com/track/" + spotify)
        XCTAssertEqual(SongLink.extract("https://music.youtube.com/watch?v=hTWKbfoikeg&list=secret"), "https://youtu.be/hTWKbfoikeg")
        XCTAssertEqual(SongLink.extract("https://deezer.com/us/track/42"), "https://www.deezer.com/track/42")
        XCTAssertEqual(SongLink.extract("https://song.link/i/7#secret"), "https://song.link/i/7")
        for invalid in ["http://song.link/i/7", "https://song.link.evil/i/7", "https://u@song.link/i/7",
                        "https://song.link:444/i/7", "https://song.link/s/7", "https://music.apple.com/us/album/42",
                        String(repeating: "x", count: 8192) + " " + songURL] {
            XCTAssertNil(SongLink.extract(invalid))
        }
        XCTAssertNil(QuickMusic.searchTerm(sharedText))
    }

    func testOnlyResolvedLibraryMatchesCanPlay() async throws {
        let api = try fixture(songResults, songResults.replacingOccurrences(of: "read", with: "no_match"),
                              songResults.replacingOccurrences(of: "read", with: "unknown"))
        let session = DroppedNeedle.LibrarySession(client: api, token: "test", device: "TV")
        let ignored = try await session.librarySearch(sharedText)
        let unsupported = try await session.catalogSearch("https://example.invalid/")
        XCTAssertTrue(ignored.tracks.isEmpty)
        XCTAssertNotNil(unsupported.notice)
        XCTAssertTrue(calls.isEmpty)
        let found = try await session.catalogSearch(sharedText)
        XCTAssertEqual(found.local.map(\.id), ["track01"])
        XCTAssertEqual(found.items.map(\.title), ["Missing"])
        let url = try XCTUnwrap(calls.first?.url)
        XCTAssertEqual(url.path, "/dn/api/v3/search")
        let params = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems
        XCTAssertEqual(params?.first { $0.name == "q" }?.value, songURL)
        XCTAssertEqual(params?.first { $0.name == "buckets" }?.value, "tracks")
        for _ in 0..<2 {
            let result = try await session.catalogSearch(songURL)
            XCTAssertNotNil(result.notice)
            XCTAssertTrue(result.items.isEmpty && result.local.isEmpty)
        }
    }

    func testSongRequestIsSessionBoundAndOfflineSafe() async throws {
        let api = try DroppedNeedle(address: "https://music.example/dn", clientID: "otohari", fetch: { request, _ in
            self.calls.append(request)
            if request.url?.path == "/dn/api/v3/requests/tracks" {
                return Reply(status: 202, data: Data(#"{"status":"awaiting_approval"}"#.utf8))
            }
            return Reply(status: 200, data: Data(songResults.utf8))
        }, now: { 0 }, wait: { _ in })
        let session = DroppedNeedle.LibrarySession(client: api, token: "test", device: "Phone")
        let other = DroppedNeedle.LibrarySession(client: api, token: "test", device: "Phone")
        let found = try await session.catalogSearch(songURL)
        let song = try XCTUnwrap(found.items.first?.recording)
        do { _ = try await other.requestRecording(song); XCTFail() } catch DNError.denied {}
        session.policy.offlineOnly = true
        do { _ = try await session.requestRecording(song); XCTFail() } catch is URLError {}
        session.policy.offlineOnly = false
        let result = try await session.requestRecording(song)
        XCTAssertEqual(result, "Awaiting approval")
        XCTAssertEqual(calls.count, 2)
        let body = try XCTUnwrap(calls.last?.httpBody)
        let row = try XCTUnwrap(JSONSerialization.jsonObject(with: body) as? Row)
        XCTAssertEqual(row["recording_mbid"] as? String, "12345678-1234-4234-8234-123456789012")
        XCTAssertEqual(row["duration_seconds"] as? Int, 129)
        XCTAssertFalse(String(decoding: body, as: UTF8.self).contains("https"))
    }

    func testUnresolvedEntryNeverClaimsAFileOrRequestsMusic() async throws {
        let api = try fixture(songResults, emptyPlaylist, emptyPlaylist, missingEntry, missingEntry, missingEntry)
        let session = DroppedNeedle.LibrarySession(client: api, token: "test", device: "Phone")
        let found = try await session.catalogSearch(songURL)
        let song = try XCTUnwrap(found.items.first?.recording)
        let before = try await session.playlistDetail("p")
        let after = try await session.changePlaylist(before, change: .addRecording(song))
        XCTAssertEqual(after?.entries.map(\.id), ["r"])
        do { _ = try await session.changePlaylist(before, change: .addRecording(song)); XCTFail() } catch is PlaylistChanged {}
        let writes = calls.filter { $0.httpMethod == "POST" }
        XCTAssertEqual(writes.count, 1)
        XCTAssertEqual(writes.first?.url?.path, "/dn/api/v3/playlists/p/tracks")
        let body = try JSONSerialization.jsonObject(with: XCTUnwrap(writes.first?.httpBody)) as? Row
        let row = try XCTUnwrap((body?["tracks"] as? [Row])?.first)
        XCTAssertNil(row["track_source_id"])
        XCTAssertEqual(row["recording_mbid"] as? String, song.id)
    }
}
