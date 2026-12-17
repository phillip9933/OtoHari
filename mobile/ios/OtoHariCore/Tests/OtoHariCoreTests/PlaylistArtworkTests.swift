import Foundation
import XCTest
@testable import OtoHariCore

private let music = Pin(.playlist, "p", "Music")
private let automaticCover = #"{"id":"p","name":"Music","is_redacted":false,"is_owner":true,"updated_at":7,"custom_cover_url":null,"cover_urls":["/api/v3/library/albums/a/artwork"]}"#
private let uploadedCover = automaticCover.replacingOccurrences(of: ":null", with: #":"/api/v3/playlists/p/cover""#)
private let coverReceipt = #"{"cover_url":"/api/v3/playlists/p/cover"}"#

final class PlaylistArtworkClientTests: ClientFixture {
    func testSharedCoverWritesUseOnlyCoverRouteAndReadBack() async throws {
        let api = try fixture(providers, challenge, token, automaticCover, automaticCover, coverReceipt,
                              uploadedCover, "pixels", uploadedCover, "pixels", #"{"status":"ok"}"#, automaticCover)
        let session = try await api.link(name: "TV") { _ in }
        let before = try await session.playlistArtwork(music)
        XCTAssertTrue(before.owned)
        XCTAssertNil(before.photo)
        let saved = try await session.setPlaylistArtwork(before, png: Data("pixels".utf8))
        XCTAssertEqual(saved.photo, Data("pixels".utf8))
        XCTAssertEqual(saved.art.parts, ["playlist:p"])
        let body = try JSONSerialization.jsonObject(with: XCTUnwrap(calls[5].httpBody)) as? [String: String]
        XCTAssertEqual(body, ["image_base64": "cGl4ZWxz", "content_type": "image/png"])
        let restored = try await session.setPlaylistArtwork(saved, png: nil)
        XCTAssertNil(restored.photo)
        XCTAssertEqual(restored.art.parts, ["album:a"])
        XCTAssertEqual(calls.dropFirst(3).compactMap(\.httpMethod), ["GET","GET","POST","GET","GET","GET","GET","DELETE","GET"])
        for request in calls.dropFirst(3) where request.httpMethod != "GET" {
            XCTAssertEqual(request.url?.path, "/dn/api/v3/playlists/p/cover")
            XCTAssertNotNil(request.value(forHTTPHeaderField: "Authorization"))
        }
    }

    func testCoverSameTimestampWebReplacementAndOwnerChangesPreventWrites() async throws {
        for next in [uploadedCover, uploadedCover.replacingOccurrences(of: ":true", with: ":false"),
                     uploadedCover.replacingOccurrences(of: ":7,", with: ":8,")] {
            calls.removeAll()
            let api = try fixture(providers, challenge, token, uploadedCover, "first", next, next == uploadedCover ? "second" : "first")
            let session = try await api.link(name: "TV") { _ in }
            let before = try await session.playlistArtwork(music)
            do { _ = try await session.setPlaylistArtwork(before, png: nil); XCTFail() }
            catch is PlaylistChanged {}
            XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
        }
    }

    func testCoverOlderAndUntrustedResponsesAndReadOnlyAccess() async throws {
        for value in ["missing", automaticCover.replacingOccurrences(of: "custom_cover_url", with: "other"),
                      uploadedCover.replacingOccurrences(of: "/api/v3", with: "https://example.org/api/v3"),
                      automaticCover.replacingOccurrences(of: ":false", with: ":true"),
                      automaticCover.replacingOccurrences(of: #""id":"p""#, with: #""id":"q""#)] {
            calls.removeAll()
            let session = try await fixture(providers, challenge, token, value).link(name: "TV") { _ in }
            do { _ = try await session.playlistArtwork(music); XCTFail() }
            catch {}
            XCTAssertEqual(calls.count, 4)
        }
        calls.removeAll()
        let api = try fixture(providers, challenge, token, automaticCover.replacingOccurrences(of: ":true", with: ":false"), automaticCover)
        let session = try await api.link(name: "TV") { _ in }
        let shared = try await session.playlistArtwork(music)
        XCTAssertFalse(shared.owned)
        do { _ = try await session.setPlaylistArtwork(shared, png: Data([1])); XCTFail() }
        catch DNError.invalidResponse {}
        let before = try await session.playlistArtwork(music)
        for invalid in [nil, Data(), Data(count: PlaylistArtwork.maxBytes + 1)] {
            do { _ = try await session.setPlaylistArtwork(before, png: invalid); XCTFail() }
            catch DNError.invalidResponse {}
        }
        do { _ = try await session.playlistArtwork(Pin(.smart, "p", "Music")); XCTFail() }
        catch DNError.invalidResponse {}
        XCTAssertEqual(calls.count, 5)
        calls.removeAll()
        let other = try await fixture(providers, challenge, token).link(name: "TV") { _ in }
        do { _ = try await other.setPlaylistArtwork(before, png: Data([1])); XCTFail() }
        catch DNError.invalidResponse {}
        XCTAssertEqual(calls.count, 3)
    }

    func testFailedCoverVerificationDoesNotRepeatUpload() async throws {
        let api = try fixture(providers, challenge, token, automaticCover, automaticCover, coverReceipt, uploadedCover, "other")
        let session = try await api.link(name: "TV") { _ in }
        let before = try await session.playlistArtwork(music)
        do { _ = try await session.setPlaylistArtwork(before, png: Data("pixels".utf8)); XCTFail() }
        catch is PlaylistChanged {}
        XCTAssertEqual(calls.dropFirst(3).filter { $0.httpMethod == "POST" }.count, 1)
    }

    func testScopedPlaylistOverridesAndEmptyWebReset() {
        let keys = [Pin.Kind.playlist, .smart, .localSmart].compactMap {
            PlaylistArtwork.identity(owner: "owner", pin: Pin($0, "p", "Music"))
        }
        XCTAssertEqual(Set(keys).count, 3)
        XCTAssertFalse(keys.contains(PlaylistArtwork.identity(owner: "other", pin: music) ?? ""))
        XCTAssertNil(PlaylistArtwork.identity(owner: nil, pin: music))
        XCTAssertNil(PlaylistArtwork.identity(owner: "owner", pin: Pin(.artist, "p", "Music")))
        var gallery = CollectionGallery()
        gallery.remember([Pick(music, "", art: CollectionArt(playlist: ["custom_cover_url": "/api/v3/playlists/p/cover"], id: "p"))])
        XCTAssertEqual(gallery.art(music.id).parts, ["playlist:p"])
        gallery.remember([Pick(music, "")])
        XCTAssertTrue(gallery.art(music.id).parts.isEmpty)
    }
}
