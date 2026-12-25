import XCTest
@testable import OtoHariPlayback

final class WatchCompanionTests: XCTestCase {
    func testSnapshotCodableRoundTripAndProjection() throws {
        let updatedAt = Date(timeIntervalSince1970: 1_700_000_000)
        let queue = [
            WatchQueueItem(id: "0:trk-1", index: 0, title: "Daydreaming", artist: "Radiohead", isCurrent: true),
            WatchQueueItem(id: "1:trk-2", index: 1, title: "Decks Dark", artist: "Radiohead", isCurrent: false)
        ]
        let snapshot = WatchPlaybackSnapshot(
            trackID: "trk-1",
            title: "Daydreaming",
            artist: "Radiohead",
            album: "A Moon Shaped Pool",
            isPlaying: true,
            position: 45,
            duration: 384,
            isFavorite: true,
            rating: 5,
            guestDJMode: "deepCuts",
            canPrevious: true,
            canNext: true,
            queue: queue,
            updatedAt: updatedAt
        )

        let data = try JSONEncoder().encode(snapshot)
        let decoded = try JSONDecoder().decode(WatchPlaybackSnapshot.self, from: data)
        XCTAssertEqual(decoded, snapshot)
        XCTAssertTrue(decoded.hasTrack)

        let tenSecondsLater = updatedAt.addingTimeInterval(10)
        XCTAssertEqual(decoded.projectedPosition(at: tenSecondsLater), 55, accuracy: 0.001)
        XCTAssertEqual(decoded.progress(at: tenSecondsLater), 55.0 / 384.0, accuracy: 0.0001)

        let pastEnd = updatedAt.addingTimeInterval(1000)
        XCTAssertEqual(decoded.projectedPosition(at: pastEnd), 384, accuracy: 0.001)
        XCTAssertEqual(decoded.progress(at: pastEnd), 1.0, accuracy: 0.0001)

        let paused = WatchPlaybackSnapshot(
            trackID: "trk-1",
            title: "Daydreaming",
            artist: "Radiohead",
            isPlaying: false,
            position: 45,
            duration: 384,
            updatedAt: updatedAt
        )
        XCTAssertEqual(paused.projectedPosition(at: tenSecondsLater), 45, accuracy: 0.001)
    }

    func testSnapshotClampsRatingTruncatesQueueAndSanitizesTimings() {
        let oversizedQueue = (0..<40).map { index in
            WatchQueueItem(
                id: "\(index):trk-\(index)",
                index: index,
                title: "Song \(index)",
                artist: "Artist \(index)",
                isCurrent: index == 0
            )
        }

        let highRating = WatchPlaybackSnapshot(
            trackID: "trk-0",
            title: "Song 0",
            artist: "Artist 0",
            position: -12,
            duration: .nan,
            rating: 99,
            queue: oversizedQueue
        )
        XCTAssertEqual(highRating.rating, 5)
        XCTAssertEqual(highRating.position, 0)
        XCTAssertEqual(highRating.duration, 0)
        XCTAssertEqual(highRating.queue.count, WatchPlaybackSnapshot.maxQueueItems)
        XCTAssertEqual(highRating.queue.first?.index, 0)
        XCTAssertEqual(highRating.queue.last?.index, 24)

        let negativeRating = WatchPlaybackSnapshot(rating: -4)
        XCTAssertEqual(negativeRating.rating, 0)
        XCTAssertEqual(WatchPayloadCodec.clampRating(-1), 0)
        XCTAssertEqual(WatchPayloadCodec.clampRating(3), 3)
        XCTAssertEqual(WatchPayloadCodec.clampRating(12), 5)
        XCTAssertEqual(WatchPayloadCodec.truncateQueue(oversizedQueue).count, 25)
    }

    func testWatchCommandCodableRoundTripAndValidation() throws {
        let issuedAt = Date(timeIntervalSince1970: 1_700_000_100)
        let kinds: [WatchCommandKind] = [
            .playPause,
            .next,
            .previous,
            .toggleFavorite,
            .setRating(9),
            .startRadio,
            .setGuestDJ("  offlineLocal  "),
            .jumpToQueueIndex(4),
            .requestSync
        ]

        for kind in kinds {
            let command = WatchCommand(id: UUID(), kind: kind, issuedAt: issuedAt)
            let data = try JSONEncoder().encode(command)
            let decoded = try JSONDecoder().decode(WatchCommand.self, from: data)
            XCTAssertEqual(decoded, command.normalized())
            XCTAssertTrue(decoded.kind.isValid)
        }

        XCTAssertEqual(WatchCommand(kind: .setRating(10)).kind, .setRating(5))
        XCTAssertEqual(WatchCommand(kind: .setRating(-3)).kind, .setRating(0))
        XCTAssertEqual(WatchCommand(kind: .setGuestDJ("  twofer \n")).kind, .setGuestDJ("twofer"))
        XCTAssertFalse(WatchCommand(kind: .jumpToQueueIndex(-1)).kind.isValid)
        XCTAssertFalse(WatchCommand(kind: .setGuestDJ("   ")).kind.isValid)
        XCTAssertFalse(WatchCommand(kind: .setGuestDJ("bad\u{0000}mode")).kind.isValid)
    }

    func testPayloadCodecDictionaryRoundTripsAndNormalization() {
        let updatedAt = Date(timeIntervalSince1970: 1_700_000_250)
        let oversizedQueue = (0..<32).map { index in
            WatchQueueItem(id: "\(index):t\(index)", index: index, title: "Track \(index)", artist: "Artist", isCurrent: index == 0)
        }
        let snapshot = WatchPlaybackSnapshot(
            trackID: "t0",
            title: "Track 0",
            artist: "Artist",
            album: "Album",
            isPlaying: true,
            position: 18.5,
            duration: 210,
            isFavorite: true,
            rating: 4,
            guestDJMode: "stretch",
            canPrevious: true,
            canNext: true,
            queue: oversizedQueue,
            updatedAt: updatedAt
        )

        let encodedSnapshot = WatchPayloadCodec.encodeSnapshot(snapshot)
        let decodedSnapshot = WatchPayloadCodec.decodeSnapshot(from: encodedSnapshot)
        XCTAssertEqual(decodedSnapshot, snapshot)
        XCTAssertEqual(decodedSnapshot?.queue.count, 25)

        // Verify raw dictionary decoding still clamps rating and truncates queue.
        var tampered = encodedSnapshot
        tampered["rating"] = 42
        tampered["queue"] = oversizedQueue.map {
            ["id": $0.id, "index": $0.index, "title": $0.title, "artist": $0.artist, "isCurrent": $0.isCurrent] as [String: Any]
        }
        let sanitized = WatchPayloadCodec.decodeSnapshot(from: tampered)
        XCTAssertEqual(sanitized?.rating, 5)
        XCTAssertEqual(sanitized?.queue.count, 25)

        // Verify all command kinds round-trip via [String: Any].
        let commandKinds: [WatchCommandKind] = [
            .playPause,
            .next,
            .previous,
            .toggleFavorite,
            .setRating(3),
            .startRadio,
            .setGuestDJ("artistMix"),
            .jumpToQueueIndex(7),
            .requestSync
        ]
        for kind in commandKinds {
            let cmd = WatchCommand(kind: kind, issuedAt: updatedAt)
            let dict = WatchPayloadCodec.encodeCommand(cmd)
            let decodedCmd = WatchPayloadCodec.decodeCommand(from: dict)
            XCTAssertEqual(decodedCmd, cmd)
        }

        // Verify outcome round-trip and malformed rejection.
        let outcome = WatchCommandOutcome(succeeded: true, message: "Rated 4 stars.", snapshot: snapshot)
        let encodedOutcome = WatchPayloadCodec.encodeOutcome(outcome)
        XCTAssertEqual(WatchPayloadCodec.decodeOutcome(from: encodedOutcome), outcome)

        XCTAssertNil(WatchPayloadCodec.decodeSnapshot(from: ["type": "command", "command": "playPause"]))
        XCTAssertNil(WatchPayloadCodec.decodeCommand(from: ["type": "snapshot", "trackID": "t0"]))
        XCTAssertNil(WatchPayloadCodec.decodeCommand(from: ["type": "command", "command": "unknownAction"]))
        XCTAssertNil(WatchPayloadCodec.decodeOutcome(from: ["type": "outcome", "succeeded": true]))
    }

    @MainActor
    func testCommandDispatcherRoutesAndExecutesAgainstMockExecutor() async {
        final class MockExecutor: WatchCommandExecutor {
            var receivedCommands = [WatchCommandKind]()
            var snapshot = WatchPlaybackSnapshot(
                trackID: "trk-1",
                title: "Track One",
                artist: "Artist A",
                album: "Album A",
                isPlaying: false,
                position: 12,
                duration: 200,
                isFavorite: false,
                rating: 0,
                guestDJMode: "off",
                canPrevious: true,
                canNext: true,
                queue: [
                    WatchQueueItem(id: "0:trk-1", index: 0, title: "Track One", artist: "Artist A", isCurrent: true),
                    WatchQueueItem(id: "1:trk-2", index: 1, title: "Track Two", artist: "Artist B", isCurrent: false),
                    WatchQueueItem(id: "2:trk-3", index: 2, title: "Track Three", artist: "Artist C", isCurrent: false)
                ]
            )

            func currentWatchSnapshot() -> WatchPlaybackSnapshot {
                snapshot
            }

            func executeWatchCommand(_ command: WatchCommand) async -> WatchCommandOutcome {
                receivedCommands.append(command.kind)
                switch command.kind {
                case .playPause:
                    snapshot = WatchPlaybackSnapshot(
                        trackID: snapshot.trackID,
                        title: snapshot.title,
                        artist: snapshot.artist,
                        album: snapshot.album,
                        isPlaying: !snapshot.isPlaying,
                        position: snapshot.position,
                        duration: snapshot.duration,
                        isFavorite: snapshot.isFavorite,
                        rating: snapshot.rating,
                        guestDJMode: snapshot.guestDJMode,
                        canPrevious: snapshot.canPrevious,
                        canNext: snapshot.canNext,
                        queue: snapshot.queue
                    )
                case .toggleFavorite:
                    snapshot = WatchPlaybackSnapshot(
                        trackID: snapshot.trackID,
                        title: snapshot.title,
                        artist: snapshot.artist,
                        album: snapshot.album,
                        isPlaying: snapshot.isPlaying,
                        position: snapshot.position,
                        duration: snapshot.duration,
                        isFavorite: !snapshot.isFavorite,
                        rating: snapshot.rating,
                        guestDJMode: snapshot.guestDJMode,
                        canPrevious: snapshot.canPrevious,
                        canNext: snapshot.canNext,
                        queue: snapshot.queue
                    )
                case .setRating(let stars):
                    snapshot = WatchPlaybackSnapshot(
                        trackID: snapshot.trackID,
                        title: snapshot.title,
                        artist: snapshot.artist,
                        album: snapshot.album,
                        isPlaying: snapshot.isPlaying,
                        position: snapshot.position,
                        duration: snapshot.duration,
                        isFavorite: snapshot.isFavorite,
                        rating: stars,
                        guestDJMode: snapshot.guestDJMode,
                        canPrevious: snapshot.canPrevious,
                        canNext: snapshot.canNext,
                        queue: snapshot.queue
                    )
                case .setGuestDJ(let mode):
                    snapshot = WatchPlaybackSnapshot(
                        trackID: snapshot.trackID,
                        title: snapshot.title,
                        artist: snapshot.artist,
                        album: snapshot.album,
                        isPlaying: snapshot.isPlaying,
                        position: snapshot.position,
                        duration: snapshot.duration,
                        isFavorite: snapshot.isFavorite,
                        rating: snapshot.rating,
                        guestDJMode: mode,
                        canPrevious: snapshot.canPrevious,
                        canNext: snapshot.canNext,
                        queue: snapshot.queue
                    )
                case .jumpToQueueIndex(let idx):
                    guard snapshot.queue.indices.contains(idx) else {
                        return WatchCommandOutcome(succeeded: false, message: "Out of range", snapshot: snapshot)
                    }
                    let target = snapshot.queue[idx]
                    snapshot = WatchPlaybackSnapshot(
                        trackID: target.id,
                        title: target.title,
                        artist: target.artist,
                        album: snapshot.album,
                        isPlaying: true,
                        position: 0,
                        duration: snapshot.duration,
                        isFavorite: snapshot.isFavorite,
                        rating: snapshot.rating,
                        guestDJMode: snapshot.guestDJMode,
                        canPrevious: true,
                        canNext: idx + 1 < snapshot.queue.count,
                        queue: snapshot.queue
                    )
                case .next, .previous, .startRadio, .requestSync:
                    break
                }
                return WatchCommandOutcome(succeeded: true, message: "OK", snapshot: snapshot)
            }
        }

        let dispatcher = WatchCommandDispatcher()
        XCTAssertFalse(dispatcher.isAttached)
        XCTAssertNil(dispatcher.currentSnapshot())

        let disconnected = await dispatcher.dispatch(WatchCommand(kind: .playPause))
        XCTAssertFalse(disconnected.succeeded)

        let executor = MockExecutor()
        dispatcher.attach(executor)
        XCTAssertTrue(dispatcher.isAttached)
        XCTAssertEqual(dispatcher.currentSnapshot()?.trackID, "trk-1")

        let playOutcome = await dispatcher.dispatch(WatchCommand(kind: .playPause))
        XCTAssertTrue(playOutcome.succeeded)
        XCTAssertEqual(playOutcome.snapshot?.isPlaying, true)

        let favOutcome = await dispatcher.dispatch(WatchCommand(kind: .toggleFavorite))
        XCTAssertTrue(favOutcome.succeeded)
        XCTAssertEqual(favOutcome.snapshot?.isFavorite, true)

        let rateOutcome = await dispatcher.dispatch(WatchCommand(kind: .setRating(11)))
        XCTAssertTrue(rateOutcome.succeeded)
        XCTAssertEqual(rateOutcome.snapshot?.rating, 5)

        let djPayload = WatchPayloadCodec.encodeCommand(WatchCommand(kind: .setGuestDJ("offlineLocal")))
        let djOutcome = await dispatcher.dispatchPayload(djPayload)
        XCTAssertTrue(djOutcome.succeeded)
        XCTAssertEqual(djOutcome.snapshot?.guestDJMode, "offlineLocal")

        let jumpOutcome = await dispatcher.dispatch(WatchCommand(kind: .jumpToQueueIndex(2)))
        XCTAssertTrue(jumpOutcome.succeeded)
        XCTAssertEqual(jumpOutcome.snapshot?.title, "Track Three")

        // Invalid commands must fail before hitting the executor.
        let countBeforeInvalid = executor.receivedCommands.count
        let invalidJump = await dispatcher.dispatch(WatchCommand(kind: .jumpToQueueIndex(-2)))
        XCTAssertFalse(invalidJump.succeeded)
        let invalidDJ = await dispatcher.dispatch(WatchCommand(kind: .setGuestDJ("   ")))
        XCTAssertFalse(invalidDJ.succeeded)
        XCTAssertEqual(executor.receivedCommands.count, countBeforeInvalid)

        let other = MockExecutor()
        dispatcher.detach(other)
        XCTAssertTrue(dispatcher.isAttached)
        dispatcher.detach(executor)
        XCTAssertFalse(dispatcher.isAttached)
    }
}
