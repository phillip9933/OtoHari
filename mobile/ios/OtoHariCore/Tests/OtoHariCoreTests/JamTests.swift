import XCTest
import OtoHariPlayback
@testable import OtoHariCore

final class JamTests: ClientFixture {
    func testExplainsRejectedQueueWithoutEnablingSharing() {
        XCTAssertEqual(jamQueueHint(songs: 0, radio: true, partial: true), .jamQueueRadio)
        XCTAssertEqual(jamQueueHint(songs: 501, radio: false, partial: true), .jamQueueLarge)
        XCTAssertEqual(jamQueueHint(songs: 10, radio: false, partial: true), .jamQueuePartial)
        XCTAssertEqual(jamQueueHint(songs: 0, radio: false, partial: false), .jamQueueEmpty)
        XCTAssertEqual(jamQueueHint(songs: 500, radio: false, partial: false), .jamQueueUnavailable)
    }

    private let me = #"{"id":"self"}"#
    private let invite = #"{"jam":null,"invites":[{"jam_id":"r1","host_name":"DJ","name":"Night"}]}"#
    private let song = #"{"id":"a","title":"Sound","album_id":"b","artist_name":"Band","album_title":"Set"}"#
    private var active: String {
        #"""
        {"invites":[],"jam":{"id":"r1","revision":3,"name":"Night","songs_wait":true,"members_steer":true,
        "playing":{"song_id":2,"player":"web","is_playing":true},"people":[{"user_id":"self","state":"joined","host":false}],
        "queue":[1,2,3,4],"waiting":[5],"songs":[{"id":2,"track":\#(song)},{"id":4,"track":\#(song)},{"id":5,"track":\#(song)}]}}
        """#
    }

    private var group: String {
        active.replacingOccurrences(of: #"{"user_id":"self""#, with: #"{"id":11,"name":"Alex","user_id":"self""#)
            .replacingOccurrences(of: #"false}]"#, with: #"false},{"id":12,"name":"Alex","host":false,"state":"waiting"}]"#)
            .replacingOccurrences(of: #","track":"#, with: #","added_by":11,"track":"#)
    }

    private var hostPage: String {
        group.replacingOccurrences(of: #""joined","host":false"#, with: #""joined","host":true"#)
    }
    private let linkPath = "/share/jam/r1?sig=" + String(repeating: "a", count: 32)
    private var link: String {
        #"{"link":{"path":"\#(linkPath)","code":"002345","guests_wait":true,"url":"https://other.example"}}"#
    }
    private let off = #"{"link":null}"#

    func testOnlyExplicitGuestChangesWriteAndCodeStaysOutsideQR() async throws {
        let client = try fixture(hostPage, me, off, off, hostPage, link, link, link, hostPage, #"{"id":"r1"}"#, off)
        let session = DroppedNeedle.LibrarySession(client: client, token: "beta", device: "TV")
        let initial = try await session.jams()
        let page = try XCTUnwrap(initial)
        XCTAssertTrue(session.canManageJamGuests(page))
        XCTAssertFalse(calls.contains { $0.url?.path.hasSuffix("/jam/guests") == true })
        let closed = try await session.guestDoor(page)
        XCTAssertNil(closed.code)
        XCTAssertTrue(calls.allSatisfy { $0.httpMethod == "GET" })
        let issued = try await session.guestDoor(page, change: .issue, expected: closed)
        XCTAssertEqual(issued.qr, server + linkPath)
        XCTAssertEqual(issued.code, "002345")
        XCTAssertTrue(issued.waiting)
        let disabled = try await session.guestDoor(page, change: .disable, expected: issued)
        XCTAssertNil(disabled.code)
        XCTAssertEqual(calls.filter { $0.httpMethod != "GET" }.map(\.httpMethod), ["POST", "DELETE"])
        XCTAssertTrue(calls.allSatisfy { $0.url?.query == nil })
    }

    func testRejectGuestLinkForDifferentJamAndCodeChangedOnWeb() async throws {
        let client = try fixture(hostPage, me, link.replacingOccurrences(of: "/r1?", with: "/r2?"),
            link.replacingOccurrences(of: "002345", with: "00000x"), link,
            link.replacingOccurrences(of: "002345", with: "002344"), group, me)
        let session = DroppedNeedle.LibrarySession(client: client, token: "beta", device: "TV")
        let initial = try await session.jams()
        let page = try XCTUnwrap(initial)
        for _ in 0..<2 {
            do { _ = try await session.guestDoor(page); XCTFail() } catch JamError.changed {}
        }
        let before = try await session.guestDoor(page)
        do { _ = try await session.guestDoor(page, change: .issue, expected: before); XCTFail() } catch JamError.changed {}
        XCTAssertTrue(calls.allSatisfy { $0.httpMethod == "GET" })
        let other = DroppedNeedle.LibrarySession(client: client, token: "beta", device: "Phone")
        let member = try await other.jams()
        XCTAssertFalse(other.canManageJamGuests(try XCTUnwrap(member)))
        XCTAssertFalse(other.canManageJamGuests(page))
        do { _ = try await other.guestDoor(XCTUnwrap(member)); XCTFail() } catch JamError.changed {}
        do { _ = try await other.guestDoor(page); XCTFail() } catch JamError.changed {}
        XCTAssertEqual(calls.count, 8)
    }

    func testRevokeEvenAfterLossOfSharingPermission() async throws {
        let client = try fixture(hostPage, me, "guest-forbidden", "guest-forbidden", hostPage, #"{"id":"r1"}"#, "guest-forbidden")
        let session = DroppedNeedle.LibrarySession(client: client, token: "beta", device: "TV")
        let initial = try await session.jams()
        let page = try XCTUnwrap(initial)
        let restricted = try await session.guestDoor(page)
        XCTAssertTrue(restricted.restricted)
        let result = try await session.guestDoor(page, change: .disable, expected: restricted)
        XCTAssertTrue(result.restricted)
        XCTAssertEqual(calls.filter { $0.httpMethod != "GET" }.map(\.httpMethod), ["DELETE"])
    }

    func testMoveDuplicateAndWithdrawByNumber() async throws {
        let moved = group.replacingOccurrences(of: "1,2,3,4", with: "1,2,4,3")
            .replacingOccurrences(of: #""revision":3"#, with: #""revision":4"#)
        let after = moved.replacingOccurrences(of: #""revision":4"#, with: #""revision":5"#)
            .replacingOccurrences(of: "[5]", with: "[]")
            .replacingOccurrences(of: #",{"id":5,"added_by":11,"track":\#(song)}"#, with: "")
        let client = try fixture(group, me, group, me, "{}", moved, me, moved, me, "{}", after, me)
        let session = DroppedNeedle.LibrarySession(client: client, token: "beta", device: "TV")
        let initial = try await session.jams()
        let page = try XCTUnwrap(initial)
        let jam = try XCTUnwrap(page.jam)
        XCTAssertFalse(jam.canRemove(2))
        XCTAssertFalse(jam.canRemove(3))
        XCTAssertTrue(jam.canRemove(4))
        XCTAssertTrue(jam.canRemove(5))
        XCTAssertTrue(jam.moves(2).isEmpty)
        XCTAssertEqual(jam.moves(3), [JamPlacement(id: 3, after: 4, direction: .later)])
        XCTAssertEqual(jam.upcoming.last?.requester?.name, "Alex")
        let next = try await session.changeJam(page, .move(XCTUnwrap(jam.moves(4).first)))
        XCTAssertEqual(next.jam?.upcoming.map(\.id), [2, 4, 3])
        XCTAssertEqual(calls[4].url?.path, "/dn/api/v3/jam/songs/place")
        let body = try XCTUnwrap(JSONSerialization.jsonObject(with: XCTUnwrap(calls[4].httpBody)) as? [String: Any])
        XCTAssertEqual(body["song_ids"] as? [Int], [4])
        XCTAssertEqual(body["after"] as? Int, 2)
        let result = try await session.changeJam(next, .remove(5))
        XCTAssertEqual(result.jam?.waiting.count, 0)
        XCTAssertEqual(calls[9].httpMethod, "DELETE")
        XCTAssertEqual(try JSONDecoder().decode([String: [Int]].self, from: XCTUnwrap(calls[9].httpBody)), ["song_ids": [5]])
    }

    func testHostManagesOnlySelectedGuest() async throws {
        let host = group.replacingOccurrences(of: #""joined","host":false"#, with: #""joined","host":true"#)
        let admitted = host.replacingOccurrences(of: #""revision":3"#, with: #""revision":4"#)
            .replacingOccurrences(of: #""state":"waiting""#, with: #""state":"joined""#)
        let gone = active.replacingOccurrences(of: #""revision":3"#, with: #""revision":5"#)
            .replacingOccurrences(of: #""host":false"#, with: #""host":true"#)
        let client = try fixture(host, me, host, me, "{}", admitted, me, admitted, me, "{}", gone, me)
        let session = DroppedNeedle.LibrarySession(client: client, token: "beta", device: "TV")
        let initial = try await session.jams()
        let page = try XCTUnwrap(initial)
        let roster = try XCTUnwrap(page.jam?.participants)
        XCTAssertEqual(roster.first?.canDismiss, false)
        let waiting = try XCTUnwrap(roster.last)
        XCTAssertTrue(waiting.canAdmit)
        let next = try await session.changeJam(page, .manage(waiting, admit: true))
        let guest = try XCTUnwrap(next.jam?.participants.last)
        XCTAssertTrue(guest.canDismiss && !guest.canAdmit)
        _ = try await session.changeJam(next, .manage(guest, admit: false))
        XCTAssertEqual(calls.filter { $0.url?.path == "/dn/api/v3/jam/people/12" }.map(\.httpMethod), ["POST", "DELETE"])
    }

    func testRejectSpoofedOwnerStaleMoveAndMissingReadback() async throws {
        let locked = group.replacingOccurrences(of: #""members_steer":true"#, with: #""members_steer":false"#)
            .replacingOccurrences(of: #""added_by":11"#, with: #""added_by":99"#)
        let client = try fixture(group, me, group, me, group, me, locked, me, locked, me, group, me, "{}", group, me)
        let session = DroppedNeedle.LibrarySession(client: client, token: "beta", device: "TV")
        let initial = try await session.jams()
        let page = try XCTUnwrap(initial)
        let guest = try XCTUnwrap(page.jam?.participants.last)
        let move = try XCTUnwrap(page.jam?.moves(4).first)
        for action in [JamAction.manage(guest, admit: true), .remove(2), .move(move), .remove(5)] {
            do { _ = try await session.changeJam(page, action); XCTFail() } catch JamError.changed {}
        }
        XCTAssertTrue(calls.allSatisfy { $0.httpMethod == "GET" })
        do { _ = try await session.changeJam(page, .move(move)); XCTFail() } catch JamError.changed {}
        XCTAssertEqual(calls.filter { $0.httpMethod == "POST" }.count, 1)
    }

    #if os(iOS) || os(tvOS)
    @MainActor func testStaleSampleTapDoesNotLeaveJam() async throws {
        let timed = active.replacingOccurrences(of: #""revision":3"#, with: #""revision":3,"now_ms":1500"#)
            .replacingOccurrences(of: #""song_id":2"#, with: #""song_id":2,"at_ms":1000,"position_ms":3000"#)
        let session = DroppedNeedle.LibrarySession(client: try fixture(timed, me), token: "beta", device: "Phone")
        let reply = try await session.jams()
        let page = try XCTUnwrap(reply)
        let player = LibraryPlayer()
        defer { player.stop(forget: true) }
        let sample = CatalogItem(kind: .track, title: "Sample", artist: "Band", context: "", requested: false)
        XCTAssertTrue(player.listenAlong(page, session: session))
        XCTAssertFalse(player.preview.open(sample, session: session, player: player))
        XCTAssertNil(player.preview.item)
        XCTAssertNotNil(player.listeningAlong)
        XCTAssertEqual(calls.count, 2)
    }
    #endif

    func testFollowsServerTimeOnlyForJoinedSessionAndBoundsCorrections() async throws {
        let timed = active.replacingOccurrences(of: #""revision":3"#, with: #""revision":3,"now_ms":1500"#)
            .replacingOccurrences(of: #""song_id":2"#, with: #""song_id":2,"at_ms":1000,"position_ms":3000"#)
        let later = timed.replacingOccurrences(of: #""revision":3"#, with: #""revision":4"#)
            .replacingOccurrences(of: #""song_id":2"#, with: #""song_id":4"#)
        let client = try fixture(timed, me, timed, timed.replacingOccurrences(of: #""is_playing":true"#, with: #""is_playing":false"#),
                                 later, timed, timed.replacingOccurrences(of: #""host":false"#, with: #""host":true"#), active)
        let session = DroppedNeedle.LibrarySession(client: client, token: "beta", device: "Phone")
        let first = try await session.jams()
        let page = try XCTUnwrap(first)
        let refreshed = try await session.jams(following: page)
        let jam = try XCTUnwrap(refreshed?.jam)
        XCTAssertTrue(jam.canListenAlong)
        XCTAssertEqual(calls.map { $0.url?.lastPathComponent }, ["jam", "me", "jam"])
        let other = DroppedNeedle.LibrarySession(client: client, token: "other", device: "TV")
        do { _ = try await other.jams(following: page); XCTFail("Another account supplied the membership") }
        catch JamError.changed {}
        var sync = JamFollow(id: "r1")
        func step(_ snapshot: Jam?, now: Int64 = 10000, latency: Int64 = 200, offset: Int64 = 0,
                  converted: Bool = false, ended: Bool = false) -> JamMove {
            sync.next(snapshot, now: now, roundTrip: latency, position: offset, running: true, converted: converted, ended: ended)
        }
        let start = JamMove.start(try XCTUnwrap(jam.upcoming.first?.track), 3600)
        XCTAssertEqual(step(jam, latency: 5001), .wait)
        XCTAssertEqual(step(jam), start)
        XCTAssertEqual(step(jam, now: 12000, offset: 3350), .stay)
        XCTAssertEqual(step(jam, now: 17000, converted: true), .stay)
        XCTAssertEqual(step(jam, now: 21000, offset: 1800, converted: true), .stay)
        for tick in 1...3 { XCTAssertEqual(step(jam, now: 21000 + Int64(tick) * 2000), .seek(3600)) }
        XCTAssertEqual(step(jam, now: 29000), .stay)
        let paused = try await session.jams(following: page)
        XCTAssertEqual(step(paused?.jam), .wait)
        XCTAssertEqual(step(jam, now: 31000), start)
        XCTAssertEqual(step(jam, now: 32000, ended: true), .stay)
        let repeated = try await session.jams(following: page)
        XCTAssertEqual(step(repeated?.jam, now: 33000), start)
        for _ in 1...3 {
            let invalid = try await session.jams(following: page)
            XCTAssertEqual(step(invalid?.jam), .stop)
        }
        XCTAssertEqual(step(nil), .stop)
        XCTAssertTrue(calls.allSatisfy { $0.httpMethod == "GET" })
    }

    func testEventsOnlyWakeAfterCompleteRelevantFrames() throws {
        let frames = ":comment\r\nevent: stream.hello\r\n\r\ndata: event: jam_changed\n\nevent: other\n\n" +
            "event:jam_notice\ndata: {}\n\nevent: jam_changed\n\nevent: jam_changed\ndata: unfinished\n"
        var reader = JamEventReader()
        var wakes = 0
        for byte in frames.utf8 { if try reader.accept(byte) { wakes += 1 } }
        XCTAssertEqual(wakes, 3)
        for _ in 0..<1048576 { _ = try reader.accept(97) }
        XCTAssertThrowsError(try reader.accept(97))
    }

    private func playing(_ owner: String, _ revision: Int, id: Int = 2, ask: String? = nil,
                         at: Int = 9900, running: Bool = true) -> String {
        let wish = ask.map { #", "asked":{"does":"\#($0)","song_id":\#(id),"at_ms":\#(at),"position_ms":5100}"# } ?? ""
        return active.replacingOccurrences(of: #""host":false"#, with: #""host":true"#)
            .replacingOccurrences(of: #""revision":3"#, with: #""revision":\#(revision),"now_ms":10000"#)
            .replacingOccurrences(of: #""song_id":2,"player":"web","is_playing":true"#, with:
                #""song_id":\#(id),"player":"\#(owner)","is_playing":\#(running),"at_ms":10000,"position_ms":1000\#(wish)"#)
    }

    func testHostSelectsOnlyPlayableUpcomingOccurrenceWithoutTaking() async throws {
        let client = try fixture(playing("phone", 3), me, "{}", playing("phone", 4, id: 4))
        let session = DroppedNeedle.LibrarySession(client: client, token: "beta", device: "Phone")
        let result = try await session.jams()
        let page = try XCTUnwrap(result)
        let host = JamHost(page, player: "phone")
        func pick(_ from: Int64, _ id: Int64, song: Int64? = 2) async throws -> JamFrame {
            try await host.update(session, current: page, song: song, position: 1000, paused: false,
                                  ended: false, sounding: true, command: .select(from: from, song: id))
        }
        do { _ = try await pick(2, 4, song: nil); XCTFail() } catch JamError.changed {}
        for (from, id) in [(2, 1), (2, 2), (2, 3), (2, 5), (2, 999), (1, 4)] {
            guard case .stay = try await pick(Int64(from), Int64(id)).move else { return XCTFail() }
        }
        let frame = try await pick(2, 4)
        guard case .start = frame.move else { return XCTFail() }
        XCTAssertEqual(frame.page.jam?.upcoming.first?.id, 4)
        let writes = calls.filter { $0.httpMethod == "PUT" }
        XCTAssertEqual(writes.count, 1)
        let body = try XCTUnwrap(JSONSerialization.jsonObject(with: XCTUnwrap(writes.first?.httpBody)) as? [String: Any])
        XCTAssertEqual(body["take"] as? Bool, false)
        XCTAssertEqual(body["song_id"] as? Int, 4)
        XCTAssertEqual(body["position_ms"] as? Int, 0)
    }

    func testHostApprovesOnlyPlayableRequestsThenClearsOnlyUpcoming() async throws {
        let before = hostPage.replacingOccurrences(of: #"[1,2,3,4],"waiting":[5]"#, with: #"[1,2],"waiting":[4,3,5]"#)
        let approved = before.replacingOccurrences(of: #"[1,2],"waiting":[4,3,5]"#, with: #"[1,2,4,5],"waiting":[3]"#)
            .replacingOccurrences(of: #""revision":3"#, with: #""revision":4"#)
        let cleared = approved.replacingOccurrences(of: "[1,2,4,5]", with: "[1,2]")
            .replacingOccurrences(of: #""revision":4"#, with: #""revision":5"#)
            .components(separatedBy: #",{"id":4,"added_by""#)[0] + "]}}"
        let client = try fixture(before, me, before, me, "{}", approved, me, approved, me, "{}", cleared, me)
        let session = DroppedNeedle.LibrarySession(client: client, token: "beta", device: "TV")
        let result = try await session.jams()
        let first = try XCTUnwrap(result)
        let next = try await session.changeJam(first, .approveAll(XCTUnwrap(first.jam).approvableIDs))
        let last = try await session.changeJam(next, .clearUpcoming(XCTUnwrap(next.jam).upNextIDs))
        XCTAssertEqual(last.jam?.upcoming.map(\.id), [2])
        XCTAssertEqual(last.jam?.waiting.map(\.id), [3])
        XCTAssertEqual(calls.filter { $0.httpMethod != "GET" }.map(\.httpMethod), ["POST", "DELETE"])
        for i in [4, 9] {
            XCTAssertEqual(try JSONDecoder().decode([String: [Int]].self, from: XCTUnwrap(calls[i].httpBody)), ["song_ids": [4, 5]])
        }
    }

    func testStaleHostActionsAndGuestEscalationDoNotWrite() async throws {
        let client = try fixture(hostPage, me, hostPage, me, hostPage, me,
            hostPage.replacingOccurrences(of: #""revision":3"#, with: #""revision":4"#), me, group, me, group, me, group, me)
        let session = DroppedNeedle.LibrarySession(client: client, token: "beta", device: "TV")
        let result = try await session.jams()
        let page = try XCTUnwrap(result)
        func reject(_ p: JamPage, _ action: JamAction) async throws {
            do { _ = try await session.changeJam(p, action); XCTFail() } catch JamError.changed {}
        }
        try await reject(page, .clearUpcoming([2, 3, 4]))
        try await reject(page, .approveAll([4, 5]))
        try await reject(page, .clearUpcoming(XCTUnwrap(page.jam).upNextIDs))
        let other = try await session.jams()
        let guest = try XCTUnwrap(other)
        try await reject(guest, .clearUpcoming([3, 4]))
        try await reject(guest, .add(XCTUnwrap(guest.jam?.upcoming.first?.track), next: true))
        XCTAssertTrue(calls.allSatisfy { $0.httpMethod == "GET" })
    }

    func testHostInsertsNewOccurrenceAndRejectsUnchangedQueue() async throws {
        let updated = hostPage.replacingOccurrences(of: #""revision":3"#, with: #""revision":4"#)
        let inserted = updated.replacingOccurrences(of: "[1,2,3,4]", with: "[1,2,6,3,4]")
            .replacingOccurrences(of: #""songs":["#, with: #""songs":[{"id":6,"track":\#(song)},"#)
        let client = try fixture(hostPage, me, hostPage, me, "{}", inserted, me, hostPage, me, "{}", updated, me)
        let session = DroppedNeedle.LibrarySession(client: client, token: "beta", device: "Phone")
        let result = try await session.jams()
        let page = try XCTUnwrap(result)
        let add = JamAction.add(try XCTUnwrap(page.jam?.upcoming.first?.track), next: true)
        let next = try await session.changeJam(page, add)
        XCTAssertEqual(next.jam?.upcoming[1].id, 6)
        let body = try XCTUnwrap(JSONSerialization.jsonObject(with: XCTUnwrap(calls[4].httpBody)) as? [String: Any])
        XCTAssertEqual(body["next"] as? Bool, true)
        do { _ = try await session.changeJam(page, add); XCTFail() } catch JamError.changed {}
        XCTAssertEqual(calls.filter { $0.httpMethod == "POST" }.count, 2)
    }

    func testHostHonorsFreshRequestsOnlyAndStopsAfterTakeover() async throws {
        let client = try fixture(playing("web", 1, running: false), me, "{}", playing("phone", 2),
            playing("phone", 3, ask: "next", at: 2000), playing("phone", 4, ask: "seek"),
            "{}", playing("phone", 5), playing("phone", 6, ask: "next"), "{}", playing("phone", 7, id: 4),
            playing("other", 8, id: 4), playing("other", 8, id: 4))
        let session = DroppedNeedle.LibrarySession(client: client, token: "beta", device: "Phone")
        let result = try await session.jams()
        let page = try XCTUnwrap(result)
        let host = JamHost(page, player: "phone")
        func tick(_ snapshot: JamPage?, song: Int64? = 2) async throws -> JamFrame {
            try await host.update(session, current: XCTUnwrap(snapshot), song: song, position: 1000,
                                  paused: false, ended: false, sounding: true, command: .check)
        }
        let first = try await tick(page, song: nil)
        guard case .start = first.move else { return XCTFail() }
        let stale = try await tick(session.jams(following: page))
        XCTAssertEqual(stale.move, .stay)
        let seek = try await tick(session.jams(following: page))
        XCTAssertEqual(seek.move, .seek(5100))
        let skip = try await tick(session.jams(following: page))
        XCTAssertEqual(skip.page.jam?.upcoming.first?.id, 4)
        guard case .start = skip.move else { return XCTFail() }
        do { _ = try await tick(session.jams(following: page), song: 4); XCTFail("Played after another player took over") }
        catch JamError.changed {}
        try await host.release(session)
        let writes = try calls.filter { $0.httpMethod == "PUT" }.map { call -> [String: Any] in
            XCTAssertEqual(call.url?.path, "/dn/api/v3/jam/playing")
            return try XCTUnwrap(JSONSerialization.jsonObject(with: XCTUnwrap(call.httpBody)) as? [String: Any])
        }
        XCTAssertEqual(writes.compactMap { $0["take"] as? Bool }, [true, false, false])
        XCTAssertEqual(writes.compactMap { $0["song_id"] as? Int }, [2, 2, 4])
        XCTAssertEqual(writes[1]["position_ms"] as? Int, 5100)
        XCTAssertEqual(writes[2]["answered_at_ms"] as? Int, 9900)
    }

    func testHostRefusesStaleStartAndNeverReclaimsOnFailedReadback() async throws {
        let client = try fixture(playing("web", 1), me, playing("web", 2), "{}", playing("other", 3))
        let session = DroppedNeedle.LibrarySession(client: client, token: "beta", device: "TV")
        let first = try await session.jams()
        let page = try XCTUnwrap(first)
        let current = try await session.jams(following: page)
        let latest = try XCTUnwrap(current)
        for visit in [JamHost(page), JamHost(latest)] {
            do {
                _ = try await visit.update(session, current: latest, song: nil, position: 0,
                                           paused: false, ended: false, sounding: false, command: .check)
                XCTFail()
            } catch JamError.changed {}
        }
        XCTAssertEqual(calls.filter { $0.httpMethod == "PUT" }.count, 1)
    }

    func testHostChangesOnePermissionAndDeclinesByOccurrence() async throws {
        let host = active.replacingOccurrences(of: #""host":false"#, with: #""host":true"#)
        let client = try fixture(host, me, host, me, "{}", host, me, host, me, "{}", host, me)
        let session = DroppedNeedle.LibrarySession(client: client, token: "beta", device: "TV")
        let initial = try await session.jams()
        let page = try await session.changeJam(XCTUnwrap(initial), .allowSteering(false))
        XCTAssertEqual(calls[4].httpMethod, "PATCH")
        XCTAssertEqual(try JSONDecoder().decode([String: Bool].self, from: XCTUnwrap(calls[4].httpBody)), ["members_steer": false])
        _ = try await session.changeJam(page, .decline(5))
        XCTAssertEqual(calls[9].httpMethod, "DELETE")
        XCTAssertEqual(calls[9].url?.path, "/dn/api/v3/jam/songs")
        XCTAssertEqual(try JSONDecoder().decode([String: [Int]].self, from: XCTUnwrap(calls[9].httpBody)), ["song_ids": [5]])
    }

    private var advanced: String { active.replacingOccurrences(of: #""revision":3"#, with: #""revision":4"#) }
    private func receipt(_ command: String, offset: Int? = nil) -> String {
        let spot = offset.map { #","position_ms":\#($0)"# } ?? ""
        return #"{"id":"r1","revision":4,"playing":{"song_id":2,"player":"web","asked":{"song_id":2,"does":"\#(command)","at_ms":10001\#(spot)}}}"#
    }

    private func steering(_ now: Int = 10000, length: Int = 60) -> String {
        playing("web", 3).replacingOccurrences(of: #""host":true"#, with: #""host":false"#)
            .replacingOccurrences(of: #""now_ms":10000"#, with: #""now_ms":\#(now)"#)
            .replacingOccurrences(of: #""title":"Sound""#, with: #""title":"Sound","duration_seconds":\#(length)"#)
    }

    func testSeekUsesRefreshedHostTimeAndChecksReceipt() async throws {
        let client = try fixture(steering(), me, steering(12000), me, receipt("seek", offset: 18000), advanced)
        let session = DroppedNeedle.LibrarySession(client: client, token: "beta", device: "TV")
        let initial = try await session.jams()
        let page = try XCTUnwrap(initial)
        XCTAssertEqual(page.jam?.seekTarget(forward: false), 0)
        XCTAssertEqual(page.jam?.seekTarget(forward: true), 16000)
        _ = try await session.changeJam(page, .seek(forward: true))
        let post = try XCTUnwrap(calls.first { $0.httpMethod == "POST" })
        XCTAssertEqual(post.url?.path, "/dn/api/v3/jam/playing/ask")
        let body = try XCTUnwrap(JSONSerialization.jsonObject(with: XCTUnwrap(post.httpBody)) as? [String: Any])
        XCTAssertEqual(body["position_ms"] as? Int, 18000)
        XCTAssertEqual(body["does"] as? String, "seek")
        XCTAssertEqual(body["song_id"] as? Int, 2)
    }

    func testBlockedSeekAndChangedOccurrenceNeverWrite() async throws {
        for doc in [steering(length: 16), playing("web", 3, ask: "seek"), steering().replacingOccurrences(of: "web", with: "app:other"),
                    playing("web", 3, running: false)] {
            calls.removeAll()
            let client = try fixture(doc, me, doc, me)
            let session = DroppedNeedle.LibrarySession(client: client, token: "beta", device: "TV")
            let initial = try await session.jams()
            let page = try XCTUnwrap(initial)
            XCTAssertNil(page.jam?.seekTarget(forward: true))
            do { _ = try await session.changeJam(page, .seek(forward: true)); XCTFail() } catch JamError.changed {}
            XCTAssertTrue(calls.allSatisfy { $0.httpMethod == "GET" })
        }
        calls.removeAll()
        let client = try fixture(steering(), me, steering().replacingOccurrences(of: #""song_id":2"#, with: #""song_id":4"#), me)
        let session = DroppedNeedle.LibrarySession(client: client, token: "beta", device: "TV")
        let initial = try await session.jams()
        let page = try XCTUnwrap(initial)
        do { _ = try await session.changeJam(page, .skip(forward: true)); XCTFail() } catch JamError.changed {}
        XCTAssertTrue(calls.allSatisfy { $0.httpMethod == "GET" })
    }

    func testCompetingRequestWithSuccessStatusIsNotOurAnswer() async throws {
        let client = try fixture(steering(), me, steering(), me, receipt("seek", offset: 2300))
        let session = DroppedNeedle.LibrarySession(client: client, token: "beta", device: "TV")
        let initial = try await session.jams()
        let page = try XCTUnwrap(initial)
        do { _ = try await session.changeJam(page, .seek(forward: false)); XCTFail() } catch JamError.changed {}
        XCTAssertEqual(calls.filter { $0.httpMethod == "POST" }.count, 1)
    }

    func testJoinReadBackAndSteeringByOccurrence() async throws {
        let client = try fixture(invite, invite, "{}", active, me, active, me, receipt("next"), advanced)
        let session = DroppedNeedle.LibrarySession(client: client, token: "beta", device: "TV")
        let initial = try await session.jams()
        let page = try XCTUnwrap(initial)
        let next = try await session.changeJam(page, .answer(page.invites[0], join: true))
        XCTAssertEqual(calls[2].url?.path, "/dn/api/v3/jam/invites/r1")
        let jam = try XCTUnwrap(next.jam)
        XCTAssertEqual(jam.upcoming.map { $0.track?.id }, ["a",nil,"a"])
        XCTAssertEqual(jam.waiting.first?.id, 5)
        XCTAssertTrue(jam.canSteer)
        _ = try await session.changeJam(next, .skip(forward: true))
        XCTAssertEqual(calls[7].url?.path, "/dn/api/v3/jam/playing/ask")
        let body = try XCTUnwrap(JSONSerialization.jsonObject(with: XCTUnwrap(calls[7].httpBody)) as? [String: Any])
        XCTAssertEqual(body["song_id"] as? Int, 2)
        XCTAssertEqual(body["does"] as? String, "next")
        XCTAssertTrue(calls.allSatisfy { $0.value(forHTTPHeaderField: "Authorization") == "Bearer beta" })
    }

    func testUnavailableStaleAndForeignAttempts() async throws {
        let app = active.replacingOccurrences(of: "web", with: "app:123")
        let changed = active.replacingOccurrences(of: #""revision":3"#, with: #""revision":4"#)
        let client = try fixture("missing", app, me, app, me, changed, me)
        let session = DroppedNeedle.LibrarySession(client: client, token: "beta", device: "TV")
        let legacy = try await session.jams()
        XCTAssertNil(legacy)
        let initial = try await session.jams()
        let page = try XCTUnwrap(initial)
        XCTAssertFalse(try XCTUnwrap(page.jam).canSteer)
        do { _ = try await session.changeJam(page, .skip(forward: true)); XCTFail() } catch JamError.changed {}
        do { _ = try await session.changeJam(page, .leave); XCTFail() } catch JamError.changed {}
        let other = DroppedNeedle.LibrarySession(client: client, token: "other", device: "Phone")
        do { _ = try await other.changeJam(page, .leave); XCTFail() } catch JamError.changed {}
        XCTAssertTrue(calls.allSatisfy { $0.httpMethod == "GET" })
    }

    func testPlaylistJamReviewDoesNotResolveOrMutateAndRetainsDuplicates() async throws {
        let row = #"{"source_type":"local","track_source_id":"a","track_name":"Repeat"}"#
        let missing = #"{"source_type":"","album_id":"unmatched"}"#
        let entries = [missing] + Array(repeating: row, count: 501)
        let document = #"{"id":"mix","is_owner":true,"tracks":[\#(entries.joined(separator: ","))]}"#
        let session = DroppedNeedle.LibrarySession(client: try fixture(document), token: "test", device: "Phone")
        let source = try await session.jamSource(Pin(.playlist, "mix", "My mix"))
        XCTAssertEqual(source.name, "My mix")
        XCTAssertEqual(source.unavailable, 1)
        XCTAssertTrue(source.truncated)
        XCTAssertEqual(source.count, 500)
        XCTAssertEqual(source.queue.tracks.map(\.id), Array(repeating: "a", count: 500))
        XCTAssertEqual(source.queue.offsetMs, 0)
        XCTAssertEqual(calls.map(\.httpMethod), ["GET"])
        XCTAssertEqual(calls.first?.url?.path, "/dn/api/v3/playlists/mix")
    }

    func testSmartJamReadsPagesAndRejectsUnavailableOrReplacedSource() async throws {
        let other = song.replacingOccurrences(of: #""a""#, with: #""c""#)
        let client = try fixture(#"{"items":[\#(song)],"next_cursor":"more"}"#,
                                 #"{"items":[\#(other)]}"#,
                                 #"{"id":"mix","tracks":[{"source_type":""}]}"#,
                                 #"{"id":"other","tracks":[]}"#,
                                 #"{"id":"mix","is_redacted":true,"tracks":[]}"#)
        let session = DroppedNeedle.LibrarySession(client: client, token: "test", device: "Phone")
        let source = try await session.jamSource(Pin(.smart, "smart", "Favorites"))
        XCTAssertEqual(source.queue.tracks.map(\.id), ["a", "c"])
        XCTAssertFalse(source.truncated)
        XCTAssertEqual(calls.first?.url?.path, "/dn/api/v3/smart-playlists/smart/tracks")
        let pin = Pin(.playlist, "mix", "My mix")
        do { _ = try await session.jamSource(pin); XCTFail() } catch JamSourceError.empty {}
        for _ in 0..<2 {
            do { _ = try await session.jamSource(pin); XCTFail() } catch DNError.invalidResponse {}
        }
        XCTAssertTrue(calls.allSatisfy { $0.httpMethod == "GET" })
    }

    func testJamQueueRequiresCompleteValidSnapshotAndFreshMembership() async throws {
        let item = Track(id: "a", title: "A", artistName: "Band", albumId: "b", albumTitle: "Set")
        func queue(_ count: Int, _ index: Int, time: Int64 = 400) -> QueueSnapshot {
            QueueSnapshot(tracks: Array(repeating: item, count: count), index: index, offsetMs: time, repeatMode: 0, next: nil)
        }
        XCTAssertNil(JamStart(name: "Big", queue: queue(501, 500)))
        XCTAssertNil(JamStart(name: "Empty", queue: queue(0, 0)))
        XCTAssertNil(JamStart(name: "Partial", queue: QueueSnapshot(tracks: [item], index: 0,
            offsetMs: 0, repeatMode: 0, next: nil, windowStart: 10)))
        let draft = try XCTUnwrap(JamStart(name: "Evening", queue: queue(4, 1)))
        XCTAssertEqual(draft.count, 3)
        XCTAssertTrue(draft.matches(queue(4, 1, time: 820)))
        XCTAssertFalse(draft.matches(queue(4, 2)))
        let session = DroppedNeedle.LibrarySession(client: try fixture(invite, active, me), token: "test", device: "Phone")
        let initial = try await session.jams()
        do { _ = try await session.changeJam(XCTUnwrap(initial), .start(draft.queue)); XCTFail() } catch JamError.changed {}
        XCTAssertTrue(calls.allSatisfy { $0.httpMethod == "GET" })
    }

    func testJamPreviewUsesCurrentSongArtworkAndDetectsChangedOrder() throws {
        let recent = Track(id: "a", title: "Past", artistName: "Past artist", albumId: "old", albumTitle: "A")
        let current = Track(id: "b", title: "Now", artistName: "Band", albumId: "new", albumTitle: "B")
        func snapshot(_ tracks: [Track]) -> QueueSnapshot {
            QueueSnapshot(tracks: tracks, index: 1, offsetMs: 92000, repeatMode: 0, next: nil)
        }
        let source = try XCTUnwrap(JamStart(name: "Evening", queue: snapshot([recent, current, current, recent])))
        XCTAssertEqual(source.first.title, "Now")
        XCTAssertEqual(source.first.artistName, "Band")
        XCTAssertEqual(source.first.artworkKey, "album:new")
        XCTAssertEqual(source.count, 3)
        XCTAssertEqual(source.queue.offsetMs, 92000)
        XCTAssertFalse(source.matches(snapshot([recent, current, recent, current])))
    }

    func testStartUsesOnlyCurrentAndFollowingSongsPaused() async throws {
        let client = try fixture(invite, invite, "{}", active, me)
        let session = DroppedNeedle.LibrarySession(client: client, token: "beta", device: "TV")
        let rows = ["x","a","a"].map { Track(id: $0, title: "Song", artistName: "Band", albumId: "b", albumTitle: "Set") }
        let queue = QueueSnapshot(tracks: rows, index: 1, offsetMs: 901, repeatMode: 0, next: nil)
        let initial = try await session.jams()
        _ = try await session.changeJam(XCTUnwrap(initial), .start(queue))
        let body = try XCTUnwrap(JSONSerialization.jsonObject(with: XCTUnwrap(calls[2].httpBody)) as? [String: Any])
        XCTAssertEqual(body["track_ids"] as? [String], ["a","a"])
        XCTAssertEqual(body["position_ms"] as? Int, 901)
        XCTAssertEqual(body["is_playing"] as? Bool, false)
    }

    func testScanServerAndReviewOnlyTheSignedInServer() async throws {
        XCTAssertEqual(ServerQR.address("https://music.example:9443/dn/"), "https://music.example:9443/dn")
        for value in ["http://dn.example", "https://user:pw@dn.example", server + "?token=x",
                      server + "#session", server + "/connect/device", server + "/%2e%2e",
                      server + "/../other", "https://dn.example:65536", server + "\n", "OTOHARI1:foo"] {
            XCTAssertNil(ServerQR.address(value), value)
        }
        let reply = #"{"request_id":"one","user_code":"ABC-234","client_name":"OtoHari","device_name":"TV","replaces_existing":true,"at_limit":false}"#
        let client = try fixture(reply, "logout", "guest-forbidden", reply.replacingOccurrences(of: "ABC", with: "DEF"))
        let session = DroppedNeedle.LibrarySession(client: client, token: "beta", device: "Phone")
        let qr = server + "/connect/device#code=ABC-234"
        XCTAssertNil(ServerQR.address(qr))
        for bad in [qr + "&go=elsewhere", qr + "\n", qr.replacingOccurrences(of: "/dn", with: ""),
                    qr.replacingOccurrences(of: "music.example", with: "other.example")] {
            do { _ = try await session.reviewDevice(bad); XCTFail() } catch DNError.invalidResponse {}
        }
        XCTAssertTrue(calls.isEmpty)
        let result = try await session.reviewDevice(qr)
        let review = try XCTUnwrap(result)
        XCTAssertEqual(calls.first?.value(forHTTPHeaderField: "Authorization"), "Bearer beta")
        XCTAssertEqual(calls.first?.url?.absoluteString, server + "/api/v3/auth/app-connect/device/request")
        XCTAssertEqual(review.name, "TV")
        XCTAssertTrue(review.replaces)
        XCTAssertEqual(calls.count, 1)
        let other = DroppedNeedle.LibrarySession(client: client, token: "other", device: "Phone")
        do { try await other.decideDevice(review, approve: true); XCTFail() } catch DNError.denied {}
        try await session.decideDevice(review, approve: true)
        XCTAssertEqual(calls.map { $0.url?.lastPathComponent }, ["request", "decision"])
        XCTAssertTrue(calls.allSatisfy { $0.httpMethod == "POST" && $0.url?.fragment == nil })
        let body = try JSONSerialization.jsonObject(with: XCTUnwrap(calls.last?.httpBody)) as? [String: Any]
        XCTAssertEqual(body?["request_id"] as? String, "one")
        XCTAssertEqual(body?["approved"] as? Bool, true)
        let browser = try await session.reviewDevice(qr)
        XCTAssertNil(browser)
        do { _ = try await session.reviewDevice(qr); XCTFail() } catch DNError.invalidResponse {}
    }

    func testDeviceReviewRetryRequiresANewScan() async throws {
        let response = #"{"request_id":"one","user_code":"ABC-234","client_name":"TV","replaces_existing":false,"at_limit":false}"#
        let client = try fixture("throttle", response, "conflict")
        let session = DroppedNeedle.LibrarySession(client: client, token: "beta", device: "Phone")
        let qr = server + "/connect/device#code=ABC234"
        do { _ = try await session.reviewDevice(qr); XCTFail() } catch DeviceConsentError.throttled {}
        XCTAssertEqual(calls.count, 1)
        let result = try await session.reviewDevice(qr)
        let review = try XCTUnwrap(result)
        do { try await session.decideDevice(review, approve: true); XCTFail() } catch DeviceConsentError.changed {}
        XCTAssertEqual(calls.count, 3)
    }

    func testDeviceLimitAllowsOnlyDeny() async throws {
        let client = try fixture(#"{"request_id":"one","user_code":"ABC-234","client_name":"TV","replaces_existing":false,"at_limit":true}"#, "logout")
        let session = DroppedNeedle.LibrarySession(client: client, token: "beta", device: "Phone")
        let result = try await session.reviewDevice(server + "/connect/device#code=ABC234")
        let review = try XCTUnwrap(result)
        do { try await session.decideDevice(review, approve: true); XCTFail() } catch DNError.denied {}
        try await session.decideDevice(review, approve: false)
        let body = try JSONSerialization.jsonObject(with: XCTUnwrap(calls.last?.httpBody)) as? [String: Any]
        XCTAssertEqual(body?["approved"] as? Bool, false)
    }

    func testDeviceApprovalIsPublicAndBasePathBound() async throws {
        let client = try fixture(#"{"device_authorization":false}"#, providers, "{}", providers, "{}", "{}")
        let session = DroppedNeedle.LibrarySession(client: client, token: "beta", device: "Phone")
        let url = try await session.deviceApprovalPage()
        XCTAssertEqual(url?.absoluteString, server + "/connect/device")
        XCTAssertEqual(calls.map { $0.url?.query }, ["client_id=otohari-tv","client_id=otohari"])
        let withoutTV = try await session.deviceApprovalPage()
        XCTAssertEqual(withoutTV, url)
        let legacy = try await session.deviceApprovalPage()
        XCTAssertNil(legacy)
        XCTAssertEqual(calls.count, 6)
        XCTAssertTrue(calls.allSatisfy { $0.value(forHTTPHeaderField: "Authorization") == nil })
    }

    func testServerPlaysAreAdminOnlyAndZeroIsDifferentFromUnavailable() async throws {
        let admin = #"{"role":"admin"}"#
        let song = Track(id: "id_1", title: "Song", artistName: "Band", albumId: "a", albumTitle: "Album")
        let client = try fixture(me, admin, "missing", admin, #"{"tracks":{}}"#, admin, #"{"tracks":{"id_1":7}}"#)
        let session = DroppedNeedle.LibrarySession(client: client, token: "test", device: "Phone")
        var counts = [Int64?]()
        for _ in 0..<4 { counts.append(try await session.serverPlays(song)) }
        XCTAssertEqual(counts, [nil, nil, 0, 7])
        XCTAssertEqual(calls.filter { $0.httpMethod == "POST" && $0.url?.path == "/dn/api/v3/library/play-totals" }.count, 3)
    }

    func testPrivateProfileStaysLocalAndInvitationsUseOnlyTheDirectory() async throws {
        let privateHost = hostPage.replacingOccurrences(of: #""id":11,"name":"Alex""#, with: #""id":11,"name":"No display name""#)
            .replacingOccurrences(of: #""id":12,"#, with: #""id":12,"user_id":"pending","#)
            .replacingOccurrences(of: #""state":"waiting""#, with: #""state":"invited""#)
        let profile = #"{"id":"self","display_name":"Sam","email":"hidden@example.test","avatar_url":"https://elsewhere.invalid/picture?v=4"}"#
        let names = #"{"users":[{"id":"pending","display_name":"Alex"},{"id":"family","display_name":"Alex"}]}"#
        let client = try fixture(privateHost, profile, privateHost, "image", names)
        let session = DroppedNeedle.LibrarySession(client: client, token: "test", device: "Phone")
        let initial = try await session.jams()
        let refreshed = try await session.jams(following: initial)
        let page = try XCTUnwrap(refreshed)
        let mine = try XCTUnwrap(page.myProfile)
        XCTAssertNil(mine.value(.email))
        let people = try XCTUnwrap(page.jam).participants
        XCTAssertEqual(people.first?.name, "No display name")
        XCTAssertEqual(people.first?.label(profile: mine), "Sam (you)")
        XCTAssertEqual(people.first?.label(profile: nil), "You")
        XCTAssertEqual(people.last?.label(profile: mine), "Alex")
        let photo = try await session.profilePhoto(mine)
        XCTAssertEqual(photo, Data("image".utf8))
        XCTAssertEqual(calls[3].url?.path, "/dn/api/v3/users/self/avatar")
        XCTAssertEqual(calls[3].url?.query, "v=4")
        XCTAssertEqual(calls[3].url?.host, calls[0].url?.host)
        let peopleToInvite = try await session.jamListeners(page)
        XCTAssertEqual(peopleToInvite.map(\.id), ["family"])
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/users/directory")
        XCTAssertEqual(calls.count, 5)
    }

    func testHostApprovalAndInvitingByListenerId() async throws {
        let host = active.replacingOccurrences(of: #""host":false"#, with: #""host":true"#)
        let people = #"{"users":[{"id":"self","display_name":"Host"},{"id":"guest","display_name":"Listener"}]}"#
        let client = try fixture(host, me, people, host, me, "{}", host, me, host, me, "{}", host, me)
        let session = DroppedNeedle.LibrarySession(client: client, token: "test", device: "Phone")
        let initial = try await session.jams()
        let page = try XCTUnwrap(initial)
        let results = try await session.jamListeners(page)
        XCTAssertEqual(results.map(\.id), ["guest"])
        let updated = try await session.changeJam(page, .invite(XCTUnwrap(results.first)))
        _ = try await session.changeJam(updated, .approve(5))
        XCTAssertEqual(calls[5].url?.path, "/dn/api/v3/jam/invites")
        XCTAssertEqual(calls[10].url?.path, "/dn/api/v3/jam/songs/place")
        let body = try XCTUnwrap(JSONSerialization.jsonObject(with: XCTUnwrap(calls[10].httpBody)) as? [String: Any])
        XCTAssertEqual(body["song_ids"] as? [Int], [5])
    }
}

