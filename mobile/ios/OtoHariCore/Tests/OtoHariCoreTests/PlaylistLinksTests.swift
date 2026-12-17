import XCTest
@testable import OtoHariCore

final class PlaylistLinksTests: XCTestCase {
    func testRememberedShortcutsAreScopedAndRevalidated() throws {
        var links = PlaylistLinks(owner: "user", data: nil)
        for kind in [Pin.Kind.playlist, .smart, .localSmart] {
            let pin = Pin(kind, "id", "List", "private")
            links.update(pin, remove: false)
            let token = try XCTUnwrap(links.entries.first?.token)
            let data = try links.encode()
            XCTAssertNil(PlaylistLinks(owner: "someone else", data: data).resolve(token))
            XCTAssertNil(PlaylistLinks(owner: "user", data: Data()).resolve(token))
            XCTAssertEqual(PlaylistLinks(owner: "user", data: data).resolve(token), Pin(kind, "id", "List"))
            links.update(Pin(kind, "id", "Renamed"), remove: false)
            XCTAssertEqual(links.resolve(token)?.title, "Renamed")
            links.update(pin, remove: true)
            XCTAssertNil(links.resolve(token))
        }
    }

    func testShortcutExpiresEvenWhenTargetWasNotMounted() throws {
        var links = PlaylistLinks(owner: "listener", data: nil)
        let pin = Pin(.playlist, "music", "Music")
        links.update(pin, remove: false)
        let now = ContinuousClock.now
        let action = PlaylistShortcut(try XCTUnwrap(links.entries.first?.token), now: now)
        XCTAssertEqual(action.resolve(in: links, now: now.advanced(by: .seconds(29))), pin)
        XCTAssertNil(action.resolve(in: links, now: now.advanced(by: .seconds(30))))
        links.update(pin, remove: true)
        XCTAssertNil(action.resolve(in: links, now: now))
    }

    func testOnlyFourMostRecentValidPlaylistPins() {
        var links = PlaylistLinks(owner: "user", data: nil)
        for i in 0...5 { links.update(Pin(.smart, String(i), "List"), remove: false) }
        links.update(Pin(.artist, "a", "Artist"), remove: false)
        for key in [" ", ".", "..", "a/b", "%2f", "line\n", String(repeating: "x", count: 321)] {
            links.update(Pin(.playlist, key, "List"), remove: false)
        }
        XCTAssertEqual(links.entries.map { $0.pin.key }, ["5", "4", "3", "2"])
    }
}
