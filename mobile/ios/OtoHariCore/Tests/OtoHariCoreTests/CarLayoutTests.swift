import XCTest
@testable import OtoHariCore

final class CarLayoutTests: XCTestCase {
    func testDefaultLayoutMatchesLegacyFourCarRoots() {
        let roots = QuickMusic.carRoots(limit: 4, downloads: true)
        XCTAssertEqual(roots.map(\.title), ["Library", "Playlists", "Favorite songs", "Downloads"])
        XCTAssertFalse(QuickMusic.carRoots(limit: 4, downloads: false).contains { $0.title == "Downloads" })
    }

    func testRoundTripAndSanitizationEnforceBoundsAndUniqueness() throws {
        let custom = CarLayout(
            tabs: [.queue, .pinned, .playlists, .recent, .discover, .queue],
            gridBrowse: false,
            showArtwork: false,
            offlineOnly: true,
            actions: [.speed, .trackRadio, .speed]
        )
        let data = try custom.encode()
        let restored = CarLayout(saved: data)
        XCTAssertEqual(restored.normalizedTabs, [.queue, .pinned, .playlists, .recent])
        XCTAssertEqual(restored.normalizedActions, [.speed, .trackRadio])
        XCTAssertFalse(restored.gridBrowse)
        XCTAssertFalse(restored.showArtwork)
        XCTAssertTrue(restored.offlineOnly)
    }

    func testTabEditingRespectsMinimumOneAndMaximumFour() {
        var layout = CarLayout(tabs: [.library])
        layout.toggleTab(.library)
        XCTAssertEqual(layout.normalizedTabs, [.library])
        layout.toggleTab(.playlists)
        layout.toggleTab(.queue)
        layout.toggleTab(.pinned)
        XCTAssertEqual(layout.normalizedTabs.count, 4)
        layout.toggleTab(.discover)
        XCTAssertEqual(layout.normalizedTabs.count, 4)
        layout.moveTab(.queue, by: -1)
        XCTAssertEqual(layout.normalizedTabs, [.library, .queue, .playlists, .pinned])
    }

    func testOfflineCarModeShowsDownloadsAndOptionalQueueOnly() {
        let withQueue = CarLayout(tabs: [.library, .queue, .downloads], offlineOnly: true)
        XCTAssertEqual(withQueue.effectiveTabs(limit: 4, downloads: true), [.downloads, .queue])
        let withoutQueue = CarLayout(tabs: [.library, .playlists], offlineOnly: true)
        XCTAssertEqual(withoutQueue.effectiveTabs(limit: 4, downloads: true), [.downloads])
        XCTAssertTrue(withoutQueue.effectiveTabs(limit: 4, downloads: false).isEmpty)
    }

    func testCarSettingsTopicMatchesCarPlaySearch() {
        let matches = SettingsTopic.matching("carplay", downloads: true, online: true, cache: true, listener: true, history: true)
        XCTAssertEqual(matches, [.car])
    }
}
