import XCTest
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import OtoHariCore

final class MissingAlbumTracksTests: ClientFixture {
    private let group = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
    private let release = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"
    private let other = "cccccccc-cccc-4ccc-8ccc-cccccccccccc"
    private let first = "11111111-1111-4111-8111-111111111111"
    private let second = "22222222-2222-4222-8222-222222222222"
    private let pin = Pin(.album, "local", "Record", "Band")

    private var owned: Track {
        Track(id: "file", title: "Renamed", artistName: "Band", albumId: pin.key, albumTitle: pin.title,
              seed: RadioSeed(["recording_mbid": second]), trackNumber: 2)
    }

    private var listing: String {
        """
        {"selected_release_mbid":"\(release)","video_discs":[{"disc_number":3,"format":"DVD"}],"tracks":[
        {"disc_number":1,"position":1,"title":"First","length":125750,"recording_id":"\(first)"},
        {"disc_number":1,"position":2,"title":"Second","recording_id":"\(second)"},
        {"disc_number":2,"position":1,"title":"First again","recording_id":"\(first)"},
        {"disc_number":2,"position":2,"title":"Preview only","media_format":"DVD-Audio","recording_id":"bad"},
        {"disc_number":3,"position":1,"title":"Video"},
        {"disc_number":4,"position":1,"title":"Video","media_format":" Blu-Ray "}]}
        """
    }

    private func profile(_ id: String? = nil, count: Int = 1) -> AlbumProfile {
        AlbumProfile(artist: nil, stats: "", group: nil, radio: nil, copyLabel: "", release: id, trackCount: count)
    }

    func testOneOwnedSongInSearchAlbumUsesExactEditionAndOnlyRequestsOnConfirmation() async throws {
        let album = #"{"id":"local","track_count":1,"release_group_mbid":"\#(group)","release_mbid":"\#(release)"}"#
        let api = try DroppedNeedle(address: server, clientID: "otohari", fetch: { call, _ in
            self.calls.append(call)
            if call.httpMethod == "POST" {
                return Reply(status: 202, data: Data(#"{"status":"awaiting_approval"}"#.utf8))
            }
            return Reply(status: 200, data: Data((self.calls.count == 1 ? album : self.listing).utf8))
        }, now: { 0 }, wait: { _ in })
        let session = DroppedNeedle.LibrarySession(client: api, token: "test", device: "Phone")
        let profile = try await session.albumProfile(pin)
        let rows = try await session.missingAlbumTracks(pin, profile: profile, library: [owned])
        XCTAssertEqual(rows.map(\.song.number), ["1", "2.2"])
        XCTAssertEqual(rows.map(\.sample.title), ["First", "Preview only"])
        XCTAssertNil(rows.last?.sample.recording)
        XCTAssertEqual(calls.map(\.httpMethod), ["GET", "GET"])
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/albums/\(group)/editions/\(release)/tracks")
        let song = try XCTUnwrap(rows.first?.sample.recording)
        let otherUser = DroppedNeedle.LibrarySession(client: api, token: "other", device: "TV")
        do { _ = try await otherUser.requestRecording(song); XCTFail() } catch DNError.denied {}
        XCTAssertEqual(calls.count, 2)
        let receipt = try await session.requestRecording(song)
        XCTAssertEqual(receipt, "Awaiting approval")
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/requests/tracks")
        let body = try XCTUnwrap(JSONSerialization.jsonObject(with: XCTUnwrap(calls.last?.httpBody)) as? Row)
        XCTAssertEqual(body["recording_mbid"] as? String, first)
        XCTAssertEqual(body["release_group_mbid"] as? String, group)
        XCTAssertEqual(body["release_mbid"] as? String, release)
        XCTAssertEqual(body["duration_seconds"] as? Int, 126)
        XCTAssertEqual(body["artist_name"] as? String, "Band")
        XCTAssertEqual(body["track_title"] as? String, "First")
        XCTAssertNil(body["track_id"])
    }

    func testServerSelectionAtLocalAlbumPathMatchesUntaggedPositionsAndPreservesDiscNumbers() async throws {
        let session = DroppedNeedle.LibrarySession(client: try fixture(listing), token: "test", device: "TV")
        var untagged = owned
        untagged.seed = nil
        let rows = try await session.missingAlbumTracks(pin, profile: profile(), library: [untagged])
        XCTAssertEqual(calls.map { $0.url?.path }, ["/dn/api/v3/albums/local/tracks"])
        XCTAssertEqual(rows.map(\.song.number), ["1", "2.2"])
        let request = try XCTUnwrap(rows.first?.sample.recording)
        XCTAssertNil(request.intake["release_group_mbid"])
        XCTAssertEqual(request.intake["release_mbid"] as? String, release)
    }

    func testEditionIndexUsesExplicitSelectionThenUniqueOwnedOrSoleEditionAndNeverGuesses() async throws {
        let a = #"{"release_mbid":"\#(release)","is_owned":true}"#
        let b = #"{"release_mbid":"\#(other)","is_owned":true}"#
        let c = #"{"release_mbid":"\#(release)","is_owned":false}"#
        let d = #"{"release_mbid":"\#(other)","is_owned":false}"#
        let selected = #"{"items":[\#(b),\#(c)],"selected_release_mbid":"\#(release)"}"#
        let api = try fixture("missing", selected, listing, #"{"tracks":[]}"#, #"{"items":[\#(d),\#(a)]}"#, listing,
                              "missing", #"{"items":[\#(c)]}"#, listing, "missing", #"{"items":[\#(a),\#(b)]}"#,
                              "missing", #"{"items":[\#(c),\#(d)]}"#)
        let session = DroppedNeedle.LibrarySession(client: api, token: "test", device: "TV")
        for _ in 0..<3 {
            let rows = try await session.missingAlbumTracks(pin, profile: profile(), library: [owned])
            XCTAssertEqual(rows.first?.sample.recording?.id, first)
            XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/albums/local/editions/\(release)/tracks")
        }
        for _ in 0..<2 {
            let rows = try await session.missingAlbumTracks(pin, profile: profile(), library: [owned])
            XCTAssertTrue(rows.isEmpty)
            XCTAssertEqual(calls.last?.url?.lastPathComponent, "editions")
        }
        XCTAssertEqual(calls.count, 13)
    }

    func testIncompleteDuplicateOfflineOrUnverifiedListDoesNotOfferRequests() async throws {
        let unverified = listing.replacingOccurrences(of: "\"selected_release_mbid\":\"\(release)\",", with: "")
        let session = DroppedNeedle.LibrarySession(client: try fixture(unverified, listing), token: "test", device: "TV")
        for tracks in [[owned], [owned, owned], []] {
            let rows = try await session.missingAlbumTracks(pin, profile: profile(release, count: 2), library: tracks)
            XCTAssertTrue(rows.isEmpty)
        }
        session.policy.offlineOnly = true
        let offline = try await session.missingAlbumTracks(pin, profile: profile(release), library: [owned])
        XCTAssertTrue(offline.isEmpty)
        XCTAssertTrue(calls.isEmpty)
        session.policy.offlineOnly = false
        let noID = try await session.missingAlbumTracks(pin, profile: profile(release), library: [owned])
        XCTAssertTrue(noID.isEmpty)
        do {
            _ = try await session.missingAlbumTracks(pin, profile: profile(other), library: [owned])
            XCTFail("Another release must not replace the local edition")
        } catch DNError.invalidResponse {}
        XCTAssertEqual(calls.count, 2)
    }

    func testCatalogEditionPreviewsAttachOnlyVerifiedAudioRecordings() async throws {
        let session = DroppedNeedle.LibrarySession(client: try fixture(listing), token: "test", device: "TV")
        let item = CatalogItem(kind: .album, title: pin.title, artist: "Band", context: "", requested: false, group: group)
        let edition = AlbumEdition(release: release, description: "CD", owned: false, pinned: false)
        let songs = try await session.editionSongs(item, edition: edition)
        let samples = edition.songPreviews(songs, library: [], artist: item.artist, album: item.title)
        XCTAssertEqual(samples.keys.sorted(), [0, 1, 2, 3])
        XCTAssertEqual(samples[0]?.recording?.id, first)
        XCTAssertEqual(samples[1]?.recording?.intake["release_group_mbid"] as? String, group)
        XCTAssertNil(samples[3]?.recording)
        XCTAssertEqual(calls.count, 1)
    }
}
