import Foundation
import XCTest
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import OtoHariCore

private let scope = String(repeating: "a", count: 64)
private let home = String(repeating: "b", count: 64)

private struct ArchiveFixture {
    let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    let revision = UUID()
    var folder: URL { root.appendingPathComponent("DNPlayback").appendingPathComponent(scope) }
    var file: URL { folder.appendingPathComponent("queue.json") }
    var checkpoint: URL { folder.appendingPathComponent("cursor.json") }

    func cursor(_ index: Int = 1, id: UUID? = nil) -> [String: Any] {
        ["revision": (id ?? revision).uuidString, "index": index, "position": 12.345, "repeatMode": "all"]
    }

    func record(_ path: String? = nil) -> [String: Any] {
        let tracks: [[String: Any]] = ["a", "a", "b", "c", "d"].map { id in
            ["id": id, "title": "Song " + id, "artist": "Artist", "album": "Album",
             "duration": 215.5, "replayGainTrackDb": -3, "trackNumber": 9,
             "streamUrl": path ?? "/api/v3/stream/local/" + id, "artworkUrl": "https://old.example/unused"]
        }
        return ["cursor": cursor(0), "tracks": tracks,
                "order": ["priority": [2], "original": [0, 2, 4, 3, 1], "extras": []]]
    }

    func write(_ value: [String: Any], to url: URL) throws {
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        try JSONSerialization.data(withJSONObject: value).write(to: url)
    }

    func read() throws -> [EarlierQueue] { try EarlierQueue.read(root: root, scope: scope) }
}

final class EarlierQueueClientTests: ClientFixture {
    func testEarlierNamedQueueReviewsOneOccurrenceAndProtectsTheCopy() async throws {
        let f = ArchiveFixture()
        defer { try? FileManager.default.removeItem(at: f.root) }
        let me = #"{"id":"listener"}"#
        let session = try await fixture(providers, challenge, token, me, me, me, me, me, me, #"{"id":"another"}"#)
            .link(name: "phone") { _ in }
        let store = try XCTUnwrap(SavedQueues(owner: home, root: f.root))
        let digest: (Data) -> String = { data in
            data == (try? JSONEncoder().encode(["https://music.example/dn", "listener"])) ? home : "unknown"
        }
        let record = #"{"item":{"id":"18a1bb01-cf4b-495f-b769-feb143131e16","name":"Night drive","count":5},"ids":["a","b","c","a","d"],"cursor":3,"position":45321,"repeat":"one","order":[0,4,3,1,2],"priority":[0,1],"songs":[{"id":"a","title":"First","duration":221.5,"replayGainTrackDb":-3},{"id":"b","title":"Second"},{"id":"c","title":"Third"},{"id":"d","title":"Fourth"}]}"#
        let reader: EarlierNamedReader = { data, id in
            XCTAssertEqual(try JSONDecoder().decode([String].self, from: data), ["https://music.example/dn", "listener"])
            if id.isEmpty { return #"[{"id":"18a1bb01-cf4b-495f-b769-feb143131e16","name":"Night drive","count":5}]"# }
            XCTAssertEqual(id, "18a1bb01-cf4b-495f-b769-feb143131e16")
            return record
        }
        let rows = try await store.earlierNames(session, reader: reader, digest: digest)
        let item = try XCTUnwrap(rows.first)
        let review = try await store.reviewNamed(item, session: session, reader: reader, digest: digest)
        let state = review.snapshot
        XCTAssertEqual(state.tracks.map(\.id), ["a","d","a","b","c"])
        XCTAssertEqual(state.index, 2)
        XCTAssertEqual(state.offsetMs, 45321)
        XCTAssertEqual(state.repeatMode, 1)
        XCTAssertEqual(state.tracks[2].durationSeconds, 221.5)
        let ranks = try UpcomingOrder(earlier: 5, original: [0,3,4,2,1], priority: [3], current: 2)
        XCTAssertEqual(state.order, ranks)
        do {
            _ = try await store.importNamed(review, session: session, reader: { _, _ in
                record.replacingOccurrences(of: "45321", with: "1234")
            }, digest: digest)
            XCTFail("Changed since review")
        } catch DNError.invalidResponse {}
        let before = try await store.list()
        XCTAssertTrue(before.isEmpty)
        let copy = try await store.importNamed(review, session: session, reader: reader, digest: digest)
        XCTAssertEqual(copy, item)
        let saved = try await store.load(copy.id)
        XCTAssertEqual(saved, state)
        _ = try await store.rename(copy.id, name: "Still mine")
        let remaining = try await store.earlierNames(session, reader: reader, digest: digest)
        XCTAssertTrue(remaining.isEmpty)
        do {
            _ = try await store.importNamed(review, session: session, reader: reader, digest: digest)
            XCTFail("Already copied")
        } catch DNError.invalidResponse {}
        let after = try await store.list()
        XCTAssertEqual(after.first?.name, "Still mine")
        do {
            _ = try await store.earlierNames(session, reader: { _, _ in XCTFail("Wrong listener"); return "[]" }, digest: digest)
            XCTFail("Wrong listener")
        } catch DNError.denied {}
        for (key, value) in [("[0,4,3,1,2]", "[0,0,3,1,2]"), ("[0,1]", "[7]"), ("45321", "-1"),
                             (#""id":"d""#, #""id":"e""#)] {
            XCTAssertThrowsError(try EarlierNamedQueue.decode(record.replacingOccurrences(of: key, with: value), expected: item))
        }
        let plain = try EarlierNamedQueue.decode(record.replacingOccurrences(of: "[0,4,3,1,2]", with: "null"), expected: item)
        XCTAssertEqual(plain.snapshot.index, 3)
        XCTAssertNil(plain.snapshot.order)
    }

    func testEarlierPlaybackUsesLiveListenerAndRechecksBeforeSaving() async throws {
        let f = ArchiveFixture()
        defer { try? FileManager.default.removeItem(at: f.root) }
        let me = #"{"id":"listener"}"#
        let session = try await fixture(providers, challenge, token, me, me, me, #"{"id":"another"}"#).link(name: "phone") { _ in }
        let store = try XCTUnwrap(SavedQueues(owner: home, root: f.root))
        let digest: (Data) -> String = { data in
            if data == Data("https://music.example/dn\nlistener".utf8) { return scope }
            if data == (try? JSONEncoder().encode(["https://music.example/dn", "listener"])) { return home }
            return "unknown"
        }
        try f.write(f.record(), to: f.file)
        let first = try await store.earlierQueues(session, digest: digest)
        let entry = try XCTUnwrap(first.first)
        let copy = try await store.importEarlier(entry, session: session, digest: digest)
        let saved = try await store.load(copy.id)
        XCTAssertEqual(saved, entry.snapshot)
        try f.write(f.cursor(), to: f.checkpoint)
        do {
            _ = try await store.importEarlier(entry, session: session, digest: digest)
            XCTFail("The checkpoint changed after review")
        } catch AccountQueueError.changed {}
        do {
            _ = try await store.earlierQueues(session, digest: digest)
            XCTFail("Wrong listener")
        } catch DNError.denied {}
        let rows = try await store.list()
        XCTAssertEqual(rows, [copy])
        XCTAssertEqual(calls.suffix(4).map { $0.url!.path }, Array(repeating: "/dn/api/v3/me", count: 4))
    }
}

final class EarlierQueueTests: XCTestCase {
    func testTransferredSessionAndQueueUseTheSameServerAndListener() async throws {
        let f = ArchiveFixture()
        defer { try? FileManager.default.removeItem(at: f.root) }
        let base = "https://music.example/dn"
        let record = ["userId":"listener", "displayName":"Mara", "serverUrl":base, "token":"fixture"]
        let data = try JSONEncoder().encode(String(decoding: JSONEncoder().encode(record), as: UTF8.self))
        let read: (String) -> Data? = { $0 == EarlierSignIn.key ? data : nil }
        let client = try DroppedNeedle(address: base, clientID: "otohari", fetch: { request, _ in
            XCTAssertEqual(request.url?.absoluteString, base + "/api/v3/me")
            XCTAssertEqual(request.value(forHTTPHeaderField: "Authorization"), "Bearer fixture")
            return Reply(status: 200, data: Data(#"{"id":"listener","display_name":"Mara"}"#.utf8))
        }, now: { 0 }, wait: { _ in })
        let proposal = try XCTUnwrap(EarlierSignIn.review(read: read))
        let session = try await proposal.verify(name: "phone", read: read, client: client)
        let store = try XCTUnwrap(SavedQueues(owner: home, root: f.root))
        let digest: (Data) -> String = { bytes in
            if bytes == Data((base + "\nlistener").utf8) { return scope }
            if bytes == (try? JSONEncoder().encode([base, "listener"])) { return home }
            return "unknown"
        }
        try f.write(f.record(), to: f.file)
        try f.write(f.cursor(), to: f.checkpoint)
        let reviewed = try await store.earlierQueues(session, digest: digest)
        let candidate = try XCTUnwrap(reviewed.first)
        let paused = try await store.recheckEarlier(candidate, session: session, digest: digest)
        XCTAssertEqual(paused.index, 1)
        XCTAssertEqual(paused.offsetMs, 12345)
        XCTAssertNil(paused.savedID)
        let beforeSave = try await store.list()
        XCTAssertTrue(beforeSave.isEmpty)
        let copy = try await store.importEarlier(candidate, session: session, digest: digest)
        let saved = try await store.load(copy.id)
        XCTAssertEqual(saved.index, 1)
        XCTAssertEqual(saved.offsetMs, 12345)
    }

    func testExactOccurrenceAndOriginalOrderAreRecoveredWithoutAddresses() throws {
        let f = ArchiveFixture()
        defer { try? FileManager.default.removeItem(at: f.root) }
        var row = f.record()
        row["previous"] = f.record()
        row["continuation"] = ["secret": "do-not-copy"]
        try f.write(row, to: f.file)
        try f.write(f.cursor(), to: f.checkpoint)
        let original = try Data(contentsOf: f.file)
        let entries = try f.read()
        XCTAssertEqual(entries.map(\.previous), [false, true])
        XCTAssertEqual(entries.map(\.window), [true, false])
        XCTAssertEqual(entries.map(\.snapshot.index), [1, 0])
        let state = try XCTUnwrap(entries.first?.snapshot)
        XCTAssertEqual(state.tracks.map(\.id), ["a", "a", "b", "c", "d"])
        XCTAssertEqual(state.repeatMode, 2)
        XCTAssertEqual(state.offsetMs, 12345)
        XCTAssertEqual(state.tracks.first?.durationSeconds, 215.5)
        XCTAssertEqual(state.tracks.first?.trackNumber, 9)
        var order = try XCTUnwrap(state.order)
        XCTAssertTrue(order.picked(2))
        XCTAssertEqual(order.toggle(1), [0, 1, 2, 4, 3])
        let json = String(decoding: try XCTUnwrap(state.encoded()), as: UTF8.self)
        XCTAssertFalse(json.contains("do-not-copy"))
        XCTAssertFalse(json.contains("unused"))
        XCTAssertEqual(try Data(contentsOf: f.file), original)
    }

    func testBadCursorFallsBackAndInvalidFilesCannotBeImported() throws {
        let f = ArchiveFixture()
        defer { try? FileManager.default.removeItem(at: f.root) }
        try f.write(f.record(), to: f.file)
        for bad in [f.cursor(12), f.cursor(id: UUID()), ["not": "a cursor"]] {
            try f.write(bad, to: f.checkpoint)
            XCTAssertEqual(try f.read().first?.snapshot.index, 0)
        }
        for path in ["https://another.example/api/v3/stream/local/a", "/api/v3/stream/local/other"] {
            try f.write(f.record(path), to: f.file)
            XCTAssertTrue(try f.read().isEmpty)
        }
        var row = f.record()
        row["order"] = ["priority": [1], "original": [0, 0, 1, 3, 2]]
        try f.write(row, to: f.file)
        XCTAssertTrue(try f.read().isEmpty)
        let copy = f.folder.appendingPathComponent("elsewhere")
        try f.write(f.record(), to: copy)
        try FileManager.default.removeItem(at: f.file)
        try FileManager.default.createSymbolicLink(at: f.file, withDestinationURL: copy)
        XCTAssertThrowsError(try f.read())
        XCTAssertThrowsError(try EarlierQueue.read(root: f.root, scope: "../"))
    }
}
