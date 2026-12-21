import XCTest
@testable import OtoHariCore

final class QueueSnapshotTests: XCTestCase {
    private let song = Track(id: "123", title: "Title", artistName: "Artist", albumId: "", albumTitle: "")

    func testOnlyOfflineFailuresMayReuseTheSameSavedProfile() async throws {
        let key = "pins.v1." + String(repeating: "f", count: 64)
        let result = try await resolveProfile(fetch: { throw URLError(.notConnectedToInternet) }, cached: { key })
        XCTAssertEqual(result.key, key)
        XCTAssertTrue(result.offline)
        let live = try await resolveProfile(fetch: { "server" }, cached: { XCTFail("Unexpected cache"); return key })
        XCTAssertFalse(live.offline)
        XCTAssertEqual(live.key, "server")
        do {
            _ = try await resolveProfile(fetch: { throw URLError(.cannotConnectToHost) }, cached: { nil })
            XCTFail("Missing cache")
        } catch is URLError {}
        do {
            _ = try await resolveProfile(fetch: { throw URLError(.cancelled) }, cached: { key })
            XCTFail("Cancelled")
        } catch is URLError {}
        do {
            _ = try await resolveProfile(fetch: { throw DNError.signedOut }, cached: { key })
            XCTFail("Expected sign-out")
        } catch DNError.signedOut {}
        do {
            _ = try await resolveProfile(fetch: { throw URLError(.timedOut) }, cached: { "../files" })
            XCTFail("Invalid cache")
        } catch is URLError {}
    }

    func testSavedQueueReviewRespectsOccurrencesAndRechecksDownloads() throws {
        let other = Track(id: "other", title: "", artistName: "", albumId: "", albumTitle: "")
        var order = UpcomingOrder(count: 1)
        order.insert(at: 1, count: 3, playNext: true)
        let queue = QueueSnapshot(tracks: [song, other, song, other], index: 0, offsetMs: 42700,
                                  repeatMode: 2, next: nil, order: order)
        let pick = QueueHit(2, song)
        let review = try XCTUnwrap(queue.savedStart(pick, downloads: [song.id, other.id]))
        XCTAssertEqual(review.index, 2)
        XCTAssertEqual(review.offsetMs, 0)
        XCTAssertEqual(review.repeatMode, 2)
        XCTAssertEqual(review.order?.picked(1), false)
        XCTAssertEqual(review.order?.picked(2), false)
        XCTAssertEqual(review.order?.picked(3), true)
        XCTAssertEqual(queue.order?.picked(1), true)
        XCTAssertEqual(queue.savedStart(QueueHit(0, song))?.offsetMs, 42700)
        XCTAssertNil(queue.savedStart(pick, downloads: [song.id]))
        XCTAssertNil(queue.savedStart(QueueHit(2, other)))
        XCTAssertNil(queue.savedStart(QueueHit(4, song)))
    }

    func testOfflineQueueReviewKeepsOccurrenceAndLatestPausePoint() throws {
        let missing = Track(id: "other", title: "", artistName: "", albumId: "", albumTitle: "")
        let generation = UUID(), token = UUID(), saved = UUID()
        var order = UpcomingOrder(count: 3)
        order.insert(at: 3, count: 1, playNext: true)
        func queue(_ index: Int, _ time: Int64) -> QueueSnapshot {
            QueueSnapshot(tracks: [song, missing, song, song], index: index, offsetMs: time,
                          repeatMode: 2, next: nil, order: order, savedID: saved)
        }
        let source = queue(2, 42700)
        let review = try XCTUnwrap(OfflineQueueReview(source, queueID: generation, token: token, ids: [song.id]))
        let kept = try XCTUnwrap(review.confirm(queue(2, 49007), queueID: generation, token: token, ids: [song.id, "unrelated"]))
        XCTAssertEqual(review.total, 4)
        XCTAssertEqual(kept.tracks.count, 3)
        XCTAssertEqual(kept.index, 1)
        XCTAssertEqual(kept.offsetMs, 49007)
        XCTAssertEqual(kept.order?.picked(2), true)
        XCTAssertNil(kept.savedID)
        XCTAssertEqual(QueueSnapshot.decode(try XCTUnwrap(source.recoveryData())), source)
        let skipped = try XCTUnwrap(OfflineQueueReview(queue(1, 42700), queueID: generation, token: token, ids: [song.id]))
        XCTAssertEqual(skipped.result.index, 1)
        XCTAssertEqual(skipped.result.offsetMs, 0)
    }

    func testOfflineEditRefusesStaleAndIncompleteQueues() throws {
        let other = Track(id: "other", title: "", artistName: "", albumId: "", albumTitle: "")
        let generation = UUID(), token = UUID()
        let next = QueueContinuation(cursor: "page", favorites: false, recent: false, source: nil, term: "", shuffle: false)
        func queue(_ index: Int, _ page: QueueContinuation? = nil) -> QueueSnapshot {
            QueueSnapshot(tracks: [song, other, song], index: index, offsetMs: 1000, repeatMode: 2, next: page)
        }
        let source = queue(1)
        XCTAssertNil(OfflineQueueReview(queue(1, next), queueID: generation, token: token, ids: [song.id]))
        let trimmed = QueueSnapshot(tracks: source.tracks, index: 1, offsetMs: 1000, repeatMode: 2, next: nil, windowStart: 1948)
        XCTAssertNil(OfflineQueueReview(trimmed, queueID: generation, token: token, ids: [song.id]))
        XCTAssertNil(OfflineQueueReview(source, queueID: generation, token: token, ids: []))
        XCTAssertNil(OfflineQueueReview(source, queueID: generation, token: token, ids: [song.id, other.id]))
        let edit = try XCTUnwrap(OfflineQueueReview(source, queueID: generation, token: token, ids: [song.id]))
        XCTAssertNil(edit.confirm(source, queueID: UUID(), token: token, ids: [song.id]))
        XCTAssertNil(edit.confirm(source, queueID: generation, token: UUID(), ids: [song.id]))
        XCTAssertNil(edit.confirm(queue(2), queueID: generation, token: token, ids: [song.id]))
        XCTAssertNil(edit.confirm(source, queueID: generation, token: token, ids: []))
        XCTAssertNil(edit.confirm(source, queueID: generation, token: token, ids: [song.id, other.id]))
    }

    func testSavedQueueWithMissingTailKeepsTheLastAvailableOccurrence() throws {
        let other = Track(id: "other", title: "", artistName: "", albumId: "", albumTitle: "")
        let order = try UpcomingOrder(earlier: 5, original: [0, 2, 4, 1, 3], priority: [], current: 3)
        let queue = QueueSnapshot(tracks: [song, other, song, other, other], index: 3, offsetMs: 42700,
                                  repeatMode: 2, next: nil, order: order)
        let restored = try XCTUnwrap(queue.downloaded([song.id], restoringSavedQueue: true))
        XCTAssertEqual(restored.index, 1)
        XCTAssertEqual(restored.offsetMs, 0)
        XCTAssertEqual(restored.tracks, [song, song])
        XCTAssertEqual(restored.repeatMode, 2)
        XCTAssertEqual(restored.order?.shuffled, true)
        XCTAssertEqual(queue.downloaded([song.id])?.index, 0)
        XCTAssertEqual(queue.index, 3)
        XCTAssertEqual(queue.offsetMs, 42700)
    }

    func testDownloadedOnlyResumesOccurrenceOrSkipsMissingRows() throws {
        let other = Track(id: "other", title: "", artistName: "", albumId: "", albumTitle: "")
        let tracks = [song, other, song, other]
        let original = QueueSnapshot(tracks: tracks, index: 2, offsetMs: 42700, repeatMode: 2, next: nil)
        let saved = try XCTUnwrap(original.downloaded([song.id]))
        XCTAssertEqual(saved.tracks, [song, song])
        XCTAssertEqual(saved.index, 1)
        XCTAssertEqual(saved.offsetMs, 42700)
        XCTAssertEqual(saved.repeatMode, 2)
        let advanced = try XCTUnwrap(original.downloaded([other.id]))
        XCTAssertEqual(advanced.index, 1)
        XCTAssertEqual(advanced.offsetMs, 0)
        let last = QueueSnapshot(tracks: tracks, index: 3, offsetMs: 1000, repeatMode: 0, next: nil)
        XCTAssertEqual(last.downloaded([song.id])?.index, 0)
        XCTAssertNil(original.downloaded([]))
    }

    func testRestoresSecondCopyAndPaging() throws {
        let next = QueueContinuation(cursor: "random", favorites: false, recent: false,
                                     source: Pin(.artist, "band", "Band"), term: "mix", shuffle: true)
        let state = QueueSnapshot(tracks: [song, song], index: 1, offsetMs: 42700, repeatMode: 2, next: next)
        XCTAssertEqual(QueueSnapshot.decode(try XCTUnwrap(state.encoded())), state)
    }

    func testMoveOnlyAffectsTheSelectedOccurrence() throws {
        let other = Track(id: "other", title: "", artistName: "", albumId: "", albumTitle: "")
        let input = [song, other, song, other]
        let moved = try XCTUnwrap(movingUpcoming(input, current: 0, from: 2, to: 1))
        XCTAssertEqual(moved, [song, song, other, other])
        XCTAssertEqual(movingUpcoming(moved, current: 0, from: 1, to: 2), input)
        XCTAssertNil(movingUpcoming(input, current: 1, from: 2, to: 1))
        XCTAssertNil(movingUpcoming(input, current: 1, from: 0, to: 2))
        XCTAssertNil(movingUpcoming(input, current: 1, from: 2, to: 4))
    }

    func testRejectsCorruptAndFutureQueues() throws {
        let state = QueueSnapshot(tracks: [song], index: 0, offsetMs: 5, repeatMode: 0, next: nil)
        let data = try XCTUnwrap(state.encoded())
        let original = try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String: Any])
        for (field, value) in ["version": 2, "index": 1, "repeatMode": 5, "offsetMs": -1] {
            var invalid = original
            invalid[field] = value
            XCTAssertNil(QueueSnapshot.decode(try JSONSerialization.data(withJSONObject: invalid)))
        }
        XCTAssertNil(QueueSnapshot.decode(Data(String(decoding: data, as: UTF8.self).replacingOccurrences(of: "123", with: "..").utf8)))
        XCTAssertNil(QueueSnapshot.decode(Data(count: QueueSnapshot.maxBytes + 1)))
        XCTAssertNil(QueueSnapshot.decode(Data()))
    }

    func testLiveQueueRestoresCommittedStationAndSavedIdentity() throws {
        var radio = Station(radio: try XCTUnwrap(song.soundRadio))
        for i in 0..<60 { radio = radio.voting("id" + String(i), .more) }
        radio = radio.voting("avoid", .less)
        XCTAssertEqual(radio.more.count, 50)
        let seed = Track(id: "original", title: "Seed", artistName: "", albumId: "", albumTitle: "")
        for station in [radio] + SoundPattern.allCases.map({ Station($0, seed: seed) }) {
            let live = QueueSnapshot(tracks: [song, song], index: 1, offsetMs: 42700, repeatMode: 0, next: nil,
                station: StationResume(station, exhausted: station == radio), savedID: UUID())
            let restored = try XCTUnwrap(QueueSnapshot.decode(try XCTUnwrap(live.recoveryData())))
            XCTAssertEqual(restored, live)
            XCTAssertEqual(restored.station?.station.patternFor(seed.id), station.pattern)
            XCTAssertNil(restored.station?.station.patternFor(song.id))
            XCTAssertNil(live.encoded(named: true))
            let offline = try XCTUnwrap(live.downloaded([song.id]))
            XCTAssertNil(offline.station)
            XCTAssertNil(offline.savedID)
        }
    }

    func testUnknownOrDamagedFeedStillLoadsOrdinaryQueue() throws {
        let radio = Station(radio: try XCTUnwrap(song.soundRadio)).voting("avoid", .less)
        let live = QueueSnapshot(tracks: [song], index: 0, offsetMs: 300, repeatMode: 0, next: nil,
            station: StationResume(radio, exhausted: false))
        let data = try XCTUnwrap(live.encoded())
        var row = try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String: Any])
        let station = try XCTUnwrap(row["station"] as? [String: Any])
        let corrupt: [(String, Any)] = [("version", 2), ("seed", []), ("more", ["avoid"]),
            ("less", (0...50).map { "id" + String($0) }), ("more", [".."])]
        for (field, value) in corrupt {
            var invalid = station
            invalid[field] = value
            row["station"] = invalid
            let restored = try XCTUnwrap(QueueSnapshot.decode(JSONSerialization.data(withJSONObject: row)))
            XCTAssertNil(restored.station)
            XCTAssertEqual(restored.tracks, [song])
            XCTAssertEqual(restored.offsetMs, 300)
        }
    }

    func testOptionalAudioCannotDisplaceStationHistory() throws {
        let station = StationResume(Station(radio: try XCTUnwrap(song.soundRadio)), exhausted: false)
        func queue(_ track: Track) -> QueueSnapshot {
            QueueSnapshot(tracks: Array(repeating: track, count: 1000), index: 800, offsetMs: 1500,
                          repeatMode: 0, next: nil, station: station)
        }
        let baseline = try XCTUnwrap(queue(song).encoded())
        let padding = (2 * 1024 * 1024 - baseline.count) / 1000 - 5
        var track = Track(id: song.id, title: song.title + String(repeating: "x", count: padding),
                          artistName: song.artistName, albumId: "", albumTitle: "")
        let original = queue(track)
        track.sourceAudio = SourceAudio(rate: 96000, depth: 24, bitrate: 2200, channels: 2, bytes: 3456789012)
        let recovered = try XCTUnwrap(QueueSnapshot.decode(try XCTUnwrap(queue(track).recoveryData())))
        XCTAssertEqual(recovered.tracks.count, 1000)
        XCTAssertEqual(recovered.index, 800)
        XCTAssertTrue(recovered == original)
    }

    func testLargeQueueRestoresAllOccurrencesOrderCreditsOffsetAndCursor() throws {
        var credit = Track(id: "t", title: String(repeating: "x", count: 210), artistName: "Guest",
                           albumId: "a", albumTitle: "Album")
        credit.artistId = "guest"
        credit.albumArtistId = "main"
        credit.albumArtistName = "Band"
        credit.dateAdded = 1700000000.5
        credit.discNumber = 2
        credit.trackNumber = 3
        let count = 10_000
        var order = UpcomingOrder(count: count - 1)
        order.insert(at: count - 1, count: 1, playNext: true)
        let next = QueueContinuation(cursor: "page", favorites: false, recent: false, source: nil, term: "", shuffle: false)
        let live = QueueSnapshot(tracks: Array(repeating: credit, count: count), index: count - 2,
                                 offsetMs: 42700, repeatMode: 2, next: next, order: order, savedID: UUID())
        let data = try XCTUnwrap(live.recoveryData())
        XCTAssertGreaterThan(data.count, 2 * 1024 * 1024)
        XCTAssertEqual(QueueSnapshot.decode(data), live)
        let tooLong = QueueSnapshot(tracks: live.tracks + [song], index: 0, offsetMs: 0, repeatMode: 0, next: nil)
        XCTAssertNil(tooLong.recoveryData())
        let station = StationResume(Station(radio: try XCTUnwrap(song.soundRadio)), exhausted: false)
        let pending = QueueSnapshot(tracks: live.tracks, index: 10, offsetMs: 0, repeatMode: 0, next: nil, station: station)
        XCTAssertNil(pending.recoveryData())
    }

    func testRecoveryTrimsOnlyPlayedHistory() throws {
        let station = StationResume(Station(radio: try XCTUnwrap(song.soundRadio)), exhausted: false)
        let large = Track(id: "past", title: String(repeating: "x", count: 1500), artistName: "", albumId: "", albumTitle: "")
        let tail = [song, Track(id: "next", title: "", artistName: "", albumId: "", albumTitle: ""), song]
        for past in [Array(repeating: song, count: 5100), Array(repeating: large, count: 1500)] {
            let live = QueueSnapshot(tracks: past + tail, index: past.count, offsetMs: 42700, repeatMode: 0, next: nil, station: station)
            XCTAssertNil(live.encoded())
            let loaded = try XCTUnwrap(QueueSnapshot.decode(XCTUnwrap(live.recoveryData())))
            XCTAssertEqual(loaded.station, station)
            XCTAssertEqual(Array(loaded.tracks.dropFirst(loaded.index)), tail)
            XCTAssertEqual(loaded.offsetMs, 42700)
            XCTAssertTrue((1..<past.count).contains(loaded.index))
        }
    }
}
