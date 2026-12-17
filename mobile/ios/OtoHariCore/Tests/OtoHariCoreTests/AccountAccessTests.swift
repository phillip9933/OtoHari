import XCTest
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import OtoHariCore

final class AccountAccessTests: XCTestCase {
    private typealias Response = (Int, String)
    private let root = "https://example.test/sub/dn"
    private let here = #"{"id":"phone","kind":"companion","label":"Pixel","current":true,"created_at":40,"last_seen_at":120,"expires_at":5000000000}"#
    private let other = #"{"id":"tv-01","kind":"standard","label":"TV","current":false,"created_at":50,"last_seen_at":110,"expires_at":4000000000}"#
    private var calls = [URLRequest]()
    private func rows(_ devices: String...) -> Response { (200, "{\"sessions\":[" + devices.joined(separator: ",") + "]}") }
    private var devices: Response { rows(here, other) }

    private func client(_ responses: Response...) throws -> DroppedNeedle {
        calls.removeAll()
        return try DroppedNeedle(address: root, clientID: "app", fetch: { call, _ in
            let index = self.calls.count
            self.calls.append(call)
            guard responses.indices.contains(index) else { XCTFail("Unexpected request"); throw DNError.invalidResponse }
            return Reply(status: responses[index].0, data: Data(responses[index].1.utf8))
        }, now: { 0 }, wait: { _ in })
    }

    private func session(_ dn: DroppedNeedle) -> DroppedNeedle.LibrarySession {
        .init(client: dn, token: "token", device: "phone")
    }

    private func rejects<T>(_ action: () async throws -> T, line: UInt = #line) async {
        do { _ = try await action(); XCTFail("Expected rejection", line: line) } catch {}
    }

    func testStatisticsKeepPersonalCountsSeparateAndHandleLargeFiles() async throws {
        let json = #"{"total_artists":123,"total_albums":385,"total_tracks":4982,"total_size_bytes":10737418240,"favorite_artists":9,"favorite_albums":81,"favorite_tracks":160,"format_breakdown":{"FLAC":3215,"MP3":1767}}"#
        let user = try session(client((200, json), (200, json.replacingOccurrences(of: "3215", with: "-1")), (403, json)))
        let stats = try await user.libraryStatistics()
        XCTAssertEqual(stats.totalSizeBytes, 10737418240)
        XCTAssertEqual(stats.totalTracks, 4982)
        XCTAssertEqual(stats.favoriteTracks, 160)
        XCTAssertEqual(stats.formatBreakdown["FLAC"], 3215)
        XCTAssertNil(stats.losslessTracks)
        XCTAssertNil(stats.yourPlays)
        await rejects { try await user.libraryStatistics() }
        await rejects { try await user.libraryStatistics() }
        XCTAssertEqual(calls.count, 3)
        XCTAssertTrue(calls.allSatisfy { $0.httpMethod == "GET" && $0.url?.absoluteString == root + "/api/v3/library/stats" })
    }

    func testManualTokenIsOnlySentToSelectedServer() async throws {
        let dn = try client((200, #"{"id":"me","display_name":"Ada"}"#))
        for bad in ["", "a b", "abc\nxyz", String(repeating: "x", count: 8193)] {
            await rejects { try await dn.signInWithToken(bad, name: "phone") }
        }
        let account = try await dn.signInWithToken(" test-token\n", name: "phone")
        XCTAssertEqual(calls.map { $0.url?.absoluteString }, [root + "/api/v3/me"])
        XCTAssertEqual(calls.first?.value(forHTTPHeaderField: "Authorization"), "Bearer test-token")
        XCTAssertEqual(account.servicesPage?.absoluteString, root + "/profile#connected-services")
        for bad in [(200, #"{"id":"me"}"#), (401, ""), (302, "")] {
            await rejects { try await client(bad).signInWithToken("token", name: "phone") }
        }
    }

    func testBrowserReviewKeepsOnlyPublicPageAndValidatedCodeAfter403() async throws {
        let dn = try client((200, #"{"device_authorization":true}"#),
                            (403, #"{"url":"https://other.test/","request_id":"ignored"}"#), rows(here))
            .withProxy(id: "fixture-id", secret: "fixture-secret")
        let account = session(dn)
        let available = try await account.deviceApprovalPage()
        let page = try XCTUnwrap(available)
        let manual = try XCTUnwrap(DeviceApprovalLink(session: account, page: page))
        XCTAssertEqual(manual.url.absoluteString, root + "/connect/device")
        XCTAssertNil(manual.code)
        let scan = root + "/connect/device#code=ABC-234"
        let link = try XCTUnwrap(DeviceApprovalLink(session: account, page: page, scan: scan))
        let review = try await account.reviewDevice(scan)
        XCTAssertNil(review)
        XCTAssertEqual(link.server, root)
        XCTAssertEqual(link.url.absoluteString, scan)
        XCTAssertEqual(link.code, "ABC-234")
        XCTAssertEqual(calls.count, 2)
        XCTAssertEqual(calls.last?.value(forHTTPHeaderField: "Authorization"), "Bearer token")
        let refreshed = try await account.loginDevices()
        XCTAssertEqual(refreshed?.map(\.current), [true])
        XCTAssertEqual(calls.map { $0.url?.lastPathComponent }, ["providers", "request", "sessions"])
        XCTAssertEqual(calls.map(\.httpMethod), ["GET", "POST", "GET"])
    }

    func testBrowserReviewRejectsForeignPageAndExtraFieldsEvenBeforeRequest() throws {
        let account = session(try client())
        let address = root + "/connect/device"
        let page = try XCTUnwrap(URL(string: address))
        for bad in ["https://other.test/sub/dn/connect/device", "https://example.test/connect/device",
                    address + "?token=x", address + "#code=ABC234"] {
            let url = try XCTUnwrap(URL(string: bad))
            XCTAssertNil(DeviceApprovalLink(session: account, page: url))
            XCTAssertNil(DeviceApprovalLink(session: account, page: url, scan: bad + "#code=ABC234"))
        }
        for suffix in ["", "?code=ABC234", "#code=ABC234&token=x", "#code=ABC234#more", "#code=ABC%2D234"] {
            XCTAssertNil(DeviceApprovalLink(session: account, page: page, scan: address + suffix))
        }
        account.policy.offlineOnly = true
        XCTAssertNil(DeviceApprovalLink(session: account, page: page))
        XCTAssertNil(DeviceApprovalLink(session: account, page: page, scan: address + "#code=ABC234"))
        XCTAssertTrue(calls.isEmpty)
    }

    func testChecksOtherSessionBeforeAndAfterRevoke() async throws {
        let updated = rows(here, other.replacingOccurrences(of: "110", with: "112"))
        let account = session(try client(devices, updated, (204, ""), rows(here)))
        let loaded = try await account.loginDevices()
        let list = try XCTUnwrap(loaded)
        XCTAssertFalse(list[0].canRevoke)
        XCTAssertTrue(list[1].canRevoke)
        XCTAssertEqual(list[0].expiresAt, 5000000000)
        let remaining = try await account.revokeDevice(list[1])
        XCTAssertEqual(remaining.map(\.current), [true])
        XCTAssertEqual(calls.map(\.httpMethod), ["GET", "GET", "DELETE", "GET"])
        XCTAssertEqual(calls[2].url?.absoluteString, root + "/api/v3/auth/sessions/tv-01")
        XCTAssertTrue(calls.allSatisfy { $0.value(forHTTPHeaderField: "Authorization") == "Bearer token" })
    }

    func testRejectsCurrentUnknownCrossSessionAndChangedDevices() async throws {
        let unknown = other.replacingOccurrences(of: "tv-01", with: "x").replacingOccurrences(of: "standard", with: "unknown")
        let dn = try client(rows(here, other, unknown), rows(here, other.replacingOccurrences(of: "TV", with: "Changed")))
        let account = session(dn)
        let result = try await account.loginDevices()
        let list = try XCTUnwrap(result)
        await rejects { try await account.revokeDevice(list[0]) }
        await rejects { try await account.revokeDevice(list[2]) }
        await rejects { try await session(dn).revokeDevice(list[1]) }
        XCTAssertEqual(calls.count, 1)
        await rejects { try await account.revokeDevice(list[1]) }
        XCTAssertEqual(calls.map(\.httpMethod), ["GET", "GET"])
    }

    func testMalformedListsOrUnverifiedSignOutFailClosed() async throws {
        for bad in [rows(other), rows(here, here.replacingOccurrences(of: "phone", with: "x")), rows(here, other, other),
                    rows(here, other.replacingOccurrences(of: "tv-01", with: "../x")),
                    rows(here, other.replacingOccurrences(of: "false", with: "\"false\""))] {
            await rejects { try await session(client(bad)).loginDevices() }
        }
        for status in [204, 403, 404, 500] {
            let account = session(try client(devices, devices, (status, ""), devices))
            let target = try await account.loginDevices()?.last
            let device = try XCTUnwrap(target)
            await rejects { try await account.revokeDevice(device) }
            XCTAssertEqual(calls.filter { $0.httpMethod == "DELETE" }.count, 1)
        }
    }

    func testServicesAreIndependentAndOfflineStopsDispatch() async throws {
        let response = #"{"connections":[{"service":"plex","enabled":false,"username":"A"}]}"#
        let account = session(try client((404,""), (200,response), (501,"")))
        let missing = try await account.loginDevices()
        XCTAssertNil(missing)
        let links = try await account.linkedServices()
        XCTAssertEqual(links?.first?.username, "A")
        XCTAssertEqual(links?.first?.enabled, false)
        XCTAssertEqual(calls.last?.url?.absoluteString, root + "/api/v3/me/connections")
        let unsupported = try await account.linkedServices()
        XCTAssertNil(unsupported)
        account.policy.offlineOnly = true
        await rejects { try await account.loginDevices() }
        XCTAssertEqual(calls.count, 3)
    }
}

extension AccountAccessTests {
    private func profile(_ name: String = "Sam", username: String = "Sam_1", email: String? = nil,
                         avatar: String? = nil, id: String = "self") throws -> Response {
        let row: [String: Any] = ["id": id, "display_name": name, "username_display": username,
                                  "username": username.lowercased(), "email": email as Any, "avatar_url": avatar as Any]
        return (200, String(decoding: try JSONSerialization.data(withJSONObject: row), as: UTF8.self))
    }

    private func profileBody(_ index: Int) throws -> [String: Any] {
        try XCTUnwrap(JSONSerialization.jsonObject(with: XCTUnwrap(calls[index].httpBody)) as? [String: Any])
    }

    func testSharingAnUnchangedDisplayNameRequiresOptInAndDirectoryVerification() async throws {
        let hidden = (200, #"{"users":[{"id":"other","display_name":"Sam"}]}"#)
        let visible = (200, #"{"users":[{"id":"self","display_name":"Sam"}]}"#)
        let dn = session(try client(profile(), hidden, profile(), profile(), visible))
        let before = try await dn.accountProfile()
        let listed = try await dn.isDisplayNameListed(before)
        XCTAssertFalse(listed)
        await rejects { try await dn.updateProfile(before, field: .name, raw: "Sam") }
        await rejects { try await dn.updateProfile(before, field: .email, raw: "", shareCurrentName: true) }
        XCTAssertEqual(calls.count, 2)
        _ = try await dn.updateProfile(before, field: .name, raw: "Sam", shareCurrentName: true)
        XCTAssertEqual(calls.map(\.httpMethod), ["GET", "GET", "GET", "PATCH", "GET"])
        XCTAssertEqual(try profileBody(3) as? [String: String], ["display_name": "Sam"])
        XCTAssertEqual(calls.last?.url?.absoluteString, root + "/api/v3/users/directory")
        let ignored = session(try client(profile(), profile(), profile(), hidden))
        let prior = try await ignored.accountProfile()
        await rejects { try await ignored.updateProfile(prior, field: .name, raw: "Sam", shareCurrentName: true) }
    }

    func testEditsOneProfileFieldAndRetainsUnrelatedWebChanges() async throws {
        let dn = session(try client(profile(), profile(email: "from@web.dev"), profile("DJ", email: "from@web.dev")))
        let before = try await dn.accountProfile()
        let saved = try await dn.updateProfile(before, field: .name, raw: " DJ ")
        XCTAssertEqual(saved.value(.email), "from@web.dev")
        XCTAssertEqual(saved.value(.username), "Sam_1")
        XCTAssertEqual(calls.map(\.httpMethod), ["GET", "GET", "PATCH"])
        XCTAssertTrue(calls.allSatisfy { $0.url?.absoluteString == root + "/api/v3/me"
            && $0.value(forHTTPHeaderField: "Authorization") == "Bearer token" })
        XCTAssertEqual(try profileBody(2) as? [String: String], ["display_name": "DJ"])
        XCTAssertEqual(dn.accountPage?.absoluteString, root + "/profile#account")
    }

    func testProfileUsernameCaseAndEmailRemoval() async throws {
        let user = try profile(username: "SAM_1")
        let set = try profile(username: "SAM_1", email: "a@dn.test")
        let dn = session(try client(profile(), profile(), user, user, set, set, user))
        let initial = try await dn.accountProfile()
        let renamed = try await dn.updateProfile(initial, field: .username, raw: "SAM_1")
        let added = try await dn.updateProfile(renamed, field: .email, raw: " A@DN.Test ")
        _ = try await dn.updateProfile(added, field: .email, raw: " ")
        XCTAssertEqual(calls[2].url?.absoluteString, root + "/api/v3/me/username")
        XCTAssertEqual(try profileBody(2)["username"] as? String, "SAM_1")
        XCTAssertEqual(calls[4].url?.absoluteString, root + "/api/v3/me/email")
        XCTAssertEqual(try profileBody(4)["email"] as? String, "a@dn.test")
        XCTAssertEqual(calls[6].httpMethod, "PUT")
        XCTAssertTrue(try profileBody(6)["email"] is NSNull)
    }

    func testRejectsStaleCrossSessionMissingAndInvalidProfileFields() async throws {
        let snapshot = try await session(client(profile())).accountProfile()
        let dn = session(try client(profile(), profile("Web edit")))
        await rejects { try await dn.updateProfile(snapshot, field: .name, raw: "New") }
        XCTAssertTrue(calls.isEmpty)
        let current = try await dn.accountProfile()
        await rejects { try await dn.updateProfile(current, field: .name, raw: "New") }
        XCTAssertEqual(calls.map(\.httpMethod), ["GET", "GET"])
        let old = session(try client((200, #"{"id":"me","display_name":"Sam"}"#)))
        let partial = try await old.accountProfile()
        XCTAssertFalse(partial.photoSupported)
        XCTAssertNil(partial.value(.email))
        await rejects { try await old.updateProfile(partial, field: .email, raw: "a@b.dev") }
        XCTAssertEqual(calls.count, 1)
        XCTAssertNil(ProfileField.name.normalized(String(repeating: "🎶", count: 65)))
        XCTAssertNotNil(ProfileField.name.normalized(String(repeating: "🎶", count: 64)))
        XCTAssertNil(ProfileField.username.normalized("name with space"))
        XCTAssertNil(ProfileField.email.normalized("x"))
    }

    func testNeverRetriesProfileConflictsOrMismatchedReceipts() async throws {
        for reply in [(409, "{}"), (500, "{}"), try profile("New", id: "other"), try profile()] {
            let dn = session(try client(profile(), profile(), reply))
            let current = try await dn.accountProfile()
            await rejects { try await dn.updateProfile(current, field: .name, raw: "New") }
            XCTAssertEqual(calls.count, 3)
        }
    }

    func testScopesAvatarToDNAndVerifiesUploadedBytes() async throws {
        let external = try profile(avatar: "https://other.example/picture")
        let saved = try profile(avatar: "/api/v3/users/self/avatar?v=42-abc")
        let dn = session(try client(external, (200, "old"), external, saved, (200, "new")))
        let current = try await dn.accountProfile()
        let photo = try await dn.profilePhoto(current)
        XCTAssertEqual(photo, Data("old".utf8))
        _ = try await dn.setProfilePhoto(current, png: Data("new".utf8))
        XCTAssertEqual(calls[1].url?.absoluteString, root + "/api/v3/users/self/avatar")
        XCTAssertEqual(calls[3].url?.absoluteString, root + "/api/v3/me/avatar")
        XCTAssertEqual(calls[3].httpMethod, "POST")
        XCTAssertEqual(try profileBody(3)["image_base64"] as? String, "bmV3")
        XCTAssertEqual(calls.last?.url?.absoluteString, root + "/api/v3/users/self/avatar?v=42-abc")
        let mismatch = session(try client(profile(), profile(), saved, (200, "different")))
        let original = try await mismatch.accountProfile()
        await rejects { try await mismatch.setProfilePhoto(original, png: Data("new".utf8)) }
        XCTAssertEqual(calls.count, 4)
    }
}
