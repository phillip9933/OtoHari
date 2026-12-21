import XCTest
@testable import OtoHariCore
@testable import OtoHariListening

final class QueueAccessibilityTests: XCTestCase {
    func testRepeatedSongIsIdentifiedByOccurrenceAcrossQueueWindows() {
        let song = Track(id: "1", title: "Signal", artistName: "Artist", albumId: "", albumTitle: "")
        let current = QueueAccessibility(song, index: 1, start: 40, language: .en, marker: .nowPlaying)
        let later = QueueAccessibility(song, index: 2, start: 40, language: .en)
        XCTAssertEqual(current.label, "Signal · Artist")
        XCTAssertEqual(current.value, "Now Playing · Position 42")
        XCTAssertEqual(later.value, "Position 43")
        XCTAssertEqual(later.actionValue, "Signal · Position 43")
        XCTAssertEqual(later.actionValue, QueueAccessibility(song, index: 0, start: 42, language: .en).actionValue)
    }

    func testSavedSearchResumePointIsDistinctFromNowPlayingInEveryLanguage() {
        let song = Track(id: "1", title: "Signal", artistName: "", albumId: "", albumTitle: "")
        for language in AppLanguage.allCases {
            let saved = QueueAccessibility(song, index: 0, start: 0, language: language, marker: .queueResume)
            XCTAssertEqual(saved.label, "Signal")
            XCTAssertEqual(saved.value, language[.queueResume] + " · " + language[.queuePositionField] + " 1")
            XCTAssertNotEqual(saved.value, QueueAccessibility(song, index: 0, start: 0, language: language, marker: .nowPlaying).value)
        }
    }
}
