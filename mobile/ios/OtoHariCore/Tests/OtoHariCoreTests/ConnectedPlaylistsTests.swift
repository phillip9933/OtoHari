import XCTest
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import OtoHariCore

final class ConnectedPlaylistsTests: ClientFixture {
    private let legacy = #"{"include_public_playlists":true}"#
    private let before = #"{"include_public_playlists":true,"include_smart_playlists":true}"#
    private let after = #"{"include_public_playlists":true,"include_smart_playlists":false}"#

    func testSmartChangeKeepsPublicAndNoOpDoesNotWrite() async throws {
        let dn = try await fixture(providers, challenge, token, before, before, after).link(name: "TV") { _ in }
        let fetched = try await dn.connectedPlaylists()
        let current = try XCTUnwrap(fetched)
        let saved = try await dn.setConnectedPlaylist(current, option: .smart, enabled: false)
        XCTAssertEqual(saved[.smart], false)
        XCTAssertEqual(saved[.otherPublic], true)
        _ = try await dn.setConnectedPlaylist(saved, option: .smart, enabled: false)
        XCTAssertEqual(calls.dropFirst(3).compactMap { $0.httpMethod }, ["GET", "GET", "PUT"])
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.url?.path == "/dn/api/v3/me/connect-apps" })
        let body = try JSONDecoder().decode([String: Bool].self, from: XCTUnwrap(calls.last?.httpBody))
        XCTAssertEqual(body, ["include_public_playlists": true, "include_smart_playlists": false])
    }

    func testLegacyAndAbsentCapabilitiesStayUnavailable() async throws {
        let dn = try await fixture(providers, challenge, token, "missing", legacy, legacy,
                                   #"{"include_public_playlists":false}"#).link(name: "Phone") { _ in }
        let absent = try await dn.connectedPlaylists()
        XCTAssertNil(absent)
        let fetched = try await dn.connectedPlaylists()
        let current = try XCTUnwrap(fetched)
        XCTAssertNil(current[.smart])
        do { _ = try await dn.setConnectedPlaylist(current, option: .smart, enabled: true); XCTFail() }
        catch ProfileProblem.changed {}
        _ = try await dn.setConnectedPlaylist(current, option: .otherPublic, enabled: false)
        let body = try JSONDecoder().decode([String: Bool].self, from: XCTUnwrap(calls.last?.httpBody))
        XCTAssertEqual(body, ["include_public_playlists": false])
    }

    func testWebChangesBlockReplacement() async throws {
        let dn = try await fixture(providers, challenge, token, before, after).link(name: "Phone") { _ in }
        let fetched = try await dn.connectedPlaylists()
        let current = try XCTUnwrap(fetched)
        do { _ = try await dn.setConnectedPlaylist(current, option: .otherPublic, enabled: false); XCTFail() }
        catch ProfileProblem.changed {}
        XCTAssertFalse(calls.contains { $0.httpMethod == "PUT" })
    }

    func testUnexpectedFieldsAndUnconfirmedWritesFailClosed() async throws {
        let dn = try await fixture(providers, challenge, token, #"{"include_public_playlists":false,"future_option":true}"#,
                                   before, before, before).link(name: "Phone") { _ in }
        do { _ = try await dn.connectedPlaylists(); XCTFail() } catch DNError.invalidResponse {}
        let fetched = try await dn.connectedPlaylists()
        let current = try XCTUnwrap(fetched)
        do { _ = try await dn.setConnectedPlaylist(current, option: .otherPublic, enabled: false); XCTFail() }
        catch ProfileProblem.unverified {}
        XCTAssertEqual(calls.filter { $0.httpMethod == "PUT" }.count, 1)
    }
}
