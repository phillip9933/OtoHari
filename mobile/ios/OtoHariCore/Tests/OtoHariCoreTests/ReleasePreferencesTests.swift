import XCTest
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import OtoHariCore

final class ReleasePreferencesTests: XCTestCase {
    private let admin = #"{"role":"admin","id":"listener"}"#
    private let editions = #"{"status_order":["official","custom"],"format_order":["cd","vinyl"],"countries":["JP","XW"],"avoid_types":["live"],"date":"earliest","version":"any","manage_unconfirmed":false}"#
    private var me = #"{"role":"admin","id":"listener"}"#
    private var changeAfterRead: String?
    private var record = #"{"primary_types":["album","ep"],"secondary_types":["studio"]}"#
    private var readStatus = 200, writeStatus = 200
    private var echo = true
    private var writes = [Data]()
    private var paths = [String]()

    private func session() throws -> DroppedNeedle.LibrarySession {
        let client = try DroppedNeedle(address: "https://example.test/sub/dn", clientID: "otohari", fetch: { [self] call, _ in
            let path = try XCTUnwrap(call.url?.path)
            paths.append(path)
            if path == "/sub/dn/api/v3/me" { return Reply(status: 200, data: Data(me.utf8)) }
            if call.httpMethod == "GET" {
                if let changeAfterRead { me = changeAfterRead }
                return Reply(status: readStatus, data: Data(record.utf8))
            }
            XCTAssertEqual(call.httpMethod, "PUT")
            XCTAssertEqual(call.value(forHTTPHeaderField: "Content-Type"), "application/json")
            let body = try XCTUnwrap(call.httpBody)
            writes.append(body)
            return Reply(status: writeStatus, data: echo ? body : Data(record.utf8))
        }, now: { 0 }, wait: { _ in })
        return .init(client: client, token: "fixture", device: "phone")
    }

    private func read(_ api: DroppedNeedle.LibrarySession, editions: Bool) async throws -> ReleasePreferences {
        let document = try await api.releasePreferences(editions: editions)
        return try XCTUnwrap(document)
    }

    private func rejects<T>(_ operation: () async throws -> T, line: UInt = #line) async {
        do { _ = try await operation(); XCTFail("Expected rejection", line: line) } catch {}
    }

    func testMergeIntoWebOrderAndRetainUnknownFields() async throws {
        let api = try session()
        let initial = try await read(api, editions: false)
        record = #"{"primary_types":["future","ep","album"],"secondary_types":["live"],"new":{"keep":true}}"#
        var draft = initial
        draft.primaryTypes = ["ep", "single"]
        draft.secondaryTypes = ["studio", "remix"]
        let saved = try await api.saveReleasePreferences(initial, draft: draft)
        XCTAssertEqual(saved.primaryTypes, ["future", "ep", "single"])
        XCTAssertEqual(saved.secondaryTypes, ["live", "remix"])
        let data = try XCTUnwrap(writes.first)
        let row = try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String: Any])
        XCTAssertEqual((row["new"] as? [String: Bool])?["keep"], true)
        XCTAssertNil(row["countries"])
        XCTAssertEqual(paths.last, "/sub/dn/api/v3/settings/preferences")
        record = String(decoding: data, as: UTF8.self)
        let unchanged = try await api.saveReleasePreferences(initial, draft: draft)
        XCTAssertEqual(saved, unchanged)
        XCTAssertEqual(writes.count, 1)
    }

    func testEditionOrderAndIndependentUpdates() async throws {
        record = editions
        let api = try session()
        let first = try await read(api, editions: true)
        record = editions.replacingOccurrences(of: "earliest", with: "latest")
            .replacingOccurrences(of: #""live""#, with: #""demo","live""#)
        var draft = first
        draft.manageUnconfirmed = true
        draft.statusOrder = ["custom", "official"]
        draft.formatOrder = ["vinyl", "cd", "other format"]
        draft.countries = ["XW", "US"]
        draft.version = "deluxe"
        draft.avoidTypes = ["remix"]
        let saved = try await api.saveReleasePreferences(first, draft: draft)
        draft.date = "latest"
        draft.avoidTypes = ["demo", "remix"]
        XCTAssertEqual(saved, draft)
        XCTAssertEqual(paths.last, "/sub/dn/api/v3/settings/edition-preferences")
        XCTAssertEqual(ReleasePreferences.countryOptions.first, "XW")
        XCTAssertEqual(Set(ReleasePreferences.countryOptions).count, 252)
    }

    func testConflictsDoNotOverwriteWebPriorities() async throws {
        record = editions
        let api = try session()
        let first = try await read(api, editions: true)
        record = editions.replacingOccurrences(of: "earliest", with: "latest")
            .replacingOccurrences(of: "vinyl", with: "cassette")
        var scalar = first, list = first
        scalar.date = "any"
        list.formatOrder = ["vinyl", "cd"]
        for draft in [scalar, list] {
            do { _ = try await api.saveReleasePreferences(first, draft: draft); XCTFail() } catch is AnswerChanged {}
        }
        XCTAssertTrue(writes.isEmpty)
    }

    func testUnsupportedSettingsOldServerAndInvalidPriorities() async throws {
        let api = try session()
        readStatus = 404
        let unavailable = try await api.releasePreferences(editions: true)
        XCTAssertNil(unavailable)
        readStatus = 200
        record = editions.replacingOccurrences(of: "false", with: "0")
        await rejects { try await api.releasePreferences(editions: true) }
        record = editions.replacingOccurrences(of: #","manage_unconfirmed":false"#, with: "")
        let old = try await read(api, editions: true)
        XCTAssertNil(old.manageUnconfirmed)
        let changes: [(inout ReleasePreferences) -> Void] = [
            { $0.manageUnconfirmed = true }, { $0.version = "invalid" }, { $0.countries = ["J1"] },
            { $0.statusOrder = [String(repeating: "日", count: 22)] }, { $0.formatOrder = (0...32).map { String($0) } },
            { $0.countries = ["US", "US"] }
        ]
        for change in changes {
            var draft = old
            change(&draft)
            await rejects { try await api.saveReleasePreferences(old, draft: draft) }
        }
        var draft = old
        draft.countries = []
        let saved = try await api.saveReleasePreferences(old, draft: draft)
        XCTAssertEqual(writes.count, 1)
        XCTAssertNil(saved.manageUnconfirmed)
    }

    func testRechecksAdminIdentityBeforeReadingAndWriting() async throws {
        let api = try session()
        me = #"{"role":"user","id":"listener"}"#
        await rejects { try await api.releasePreferences(editions: false) }
        XCTAssertEqual(paths, ["/sub/dn/api/v3/me"])
        me = admin
        let original = try await read(api, editions: false)
        var draft = original
        draft.primaryTypes = []
        let other = try session()
        await rejects { try await other.saveReleasePreferences(original, draft: draft) }
        changeAfterRead = admin.replacingOccurrences(of: "listener", with: "another")
        do { _ = try await api.saveReleasePreferences(original, draft: draft); XCTFail() } catch is AnswerChanged {}
        me = admin
        changeAfterRead = #"{"role":"listener","id":"listener"}"#
        await rejects { try await api.saveReleasePreferences(original, draft: draft) }
        api.policy.offlineOnly = true
        let count = paths.count
        await rejects { try await api.releasePreferences(editions: false) }
        XCTAssertEqual(paths.count, count)
        XCTAssertTrue(writes.isEmpty)
    }

    func testRejectsStaleResponsesAndIgnoredSavesWithoutRetry() async throws {
        let api = try session()
        let first = try await read(api, editions: false)
        var draft = first
        draft.primaryTypes = []
        echo = false
        for status in [409, 412, 200] {
            writeStatus = status
            do { _ = try await api.saveReleasePreferences(first, draft: draft); XCTFail() } catch is AnswerChanged {}
        }
        XCTAssertEqual(writes.count, 3)
    }
}
