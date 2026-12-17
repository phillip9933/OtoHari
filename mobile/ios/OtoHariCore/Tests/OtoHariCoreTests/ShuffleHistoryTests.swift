import XCTest
@testable import OtoHariPlayback
@testable import OtoHariCore

final class ShuffleHistoryTests: XCTestCase {
    private func song(_ id: String) -> Track {
        Track(id: id, title: "", artistName: "", albumId: "", albumTitle: "")
    }

    func testLastAudibleOrderAcrossLaunchesAndAccounts() throws {
        let suite = UUID().uuidString
        let store = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { store.removePersistentDomain(forName: suite) }
        func open(_ name: String = "a") -> ShuffleHistory {
            #if canImport(CryptoKit)
            let history = ShuffleHistory()
            #else
            // Portable tests only. Use a unique fixed-size fixture key for these short arrays.
            let history = ShuffleHistory { ids in
                ids.joined(separator: "|").utf8.map { String(format: "%02x", $0) }.joined()
                    .padding(toLength: 64, withPad: "0", startingAt: 0)
            }
            #endif
            history.connect(name, prefs: store)
            return history
        }
        let songs = [song("a"), song("b")]
        XCTAssertEqual(open().draw(songs, server: true), [0, 1])
        XCTAssertEqual(open("b").draw(songs, server: true), [0, 1])
        XCTAssertEqual(open().draw(songs), [1, 0])
        XCTAssertEqual(open().draw(Array(songs.reversed()), server: true), [1, 0])
        let duplicates = [song("a"), song("a"), song("b")]
        var previous = [String]()
        let history = open()
        for _ in 0..<20 {
            let plan = history.draw(duplicates)
            XCTAssertEqual(plan.sorted(), [0, 1, 2])
            let audible = plan.map { duplicates[$0].id }
            XCTAssertNotEqual(previous, audible)
            previous = audible
        }
        XCTAssertEqual(history.draw([song("a"), song("a")]).sorted(), [0, 1])
        for i in 0..<140 { _ = history.draw([song(String(i)), song("x")]) }
        XCTAssertEqual(store.stringArray(forKey: "a.shuffle")?.count, 128)
    }

    func testShuffleOnlyEligibleUpcomingPositions() throws {
        let tracks = ["x", "c", "d", "e"].map(song)
        let history = ShuffleHistory { $0.joined().padding(toLength: 64, withPad: "0", startingAt: 0) }
        var order = UpcomingOrder(count: 3)
        order.insert(at: 1, count: 1, playNext: true)
        let plan = order.toggle(0, draw: { history.draw(tracks, positions: $0, upcoming: true) })
        XCTAssertEqual(plan, [0, 1, 3, 2])
        XCTAssertEqual(order.toggle(0), [0, 1, 3, 2])
        XCTAssertNil(order.toggle(0, draw: { _ in [2, 2] }))
    }
}
