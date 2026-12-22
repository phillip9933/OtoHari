import XCTest
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import OtoHariCore

final class NspImportTests: XCTestCase {
    private var calls = [URLRequest]()

    func testImportOnlyPreviewsAndRejectsLargeOrUnsupportedFiles() async throws {
        let report = #"{"direction":"wider","kept":1,"total":2,"artist_names":{"abc":"Example"},"notes":[{"source":"x","reason":"unknown_field","outcome":"dropped","effect":"wider"}],"draft":{"name":"Favorites","rule_group":{"match":"all","rules":[{"field":"favorite","value":true}]},"sort":"random","order":"asc","limit":25}}"#
        let client = try DroppedNeedle(address: "https://example.org/music", clientID: "otohari", fetch: { request, _ in
            self.calls.append(request)
            let text = self.calls.count == 1 ? #"{"id":"user","role":"user","library_mode":"own","adds_need_approval":true}"# : report
            return Reply(status: 200, data: Data(text.utf8))
        }, now: { 0 }, wait: { _ in })
        let api = DroppedNeedle.LibrarySession(client: client, token: "test", device: "Phone")
        let file = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString + ".nsp")
        defer { try? FileManager.default.removeItem(at: file) }
        try Data("{}".utf8).write(to: file)
        do { _ = try await api.previewNsp(file); XCTFail() } catch {}
        XCTAssertTrue(calls.isEmpty)
        _ = try await api.refreshAccess()
        try Data(repeating: 65, count: 65537).write(to: file)
        do { _ = try await api.previewNsp(file); XCTFail() } catch PlaylistImportFile.Failure.tooLarge {}
        XCTAssertEqual(calls.count, 1)
        // Retry the exact same URL after correcting an oversized file.
        try Data("{}".utf8).write(to: file)
        let result = try await api.previewNsp(file)
        XCTAssertEqual(calls.count, 2)
        XCTAssertEqual(calls.last?.httpMethod, "POST")
        XCTAssertEqual(calls.last?.url?.path, "/music/api/v3/smart-playlists/import")
        XCTAssertEqual(result?.rules?.playlistOrder?.rawValue, "random")
        XCTAssertEqual(result?.rules?.limit, 25)
        XCTAssertEqual(result?.artists["abc"], "Example")
        XCTAssertTrue(result?.notes.first?.contains("unknown field") == true)
        let empty = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(#"{"draft":null,"artist_names":{},"direction":"mixed","kept":0,"total":1,"notes":[]}"#.utf8)) as? Row)
        XCTAssertNil(try NspImport(empty).rules)
        let unknown = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(report.replacingOccurrences(of: "favorite", with: "unrecognized").utf8)) as? Row)
        XCTAssertThrowsError(try NspImport(unknown))
    }
}
