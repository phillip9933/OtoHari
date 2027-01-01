import XCTest
#if canImport(CoreGraphics)
import CoreGraphics
#endif
@testable import OtoHariCore
@testable import OtoHariListening

final class PhonePlayerControlsTests: XCTestCase {
    func testInlineTimestampLeavesTravelForTheSliderAtLargeType() throws {
        let narrow = InlineTimelineFit(width: 164, idealLabel: 147)
        XCTAssertEqual(narrow.rail, 60, accuracy: 0.001)
        XCTAssertGreaterThan(narrow.label, 96)
        for width: CGFloat in [0, 32, 60, 88, 120, 140, 164, 240, 360, 720] {
            for label: CGFloat in [0, 35, 90, 147, 300, 680] {
                let fit = InlineTimelineFit(width: width, idealLabel: label)
                XCTAssertGreaterThanOrEqual(fit.rail + 0.0001, min(60, width * 0.45))
                XCTAssertLessThanOrEqual(fit.rail + fit.label, width + 0.0001)
                XCTAssertLessThanOrEqual(fit.label, label)
                if label == 0 { XCTAssertEqual(fit.rail, width) }
                if width >= 60 {
                    let start = try XCTUnwrap(RailScrub(touch: 6, railWidth: fit.rail, length: 222))
                    let end = try XCTUnwrap(RailScrub(touch: fit.rail - 6, railWidth: fit.rail, length: 222))
                    XCTAssertEqual(start.fraction, 0)
                    XCTAssertEqual(end.fraction, 1)
                }
            }
        }
    }

    func testOtherScreenPreviewScalesTheDrawingInsteadOfReflowingText() {
        let frames = [CGSize(width: 568, height: 202), CGSize(width: 320, height: 514),
                      CGSize(width: 160, height: 90), CGSize(width: 1024, height: 768)]
        for target in LayoutTarget.allCases {
            for frame in frames {
                let fit = EditorCanvasFit(target, in: frame)
                XCTAssertGreaterThanOrEqual(fit.drawing.width, target.wide ? 720 : 360)
                XCTAssertEqual(fit.drawing.width / fit.drawing.height, CGFloat(target.ratio), accuracy: 0.001)
                XCTAssertLessThanOrEqual(fit.frame.width, frame.width + 0.0001)
                XCTAssertLessThanOrEqual(fit.frame.height, frame.height + 0.0001)
                XCTAssertTrue(abs(fit.frame.width - frame.width) < 0.0001 || abs(fit.frame.height - frame.height) < 0.0001)
                for zoom: CGFloat in [1.5, 2, 3, 4] {
                    let magnified = EditorCanvasFit(target, in: frame, zoom: zoom)
                    XCTAssertEqual(magnified.drawing, fit.drawing)
                    XCTAssertEqual(magnified.scale, fit.scale * min(zoom, 3), accuracy: 0.0001)
                }
            }
        }
        let empty = EditorCanvasFit(.phonePortrait, in: .zero)
        XCTAssertEqual(empty.frame, .zero)
        XCTAssertTrue(empty.scale.isFinite)
        let landscape = EditorCanvasFit(.phoneLandscape, in: CGSize(width: 320, height: 514))
        XCTAssertGreaterThan(landscape.drawing.height * 2 / 40, 20)
        let portrait = EditorCanvasFit(.phonePortrait, in: CGSize(width: 568, height: 202))
        XCTAssertGreaterThan(portrait.drawing.height * 2 / 40, 30)
    }

    func testSamplesShareTheInspectorTemplateAndRemainOutsideTheLayout() throws {
        let raw = #"{"format":"droppedneedle-player-layout","version":3,"sections":[{"id":"player-text","grid":{"x":0,"y":0,"w":24,"h":4},"title":"","preview":true,"template":"{title}\n{artist} · {album}\n{position} / {count} · {elapsed} / {duration} · {remaining}"}]}"#
        let grid = try XCTUnwrap(PlayerGrid.decode(Data(raw.utf8)))
        let tile = try XCTUnwrap(grid.item(.text))
        let history = GridHistory(grid)
        XCTAssertEqual(tile.maxLines, 0)
        let expected = [
            "Midnight Lines\nMira · After Hours",
            "A bright new morning in a small room overlooking the Pacific\nNorth Pier and The Sunseekers · The longest day",
            "Soft Focus\nInk & Glass · Live",
            "Unknown track\nUnknown artist · No cover"
        ]
        XCTAssertEqual(PlayerCaptionSample.allCases.count, expected.count)
        for (i, sample) in PlayerCaptionSample.allCases.enumerated() {
            XCTAssertEqual(sample.caption(tile), expected[i] + "\n\(i + 1) / 4 · 1:24 / 3:42 · 2:18")
            XCTAssertEqual(sample.caption(PlayerTile(.title, 0, 0, 4, 2)), sample.track.title)
            XCTAssertEqual(sample.caption(PlayerTile(.elapsed, 0, 0, 4, 2)), "1:24")
            XCTAssertEqual(sample.caption(PlayerTile(.duration, 0, 0, 4, 2)), "3:42")
            XCTAssertEqual(sample.caption(PlayerTile(.remaining, 0, 0, 4, 2)), "−2:18")
        }
        XCTAssertFalse(history.canUndo)
        XCTAssertEqual(PlayerGrid.decode(try history.grid.encode()), grid)
    }

    func testQueueSampleStartsAtTheSelectedTitleAndKeepsTheNextTwoSongsInOrder() {
        var next = PlayerTile(.upNext, 0, 0, 24, 5)
        let queue = PlayerTile(.queuePanel, 0, 0, 24, 15)
        XCTAssertEqual(PlayerCaptionSample.long.queue.first, .long)
        XCTAssertEqual(PlayerCaptionSample.long.caption(next), next.displayTitle + "\n03   Soft Focus\n04   Unknown track")
        XCTAssertEqual(PlayerCaptionSample.missing.caption(next), next.displayTitle)
        XCTAssertEqual(PlayerCaptionSample.missing.caption(queue), "Play queue\n\n♫   Unknown track")
        next.preview = false
        XCTAssertEqual(PlayerCaptionSample.standard.caption(next), next.displayTitle)
    }

    func testJoinedAndIndividualLcdCaptionsKeepOnlyTheCanvasInset() throws {
        var tile = PlayerTile(.text, 0, 0, 4, 2)
        tile.infoStyle = .label
        XCTAssertEqual(tile.captionFaceInset, 8)
        tile.infoStyle = .display
        XCTAssertEqual(tile.captionFaceInset, 8)
        tile.curveAngle = 45
        XCTAssertEqual(tile.captionFaceInset, 6)
        for vertical in ["start", "center", "end"] {
            tile.appearance.vAlign = vertical
            tile.appearance.reserveLines = true
            tile.maxLines = 2
            for curve in [0.0, 45.0] {
                tile.curveAngle = curve
                tile.appearance.textOrientation = curve == 0 ? "vertical" : "horizontal"
                let frame = PlayerTile(.title, 0, 0, 30, 3)
                let display = try XCTUnwrap(TrackDisplay([frame], skin: PlayerSkin(.theme, .original, .lcdGreen)))
                let joined = display.face(tile)
                var single = tile
                single.appearance.lcdPanel = .green
                XCTAssertEqual(joined, single.lcdFace)
                XCTAssertEqual(joined.lcd, .green)
                XCTAssertEqual(joined.captionFaceInset, 0)
                XCTAssertEqual(joined.appearance.vAlign, vertical)
                XCTAssertEqual(joined.appearance.textOrientation, tile.appearance.textOrientation)
                XCTAssertEqual(joined.appearance.reserveLines, true)
                XCTAssertEqual(joined.maxLines, 2)
                XCTAssertNil(tile.lcd)
            }
        }
    }

    func testMarqueeKeepsEveryLineOfASavedMultilineCaption() {
        var tile = PlayerTile(.text, 0, 0, 24, 3)
        tile.template = "🌙 {title}\r\n{artist}\n{album}\u{2028}{elapsed}"
        let original = PlayerCaptionSample.standard.caption(tile)
        XCTAssertEqual(tile.captionForDisplay(original), original)
        tile.marquee = true
        XCTAssertEqual(tile.captionForDisplay(original), "🌙 Midnight Lines Mira After Hours 1:24")
        tile.marquee = false
        XCTAssertEqual(tile.captionForDisplay(original), original)
        XCTAssertEqual(PlayerCaptionSample.standard.caption(tile), original)
    }

    func testOnlyChosenOutputAndTimerTilesSurvivePortraitAndLandscapeEditsAndImport() throws {
        for target in [LayoutTarget.phonePortrait, .phoneLandscape] {
            let initial = target.playerGrid([:], bar: TimelineOptions())
            let edited = try XCTUnwrap(initial.removing(.rating))
            for grid in [initial, edited] {
                // The standard portrait layout deliberately includes a lower AirPlay tile.
                XCTAssertEqual(grid.displayTiles.filter { $0.field == .output }.count, target == .phonePortrait ? 1 : 0)
                if let output = grid.item(.output) { XCTAssertGreaterThan(output.y, 30) }
                XCTAssertNil(grid.item(.sleep))
                XCTAssertNotNil(grid.item(.more))
            }

            let stripped = edited.removing(.output) ?? edited
            let withTimer = try XCTUnwrap(stripped.adding(XCTUnwrap(stripped.suggestedItem(.sleep))))
            let withBoth = try XCTUnwrap(withTimer.adding(XCTUnwrap(withTimer.suggestedItem(.output))))
            for layout in [stripped, withTimer, withBoth] {
                let imported = try XCTUnwrap(PlayerGrid.decode(layout.encode()))
                let live = target.playerGrid([target: imported], bar: TimelineOptions())
                for field in [PlayerField.sleep, .output, .more] {
                    XCTAssertEqual(live.displayTiles.filter { $0.field == field }, layout.tiles.filter { $0.field == field })
                }
                XCTAssertEqual(live.needsQueueShortcut, initial.needsQueueShortcut)
            }
        }
    }

    func testTabletFallbackPreservesChosenControlsWhenTheWindowChanges() throws {
        for (phone, tablet) in [(LayoutTarget.phonePortrait, LayoutTarget.tabletPortrait), (.phoneLandscape, .tabletLandscape)] {
            let starter = phone.playerGrid([:], bar: TimelineOptions())
            let stripped = starter.removing(.output) ?? starter
            let timer = try XCTUnwrap(stripped.adding(XCTUnwrap(stripped.suggestedItem(.sleep))))
            let customTablet = tablet.playerGrid([:], bar: TimelineOptions())
            for layout in [starter, stripped, timer] {
                let imported = try XCTUnwrap(PlayerGrid.decode(layout.encode()))
                var saved = [phone: imported]
                XCTAssertEqual(tablet.playerGrid(saved, bar: TimelineOptions()), imported)
                saved[tablet] = customTablet
                XCTAssertEqual(tablet.playerGrid(saved, bar: TimelineOptions()), customTablet)
                XCTAssertEqual(phone.playerGrid(saved, bar: TimelineOptions()), imported)
            }
        }
    }

    func testRecentlyAddedUsesAlbumDisplayWithoutChangingItsDestination() throws {
        let route = BrowseSource(.added)
        let page = try XCTUnwrap(route.phoneCategoryPage)
        XCTAssertTrue(route.fixedCategoryOrder)
        XCTAssertEqual(page.savedCategoryPage(), .albums)
        XCTAssertNil(LibraryBlock.played.savedCategoryPage())
        XCTAssertEqual(LibraryBlock.tracks.savedCategoryPage(shelfKey: HomeShelf.added.rawValue), .albums)
        XCTAssertEqual(LibraryBlock.tracks.savedCategoryPage(shelfKey: HomeShelf.libraryArtists.rawValue), .artists)
        XCTAssertNil(LibraryBlock.tracks.savedCategoryPage(shelfKey: ShelfDisplay.pins))
        var pages = LibraryPages()
        XCTAssertEqual(pages[page.categoryDisplayPage].columns, 3)
        pages[.albums].grid = false
        XCTAssertFalse(pages[page.categoryDisplayPage].grid)
        pages[page.categoryDisplayPage].density = .compact
        XCTAssertEqual(pages[.albums].density, .compact)
        XCTAssertEqual(page.destination, .added)
        XCTAssertEqual(page.heading, .savedAdded)
    }

    func testSavedSectionsUseLibraryPagesWithoutExposingCategorySort() {
        let cases: [(SectionKind, LibraryBlock)] = [(.albums, .albums), (.artists, .artists),
                                                    (.songs, .tracks), (.songs, .favorites)]
        for (kind, page) in cases {
            var section = FilteredSection()
            section.name = "Evening"
            section.kind = kind
            section.query = "Jazz"
            section.favoritesOnly = page == .favorites
            if kind != .songs { section.order = .added }
            let saved = LibraryBlock.tracks.savedCategoryPage(shelfKey: section.key, filters: [section])
            XCTAssertEqual(saved, kind == .songs ? nil : page)
            for home in [false, true] {
                let route = section.source(onHome: home)
                XCTAssertEqual(route.phoneCategoryPage, page)
                XCTAssertTrue(route.fixedCategoryOrder)
                XCTAssertEqual(route.section, section)
                XCTAssertEqual(route.returnHome, home)
                XCTAssertEqual(route.query, section.query)
            }
        }
        XCTAssertFalse(BrowseSource(.albums).fixedCategoryOrder)
        XCTAssertNil(BrowseSource(.albums, detail: Pin(.album, "album", "Blue")).phoneCategoryPage)
    }

    func testCompactLibraryWindowsKeepControlsScrollableWithOrWithoutTheRail() {
        // SE landscape, keyboard-shortened portrait and a short regular-width iPad window.
        for (width, height, regular) in [(667.0, 375.0, false), (375, 320, false), (1024, 440, true)] {
            let window = AdaptiveLayoutMetrics(regularWidth: regular, width: width, height: height)
            XCTAssertEqual(window.isTabletLayout, regular)
            XCTAssertTrue(window.compactLibraryWindow)
            XCTAssertTrue(window.scrollsLibraryTools(accessibilityText: false))
        }
        for (width, height, regular) in [(375.0, 667.0, false), (1024, 768, true)] {
            let window = AdaptiveLayoutMetrics(regularWidth: regular, width: width, height: height)
            XCTAssertFalse(window.compactLibraryWindow)
            XCTAssertFalse(window.scrollsLibraryTools(accessibilityText: false))
            XCTAssertTrue(window.scrollsLibraryTools(accessibilityText: true))
        }
        let tv = AdaptiveLayoutMetrics(regularWidth: true, width: 800, height: 450, television: true)
        XCTAssertFalse(tv.compactLibraryWindow)
        XCTAssertFalse(tv.scrollsLibraryTools(accessibilityText: true))
    }
}
