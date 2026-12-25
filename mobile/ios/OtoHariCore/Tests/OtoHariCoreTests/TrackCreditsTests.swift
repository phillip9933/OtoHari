import XCTest
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import OtoHariCore

final class TrackCreditsTests: XCTestCase {
    func testDecodesFlexibleCreditsLinerNotesAndBookletsAndGroupsByRole() throws {
        let json = """
        {
          "credits": [
            {"name": "Carol", "role": "Mastering Engineer", "detail": "24-bit vinyl & digital"},
            {"name": "Alice", "role": "Producer"},
            {"name": "Bob", "role": "Electric Guitar"},
            {"name": "Alice", "role": "Producer"},
            {"name": "Dana", "role": "Lead Vocals"},
            {"name": "Eve", "role": "Mixing"},
            {"name": "Frank", "role": "Composer"},
            {"name": "Grace", "role": "Lyricist"},
            {"name": "Heidi", "role": "Recording Engineer"},
            {"name": "Ivan", "role": "Performer"},
            {"name": "Sub Echo", "role": "Label"},
            {"name": "Jules", "role": "Art Direction"},
            {"name": "", "role": "producer"}
          ],
          "liner_notes": "Recorded live in Seattle during winter 2025.",
          "booklets": [
            {
              "id": "b1",
              "title": "Album Digital Booklet",
              "mime_type": "application/pdf",
              "file_size_bytes": 2457600,
              "path": "/api/v3/library/albums/a1/booklets/b1"
            },
            {
              "id": "invalid-no-path",
              "title": "Broken"
            }
          ],
          "label": "© 2026 Sub Echo Records"
        }
        """

        let payload = try TrackCreditsPayload.decode(from: Data(json.utf8))
        XCTAssertFalse(payload.isEmpty)
        XCTAssertEqual(payload.linerNotes, "Recorded live in Seattle during winter 2025.")
        XCTAssertEqual(payload.label, "© 2026 Sub Echo Records")
        XCTAssertEqual(payload.booklets.count, 1)
        XCTAssertEqual(payload.booklets[0].id, "b1")
        XCTAssertEqual(payload.booklets[0].title, "Album Digital Booklet")
        XCTAssertEqual(payload.booklets[0].bytes, 2_457_600)
        XCTAssertTrue(payload.booklets[0].isPDF)

        let groups = payload.groupedCredits
        XCTAssertEqual(groups.map(\.role), [
            .performer, .vocals, .instrument, .producer, .engineer,
            .mixing, .mastering, .composer, .lyricist, .label, .other
        ])
        let producerGroup = try XCTUnwrap(groups.first { $0.role == .producer })
        XCTAssertEqual(producerGroup.entries.map(\.name), ["Alice"])
        let instrumentGroup = try XCTUnwrap(groups.first { $0.role == .instrument })
        XCTAssertEqual(instrumentGroup.entries.first?.detail, "Electric Guitar")
        let otherGroup = try XCTUnwrap(groups.first { $0.role == .other })
        XCTAssertEqual(otherGroup.entries.first?.detail, "Art Direction")

        let roundTrip = try TrackCreditsPayload.decode(from: JSONEncoder().encode(payload))
        XCTAssertEqual(roundTrip, payload)
    }

    func testDecodesRoleDictionaryAndSingleBookletFallback() throws {
        let json = """
        {
          "contributors": {
            "producer": ["Alice", "Bob"],
            "mastering": "Carol"
          },
          "booklet": {
            "id": 42,
            "name": "Liner Notes.pdf",
            "url": "/api/v3/library/booklets/42",
            "size": 1024
          }
        }
        """
        let payload = try TrackCreditsPayload.decode(from: Data(json.utf8))
        XCTAssertEqual(payload.groupedCredits.count, 2)
        XCTAssertEqual(payload.booklets.count, 1)
        XCTAssertEqual(payload.booklets[0].id, "42")
        XCTAssertEqual(payload.booklets[0].title, "Liner Notes.pdf")
        XCTAssertTrue(payload.booklets[0].isPDF)
        XCTAssertTrue(try TrackCreditsPayload.decode(from: Data("{}".utf8)).isEmpty)
        XCTAssertTrue(try TrackCreditsPayload.decode(from: Data()).isEmpty)
    }

    func testExpandedDownloadAndPlaybackCacheGBLimitsStayBackwardsCompatible() throws {
        XCTAssertEqual(DownloadPolicy.limits, [128, 256, 512, 1024, 2048, 4096, 8192, 16384, 32768])

        let legacyJSON = Data(#"{"sources":[],"unmetered":true,"limitMiB":512}"#.utf8)
        var policy = try JSONDecoder().decode(DownloadPolicy.self, from: legacyJSON)
        XCTAssertTrue(policy.valid)
        XCTAssertEqual(policy.limitMiB, 512)
        XCTAssertEqual(policy.cacheMiB, 512)
        XCTAssertEqual(policy.cacheBytes, Int64(512) * 1_048_576)

        for tier in [8192, 16384, 32768] {
            policy.cachePlayback = true
            policy.cacheMiB = tier
            policy.limitMiB = tier
            XCTAssertTrue(policy.valid)
            XCTAssertEqual(policy.cacheBytes, Int64(tier) * 1_048_576)
            XCTAssertEqual(policy.bytes, Int64(tier) * 1_048_576)
            let roundTrip = try JSONDecoder().decode(DownloadPolicy.self, from: JSONEncoder().encode(policy))
            XCTAssertEqual(roundTrip, policy)
        }

        policy.cacheMiB = 999_999
        XCTAssertFalse(policy.valid)
        XCTAssertEqual(policy.cacheBytes, 0)
    }
}

final class TrackCreditsClientTests: ClientFixture {
    func testEmptyServerFallbackAndBookletLocalCache() async throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: dir) }
        let cache = BookletCache(directory: dir)
        let pdfBytes = "%PDF-1.4\n1 0 obj\n<<>>\nendobj\ntrailer\n<<>>\n%%EOF\n"
        let creditsJSON = """
        {
          "credits": [{"name": "Alice", "role": "producer"}],
          "booklets": [{"id": "b1", "title": "Booklet", "mime": "application/pdf", "path": "/api/v3/library/albums/a1/booklets/b1"}]
        }
        """

        let client = try fixture(providers, challenge, token, "missing", creditsJSON, pdfBytes)
        let session = try await client.link(name: "Phone") { _ in }
        let track = Track(id: "t1", title: "Song", artistName: "Artist", albumId: "a1", albumTitle: "Album")

        let unsupported = try await session.trackCredits(track, cache: cache)
        XCTAssertTrue(unsupported.isEmpty)

        let loaded = try await session.trackCredits(track, cache: cache)
        XCTAssertEqual(loaded.credits.map(\.name), ["Alice"])
        let asset = try XCTUnwrap(loaded.booklets.first)

        let cachedURL = try await session.bookletPDF(asset, cache: cache)
        XCTAssertEqual(try Data(contentsOf: cachedURL), Data(pdfBytes.utf8))
        XCTAssertEqual(calls.count, 6)

        // Second open uses local offline cache without an extra network call.
        let secondURL = try await session.bookletPDF(asset, cache: cache)
        XCTAssertEqual(secondURL, cachedURL)
        XCTAssertEqual(calls.count, 6)

        // Reject off-origin and path traversal booklet paths.
        let evil = BookletAsset(id: "evil", title: "Evil", path: "https://other.example/booklet.pdf")
        do {
            _ = try session.bookletRequest(for: evil)
            XCTFail("Expected invalidResponse for off-origin booklet URL")
        } catch DNError.invalidResponse {}

        let traversal = BookletAsset(id: "trav", title: "Trav", path: "/api/v3/../secret.pdf")
        do {
            _ = try session.bookletRequest(for: traversal)
            XCTFail("Expected invalidResponse for traversal path")
        } catch DNError.invalidResponse {}

        // Offline mode reads cached credits and PDF cleanly.
        session.policy.offlineOnly = true
        let offlineCredits = try await session.trackCredits(track, cache: cache)
        XCTAssertEqual(offlineCredits, loaded)
        let offlinePDF = try await session.bookletPDF(asset, cache: cache)
        XCTAssertEqual(offlinePDF, cachedURL)
    }
}
