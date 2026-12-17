import Foundation
import XCTest
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import OtoHariCore

final class PlaylistImportTests: ClientFixture {
    private func file(_ filename: String, _ data: Data) async throws -> PlaylistImportFile {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        let url = dir.appendingPathComponent(filename)
        try data.write(to: url)
        return try await PlaylistImportFile.read(url)
    }

    func testPlaylistFileLimitsAndFormats() async throws {
        let max = 2 * 1024 * 1024
        let exact = try await file("Playlist.M3U8", Data(repeating: 65, count: max))
        XCTAssertEqual(exact.suggestedName, "Playlist")
        let rejected: [(String, Data, PlaylistImportFile.Failure)] = [
            ("Long.m3u", Data(repeating: 65, count: max + 1), .tooLarge),
            ("Wrong.m3u.txt", Data("text".utf8), .unsupported),
            ("Binary.csv", Data([0xFF, 0xFE, 0x41, 0]), .invalidText),
            ("Empty.m3u", Data(" \r\n".utf8), .invalidText)
        ]
        for (filename, data, expected) in rejected {
            do {
                _ = try await file(filename, data)
                XCTFail("Unexpectedly accepted \(filename)")
            } catch let failure as PlaylistImportFile.Failure {
                XCTAssertEqual(failure, expected)
            }
        }
    }

    func testM3UImportRequiresSubmissionAndPreservesBasePath() async throws {
        let reply = #"{"playlist_id":"abc","name":"Mix","matched":1,"unmatched":[{"title":"No song","artist":"A","reason":"no_match"}],"over_limit":2}"#
        let session = try await fixture(providers, challenge, token, reply).link(name: "Phone") { _ in }
        let text = "#EXTM3U\nLocal/Track.flac\n"
        let draft = try await file("January.M3U", Data(("\u{FEFF}" + text).utf8))
        XCTAssertEqual(draft.suggestedName, "January")
        for name in [" \n", "A\nB", String(repeating: "日", count: 67)] {
            do {
                _ = try await session.importPlaylist(draft, name: name, libraryOnly: true)
                XCTFail("Invalid name")
            } catch PlaylistImportFile.Failure.invalidName {}
        }
        XCTAssertEqual(calls.count, 3)
        let report = try await session.importPlaylist(draft, name: "  Mix ", libraryOnly: true)
        XCTAssertEqual(calls.count, 4)
        let request = try XCTUnwrap(calls.last)
        XCTAssertEqual(request.url?.path, "/dn/api/v3/playlists/import")
        XCTAssertEqual(request.httpMethod, "POST")
        let body = try XCTUnwrap(JSONSerialization.jsonObject(with: XCTUnwrap(request.httpBody)) as? [String: Any])
        XCTAssertEqual(body["format"] as? String, "m3u8")
        XCTAssertEqual(body["content"] as? String, text)
        XCTAssertEqual(body["library_only"] as? Bool, true)
        XCTAssertEqual(body["name"] as? String, "Mix")
        XCTAssertEqual(report.unmatched.first?.reason, "no_match")
        XCTAssertEqual(report.overLimit, 2)
        XCTAssertNil(report.kept)
    }

    func testCSVImportWithRequestsAndNoAutomaticRetry() async throws {
        let reply = #"{"playlist_id":"abc","name":"Known","matched":2,"kept":1,"unmatched":[],"over_limit":0}"#
        let session = try await fixture(providers, challenge, token, reply, "missing").link(name: "Phone") { _ in }
        let draft = try await file("Known.csv", Data("title,artist\nSong,Artist\n".utf8))
        let report = try await session.importPlaylist(draft, name: draft.suggestedName, libraryOnly: false)
        let body = try XCTUnwrap(JSONSerialization.jsonObject(with: XCTUnwrap(calls.last?.httpBody)) as? [String: Any])
        XCTAssertEqual(body["format"] as? String, "csv")
        XCTAssertNil(body["library_only"])
        XCTAssertEqual(report.kept, 1)
        do {
            _ = try await session.importPlaylist(draft, name: draft.suggestedName, libraryOnly: false)
            XCTFail("Unsupported route")
        } catch DNError.invalidResponse {}
        XCTAssertEqual(calls.count, 5)
    }
}
