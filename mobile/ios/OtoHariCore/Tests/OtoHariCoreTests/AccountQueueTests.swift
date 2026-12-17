import XCTest
@testable import OtoHariCore

final class AccountQueueClientTests: ClientFixture {
    private var noQueue: String {
        #"{"tracks":[],"current_index":null,"position_ms":0,"changed_at":0,"changed_by":""}"#
    }
    private var resumeQueue: String {
        let rows = ["a", "b", "a"].map { key in
            #"{"id":"\#(key)","title":"Song","album_id":"x","album_title":"Album","artist_name":"Band","duration_seconds":136.9,"disc_number":1,"track_number":2,"format":"flac"}"#
        }
        return #"{"tracks":[\#(rows.joined(separator: ","))],"current_index":2,"position_ms":8500,"changed_at":24,"changed_by":"Web"}"#
    }
    private func exportQueue(_ count: Int = 3) -> QueueSnapshot {
        let tracks = (0..<count).map { Track(id: $0 == 1 ? "b" : "a", title: "Song", artistName: "Band", albumId: "x", albumTitle: "Album") }
        return QueueSnapshot(tracks: tracks, index: 2, offsetMs: 8500, repeatMode: 2, next: nil)
    }

    func testAccountQueueUsesOnlyOrderedIDsAndPosition() async throws {
        let session = try await fixture(providers, challenge, token, noQueue, noQueue, #"{"changed_at":24}"#, resumeQueue)
            .link(name: "TV") { _ in }
        let observed = try await session.accountQueue()
        let before = try XCTUnwrap(observed)
        XCTAssertNil(before.snapshot)
        let result = try await session.saveAccountQueue(before, source: exportQueue())
        let snapshot = try XCTUnwrap(result.snapshot)
        XCTAssertEqual(snapshot.index, 2)
        XCTAssertEqual(snapshot.offsetMs, 8500)
        XCTAssertEqual(snapshot.repeatMode, 0)
        XCTAssertEqual(snapshot.tracks.first?.durationSeconds, 136.9)
        XCTAssertEqual(snapshot.tracks.first?.trackNumber, 2)
        XCTAssertEqual(calls.dropFirst(3).compactMap(\.httpMethod), ["GET","GET","PUT","GET"])
        XCTAssertTrue(calls.dropFirst(3).allSatisfy {
            $0.url?.absoluteString == server + "/api/v3/me/play-queue" && $0.value(forHTTPHeaderField: "Authorization") == "Bearer test"
        })
        let body = try XCTUnwrap(JSONSerialization.jsonObject(with: XCTUnwrap(calls[5].httpBody)) as? [String: Any])
        XCTAssertEqual(body.count, 3)
        XCTAssertEqual(body["track_ids"] as? [String], ["a","b","a"])
        XCTAssertEqual(body["current_index"] as? Int, 2)
        XCTAssertEqual(body["position_ms"] as? Int, 8500)
    }

    func testAccountQueueRejectsStaleAndForeignChanges() async throws {
        let changed = resumeQueue.replacingOccurrences(of: #""current_index":2"#, with: #""current_index":0"#)
        let session = try await fixture(providers, challenge, token, "missing", resumeQueue, changed, "missing")
            .link(name: "Phone") { _ in }
        let unsupported = try await session.accountQueue()
        XCTAssertNil(unsupported)
        let result = try await session.accountQueue()
        let before = try XCTUnwrap(result)
        let other = DroppedNeedle.LibrarySession(client: try fixture(), token: "other", device: "TV")
        do { _ = try await other.saveAccountQueue(before, source: exportQueue()); XCTFail() }
        catch AccountQueueError.changed {}
        do { _ = try await session.saveAccountQueue(before, source: exportQueue()); XCTFail() }
        catch AccountQueueError.changed {}
        do { _ = try await session.recheckQueue(before); XCTFail() }
        catch AccountQueueError.changed {}
        XCTAssertEqual(calls.count, 7)
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
    }

    func testSavedSearchRetainsTheRightOccurrenceAndOffset() async throws {
        let source = exportQueue()
        let last = try await searchQueue(source.tracks, query: "#3")
        let first = try await searchQueue(source.tracks, query: "#1")
        let hit = try XCTUnwrap(last.first)
        let selected = try XCTUnwrap(source.savedStart(hit, downloads: ["a", "b"]))
        XCTAssertEqual(selected.index, 2)
        XCTAssertEqual(selected.offsetMs, source.offsetMs)
        XCTAssertNil(source.savedStart(hit, downloads: ["a"]))
        XCTAssertEqual(source.savedStart(try XCTUnwrap(first.first))?.offsetMs, 0)
        let paged = QueueSnapshot(tracks: source.tracks, index: 0, offsetMs: 0, repeatMode: 0,
                                  next: QueueContinuation(cursor: "next", favorites: false, recent: false, source: nil))
        XCTAssertFalse(paged.canShareOnDN)
        XCTAssertEqual(source.index, 2)
    }

    func testAccountQueuePartialAndChangedReadBackNeverRetries() async throws {
        let partial = #"{"tracks":[{"id":"a","title":"Song","album_id":"x","album_title":"Album","artist_name":"Band"}],"current_index":0,"position_ms":8500,"changed_at":24,"changed_by":"Web"}"#
        let receipt = #"{"changed_at":24}"#
        let session = try await fixture(providers, challenge, token, noQueue, noQueue, receipt, partial,
                                        noQueue, noQueue, receipt, resumeQueue.replacingOccurrences(of: "24", with: "27"))
            .link(name: "Phone") { _ in }
        for _ in 0..<2 {
            let result = try await session.accountQueue()
            let before = try XCTUnwrap(result)
            do { _ = try await session.saveAccountQueue(before, source: exportQueue()); XCTFail() }
            catch AccountQueueError.unconfirmed {}
        }
        XCTAssertEqual(calls.filter { $0.httpMethod == "PUT" }.count, 2)
    }

    func testAccountQueueBoundsMalformedRepliesAndNoRetries() async throws {
        let invalid = [
            "{}", noQueue.replacingOccurrences(of: "null", with: "0"),
            resumeQueue.replacingOccurrences(of: "8500", with: "-1"),
            resumeQueue.replacingOccurrences(of: #""current_index":2"#, with: #""current_index":3"#),
            resumeQueue.replacingOccurrences(of: #""album_id":"x""#, with: #""album_id":"..""#)
        ]
        let session = try await fixture(providers, challenge, token, invalid[0], invalid[1], invalid[2],
                                        invalid[3], invalid[4], noQueue, noQueue, #"{"changed_at":24}"#,
                                        resumeQueue.replacingOccurrences(of: "8500", with: "0"))
            .link(name: "Phone") { _ in }
        for _ in invalid {
            do { _ = try await session.accountQueue(); XCTFail() } catch {}
        }
        XCTAssertTrue(exportQueue(500).canShareOnDN)
        XCTAssertFalse(exportQueue(501).canShareOnDN)
        XCTAssertFalse(exportQueue(2).canShareOnDN)
        let result = try await session.accountQueue()
        let before = try XCTUnwrap(result)
        do { _ = try await session.saveAccountQueue(before, source: exportQueue(501)); XCTFail() }
        catch DNError.invalidResponse {}
        do { _ = try await session.saveAccountQueue(before, source: exportQueue()); XCTFail() }
        catch AccountQueueError.unconfirmed {}
        XCTAssertEqual(calls.filter { $0.httpMethod == "PUT" }.count, 1)
    }
}
