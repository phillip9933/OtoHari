import XCTest
@testable import OtoHariCore

final class GridArrangementTests: XCTestCase {
    func testUndoDeleteAndUndoAddKeepTheIntendedPartSelected() throws {
        let base = PlayerGrid.starter(wide: false)
        var history = GridHistory(base)
        let title = try XCTUnwrap(base.item(.title))
        history.select(title.id)
        XCTAssertFalse(history.canUndo)
        history.edit(try XCTUnwrap(base.removing(id: title.id)))
        XCTAssertEqual(history.selectedID, base.tiles[0].id)
        history.undo()
        XCTAssertEqual(history.selectedID, title.id)
        XCTAssertEqual(history.grid, base)
        history.redo()
        XCTAssertNil(history.grid.item(.title))
        XCTAssertNotNil(history.grid.item(id: history.selectedID))
        history.undo()

        let artist = try XCTUnwrap(base.item(.artist))
        history.select(artist.id)
        XCTAssertTrue(history.canRedo)
        let clock = try XCTUnwrap(base.suggestedItem(.clock))
        history.edit(try XCTUnwrap(base.adding(clock)))
        history.select(clock.id)
        XCTAssertFalse(history.canRedo)
        history.undo()
        XCTAssertEqual(history.selectedID, artist.id)
        XCTAssertNil(history.grid.item(.clock))
        history.select(clock.id) // Late callbacks from the old canvas are ignored.
        XCTAssertEqual(history.selectedID, artist.id)
        history.redo()
        XCTAssertEqual(history.selectedID, clock.id)
        XCTAssertEqual(history.grid.item(id: history.selectedID), clock)
    }

    func testSwapEditAndUndoFollowNumberedCaptionsAcrossLayouts() throws {
        let data = Data("""
        {"format":"droppedneedle-player-layout","version":3,"sections":[
        {"id":"player-text","title":"","preview":true,"grid":{"x":0,"y":0,"w":15,"h":4}},
        {"id":"player-text-7","title":"","preview":true,"grid":{"x":15,"y":0,"w":15,"h":4},"template":"{artist}"}]}
        """.utf8)
        let grid = try XCTUnwrap(PlayerGrid.decode(data))
        let id = "player-text-7"
        let first = try XCTUnwrap(grid.item(id: id))
        let second = first.dragged(dx: -15, dy: 0, resize: false)
        var history = GridHistory(grid)
        history.select(id)
        history.edit(try XCTUnwrap(grid.placing(second)))
        var edited = try XCTUnwrap(history.grid.item(id: history.selectedID))
        XCTAssertEqual(edited, second)
        edited.template = "{artist} · {album}"
        history.edit(try XCTUnwrap(history.grid.placing(edited)))
        XCTAssertEqual(history.grid.item(id: id)?.template, edited.template)
        XCTAssertEqual(history.grid.item(.text)?.template, grid.item(.text)?.template)
        history.undo()
        XCTAssertEqual(history.grid.item(id: history.selectedID), second)
        history.undo()
        XCTAssertEqual(history.grid.item(id: history.selectedID), first)
        history.redo()
        history.redo()
        XCTAssertEqual(history.grid.item(id: history.selectedID), edited)
        XCTAssertEqual(history.grid, PlayerGrid.decode(try history.grid.encode()))
        history.edit(.template(.studio, wide: true))
        XCTAssertNotNil(history.grid.item(id: history.selectedID))
        history.undo()
        XCTAssertEqual(history.grid.item(id: history.selectedID), edited)
    }

    func testLockedSwapPartnerDoesNotCreateHistoryOrLoseRedo() throws {
        var grid = PlayerGrid.starter(wide: false).restyled(.studio)
        grid.playerSkin?.locks = [.shortcuts]
        let previous = try XCTUnwrap(grid.item(.previous))
        let repeatMode = try XCTUnwrap(grid.item(.repeatMode))
        let toggle = try XCTUnwrap(grid.item(.toggle))
        var history = GridHistory(grid)
        history.select(previous.id)
        history.edit(try XCTUnwrap(grid.placing(previous.dragged(dx: toggle.x - previous.x, dy: 0, resize: false))))
        history.undo()
        XCTAssertNil(history.grid.placing(previous.dragged(dx: repeatMode.x - previous.x, dy: 0, resize: false)))
        XCTAssertNil(history.grid.placing(repeatMode.dragged(dx: previous.x - repeatMode.x, dy: 0, resize: false)))
        XCTAssertEqual(history.grid.item(id: history.selectedID), previous)
        XCTAssertFalse(history.canUndo)
        XCTAssertTrue(history.canRedo)
        history.redo()
        XCTAssertEqual(history.grid.item(id: history.selectedID)?.x, toggle.x)
        XCTAssertEqual(history.grid.item(id: repeatMode.id), repeatMode)
    }

    func testFillStaysBetweenArtworkAndFavoriteAndPreservesAppearance() throws {
        for wide in [false, true] {
            var grid = PlayerGrid.template(.studio, wide: wide)
            let title = try XCTUnwrap(grid.item(.title))
            let options = Dictionary(uniqueKeysWithValues: grid.itemAlignments(title))
            var expected = title
            expected.x = wide ? 16 : 0
            expected.w += 1
            let fit = try XCTUnwrap(options["Fill available width"])
            XCTAssertEqual(fit, expected)
            XCTAssertEqual(grid.item(.favorite)?.x, fit.x + fit.w)
            XCTAssertTrue(options.values.allSatisfy { grid.accepts($0) && $0 != title })
            XCTAssertNil(options["Right edge"])
            XCTAssertFalse(grid.itemAlignments(fit).contains { $0.0 == "Fill available width" })
            let play = try XCTUnwrap(grid.item(.toggle))
            XCTAssertTrue(grid.itemAlignments(play).isEmpty)
            grid.playerSkin?.locks = [.card]
            XCTAssertTrue(grid.itemAlignments(title).isEmpty)
        }
    }

    func testEditorRecoveryKeepsOnlyChangesToInheritedLayout() throws {
        let saved = PlayerGrid.template(.tape, wide: false)
        let baseline = LayoutTarget.tabletPortrait.playerGrid([.phonePortrait: saved], bar: TimelineOptions())
        let moved = try XCTUnwrap(baseline.moving(.card, dx: 1, dy: 0))
        var history = GridHistory(baseline)
        history.edit(moved)
        XCTAssertEqual(history.grid.draft(ifChangedFrom: baseline), moved)
        history.undo()
        XCTAssertNil(history.grid.draft(ifChangedFrom: baseline))
        history.redo()
        XCTAssertEqual(history.grid.draft(ifChangedFrom: baseline), moved)

        // Undoing a later edit after relaunch must still preserve the recovered changes.
        var recovered = GridHistory(moved)
        recovered.edit(baseline)
        XCTAssertNil(recovered.grid.draft(ifChangedFrom: baseline))
        recovered.undo()
        XCTAssertEqual(recovered.grid.draft(ifChangedFrom: baseline), moved)
    }

    func testGroupEdgesPreserveOffsetsAndUndoIsAtomic() throws {
        var grid = PlayerGrid.template(.tape, wide: false)
        let options = Dictionary(uniqueKeysWithValues: grid.groupAlignments(.card))
        XCTAssertEqual(Set(options.keys), ["Left edge", "Right edge"])
        let moved = try XCTUnwrap(options["Right edge"])
        XCTAssertEqual(grid.moving(.card, dx: 1, dy: 0), moved)
        XCTAssertEqual(grid, moved.groupAlignments(.card).first { $0.0 == "Center horizontally" }?.1)
        var history = GridHistory(grid)
        history.edit(moved)
        history.undo()
        XCTAssertEqual(history.grid, grid)
        grid.playerSkin?.locks = [.card]
        XCTAssertTrue(grid.groupAlignments(.card).isEmpty)
        XCTAssertTrue(grid.groupAlignments(.background).isEmpty)
    }
}
