import Foundation
import XCTest
@testable import OtoHariCore
@testable import OtoHariPlayback

final class PlaybackWindowTests: XCTestCase {
    let a = Track(id: "a", title: "A", artistName: "", albumId: "", albumTitle: "")
    let b = Track(id: "b", title: "B", artistName: "", albumId: "", albumTitle: "")

    func testRetryOriginalFLACOnlyForStartupRangeOrDecoderFailure() {
        var song = a
        song.format = "FLAC"
        let direct = PlaybackSource(index: 0, track: song, quality: StreamQuality())
        for problem in [PlaybackProblem.range, .decoder, .http(416)] {
            XCTAssertTrue(direct.retryAsFile(problem: problem, position: 0, metered: false))
            XCTAssertFalse(direct.retryAsFile(problem: problem, position: 0, metered: true))
            XCTAssertFalse(direct.retryAsFile(problem: problem, position: 25, metered: false))
        }
        for problem in [PlaybackProblem.network, .secureConnection, .http(401), .http(403), .http(429),
                        .localFile, .audioSession, .response, .conversion, .stopped] {
            XCTAssertFalse(direct.retryAsFile(problem: problem, position: 0, metered: false))
        }
        let saved = SavedTrack(track: song, file: URL(fileURLWithPath: "/flac"), bytes: 10, automatic: false)
        for other in [PlaybackSource(index: 0, track: song, quality: StreamQuality(codec: .mp3, kbps: 320)),
                      PlaybackSource(index: 0, track: song, saved: saved, quality: StreamQuality()),
                      PlaybackSource(index: 0, track: b, quality: StreamQuality())] {
            XCTAssertFalse(other.retryAsFile(problem: .decoder, position: 0, metered: false))
        }
    }

    func testCellularBufferDefaultsOnAndPreservesAnExplicitOptOutPerListener() throws {
        let suite = "test.buffer." + UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        XCTAssertTrue(SongBuffer.cellularPreference(in: defaults, owner: "first"))
        defaults.set(false, forKey: "first.bufferOnCellular")
        XCTAssertFalse(SongBuffer.cellularPreference(in: defaults, owner: "first"))
        XCTAssertTrue(SongBuffer.cellularPreference(in: defaults, owner: "second"))
        defaults.set(true, forKey: "first.bufferOnCellular")
        XCTAssertTrue(SongBuffer.cellularPreference(in: defaults, owner: "first"))
    }

    func testCellularReadAheadRespectsPreferenceAndLowDataMode() {
        for enabled in [false, true] {
            for expensive in [false, true] {
                XCTAssertEqual(SongBuffer.allowsReadAhead(route: .cellular, constrained: false,
                    expensive: expensive, cellular: enabled), enabled)
                for route: StreamRecovery.Route? in [.wifi, .ethernet, .cellular, .other, nil] {
                    XCTAssertFalse(SongBuffer.allowsReadAhead(route: route, constrained: true,
                        expensive: expensive, cellular: enabled))
                }
                for route: StreamRecovery.Route in [.wifi, .ethernet] {
                    XCTAssertEqual(SongBuffer.allowsReadAhead(route: route, constrained: false,
                        expensive: expensive, cellular: enabled), !expensive)
                }
                for route: StreamRecovery.Route? in [.other, nil] {
                    XCTAssertFalse(SongBuffer.allowsReadAhead(route: route, constrained: false,
                        expensive: expensive, cellular: enabled))
                }
            }
        }
    }

    func testSongBufferUsesDeliveredSizeAndLeavesConstrainedNetworksToTheSystem() {
        let mib: Int64 = 1024 * 1024
        XCTAssertEqual(SongBuffer.seconds(duration: 240, bytes: 30 * mib, enabled: true), 240)
        XCTAssertEqual(SongBuffer.seconds(duration: 240, bytes: 96 * mib, enabled: true), 120)
        XCTAssertEqual(SongBuffer.seconds(duration: 7200, bytes: 180 * mib, enabled: true), 300)
        XCTAssertEqual(SongBuffer.seconds(duration: 240, bytes: 30 * mib, enabled: false), 0)
        XCTAssertEqual(SongBuffer.seconds(duration: 240, bytes: nil, enabled: true), 0)
        XCTAssertEqual(SongBuffer.seconds(duration: .nan, bytes: 10, enabled: true), 0)
        XCTAssertEqual(SongBuffer.seconds(duration: 240, bytes: 0, enabled: true), 0)
    }

    func testPreloadRetriesOnlyOneConfirmedTransportFailureForTheSameSource() {
        let song = PlaybackSource(index: 1, track: a, quality: StreamQuality())
        let other = PlaybackSource(index: 1, track: b, quality: StreamQuality())
        let first = NextPreparationFailure(song, transportFailure: true, now: 10)
        XCTAssertEqual(first.status, .fadeWaiting)
        XCTAssertTrue(first.blocks(song, now: 11.9))
        XCTAssertFalse(first.blocks(song, now: 12))
        XCTAssertFalse(first.blocks(other, now: 10))
        let second = NextPreparationFailure(song, transportFailure: true, previous: first, now: 12)
        XCTAssertTrue(second.blocks(song, now: 120))
        XCTAssertEqual(second.status, .fadeNextFailed)
        XCTAssertTrue(NextPreparationFailure(song, now: 10).blocks(song, now: 120))
        let saved = SavedTrack(track: a, file: URL(fileURLWithPath: "/song"), bytes: 42, automatic: false)
        let file = PlaybackSource(index: 1, track: a, saved: saved, quality: StreamQuality())
        XCTAssertFalse(second.blocks(file, now: 12))
        XCTAssertTrue(NextPreparationFailure(file, transportFailure: true, now: 10).blocks(file, now: 120))
    }

    func testSavedAudioRemembersItsOriginEvenAfterPromotion() {
        let file = URL(fileURLWithPath: "/song")
        let quality = StreamQuality(codec: .mp3, kbps: 320)
        func prepared(_ saved: SavedTrack) -> PlaybackSource {
            PlaybackSource(index: 0, track: a, saved: saved, quality: quality, wifi: true)
        }
        let cache = prepared(SavedTrack(track: a, file: file, bytes: 42, automatic: false, cached: true))
        let auto = prepared(SavedTrack(track: a, file: file, bytes: 42, automatic: true))
        let manual = prepared(SavedTrack(track: a, file: file, bytes: 42, automatic: false))
        XCTAssertEqual(cache, manual)
        XCTAssertEqual(auto, manual)
        XCTAssertEqual(cache.localSource, "Playback cache")
        XCTAssertEqual(auto.localSource, "Automatic download")
        XCTAssertEqual(manual.localSource, "Manual download")
        XCTAssertNil(cache.wifi)
        XCTAssertEqual(cache.quality, StreamQuality())
        let wrongSong = prepared(SavedTrack(track: b, file: file, bytes: 42, automatic: false))
        XCTAssertNil(wrongSong.localSource)
        XCTAssertNil(wrongSong.file)
        XCTAssertEqual(wrongSong.wifi, true)
        XCTAssertEqual(wrongSong.quality, quality)
    }

    func testSignalReportsActualRequestWithoutInvalidatingPreparedAudio() {
        let quality = StreamQuality(codec: .opus, kbps: 320)
        let first = PlaybackSource(index: 0, track: a, quality: quality, wifi: true)
        let second = PlaybackSource(index: 0, track: a, quality: quality, wifi: false)
        XCTAssertEqual(first, second)
        let refused = StreamDelivery(quality: quality, wifi: first.wifi, opusSupported: false, result: .declined)
        XCTAssertEqual(refused.requested, "MP3 · 320 kbps")
        XCTAssertEqual(refused.profile, "Wi-Fi")
        XCTAssertEqual(refused.response, "Original after conversion declined")
        let direct = StreamDelivery(quality: quality, wifi: second.wifi, opusSupported: true, result: .direct)
        XCTAssertEqual(direct.requested, "Opus · 320 kbps")
        XCTAssertEqual(direct.response, "Original file")
        XCTAssertEqual(direct.profile, "Mobile data")
        let unknown = StreamDelivery(quality: quality, wifi: nil, opusSupported: true, result: nil)
        XCTAssertNil(unknown.response)
        XCTAssertTrue(unknown.profile.contains("unknown"))
    }

    func testPreviousRestartsOnlyWhenSeekableAndRespectsRepeatAtTheStart() {
        func restart(_ seconds: Double?, index: Int = 1, count: Int = 2, repeatMode: Int = 0) -> Bool {
            PlaybackSource.shouldRestart(index: index, count: count, repeatMode: repeatMode, position: seconds)
        }
        XCTAssertTrue(restart(3.001))
        XCTAssertFalse(restart(3))
        XCTAssertFalse(restart(0))
        XCTAssertFalse(restart(nil, index: 0))
        XCTAssertFalse(restart(.nan))
        XCTAssertFalse(restart(9, index: 0, count: 0))
        XCTAssertTrue(restart(1, index: 0))
        XCTAssertTrue(restart(1, index: 0, repeatMode: 1))
        XCTAssertFalse(restart(1, index: 0, repeatMode: 2))
        XCTAssertTrue(restart(4, index: 0, repeatMode: 2))
        XCTAssertTrue(restart(1, index: 0, count: 1, repeatMode: 2))
    }

    func testConvertedQueueRetainsOffsetUntilReadyAndHonorsPauseDuringSeek() throws {
        var seek = PlaybackSeek()
        seek.set(55.123)
        XCTAssertNil(seek.begin(ready: false))
        for clock in [0, Double.nan, 2.5] {
            XCTAssertEqual(seek.position(clock: clock, previous: 0), 55.123)
        }
        let request = try XCTUnwrap(seek.begin(ready: true))
        XCTAssertEqual(request.seconds, 55.123)
        XCTAssertNil(seek.begin(ready: true))
        XCTAssertEqual(seek.complete(request.id, finished: true, playing: false), .stayPaused)
        XCTAssertFalse(seek.pending)
        XCTAssertEqual(seek.position(clock: .nan, previous: 55.123), 55.123)
        XCTAssertEqual(seek.position(clock: 56, previous: 55.123), 56)
    }

    func testPendingSeekDoesNotSampleTheDecoderClock() throws {
        var seek = PlaybackSeek()
        var samples = 0
        func sample() -> Double { samples += 1; return 7 }
        seek.set(19)
        XCTAssertEqual(seek.position(clock: sample(), previous: 3), 19)
        let request = try XCTUnwrap(seek.begin(ready: true))
        XCTAssertEqual(seek.position(clock: sample(), previous: 3), 19)
        XCTAssertEqual(samples, 0)
        XCTAssertEqual(seek.complete(request.id, finished: true, playing: true), .resume)
        XCTAssertEqual(seek.position(clock: .nan, previous: 19), 19)
        XCTAssertEqual(seek.position(clock: sample(), previous: 19), 7)
        XCTAssertEqual(samples, 1)
    }

    func testOnlyLatestSeekMayStartPlayback() throws {
        var seek = PlaybackSeek()
        seek.set(5)
        let old = try XCTUnwrap(seek.begin(ready: true))
        seek.set(12)
        seek.set(22)
        XCTAssertNil(seek.begin(ready: true))
        XCTAssertEqual(seek.complete(old.id, finished: false, playing: true), .seekAgain)
        let latest = try XCTUnwrap(seek.begin(ready: true))
        XCTAssertEqual(latest.seconds, 22)
        XCTAssertEqual(seek.complete(old.id, finished: true, playing: true), .ignore)
        XCTAssertEqual(seek.complete(latest.id, finished: true, playing: true), .resume)
        XCTAssertEqual(seek.complete(latest.id, finished: true, playing: true), .ignore)
    }

    func testMissedScrubRetriesBeforeResumingAndKeepsTheRequestedTime() throws {
        for playing in [true, false] {
            for landed in [0.0, 57.678, 60.743, 128.0] {
                var seek = PlaybackSeek()
                seek.set(60)
                let first = try XCTUnwrap(seek.begin(ready: true))
                XCTAssertEqual(seek.complete(first.id, finished: true, playing: playing, landed: landed), .seekAgain)
                XCTAssertEqual(seek.position(clock: landed, previous: 0), 60)
                let retry = try XCTUnwrap(seek.begin(ready: true))
                XCTAssertNotEqual(first.id, retry.id)
                XCTAssertEqual(retry.seconds, 60)
                XCTAssertEqual(seek.complete(first.id, finished: true, playing: playing), .ignore)
                XCTAssertEqual(seek.complete(retry.id, finished: true, playing: playing, landed: 60.001),
                               playing ? .resume : .stayPaused)
                XCTAssertFalse(seek.pending)
            }
        }
    }

    func testScrubWhileCorrectingAlwaysPrefersLatestTarget() throws {
        var seek = PlaybackSeek()
        seek.set(150)
        let first = try XCTUnwrap(seek.begin(ready: true))
        XCTAssertEqual(seek.complete(first.id, finished: false, playing: true), .seekAgain)
        let retry = try XCTUnwrap(seek.begin(ready: true))
        seek.set(37)
        seek.set(12.25)
        XCTAssertEqual(seek.complete(retry.id, finished: true, playing: true, landed: 150), .seekAgain)
        let newest = try XCTUnwrap(seek.begin(ready: true))
        XCTAssertEqual(newest.seconds, 12.25)
        XCTAssertEqual(seek.complete(newest.id, finished: true, playing: false, landed: 12.26), .stayPaused)
    }

    func testRestrictedSeekDoesNotLoopOrPersistAnOffsetThatWasNeverReached() throws {
        var seek = PlaybackSeek()
        seek.set(70)
        for attempt in 0..<2 {
            let request = try XCTUnwrap(seek.begin(ready: true))
            XCTAssertEqual(seek.complete(request.id, finished: true, playing: true, landed: 30),
                           attempt == 0 ? .seekAgain : .resume)
        }
        XCTAssertFalse(seek.pending)
        XCTAssertEqual(seek.position(clock: 30, previous: 70), 30)
    }

    func testRouteChangeCancelsSeekWithoutFailingHealthyTrack() throws {
        for playing in [true, false] {
            var seek = PlaybackSeek()
            seek.set(60)
            let request = try XCTUnwrap(seek.begin(ready: true))
            XCTAssertEqual(seek.complete(request.id, finished: false, playing: playing), .seekAgain)
            let retry = try XCTUnwrap(seek.begin(ready: true))
            XCTAssertEqual(seek.complete(retry.id, finished: false, playing: playing),
                           playing ? .resume : .stayPaused)
            XCTAssertFalse(seek.pending)
            XCTAssertEqual(seek.position(clock: 15, previous: 60), 15)
        }
    }

    func testStaleOrFailedSeekDoesNotResumeRepeatedTrack() throws {
        var seek = PlaybackSeek()
        seek.set(60)
        let first = try XCTUnwrap(seek.begin(ready: true))
        seek = PlaybackSeek()
        seek.set(60)
        let second = try XCTUnwrap(seek.begin(ready: true))
        XCTAssertEqual(seek.complete(first.id, finished: true, playing: true), .ignore)
        XCTAssertTrue(seek.pending)
        XCTAssertEqual(seek.complete(second.id, finished: false, playing: true, itemFailed: true), .failed)
        XCTAssertFalse(seek.pending)
    }

    func testTrackDurationAliasesRejectBooleanAndInvalidPrimaryFields() throws {
        let data = Data(#"{"duration_seconds":true,"duration":-1,"duration_s":90.25}"#.utf8)
        let row = try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String: Any])
        XCTAssertEqual(row.trackLength, 90.25)
        XCTAssertNil((["duration": true] as [String: Any]).trackLength)
        XCTAssertEqual((["duration": 45.5, "duration_seconds": 12] as [String: Any]).trackLength, 12)
    }

    func testRecoveredLengthRestoresOnlyPlayingOccurrenceAndAllowsPausedSeek() throws {
        let savedID = UUID()
        let state = QueueSnapshot(tracks: [a, b, a], index: 2, offsetMs: 55123, repeatMode: 1,
                                  next: nil, savedID: savedID)
        for bad in [Double.nan, .infinity, -1, 0, 0.0001, 604801] {
            XCTAssertEqual(state.withPlaybackDuration(trackID: "a", seconds: bad), state)
        }
        XCTAssertEqual(state.withPlaybackDuration(trackID: "b", seconds: 8), state)
        let updated = state.withPlaybackDuration(trackID: "a", seconds: 90.25)
        XCTAssertNil(state.tracks[2].durationSeconds)
        XCTAssertEqual(updated.withPlaybackDuration(trackID: "a", seconds: 10), updated)
        let restored = try XCTUnwrap(QueueSnapshot.decode(try XCTUnwrap(updated.encoded())))
        XCTAssertEqual(restored.savedID, savedID)
        XCTAssertEqual(restored.repeatMode, 1)
        XCTAssertNil(restored.tracks[0].durationSeconds)
        let paused = PausedTimeline(track: restored.tracks[restored.index], offset: Double(restored.offsetMs) / 1000)
        XCTAssertEqual(paused.position, 55.123)
        XCTAssertEqual(paused.duration, 90.25)
        XCTAssertEqual(paused.seek(23), 23)
    }

    func testCacheGetsAHeadStartWithoutReplacingReadyAudioOrBlockingFades() {
        let source = PlaybackSource(index: 1, track: b, quality: StreamQuality())
        let file = URL(fileURLWithPath: "/cached")
        let cached = SavedTrack(track: b, file: file, bytes: 42, automatic: false, cached: true)
        let saved = PlaybackSource(index: 1, track: b, saved: cached, quality: StreamQuality())
        func ready(_ song: PlaybackSource, _ position: Double, _ speed: Float = 1) -> Bool {
            song.shouldPrepare(playing: true, duration: 180, position: position, speed: speed,
                               metered: false, readingAhead: true)
        }
        XCTAssertFalse(ready(source, 0))
        XCTAssertTrue(ready(source, 125))
        XCTAssertTrue(ready(source, 70, 2))
        XCTAssertTrue(ready(saved, 0))
        XCTAssertTrue(source.canKeepPrepared(for: saved))
        XCTAssertFalse(source.canKeepPrepared(for: PlaybackSource(index: 2, track: b, saved: cached, quality: StreamQuality())))
        XCTAssertFalse(source.canKeepPrepared(for: PlaybackSource(index: 1, track: a, saved: SavedTrack(track: a, file: file, bytes: 42, automatic: false), quality: StreamQuality())))
        XCTAssertFalse(saved.canKeepPrepared(for: source))
    }

    func testGuardRepeatAndFinalSleepTrack() {
        func next(_ index: Int, _ mode: Int = 0, _ sleep: Int = 0) -> Int? {
            PlaybackSource.next(index: index, count: 2, repeatMode: mode, sleepTracks: sleep)
        }
        XCTAssertNil(next(-1))
        XCTAssertNil(next(2))
        XCTAssertNil(next(1))
        XCTAssertEqual(next(0), 1)
        XCTAssertEqual(next(1, 1), 1)
        XCTAssertEqual(next(1, 2), 0)
        for mode in 0...2 { XCTAssertNil(next(0, mode, 1)) }
        var timer = SleepTimer()
        timer.start(2, minutes: false, finish: false)
        XCTAssertEqual(next(0, 0, timer.tracks), 1)
        XCTAssertFalse(timer.transition(automatic: true))
        XCTAssertNil(next(1, 2, timer.tracks))
        XCTAssertTrue(timer.transition(automatic: true))
    }

    func testUpcomingAndExplicitSkipUseOccurrencePositions() {
        func upcoming(_ index: Int, _ count: Int, _ mode: Int = 0, _ sleep: Int = 0) -> [Int] {
            PlaybackSource.upcoming(index: index, count: count, repeatMode: mode, sleepTracks: sleep)
        }
        XCTAssertEqual(upcoming(0, 0, 2), [])
        XCTAssertEqual(upcoming(-1, 2), [])
        XCTAssertEqual(upcoming(0, 9), [1, 2, 3])
        XCTAssertEqual(upcoming(1, 3), [2])
        XCTAssertEqual(upcoming(1, 3, 1), [1])
        XCTAssertEqual(upcoming(1, 3, 2), [2, 0, 1])
        XCTAssertEqual(upcoming(1, 2, 2), [0, 1])
        XCTAssertEqual(upcoming(3, 4, 2, 2), [0])
        for mode in 0...2 { XCTAssertEqual(upcoming(1, 4, mode, 1), []) }
        XCTAssertEqual(PlaybackSource.skip(index: 0, count: 3, repeatMode: 1, forward: true), 1)
        XCTAssertEqual(PlaybackSource.skip(index: 0, count: 3, repeatMode: 2, forward: false), 2)
        XCTAssertEqual(PlaybackSource.skip(index: 2, count: 3, repeatMode: 2, forward: true), 0)
        XCTAssertNil(PlaybackSource.skip(index: 2, count: 3, repeatMode: 0, forward: true))
    }

    func testFinalClockUsesOnlyAValidDecodedDuration() {
        XCTAssertEqual(PlaybackEnd.finalTime(decodedDuration: 32), 32)
        XCTAssertEqual(PlaybackEnd.finalTime(decodedDuration: 203.375), 203.375)
        for invalid in [Double.nan, .infinity, -.infinity, 0, -1, 604801] {
            XCTAssertNil(PlaybackEnd.finalTime(decodedDuration: invalid))
        }
    }

    func testConfirmedEndWaitsForPromotionAndFallbackFiresOnce() {
        let now = ContinuousClock.now
        var end = PlaybackEnd()
        XCTAssertFalse(end.takeIfOverdue(now: now))
        end.reported(now: now)
        XCTAssertFalse(end.takeIfOverdue(now: now.advanced(by: .milliseconds(499))))
        end.reported(now: now.advanced(by: .milliseconds(499)))
        XCTAssertTrue(end.takeIfOverdue(now: now.advanced(by: .milliseconds(500))))
        XCTAssertFalse(end.takeIfOverdue(now: now.advanced(by: .seconds(1))))
    }

    func testScrubAwayFromTheEndCancelsOldQueueAdvance() {
        let now = ContinuousClock.now
        var end = PlaybackEnd()
        end.reported(now: now)
        end.cancel()
        XCTAssertFalse(end.takeIfOverdue(now: now.advanced(by: .seconds(8))))
    }

    func testOnlyPromoteActualNextOccurrence() {
        let successor = PlaybackSource(index: 1, track: b, quality: StreamQuality())
        func result(_ queue: [Track], repeatMode: Int = 0, playing: Bool = true, sleep: Bool = false) -> PlaybackSource.Boundary {
            PlaybackSource.boundary(index: 0, queue: queue, repeatMode: repeatMode, advanced: successor, playing: playing, sleep: sleep)
        }
        XCTAssertEqual(result([a, b]), .promote)
        XCTAssertEqual(result([b, b], playing: false), .promote)
        XCTAssertEqual(result([b, b], repeatMode: 1), .select(0))
        XCTAssertEqual(result([a, a, b]), .select(1))
        XCTAssertEqual(result([a, a, b], playing: false), .stop)
        XCTAssertEqual(result([a]), .stop)
        XCTAssertEqual(result([a, b], sleep: true), .stop)
        XCTAssertEqual(PlaybackSource.boundary(index: 0, queue: [a,b], repeatMode: 0, advanced: nil,
                                               playing: true, sleep: false), .select(1))
    }

    func testOfflineAndMeteredLookahead() {
        let file = URL(fileURLWithPath: "/saved.flac")
        func item(_ codec: Codec, _ url: URL? = nil) -> PlaybackSource {
            let saved = url.map { SavedTrack(track: a, file: $0, bytes: 42, automatic: false) }
            return PlaybackSource(index: 0, track: a, saved: saved, quality: StreamQuality(codec: codec))
        }
        func ready(_ source: PlaybackSource, at position: Double, speed: Float = 1, playing: Bool = true,
                   metered: Bool = false, duration: Double = 120) -> Bool {
            source.shouldPrepare(playing: playing, duration: duration, position: position, speed: speed, metered: metered)
        }
        XCTAssertEqual(item(.original, file), item(.mp3, file))
        XCTAssertNotEqual(item(.mp3), item(.mp3, file))
        XCTAssertNotEqual(item(.original), item(.mp3))
        XCTAssertFalse(ready(item(.original), at: 0, playing: false))
        XCTAssertTrue(ready(item(.original), at: 0))
        XCTAssertFalse(ready(item(.original), at: 0, metered: true))
        XCTAssertTrue(ready(item(.original, file), at: 0, metered: true))
        XCTAssertFalse(ready(item(.opus), at: 0, duration: .nan))
        XCTAssertFalse(ready(item(.mp3), at: 89))
        XCTAssertTrue(ready(item(.original), at: 90, metered: true))
        XCTAssertTrue(ready(item(.mp3), at: 60, speed: 2))
        XCTAssertFalse(ready(item(.mp3), at: 90, speed: 0.5))
    }

    @MainActor
    func testPendingSongReceivesAnalysisAndTransientErrorsCanRetry() async {
        let cache = LoudnessCache()
        let loaded = expectation(description: "Refresh prepared deck")
        let first = expectation(description: "Transient error")
        let retry = expectation(description: "Retry succeeds")
        cache.update(current: "a", next: "b", fetch: { id in
            if id == "a" { first.fulfill(); throw URLError(.timedOut) }
            return Loudness(trackGain: -6)
        }) { loaded.fulfill() }
        await fulfillment(of: [loaded, first], timeout: 2)
        XCTAssertEqual(cache.value("b").trackGain, -6)
        cache.update(current: "a", next: "b", fetch: { id in
            XCTAssertEqual(id, "a")
            return Loudness(trackGain: -3)
        }) { retry.fulfill() }
        await fulfillment(of: [retry], timeout: 2)
        XCTAssertEqual(cache.value("a").trackGain, -3)
    }
}
