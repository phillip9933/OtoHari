import XCTest
import Foundation
@testable import OtoHariCore
@testable import OtoHariPlayback

final class PlaybackRequestsTests: XCTestCase {
    func testPageSkipCoalescesAndCannotOutliveTheOccurrenceOrAnotherChoice() {
        var requests = PlaybackRequests()
        let song = UUID()
        func take() -> Bool { requests.takeNextPage(occurrence: song, stillLast: true) }
        requests.requestNextPage(occurrence: song)
        requests.requestNextPage(occurrence: song)
        XCTAssertTrue(take())
        XCTAssertFalse(take())
        requests.requestNextPage(occurrence: song)
        XCTAssertFalse(requests.takeNextPage(occurrence: UUID(), stillLast: true))
        requests.requestNextPage(occurrence: song)
        XCTAssertFalse(requests.takeNextPage(occurrence: song, stillLast: false))
        requests.requestNextPage(occurrence: song)
        let change = requests.begin()
        requests.cancelNextPage()
        XCTAssertFalse(take())
        XCTAssertTrue(requests.accept(change))
        requests.requestNextPage(occurrence: song)
        requests.leave()
        XCTAssertTrue(requests.away)
        requests.requestNextPage(occurrence: song)
        requests.enter()
        XCTAssertFalse(requests.away)
        XCTAssertFalse(take())
        requests.requestNextPage(occurrence: song)
        requests.cancel()
        XCTAssertFalse(take())
    }

    func testDelayedStationCannotStartAfterTVWake() {
        var requests = PlaybackRequests()
        let original = requests.begin()
        requests.leave()
        let hidden = requests.begin()
        requests.enter()
        XCTAssertFalse(requests.accept(original))
        XCTAssertFalse(requests.accept(hidden))
        let retry = requests.begin()
        XCTAssertTrue(requests.accept(retry))
        XCTAssertFalse(requests.accept(retry))
    }

    func testOnlyLatestChoiceCanReplacePlayback() {
        var requests = PlaybackRequests()
        let first = requests.begin()
        let second = requests.begin()
        XCTAssertFalse(requests.accept(first))
        XCTAssertTrue(requests.accept(second))
        let third = requests.begin()
        requests.cancel()
        XCTAssertFalse(requests.accept(third))
    }

    #if canImport(AVFoundation)
    @MainActor func testSpeedChoiceDoesNotStartPausedQueueAndSurvivesReopening() throws {
        let prefs = UserDefaults.standard
        let saved = prefs.object(forKey: "playback.speed")
        defer { prefs.set(saved, forKey: "playback.speed") }
        let client = try DroppedNeedle(address: "https://music.example/dn", clientID: "otohari-tv")
        let session = DroppedNeedle.LibrarySession(client: client, token: "fixture", device: "TV")
        let song = Track(id: "1", title: "Morning", artistName: "Band", albumId: "", albumTitle: "")
        let state = QueueSnapshot(tracks: [song], index: 0, offsetMs: 2500, repeatMode: 0, next: nil)
            .withPlaybackDuration(trackID: "1", seconds: 90)
        let player = LibraryPlayer()
        defer { player.stop() }
        player.load(QueueName(id: UUID(), name: "Test", count: 1), state: state, session: session)
        let token = player.occurrence
        player.setSpeed(1)
        player.setSpeed(1.25)
        player.setSpeed(5)
        XCTAssertEqual(player.speed, 1.25)
        XCTAssertEqual(player.lyricSpeed, 0)
        XCTAssertFalse(player.playing)
        XCTAssertEqual(player.occurrence, token)
        XCTAssertEqual(player.snapshot()?.offsetMs, 2500)
        let restored = LibraryPlayer()
        defer { restored.stop() }
        XCTAssertEqual(restored.speed, 1.25)
        XCTAssertFalse(restored.playing)
    }

    @MainActor func testRestoredLengthSupportsPausedSeekAndRejectsLateQueueNames() async throws {
        let client = try DroppedNeedle(address: "https://music.example/dn", clientID: "otohari-tv")
        let session = DroppedNeedle.LibrarySession(client: client, token: "fixture", device: "TV")
        let song = Track(id: "1", title: "Morning song", artistName: "Band", albumId: "", albumTitle: "")
        let original = QueueSnapshot(tracks: [song], index: 0, offsetMs: 55123, repeatMode: 0, next: nil)
        let state = original.withPlaybackDuration(trackID: "1", seconds: 90.25)
        let first = QueueName(id: UUID(), name: "First", count: 1)
        let next = QueueName(id: UUID(), name: "Next", count: 1)
        let player = LibraryPlayer()
        defer { player.stop() }
        player.load(first, state: state, session: session)
        let revision = player.queueRevision
        XCTAssertTrue(player.canSeek)
        XCTAssertEqual(player.duration, 90.25)
        player.seek(to: 23)
        XCTAssertEqual(player.snapshot()?.offsetMs, 23000)
        XCTAssertFalse(player.playing)
        player.load(next, state: state, session: session)
        player.nameIfCurrent(first, revision: revision)
        XCTAssertEqual(player.queueName, next)
    }

    @MainActor func testPlayerInvalidatesLookupsOnPauseAndAccountExit() async {
        let player = LibraryPlayer()
        let pending = player.requestPlay()
        player.pause()
        XCTAssertFalse(player.acceptPlay(pending))
        #if os(tvOS)
        let mix = player.requestPlay()
        player.leaveTelevision()
        player.enterTelevision()
        XCTAssertFalse(player.acceptPlay(mix))
        #endif
        let previous = player.requestPlay()
        player.stop()
        XCTAssertFalse(player.acceptPlay(previous))
    }
    #endif
}
