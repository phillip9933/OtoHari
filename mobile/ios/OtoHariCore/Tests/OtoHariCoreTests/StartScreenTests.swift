import XCTest
@testable import OtoHariCore

final class StartScreenTests: XCTestCase {
    func testAutomaticKeepsHomeAndPlayerNeedsAnActualSong() {
        for local in [false, true] {
            for song in [false, true] {
                XCTAssertEqual(StartScreen.automatic.resolve(offlineLibrary: local, hasSong: song), .home)
                XCTAssertEqual(StartScreen.automatic.resolve(offlineLibrary: local, hasSong: song, television: true), local ? .library : .home)
                XCTAssertEqual(StartScreen.player.resolve(offlineLibrary: local, hasSong: song), song ? .player : .library)
                for page in [StartScreen.home, .library, .discover] {
                    XCTAssertEqual(page.resolve(offlineLibrary: local, hasSong: song), page)
                }
            }
        }
    }
}
