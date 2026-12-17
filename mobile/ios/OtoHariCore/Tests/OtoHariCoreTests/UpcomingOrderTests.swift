import XCTest
@testable import OtoHariCore

final class UpcomingOrderTests: XCTestCase {
    func testWholeQueueEditsFollowEveryOccurrenceAcrossThePlayingRow() throws {
        let song = Track(id: "duplicate", title: "Song", artistName: "", albumId: "", albumTitle: "")
        for size in 1...7 {
            let songs = Array(repeating: song, count: size)
            let order = UpcomingOrder(count: size)
            let token = UUID()
            for current in songs.indices {
                for from in songs.indices {
                    let edit = try XCTUnwrap(UpcomingEdit(from, current: current, occurrence: token, queue: songs,
                                                         order: order, windowStart: 120, wholeQueue: true))
                    XCTAssertEqual(edit.moves.first, 121)
                    XCTAssertEqual(edit.up, from > 0 ? from - 1 : nil)
                    XCTAssertFalse(edit.matches(now: current, token: token, songs: songs, latest: order, windowStart: 121))
                    let cut = try XCTUnwrap(edit.change(to: nil))
                    XCTAssertEqual(cut.queue.count, size - 1)
                    XCTAssertNil(edit.relocated(from, to: nil))
                    XCTAssertEqual(cut.replaceCurrent, current == from)
                    var indices = Array(songs.indices)
                    indices.remove(at: from)
                    let expected = current == from ? min(current, size - 2) : indices.firstIndex(of: current)
                    XCTAssertEqual(cut.index, size == 1 ? nil : expected)
                    for to in songs.indices {
                        if to == from { XCTAssertNil(edit.change(to: to)); continue }
                        let move = try XCTUnwrap(edit.change(to: to))
                        var plan = indices
                        plan.insert(from, at: to)
                        XCTAssertEqual(move.index, plan.firstIndex(of: current))
                        for prepared in songs.indices {
                            XCTAssertEqual(edit.relocated(prepared, to: to), plan.firstIndex(of: prepared))
                        }
                        XCTAssertFalse(move.replaceCurrent)
                        if from <= current || to <= current { XCTAssertNil(edit.change(to: to, prioritize: true)) }
                    }
                }
            }
        }
    }

    func testFullQueueMovesConsumePicksOnlyWhenTheyPassTheActiveSong() throws {
        let songs = (0..<5).map { Track(id: String($0), title: "Song", artistName: "", albumId: "", albumTitle: "") }
        var order = UpcomingOrder(count: 3)
        order.insert(at: 2, count: 2, playNext: true)
        func edit(_ row: Int, full: Bool = true) throws -> UpcomingEdit {
            try XCTUnwrap(UpcomingEdit(row, current: 1, occurrence: UUID(), queue: songs, order: order, wholeQueue: full))
        }
        let earlier = try XCTUnwrap(edit(2).change(to: 0))
        XCTAssertFalse(earlier.order.picked(0))
        XCTAssertTrue(earlier.order.picked(3))
        let cut = try XCTUnwrap(edit(1).change(to: nil))
        XCTAssertEqual(cut.index, 1)
        XCTAssertFalse(cut.order.picked(1))
        XCTAssertTrue(cut.order.picked(2))
        XCTAssertNil(try edit(3, full: false).change(to: 0))
    }

    func testHeadingsMarkOnlyBoundariesAfterThePlayingOccurrence() {
        var order = UpcomingOrder(count: 4)
        order.insert(at: 1, count: 2, playNext: true)
        order.insert(at: 5, count: 1, playNext: true)
        XCTAssertEqual((0...6).map { order.heading($0, current: 0) }, [nil, .picks, nil, .original, nil, .picks, .original])
        XCTAssertEqual(order.heading(2, current: 1), .picks)
        XCTAssertNil(order.heading(3, current: 2))
        XCTAssertNil(order.heading(1, current: 2))
        XCTAssertNil(order.heading(7, current: 0))
        XCTAssertNil(order.heading(1, current: -1))
    }

    func testBrowserPickFollowsPlaybackButNeverReplacesOrDetaches() {
        var order = UpcomingOrder(count: 4)
        order.insert(at: 2, count: 1, playNext: true)
        let original = UUID()
        func slot(_ placement: QueuePlacement, id: UUID? = nil, size: Int = 5, current: Int = 1, radio: Bool = false) -> Int? {
            order.pickPosition(origin: original, queueID: id ?? original, size: size,
                               current: current, streamingRadio: radio, placement: placement)
        }
        XCTAssertEqual(slot(.next), 2)
        XCTAssertEqual(slot(.upNext), 3)
        XCTAssertEqual(slot(.end), 5)
        XCTAssertEqual(slot(.next, current: 3), 4)
        XCTAssertNil(slot(.next, id: UUID()))
        XCTAssertNil(slot(.end, radio: true))
        XCTAssertNil(slot(.upNext, size: 4))
        XCTAssertNil(slot(.next, current: -1))
    }

    func testDragRequiresOneOccurrenceFromTheCurrentList() throws {
        let revision = UUID()
        let drag = RowDrag(scope: revision, index: 3)
        let payload = try JSONEncoder().encode(drag)
        let copy = try JSONDecoder().decode(RowDrag.self, from: payload)
        let editable = 2..<5
        XCTAssertEqual(RowDrag.source([copy], scope: revision, target: 2, editable: editable), 3)
        XCTAssertEqual(RowDrag.source([copy], scope: revision, target: 4, editable: editable), 3)
        for target in [-1, 0, 1, 3, 5, 6] {
            XCTAssertNil(RowDrag.source([copy], scope: revision, target: target, editable: editable))
        }
        XCTAssertNil(RowDrag.source([copy], scope: UUID(), target: 4, editable: editable))
        XCTAssertNil(RowDrag.source([copy], scope: revision, target: 4, editable: 4..<5))
        XCTAssertNil(RowDrag.source([copy, copy], scope: revision, target: 4, editable: editable))
        XCTAssertNil(RowDrag.source([], scope: revision, target: 4, editable: editable))
    }

    func testRemoteMoveDraftBoundsAndNeighborsKeepThePlayingPrefix() {
        let range = MoveRange(number: 5, first: 3, last: 20)
        XCTAssertEqual(range.step("", by: -1), "4")
        XCTAssertEqual(range.step("4", by: -10), "3")
        XCTAssertEqual(range.step("3", by: 10), "13")
        XCTAssertEqual(range.step("19", by: 10), "20")
        XCTAssertEqual(range.step("bad", by: 1), "6")
        XCTAssertEqual(range.preview("3", language: .en) { "row \($0)" }, "Before · row 2")
        XCTAssertEqual(range.preview("20", language: .en) { "row \($0)" }, "After · row 19")
        for draft in ["2", "5", "21", ""] {
            XCTAssertNil(range.preview(draft, language: .en) { _ in XCTFail("Invalid preview"); return "" })
        }
    }

    func testExactMovesUseDisplayedPositionsAndNeverMoveThePlayingPrefix() throws {
        let song = Track(id: "repeat", title: "Duplicate", artistName: "", albumId: "", albumTitle: "")
        let songs = Array(repeating: song, count: 10_000)
        let choices = try XCTUnwrap(UpcomingEdit(3, current: 1, occurrence: UUID(), queue: songs,
                                                 order: UpcomingOrder(count: songs.count))).moves
        XCTAssertEqual(choices.number, 4)
        XCTAssertEqual(choices.first, 3)
        XCTAssertEqual(choices.index(" 3 "), 2)
        XCTAssertEqual(choices.index("10000"), 9999)
        for value in ["", "-1", "0", "2", "4", "12.5", "+3", "1 2", "10001", "90000000000000000000"] {
            XCTAssertNil(choices.index(value))
        }
    }

    func testRemoteEditsRejectStaleTargetsAndProtectPastRows() throws {
        let song = Track(id: "duplicate", title: "Song", artistName: "", albumId: "", albumTitle: "")
        let songs = Array(repeating: song, count: 5)
        let token = UUID()
        var order = UpcomingOrder(count: 4)
        order.insert(at: 2, count: 1, playNext: true)
        func edit(_ position: Int) -> UpcomingEdit? {
            UpcomingEdit(position, current: 1, occurrence: token, queue: songs, order: order)
        }
        XCTAssertNil(edit(0))
        XCTAssertNil(edit(1))
        XCTAssertNil(edit(5))
        let first = try XCTUnwrap(edit(2))
        XCTAssertNil(first.playNext)
        XCTAssertNil(first.afterPicks)
        XCTAssertNil(first.up)
        XCTAssertEqual(first.down, 3)
        let last = try XCTUnwrap(edit(4))
        XCTAssertEqual(last.playNext, 2)
        XCTAssertEqual(last.afterPicks, 3)
        XCTAssertEqual(last.up, 3)
        XCTAssertNil(last.down)
        XCTAssertTrue(last.matches(now: 1, token: token, songs: songs, latest: order))
        let paged = try XCTUnwrap(UpcomingEdit(4, current: 1, occurrence: token, queue: songs,
                                               order: order, windowStart: 1948))
        XCTAssertEqual(paged.moves.number, 1953)
        XCTAssertEqual(paged.moves.index("1951"), 2)
        XCTAssertTrue(paged.matches(now: 1, token: token, songs: songs, latest: order, windowStart: 1948))
        XCTAssertFalse(paged.matches(now: 1, token: token, songs: songs, latest: order, windowStart: 1950))
        XCTAssertFalse(last.matches(now: 1, token: UUID(), songs: songs, latest: order))
        XCTAssertFalse(last.matches(now: 2, token: token, songs: songs, latest: order))
        XCTAssertFalse(last.matches(now: 1, token: token, songs: Array(songs.dropLast()), latest: order))
        order.move(from: 3, to: 4)
        XCTAssertFalse(last.matches(now: 1, token: token, songs: songs, latest: order))
    }

    func testUpNextPreservesDuplicatesAndConsumedPicksStayConsumed() throws {
        var order = UpcomingOrder(count: 4)
        var songs = ["0", "1", "3", "4"]
        func put(_ id: String, _ placement: QueuePlacement) throws {
            let slot = try XCTUnwrap(order.insertion(current: 0, placement: placement))
            songs.insert(id, at: slot)
            order.insert(at: slot, count: 1, playNext: placement != .end)
        }
        try put("2", .upNext)
        try put("2", .upNext)
        try put("4", .next)
        XCTAssertEqual(songs, ["0", "4", "2", "2", "1", "3", "4"])
        let slot = try XCTUnwrap(order.destination(current: 0, from: 5))
        XCTAssertEqual(slot, 4)
        let picked = songs.remove(at: 5)
        songs.insert(picked, at: slot)
        order.move(from: 5, to: slot, prioritize: true)
        XCTAssertNil(order.destination(current: 0, from: 1))
        let plan = try XCTUnwrap(order.toggle(0))
        XCTAssertEqual(plan.filter { order.picked($0) }.map { songs[$0] }, ["4", "2", "2", "3"])
        let tracks = plan.map { Track(id: songs[$0], title: "", artistName: "", albumId: "", albumTitle: "") }
        let saved = QueueSnapshot(tracks: tracks, index: 0, offsetMs: 5000, repeatMode: 0, next: nil, order: order)
        var back = try XCTUnwrap(QueueSnapshot.decode(XCTUnwrap(saved.encoded()))?.order)
        _ = back.toggle(0)
        back.consume(through: 2)
        XCTAssertEqual(songs.indices.filter { back.picked($0) }, [3, 4])
        XCTAssertEqual(back.insertion(current: 0, placement: .upNext), 5)
        XCTAssertEqual(back.destination(current: 0, from: 1), 4)
        XCTAssertEqual(back.insertion(current: 0, placement: .next), 1)
        XCTAssertEqual(back.insertion(current: 0, placement: .end), 7)
        let offline = try XCTUnwrap(saved.downloaded(["2"])?.order)
        XCTAssertFalse(offline.picked(0))
        XCTAssertTrue(offline.picked(1))
    }

    func testPlayNextAndPagingSurviveShuffleAndReloadWithDuplicateIDs() throws {
        var order = UpcomingOrder(count: 6)
        order.insert(at: 2, count: 2, playNext: true)
        let plan = try XCTUnwrap(order.toggle(1))
        XCTAssertEqual(Array(plan.prefix(4)), [0, 1, 2, 3])
        XCTAssertNotEqual(Array(plan.dropFirst(4)), Array(4...7))
        let all = plan + order.page(4).map { $0 + 8 }
        let tracks = all.map { Track(id: "duplicate", title: String($0), artistName: "", albumId: "", albumTitle: "") }
        let state = QueueSnapshot(tracks: tracks, index: 1, offsetMs: 3800, repeatMode: 1, next: nil, order: order.snapshot)
        let saved = try XCTUnwrap(QueueSnapshot.decode(XCTUnwrap(state.encoded())))
        XCTAssertEqual(saved, state)
        var loaded = try XCTUnwrap(saved.order)
        let undo = try XCTUnwrap(loaded.toggle(1))
        XCTAssertFalse(loaded.shuffled)
        XCTAssertEqual(undo.map { saved.tracks[$0].title }, (0...11).map(String.init))
    }

    func testRestoringKeepsPlayedPrefixEditsAndRemovals() throws {
        var order = UpcomingOrder(count: 9)
        var actual = try XCTUnwrap(order.toggle(0))
        order.remove(at: 7)
        order.move(from: 6, to: 3)
        order.insert(at: 2, count: 1, playNext: true)
        actual.remove(at: 7)
        let moved = actual.remove(at: 6)
        actual.insert(moved, at: 3)
        actual.insert(20, at: 2)
        let changed = try XCTUnwrap(order.toggle(1)).map { actual[$0] }
        XCTAssertEqual(actual.prefix(3), changed.prefix(3))
        XCTAssertEqual(actual[4], changed[4])
        XCTAssertEqual(actual.sorted(), changed.sorted())
        XCTAssertEqual(actual.dropFirst(3).filter { $0 != moved }.sorted(), changed.dropFirst(3).filter { $0 != moved })
    }

    func testNoShuffleWithOnlyOneEligibleSongAndInvalidStateRejected() throws {
        var order = UpcomingOrder(count: 2)
        order.insert(at: 1, count: 1, playNext: true)
        XCTAssertNil(order.toggle(0))
        XCTAssertNil(order.toggle(-1))
        let duplicate = try JSONDecoder().decode(UpcomingOrder.self, from: Data(#"{"shuffled":true,"ranks":[1,1]}"#.utf8))
        let song = Track(id: "a", title: "", artistName: "", albumId: "", albumTitle: "")
        XCTAssertNil(QueueSnapshot(tracks: [song, song], index: 0, offsetMs: 0, repeatMode: 0, next: nil, order: duplicate).encoded())
    }

    func testOfflineSubsetRetainsRestorationRanksAndOffset() throws {
        var order = UpcomingOrder(count: 10)
        let tracks = try XCTUnwrap(order.toggle(0)).map {
            Track(id: String($0), title: "", artistName: "", albumId: "", albumTitle: "")
        }
        let state = QueueSnapshot(tracks: tracks, index: 0, offsetMs: 4400, repeatMode: 0, next: nil, order: order)
        let subset = try XCTUnwrap(state.downloaded(["0", "1", "4", "7"]))
        var saved = try XCTUnwrap(subset.order)
        let undo = try XCTUnwrap(saved.toggle(0))
        XCTAssertEqual(undo.map { subset.tracks[$0].id }, ["0", "1", "4", "7"])
        XCTAssertEqual(subset.offsetMs, 4400)
    }
}
