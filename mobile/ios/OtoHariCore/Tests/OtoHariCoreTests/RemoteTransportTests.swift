import XCTest
@testable import OtoHariCore
@testable import OtoHariPlayback

final class RemoteTransportTests: XCTestCase {
    func testSelectingTheCurrentSampleKeepsTheRequestOrReplaysPreparedAudio() {
        XCTAssertEqual(PreviewSelection(index: 0, selected: 0, loading: true, prepared: false), .pending)
        XCTAssertEqual(PreviewSelection(index: 7, selected: 7, loading: false, prepared: true), .replay)
        // A failed or closed clip must still allow another request at the same index.
        XCTAssertEqual(PreviewSelection(index: 0, selected: 0, loading: false, prepared: false), .load)
        XCTAssertEqual(PreviewSelection(index: 0, selected: 1, loading: true, prepared: false), .load)
        XCTAssertEqual(PreviewSelection(index: 1, selected: 0, loading: false, prepared: true), .load)
    }

    func testRejectedPreviewStartLeavesTheQueueAlone() {
        var levels = [Float]()
        let accepted = startPreview(volume: 0.65, setVolume: { levels.append($0) }, play: {
            XCTAssertEqual(levels, [0])
            return false
        }, pauseQueue: { XCTFail("A failed preview must not interrupt the song") })
        XCTAssertFalse(accepted)
        XCTAssertEqual(levels, [0])
    }

    func testPreviewOnlyBecomesAudibleAfterQueuePauses() {
        var levels = [Float]()
        var paused = false
        let accepted = startPreview(volume: 0.65, setVolume: {
            if $0 > 0 { XCTAssertTrue(paused) }
            levels.append($0)
        }, play: {
            XCTAssertEqual(levels, [0])
            XCTAssertFalse(paused)
            return true
        }, pauseQueue: { paused = true })
        XCTAssertTrue(accepted)
        XCTAssertTrue(paused)
        XCTAssertEqual(levels, [0, 0.65])
    }

    func testPendingOrUnavailablePreviewDoesNotHandCommandsToTheQueue() {
        let unavailable = TransportTarget(previewOpen: true, ready: false)
        XCTAssertEqual(unavailable, .unavailable)
        XCTAssertFalse(unavailable.allowsNavigation)
        XCTAssertFalse(unavailable.allowsQueueSettings)

        let playing = TransportTarget(previewOpen: true, ready: true)
        XCTAssertEqual(playing, .sample)
        XCTAssertTrue(playing.allowsNavigation)
        XCTAssertFalse(playing.allowsQueueSettings)

        let closed = TransportTarget(previewOpen: false, ready: false)
        XCTAssertEqual(closed, .queue)
        XCTAssertTrue(closed.allowsNavigation)
        XCTAssertTrue(closed.allowsQueueSettings)
    }

    func testNextOnLastLoadedSongDoesNotEnablePreviewNavigation() throws {
        func remote(sample: Bool, more: Bool) throws -> RemoteTransport {
            try XCTUnwrap(RemoteTransport(title: "One", artist: "Band", album: "", index: 0, count: 1,
                repeatMode: 0, position: 1, duration: 30, rate: 0, seek: true, sample: sample, more: more))
        }
        XCTAssertTrue(try remote(sample: false, more: true).next)
        XCTAssertFalse(try remote(sample: false, more: false).next)
        XCTAssertFalse(try remote(sample: true, more: true).next)
    }

    func testSampleOnlyExposesTheClipAndNeverWraps() throws {
        let clips = [PreviewClip(title: "One", artist: "First", address: "never published"),
                     PreviewClip(title: "Two", artist: "Second", address: "private")]
        XCTAssertNil(RemoteTransport.sample(clips, index: 2, position: 0, duration: 15, playing: false))
        XCTAssertNil(RemoteTransport.sample(clips, index: 0, position: 0, duration: 0, playing: false))
        let playing = try XCTUnwrap(RemoteTransport.sample(clips, index: 0, position: 12, duration: 23, playing: true))
        XCTAssertEqual(playing.title, "One")
        XCTAssertEqual(playing.artist, "First")
        XCTAssertEqual(playing.album, "Preview")
        XCTAssertEqual(playing.rate, 1)
        XCTAssertEqual(playing.elapsed, 12)
        XCTAssertTrue(playing.seek)
        XCTAssertFalse(playing.previous)
        XCTAssertTrue(playing.next)
        let paused = try XCTUnwrap(RemoteTransport.sample(clips, index: 1, position: 17, duration: 15, playing: false))
        XCTAssertEqual(paused.rate, 0)
        XCTAssertEqual(paused.elapsed, 15)
        XCTAssertTrue(paused.previous)
        XCTAssertFalse(paused.next)
    }

    func testTransportMatchesManualSkipAndIgnoresInvalidTiming() throws {
        func song(_ index: Int, repeatMode: Int, duration: Double) -> RemoteTransport? {
            RemoteTransport(title: "A", artist: "Band", album: "Singles", index: index, count: 3, repeatMode: repeatMode,
                            position: .nan, duration: duration, rate: 1.25, seek: true)
        }
        XCTAssertNil(song(-1, repeatMode: 0, duration: 90))
        XCTAssertNil(song(3, repeatMode: 2, duration: 90))
        let end = try XCTUnwrap(song(2, repeatMode: 1, duration: .infinity))
        XCTAssertFalse(end.next)
        XCTAssertFalse(end.seek)
        XCTAssertEqual(end.elapsed, 0)
        XCTAssertEqual(end.duration, 0)
        XCTAssertEqual(end.rate, 1.25)
        XCTAssertTrue(try XCTUnwrap(song(0, repeatMode: 0, duration: 90)).previous)
        XCTAssertFalse(try XCTUnwrap(song(0, repeatMode: 0, duration: 0)).previous)
        let wrapped = try XCTUnwrap(song(0, repeatMode: 2, duration: 90))
        XCTAssertTrue(wrapped.previous && wrapped.next && wrapped.seek)
    }

    func testRemoteQueueSettingsRequireAnActiveSongAndRespectManualOrdering() throws {
        var order = UpcomingOrder(count: 3)
        func options(_ index: Int, preview: Bool = false) -> RemoteQueueOptions? {
            RemoteQueueOptions(current: index, count: 3, preview: preview, repeatMode: 2, order: order)
        }
        XCTAssertNil(options(-1))
        XCTAssertNil(options(3))
        XCTAssertNil(options(0, preview: true))
        let initial = try XCTUnwrap(options(0))
        XCTAssertEqual(initial.repeatMode, 2)
        XCTAssertTrue(initial.shouldToggle(true))
        XCTAssertFalse(initial.shouldToggle(false))
        XCTAssertFalse(try XCTUnwrap(options(1)).shouldToggle(true))
        _ = order.toggle(0)
        let active = try XCTUnwrap(options(2))
        XCTAssertTrue(active.shouldToggle(false))
        XCTAssertFalse(active.shouldToggle(true))
    }

    func testRemoteEchoDoesNotCancelTheFirstToggle() {
        var events = TVPlayPause()
        XCTAssertTrue(events.accept(.system, at: 10))
        XCTAssertFalse(events.accept(.view, at: 10.04))
        XCTAssertTrue(events.accept(.view, at: 10.08))
        XCTAssertFalse(events.accept(.system, at: 10.12))
        XCTAssertTrue(events.accept(.system, at: 11))
        XCTAssertTrue(events.accept(.system, at: 11.02))
        XCTAssertTrue(events.accept(.view, at: 12))
    }
}
