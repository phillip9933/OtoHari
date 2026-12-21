import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
import XCTest
@testable import OtoHariCore

final class PlaylistExchangeTests: ClientFixture {
    private let pin = Pin(.playlist, "p", "CON")
    private let own = #"{"id":"p","is_owner":true,"is_redacted":false,"is_public":false,"can_delete":true}"#
    private let other = #"{"id":"p","is_owner":false,"is_redacted":false,"is_public":false,"can_delete":false}"#
    private let visible = #"{"id":"p","is_owner":true,"is_redacted":false,"is_public":true}"#
    private let members = #"{"members":[{"user_id":"b","display_name":"Bea","can_edit":false}]}"#
    private var editor: String { members.replacingOccurrences(of: "false", with: "true") }
    private let me = #"{"id":"a"}"#
    private let directory = #"{"users":[{"id":"a","display_name":"Al"},{"id":"b","display_name":"Bea"},{"id":"c","display_name":"Cat"}]}"#

    func testInvitationsKeepListenerAndPlaylistNamesVerbatim() {
        let listener = "Ann {title} 50%"
        let title = "Mix {listener}"
        for language in AppLanguage.allCases {
            let detail = language.playlistInvitation(listener: listener, title: title)
            XCTAssertTrue(detail.contains(listener))
            XCTAssertTrue(detail.contains(title))
        }
        XCTAssertEqual(AppLanguage.en.playlistInvitation(listener: listener, title: title), "Ann {title} 50% will be able to listen to Mix {listener}.")
        XCTAssertEqual(AppLanguage.ja.playlistInvitation(listener: listener, title: title), "「Mix {listener}」を Ann {title} 50% が再生できるようになります。")
    }

    func testReceiptsKeepFilenamesAndDistinguishSkippedTrackCounts() {
        let filename = "X {count} {file}.csv"
        for language in AppLanguage.allCases {
            let counts: [Int?] = [nil, 0, 1, 35]
            let messages = counts.map { language.playlistExportReceipt(filename: filename, skipped: $0) }
            XCTAssertEqual(Set(messages).count, 4)
            XCTAssertTrue(messages.allSatisfy { $0.contains(filename) })
            XCTAssertTrue(messages[3].contains("35"))
        }
        XCTAssertEqual(AppLanguage.en.playlistExportReceipt(filename: filename, skipped: 1), "Saved X {count} {file}.csv. One track had no exportable file.")
    }

    func testExportIsTypedAndScoped() async throws {
        let session = try await fixture(providers, challenge, token).link(name: "Phone") { _ in }
        let request = try PlaylistFormat.m3u8.request(session, pin, prefix: " Music + Jazz/ ")
        XCTAssertEqual(request.url?.path, "/dn/api/v3/playlists/p/export")
        XCTAssertEqual(request.value(forHTTPHeaderField: "Authorization"), "Bearer test")
        XCTAssertEqual(request.value(forHTTPHeaderField: "Accept"), "audio/x-mpegurl")
        XCTAssertTrue(request.url!.absoluteString.contains("format=m3u8&prefix=Music%20%2B%20Jazz"))
        let file = try PlaylistFormat.m3u8.file(pin.title, Reply(status: 200, data: Data("#EXTM3U".utf8), type: "audio/x-mpegurl", skippedTracks: 4))
        XCTAssertEqual(file.filename, "_CON.m3u8")
        XCTAssertEqual(file.skipped, 4)
        XCTAssertEqual(PlaylistFile.maxBytes, 64 * 1024 * 1024)
        XCTAssertThrowsError(try PlaylistFormat.csv.request(session, Pin(.playlist, "../unsafe", "x"), prefix: ""))
    }

    func testExportRejectsInvalidBytesAndNames() throws {
        let csv = PlaylistFormat.csv
        XCTAssertEqual(csv.filename("..."), "playlist.csv")
        XCTAssertEqual(csv.filename("../bad\u{202e}"), "_bad_.csv")
        XCTAssertLessThanOrEqual(csv.filename(String(repeating: "🎵", count: 150)).utf8.count, 224)
        XCTAssertEqual(try csv.file("Music", Reply(status: 200, data: Data("data".utf8), type: "text/csv")).filename, "Music.csv")
        XCTAssertThrowsError(try PlaylistFormat.prefix("a\nb"))
        XCTAssertThrowsError(try PlaylistFormat.prefix(String(repeating: "x", count: 201)))
        for reply in [Reply(status: 302, data: Data("links".utf8), type: "text/csv"), Reply(status: 200, data: Data("x".utf8), type: "text/html"),
                      Reply(status: 200, data: Data("\u{feff} <html>".utf8), type: "text/csv"), Reply(status: 200, data: Data(), type: "text/csv")] {
            XCTAssertThrowsError(try csv.file("Music", reply))
        }
    }

    func testSharingUpdatesOnlyIntendedFields() async throws {
        let session = try await fixture(providers, challenge, token, own, members, me, directory, own, members, editor, own, editor, visible)
            .link(name: "Phone") { _ in }
        let initial = try await session.playlistSharing(pin)
        XCTAssertEqual(initial.matches("a").map(\.id), ["c"])
        var next = initial.members
        next[0].editor = true
        let updated = try await session.setPlaylistListeners(initial, next: next)
        XCTAssertTrue(updated.members[0].editor)
        let result = try await session.setPlaylistVisibility(updated, everyone: true)
        XCTAssertTrue(result.everyone)
        let writes = calls.dropFirst(3).filter { $0.httpMethod != "GET" }
        XCTAssertEqual(writes.compactMap(\.httpMethod), ["PUT", "PATCH"])
        XCTAssertEqual(writes[0].url?.path, "/dn/api/v3/playlists/p/members")
        let body = try JSONSerialization.jsonObject(with: XCTUnwrap(writes[0].httpBody)) as? [String: [String]]
        XCTAssertEqual(body, ["user_ids": ["b"], "editor_ids": ["b"]])
        XCTAssertEqual(writes[1].url?.path, "/dn/api/v3/playlists/p/visibility")
    }

    func testSharingConflictsDoNotOverwrite() async throws {
        let session = try await fixture(providers, challenge, token, own, members, me, directory, own, editor, visible)
            .link(name: "Phone") { _ in }
        let initial = try await session.playlistSharing(pin)
        do { _ = try await session.setPlaylistListeners(initial, next: []); XCTFail() } catch is PlaylistChanged {}
        do { _ = try await session.setPlaylistVisibility(initial, everyone: true); XCTFail() } catch is PlaylistChanged {}
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
    }

    func testSharingConfirmationDependsOnBothAudienceAndListeners() async throws {
        let session = try await fixture(providers, challenge, token, own, members, me, directory, visible, own, editor)
            .link(name: "Phone") { _ in }
        let initial = try await session.playlistSharing(pin)
        // Another device made it public. Removing Bea would no longer revoke access.
        do { _ = try await session.setPlaylistListeners(initial, next: []); XCTFail() } catch is PlaylistChanged {}
        // Now private again, but the listener gained edit rights.
        do { _ = try await session.setPlaylistVisibility(initial, everyone: true); XCTFail() } catch is PlaylistChanged {}
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
    }

    func testLeaveOnlyPrivateSharedMembership() async throws {
        let session = try await fixture(providers, challenge, token, own, other, #"{"status":"ok"}"#).link(name: "Phone") { _ in }
        do { try await session.leavePlaylist(pin); XCTFail() } catch is PlaylistChanged {}
        try await session.leavePlaylist(pin)
        XCTAssertEqual(calls.last?.httpMethod, "DELETE")
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/playlists/p/members/me")
    }
}
