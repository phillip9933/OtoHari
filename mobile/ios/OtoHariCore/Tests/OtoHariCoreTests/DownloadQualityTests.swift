import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
import XCTest
@testable import OtoHariCore
@testable import OtoHariPlayback

private let permitted = #"{"allowed":true}"#
private let song = Track(id: "song:2", title: "Song", artistName: "Artist", albumId: "album", albumTitle: "Album")
private let opus = StreamQuality(codec: .opus, kbps: 128)

private func response(_ request: URLRequest, status: Int = 200, sized: Bool = false) throws -> (URL, URLResponse) {
    let temp = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    var headers = ["Content-Type": "audio/mpeg"]
    if sized { headers["Content-Length"] = "67" }
    let http = try XCTUnwrap(HTTPURLResponse(url: try XCTUnwrap(request.url), statusCode: status,
                                          httpVersion: "HTTP/1.1", headerFields: headers))
    try (Data("ID3".utf8) + Data(count: 64)).write(to: temp)
    return (temp, http)
}

final class DownloadQualityClientTests: ClientFixture {
    func testDownloadQualityMigrationAndRestart() throws {
        let original = DownloadIndex()
        let old = try JSONDecoder().decode(DownloadIndex.self, from: original.encodedForStorage())
        XCTAssertEqual(old.policy.quality, StreamQuality())
        let settings = ["options": ["downloadQuality": ["format": "opus", "rate": 128] as [String: Any]]]
        let previous = try XCTUnwrap(EarlierDownloadRules.read(owner: "a", index: settings, filters: []))
        let saved = original.editing(try XCTUnwrap(previous.merged(old.policy)))
        XCTAssertEqual(try JSONDecoder().decode(DownloadIndex.self, from: saved.encodedForStorage()).policy.quality, opus)
        XCTAssertThrowsError(try EarlierDownloadRules.read(owner: "a", index: [
            "options": ["downloadQuality": ["format": "opus", "rate": 999] as [String: Any]]], filters: []))
    }

    func testUnknownLengthConversionAndUnsupportedOpus() async throws {
        let session = try await fixture(providers, challenge, token, permitted).link(name: "Phone") { _ in }
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: folder) }
        let disk = OfflineLibrary(directory: folder)
        let saved = try await disk.downloadWith(session: session, track: song, automaticBudget: 67,
                                                quality: opus, opusSupported: false) { request, converted in
            XCTAssertTrue(converted)
            XCTAssertTrue(request.url!.path.hasSuffix("/stream/local/song:2"))
            XCTAssertEqual(request.url!.query, "format=mp3&max_bitrate=128")
            XCTAssertEqual(request.value(forHTTPHeaderField: "Authorization"), "Bearer test")
            XCTAssertEqual(request.value(forHTTPHeaderField: "Accept-Encoding"), "identity")
            return try response(request)
        }
        let reloaded = await disk.scan()
        XCTAssertEqual(reloaded, [saved])
        XCTAssertEqual(saved.track, song)
        XCTAssertTrue(saved.automatic)
        XCTAssertEqual(saved.bytes, 67)
        XCTAssertEqual(saved.file.pathExtension, "mp3")
    }

    func testDownloadConversionRefusalRetriesOriginalOnce() async throws {
        let session = try await fixture(providers, challenge, token, permitted, permitted).link(name: "Phone") { _ in }
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: folder) }
        let disk = OfflineLibrary(directory: folder)
        let saved = try await disk.downloadWith(session: session, track: song, automaticBudget: nil,
                                                quality: opus, opusSupported: true) { request, converted in
            if converted {
                XCTAssertEqual(request.url!.query, "format=opus&max_bitrate=128")
                return try response(request, status: 409)
            }
            XCTAssertTrue(request.url!.path.hasSuffix("/download/local/track/song:2"))
            XCTAssertNil(request.url!.query)
            return try response(request, sized: true)
        }
        XCTAssertEqual(calls.filter { $0.url!.path.hasSuffix("/download/access") }.count, 2)
        XCTAssertFalse(saved.automatic)
    }

    func testDownloadRejectsRevokedRetryOverBudgetAndPartialAudio() async throws {
        let session = try await fixture(providers, challenge, token, permitted, #"{"allowed":false}"#,
                                        permitted, permitted, permitted).link(name: "Phone") { _ in }
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: folder) }
        let disk = OfflineLibrary(directory: folder)
        for status in [409, 403, 206, 200] {
            do {
                _ = try await disk.downloadWith(session: session, track: song, automaticBudget: 66,
                                                quality: opus, opusSupported: true) { request, converted in
                    XCTAssertTrue(converted)
                    return try response(request, status: status)
                }
                XCTFail()
            } catch DNError.denied { XCTAssertTrue([409, 403].contains(status)) }
            catch DNError.invalidResponse { XCTAssertEqual(status, 206) }
            catch is DownloadLimit { XCTAssertEqual(status, 200) }
        }
        let saved = await disk.scan()
        XCTAssertTrue(saved.isEmpty)
    }
}
