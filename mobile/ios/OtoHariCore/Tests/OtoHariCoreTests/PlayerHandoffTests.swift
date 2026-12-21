import XCTest
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import OtoHariCore

final class PlayerHandoffTests: XCTestCase {
    private let phone = "da78e847-d8a2-4b6a-9a3a-51672d5d50a8"
    private let desktop = "bf21d662-8eac-415a-8a5e-ef72013a81b3"
    private let command = "f904bbf8-283f-47aa-9f8b-330b0df52ada"
    private let song = Track(id: "local_1-A", title: "One", artistName: "Band", albumId: "a", albumTitle: "Album")
    private var requests = [URLRequest]()

    private func session(_ replies: [(Int, Row)]) throws -> DroppedNeedle.LibrarySession {
        let client = try DroppedNeedle(address: "https://music.example/dn", clientID: "otohari", fetch: { call, limit in
            guard self.requests.count < replies.count else { XCTFail("Unexpected request"); throw DNError.invalidResponse }
            let (status, row) = replies[self.requests.count]
            self.requests.append(call)
            let bytes = try JSONSerialization.data(withJSONObject: row)
            XCTAssertLessThanOrEqual(bytes.count, limit)
            return Reply(status: status, data: bytes)
        }, now: { 0 }, wait: { _ in })
        return DroppedNeedle.LibrarySession(client: client, token: "fixture", device: "Phone")
    }

    private func body(_ call: URLRequest) throws -> Row {
        XCTAssertEqual(call.httpMethod, "POST")
        XCTAssertEqual(call.value(forHTTPHeaderField: "Authorization"), "Bearer fixture")
        XCTAssertEqual(call.value(forHTTPHeaderField: "Content-Type"), "application/json")
        return try XCTUnwrap(JSONSerialization.jsonObject(with: XCTUnwrap(call.httpBody)) as? Row)
    }

    private func sync(_ session: DroppedNeedle.LibrarySession, receipt: HandoffReceipt? = nil) async throws -> HandoffUpdate? {
        try await session.handoffSync(id: phone, name: "  Phone  ", playing: false, canTransfer: true,
                                      title: "One", receipt: receipt)
    }

    private func transfer(_ queue: Any) -> Row {
        ["devices": [], "command": ["id": command, "action": "transfer", "queue": queue] as Row]
    }

    func testReceiptAndRestorePreserveThePlayingOccurrenceAndOnlyWireMetadata() async throws {
        var tagged = song
        tagged.seed = RadioSeed(["artist_mbid": desktop, "recording_mbid": phone, "release_group_mbid": command])
        tagged.loudness = Loudness(trackGain: -7, trackPeak: 0.75, albumGain: -8.25, albumPeak: 1)
        tagged.durationSeconds = 240.5
        tagged.artistId = "artist"
        tagged.format = "flac"
        tagged.trackNumber = 5
        tagged.discNumber = 2
        let snapshot = QueueSnapshot(tracks: [tagged, song, tagged], index: 2, offsetMs: 73_005, repeatMode: 0, next: nil)
        let queue = try XCTUnwrap(HandoffQueue.capture(snapshot, playing: true))
        let device: Row = ["id": desktop, "name": "Desktop", "busy": false, "can_transfer": true,
                           "title": "One", "playing": true]
        let origin = try session([(200, ["devices": [device], "command": ["id": command, "action": "pause"]])])
        let update = try await sync(origin, receipt: HandoffReceipt(id: command, queue: queue))
        XCTAssertEqual(update?.devices.first?.canTransfer, true)
        XCTAssertEqual(update?.command?.action, .pause)
        let call = try XCTUnwrap(requests.first)
        XCTAssertEqual(call.url?.path, "/dn/api/v3/playback/devices/sync")
        let posted = try body(call)
        XCTAssertEqual(posted["name"] as? String, "Phone")
        XCTAssertEqual(posted["can_transfer"] as? Bool, true)
        let payload = posted.row("receipt").row("queue")
        XCTAssertEqual(payload["position_ms"] as? Int, 73_005)
        XCTAssertEqual(payload.rows("tracks").map { $0.text("id") }, Array(repeating: song.id, count: 3))
        XCTAssertEqual(payload.rows("tracks").first?["replaygain_album_gain"] as? Double, -8.25)
        XCTAssertEqual(payload.rows("tracks").first?["recording_mbid"] as? String, phone)
        XCTAssertEqual(Set(payload.keys), ["playing", "tracks", "position_ms", "index"])
        requests.removeAll()
        let receiver = try session([(200, transfer(payload))])
        let restored = try await sync(receiver)
        XCTAssertEqual(restored?.command?.queue, queue)
        XCTAssertEqual(restored?.command?.invalid, false)
    }

    func testMalformedIncomingQueuesNeverBecomeRequestsToReleaseThisQueue() async throws {
        let track: Row = ["id": "track", "artist": "Band", "album": "Album", "title": "One"]
        func queue(_ track: Row, index: Int = 0, position: Any = 0) -> Row {
            ["tracks": [track], "index": index, "playing": true, "position_ms": position]
        }
        var huge = queue(track)
        huge["padding"] = String(repeating: "x", count: 700_000)
        let invalid: [Any] = [false, "{}", [:] as Row, huge, queue(track, index: 1), queue(track, position: true),
                              queue(track, position: 604_800_001), queue(track, position: 1.5),
                              queue(track.merging(["id": "../x"]) { _, v in v }),
                              queue(track.merging(["album_id": "a/b"]) { _, v in v }),
                              queue(track.merging(["recording_mbid": "catalog"]) { _, v in v }),
                              queue(track.merging(["title": String(repeating: "猫", count: 342)]) { _, v in v }),
                              queue(track.merging(["replaygain_album_peak": "loud"]) { _, v in v })]
        let account = try session(invalid.map { (200, transfer($0)) } + [(200, transfer(NSNull()))])
        for _ in invalid {
            let result = try await sync(account)
            XCTAssertEqual(result?.command?.id, command)
            XCTAssertEqual(result?.command?.invalid, true)
            XCTAssertNil(result?.command?.queue)
        }
        let release = try await sync(account)
        XCTAssertEqual(release?.command, HandoffCommand(id: command, action: .transfer))
    }

    func testCaptureRejectsWindowsAndOversizedOrUnplayableTransfers() {
        func capture(_ tracks: [Track], offset: Int64 = 0, start: Int = 0, next: QueueContinuation? = nil) -> HandoffQueue? {
            HandoffQueue.capture(QueueSnapshot(tracks: tracks, index: 0, offsetMs: offset, repeatMode: 0,
                                               next: next, windowStart: start), playing: false)
        }
        XCTAssertNotNil(capture(Array(repeating: song, count: 2_000), offset: 604_800_000))
        XCTAssertNil(capture([]))
        XCTAssertNil(capture([song], start: 1))
        XCTAssertNil(capture([song], offset: -1))
        XCTAssertNil(capture([song], next: QueueContinuation(cursor: "more", favorites: false, recent: false, source: nil, term: "")))
        XCTAssertNil(capture(Array(repeating: song, count: 2_001)))
        let long = Track(id: "a", title: String(repeating: "猫", count: 340), artistName: "", albumId: "", albumTitle: "")
        XCTAssertNil(capture(Array(repeating: long, count: 700)))
        var bad = song
        bad.durationSeconds = .infinity
        XCTAssertNil(capture([bad]))
        bad.durationSeconds = 80
        bad.artistId = "x/y"
        XCTAssertNil(capture([bad]))
    }

    func testControlUsesFreshIDsAndDisconnectOmitsSongAndReceipt() async throws {
        let account = try session([(204, [:]), (204, [:]), (200, ["devices": []]), (409, [:])])
        XCTAssertTrue(requests.isEmpty)
        try await account.handoffControl(target: desktop, action: .transfer, destination: phone)
        try await account.handoffControl(target: desktop, action: .next)
        let first = try body(requests[0]), second = try body(requests[1])
        XCTAssertEqual(requests[0].url?.path, "/dn/api/v3/playback/devices/control")
        XCTAssertNotNil(UUID(uuidString: first.text("id")))
        XCTAssertNotEqual(first.text("id"), second.text("id"))
        XCTAssertEqual(first.text("destination"), phone)
        XCTAssertEqual(second.text("action"), "next")
        XCTAssertNil(second["destination"])
        _ = try await account.handoffSync(id: phone, name: "Phone", playing: true, canTransfer: true, title: "One",
                                          receipt: HandoffReceipt(id: command), disconnect: true)
        let end = try body(requests[2])
        XCTAssertNil(end["receipt"])
        XCTAssertNil(end["title"])
        XCTAssertEqual(end["playing"] as? Bool, false)
        XCTAssertEqual(end["can_transfer"] as? Bool, false)
        XCTAssertEqual(end["disconnect"] as? Bool, true)
        do { try await account.handoffControl(target: desktop, action: .play); XCTFail("Busy player") }
        catch { }
        do { try await account.handoffControl(target: desktop, action: .transfer, destination: desktop); XCTFail("Same player") }
        catch { }
        XCTAssertEqual(requests.count, 4)
    }

    func testUnsupportedSignedOutAndOfflineAreDistinct() async throws {
        let account = try session([(403, [:]), (404, [:]), (405, [:]), (501, [:]), (401, [:])])
        for _ in 0..<4 {
            let update = try await sync(account)
            XCTAssertNil(update)
        }
        do { _ = try await sync(account); XCTFail("Signed out") }
        catch DNError.signedOut { }
        account.policy.offlineOnly = true
        do { _ = try await sync(account); XCTFail("Offline") }
        catch { }
        XCTAssertEqual(requests.count, 5)
    }
}
