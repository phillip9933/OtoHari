import XCTest
import OtoHariCore
@testable import OtoHariPlayback

final class PlaybackGainTests: XCTestCase {
    private let initial = Loudness(trackGain: -6.0206, albumGain: -3)
    private let late = Loudness(trackGain: -12.0412, albumGain: -20)

    func testCachedGainIsSeededBeforeTheFirstAudibleCallback() {
        var item = PlaybackGain()
        item.prepare(.track, tags: late)
        XCTAssertEqual(item.factor, 0.25, accuracy: 0.00001)
        item.started()
        XCTAssertEqual(item.resolve(initial), 0.25, accuracy: 0.00001)
        item.prepare(.album, tags: Loudness())
        XCTAssertEqual(item.resolve(late), 0.1, accuracy: 0.00001)
    }

    func testAudibleModeSwitchCanRefineTrackFallbackWithEmbeddedAlbumGain() {
        var item = PlaybackGain()
        let tags = Loudness(trackGain: -6.0206)
        item.prepare(.track, tags: tags)
        item.started()
        item.prepare(.album, tags: tags)
        XCTAssertFalse(item.held)
        XCTAssertEqual(item.factor, 0.5, accuracy: 0.00001)
        XCTAssertEqual(item.resolve(tags.filling(late)), 0.1, accuracy: 0.00001)
        XCTAssertTrue(item.held)
        item.prepare(.album, tags: initial)
        XCTAssertEqual(item.resolve(initial), 0.1, accuracy: 0.00001)
    }

    func testAudibleModeSwitchAppliesEmbeddedPeakBeforeHoldingPositiveGain() {
        var item = PlaybackGain()
        item.started()
        let tags = Loudness(trackGain: 6.0206)
        item.prepare(.track, tags: tags)
        XCTAssertEqual(item.resolve(tags.filling(Loudness(trackPeak: 0.8))), 1.25, accuracy: 0.00001)
        XCTAssertEqual(item.resolve(tags), 1.25, accuracy: 0.00001)
    }

    func testPrefetchFinishesBeforePromotionButLateMetadataWaitsForReplay() {
        var item = PlaybackGain()
        item.select(.track)
        XCTAssertEqual(item.resolve(Loudness()), 1)
        XCTAssertEqual(item.resolve(initial), 0.5, accuracy: 0.00001)
        item.started()
        item.select(.track)
        XCTAssertEqual(item.resolve(late), 0.5, accuracy: 0.00001)
        var repeated = PlaybackGain()
        repeated.select(.track)
        XCTAssertEqual(repeated.resolve(late), 0.25, accuracy: 0.00001)
    }

    func testStreamRetryKeepsAnAudibleLevelAcrossLateTagsAndFailedReopens() throws {
        var original = PlaybackGain()
        original.prepare(.track, tags: initial)
        XCTAssertNil(original.forRetry)
        original.started()
        var reopened = try XCTUnwrap(original.forRetry)
        reopened.prepare(.track, tags: late)
        XCTAssertEqual(reopened.resolve(late), 0.5, accuracy: 0.00001)
        var nextAttempt = try XCTUnwrap(reopened.forRetry)
        nextAttempt.prepare(.track, tags: late)
        nextAttempt.started()
        XCTAssertEqual(nextAttempt.resolve(late), 0.5, accuracy: 0.00001)
        nextAttempt.prepare(.album, tags: late)
        XCTAssertEqual(nextAttempt.resolve(late), 0.1, accuracy: 0.00001)
        nextAttempt.prepare(.off, tags: late)
        XCTAssertEqual(nextAttempt.factor, 1)
        XCTAssertNil(nextAttempt.forRetry)
    }

    func testModeChangedWhileDisconnectedCanStillRefineGainBeforePlayback() throws {
        var original = PlaybackGain()
        original.prepare(.track, tags: initial)
        original.started()
        var reopened = try XCTUnwrap(original.forRetry)
        reopened.prepare(.album, tags: initial)
        XCTAssertFalse(reopened.held)
        _ = reopened.resolve(initial)
        XCTAssertEqual(reopened.resolve(late), 0.1, accuracy: 0.00001)
        reopened.started()
        XCTAssertEqual(reopened.resolve(initial), 0.1, accuracy: 0.00001)
    }

    func testDelayedFirstAnalysisNeverCutsThePlayingSongAndModeChangesStillWork() {
        var item = PlaybackGain()
        item.select(.track)
        item.started()
        XCTAssertEqual(item.resolve(late), 1)
        item.select(.album)
        item.started()
        XCTAssertEqual(item.resolve(late), 0.1, accuracy: 0.00001)
        XCTAssertEqual(item.resolve(initial), 0.1, accuracy: 0.00001)
        item.select(.off)
        XCTAssertEqual(item.resolve(late), 1)
        item.select(.track)
        XCTAssertEqual(item.resolve(late), 0.25, accuracy: 0.00001)
    }
}
