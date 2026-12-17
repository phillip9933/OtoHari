import Foundation
import XCTest
@testable import OtoHariPlayback

final class LiveReportsTests: XCTestCase {
    func testOverloadedReportsKeepInflightStopAndNewestListenTogether() throws {
        var reports = LiveReports()
        var history = PlaybackHistory()
        var ids: [UUID] = []
        for index in 0...32 {
            let id = UUID()
            ids.append(id)
            let end: Int64 = index == 15 ? 10 : 10000
            for event in history.observe(id, id: "repeated", position: 0, length: 10000,
                                         playing: true, now: 0) { reports.append(event) }
            if index == 0 { XCTAssertEqual(reports.next()?.operation, "start") }
            for event in history.finish(id, position: end, length: 10000, now: end) { reports.append(event) }
        }
        let first = try XCTUnwrap(reports.next())
        XCTAssertEqual(first.occurrence, ids[0])
        XCTAssertEqual(first.operation, "stop")
        for index in 1...32 where index != 15 {
            for operation in ["start", "stop"] {
                let event = try XCTUnwrap(reports.next())
                XCTAssertEqual(event.occurrence, ids[index])
                XCTAssertEqual(event.operation, operation)
            }
        }
        XCTAssertTrue(reports.isEmpty)
    }

    func testHeartbeatsDuringAStallKeepTheLatestPositionAndStop() throws {
        var events = LiveReports()
        var history = PlaybackHistory()
        let id = UUID()
        for n in 0...70 {
            let ms = Int64(n) * 5000
            for event in history.observe(id, id: "track", position: ms, length: 350000, playing: true,
                                         now: ms, heartbeat: true) { events.append(event) }
        }
        for event in history.finish(id, position: 350000, length: 350000, now: 350000) { events.append(event) }
        XCTAssertEqual(events.next()?.operation, "start")
        XCTAssertEqual(events.next()?.position, 350000)
        let stop = try XCTUnwrap(events.next())
        XCTAssertEqual(stop.operation, "stop")
        XCTAssertEqual(stop.ignoreScrobble, false)
        XCTAssertTrue(events.isEmpty)
    }
}
