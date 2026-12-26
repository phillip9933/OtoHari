import XCTest
import OtoHariCore
@testable import OtoHariListening

final class DownloadSourceChoiceTests: XCTestCase {
    func testMultipleDraftSurvivesChangesUntilOffIsExplicitlySelected() {
        var sources: [DownloadCollection] = [.recent, .favorites]
        var draft = DownloadSourceDraft(sources)
        sources.removeLast()
        XCTAssertTrue(draft.accepts(sources))
        sources = draft.choose(.favorites, from: sources)
        XCTAssertEqual(sources, [.favorites])
        sources = draft.choose(.multiple, from: sources)
        XCTAssertEqual(sources, [.recent])
        sources.removeAll()
        XCTAssertFalse(draft.accepts(sources))
        sources = draft.choose(.recent, from: sources)
        sources = draft.choose(.multiple, from: sources)
        XCTAssertTrue(sources.isEmpty)
        XCTAssertFalse(draft.accepts(sources))
        sources = draft.choose(.off, from: sources)
        XCTAssertTrue(draft.accepts(sources))
    }

    func testPendingPlaylistDoesNotSavePreviousModeOrLoseMultipleSources() {
        let both: [DownloadCollection] = [.recent, .favorites]
        var draft = DownloadSourceDraft(both)
        var sources = draft.choose(.playlist, from: both)
        XCTAssertFalse(draft.accepts(sources))
        sources = draft.choose(.off, from: sources)
        XCTAssertTrue(sources.isEmpty)
        sources = draft.choose(.multiple, from: sources)
        XCTAssertEqual(sources, both)
        XCTAssertTrue(draft.accepts(sources))
    }
}
