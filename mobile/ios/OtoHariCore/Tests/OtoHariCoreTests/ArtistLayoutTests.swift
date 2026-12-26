import XCTest
import Foundation
@testable import OtoHariCore

final class ArtistLayoutTests: XCTestCase {
    func testDefaultLayoutMatchesExpectedStackAndVisibility() {
        let layout = ArtistPageLayout()
        XCTAssertEqual(layout.widgets, [.inLibrary, .trackSpotlight, .fullDiscography, .bio, .similarArtists])
        XCTAssertTrue(layout.hidden.isEmpty)
        XCTAssertEqual(layout.visibleWidgets, [.inLibrary, .trackSpotlight, .fullDiscography, .bio, .similarArtists])
        XCTAssertTrue(layout.isVisible(.inLibrary))
        XCTAssertTrue(layout.isVisible(.trackSpotlight))
        XCTAssertTrue(layout.isVisible(.fullDiscography))
        XCTAssertTrue(layout.isVisible(.bio))
        XCTAssertTrue(layout.isVisible(.similarArtists))
        XCTAssertFalse(layout.isVisible(.topSongs))
        XCTAssertFalse(layout.isVisible(.favorites))
        XCTAssertFalse(layout.isVisible(.rated))
        XCTAssertEqual(
            layout.allOrderedWidgets,
            [.inLibrary, .trackSpotlight, .fullDiscography, .bio, .similarArtists, .topSongs, .favorites, .rated]
        )
    }

    func testTopSongsIsIndependentOfTrackSpotlight() throws {
        var layout = ArtistPageLayout()
        layout.setVisible(.trackSpotlight, false)
        layout.setVisible(.topSongs, true)
        let restored = ArtistPageLayout.decode(from: try layout.encode())
        XCTAssertTrue(restored.isVisible(.topSongs))
        XCTAssertFalse(restored.isVisible(.trackSpotlight))
        XCTAssertEqual(restored.visibleWidgets.last, .topSongs)
    }

    func testJsonRoundTripPreservesOrderAndHiddenWidgets() throws {
        let custom = ArtistPageLayout(
            widgets: [.trackSpotlight, .favorites, .inLibrary, .bio, .fullDiscography, .similarArtists],
            hidden: [.bio, .similarArtists]
        )
        let data = try custom.encode()
        let restored = try JSONDecoder().decode(ArtistPageLayout.self, from: data)
        XCTAssertEqual(restored, custom)
        XCTAssertEqual(restored.visibleWidgets, [.trackSpotlight, .favorites, .inLibrary, .fullDiscography])
    }

    func testReorderingMovesWidgetsWithinBounds() {
        var layout = ArtistPageLayout()
        layout.move(.bio, by: -1)
        XCTAssertEqual(layout.widgets, [.inLibrary, .trackSpotlight, .bio, .fullDiscography, .similarArtists])

        layout.move(.inLibrary, by: -1)
        XCTAssertEqual(layout.widgets, [.inLibrary, .trackSpotlight, .bio, .fullDiscography, .similarArtists])

        layout.move(.similarArtists, by: 1)
        XCTAssertEqual(layout.widgets, [.inLibrary, .trackSpotlight, .bio, .fullDiscography, .similarArtists])

        layout.move(fromOffsets: IndexSet(integer: 0), toOffset: 3)
        XCTAssertEqual(layout.widgets, [.trackSpotlight, .bio, .inLibrary, .fullDiscography, .similarArtists])
    }

    func testHideShowAndOptionalWidgets() {
        var layout = ArtistPageLayout()
        layout.toggleVisibility(.bio)
        XCTAssertFalse(layout.isVisible(.bio))
        XCTAssertTrue(layout.hidden.contains(.bio))
        XCTAssertEqual(layout.visibleWidgets, [.inLibrary, .trackSpotlight, .fullDiscography, .similarArtists])

        layout.toggleVisibility(.bio)
        XCTAssertTrue(layout.isVisible(.bio))
        XCTAssertEqual(layout.visibleWidgets, [.inLibrary, .trackSpotlight, .fullDiscography, .bio, .similarArtists])

        layout.setVisible(.favorites, true)
        XCTAssertTrue(layout.isVisible(.favorites))
        XCTAssertEqual(layout.widgets.last, .favorites)

        layout.setVisible(.rated, true)
        XCTAssertTrue(layout.isVisible(.rated))
        XCTAssertEqual(layout.widgets.last, .rated)

        layout.reset()
        XCTAssertEqual(layout, ArtistPageLayout())
    }

    func testUnknownWidgetResilienceAndCorruptDataFallback() throws {
        let mixedJSON = """
        {
          "widgets": ["trackSpotlight", "future_widget_v2", "inLibrary", "trackSpotlight", "bio"],
          "hidden": ["future_hidden_widget", "bio"]
        }
        """
        let decoded = try JSONDecoder().decode(ArtistPageLayout.self, from: Data(mixedJSON.utf8))
        XCTAssertEqual(decoded.widgets, [.trackSpotlight, .inLibrary, .bio])
        XCTAssertEqual(decoded.hidden, [.bio])
        XCTAssertEqual(decoded.visibleWidgets, [.trackSpotlight, .inLibrary])

        let allUnknownJSON = """
        {
          "widgets": ["future_only_1", "future_only_2"],
          "hidden": ["future_only_1"]
        }
        """
        let fallback = try JSONDecoder().decode(ArtistPageLayout.self, from: Data(allUnknownJSON.utf8))
        XCTAssertEqual(fallback.widgets, ArtistPageLayout.defaultWidgets)
        XCTAssertTrue(fallback.hidden.isEmpty)

        let corrupt = ArtistPageLayout.decode(from: Data("not-valid-json".utf8))
        XCTAssertEqual(corrupt, ArtistPageLayout())
    }

    func testUserDefaultsPersistenceAndReset() {
        let suite = "ArtistLayoutTests-\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suite)!
        defer { defaults.removePersistentDomain(forName: suite) }

        XCTAssertEqual(ArtistPageLayout.storageKey, "interface.artist.layout")
        XCTAssertEqual(ArtistPageLayout.load(from: defaults), ArtistPageLayout())

        var custom = ArtistPageLayout()
        custom.setVisible(.favorites, true)
        custom.toggleVisibility(.similarArtists)
        custom.move(.favorites, by: -2)
        custom.save(to: defaults)

        let loaded = ArtistPageLayout.load(from: defaults)
        XCTAssertEqual(loaded, custom)

        ArtistPageLayout.reset(in: defaults)
        XCTAssertEqual(ArtistPageLayout.load(from: defaults), ArtistPageLayout())
    }
}
