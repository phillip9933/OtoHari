import XCTest
@testable import OtoHariCore
@testable import OtoHariPlayback

final class EcosystemIntegrationsTests: XCTestCase {
    // MARK: - Live Activity Snapshot & 16-Bar Mini Waveform

    func testMiniWaveformDownsamples112PeaksTo16NormalizedBars() {
        let peaks: [Float] = (0..<112).map { index in
            if index == 20 { return 1.4 } // should clamp to 1.0
            if index == 50 { return .nan } // should sanitize to 0
            if index == 80 { return -0.25 } // should clamp to 0
            return Float(index % 16) / 15.0
        }

        let bars = MiniWaveform.downsample(peaks)
        XCTAssertEqual(bars.count, 16)
        XCTAssertTrue(bars.allSatisfy { $0 >= 0 && $0 <= 1 })
        XCTAssertGreaterThan(bars[2], 0.5)
    }

    func testMiniWaveformHandlesEmptyAndShortInputs() {
        XCTAssertEqual(MiniWaveform.downsample([]), [Double](repeating: 0, count: 16))
        XCTAssertEqual(MiniWaveform.downsample([0.5]), [Double](repeating: 0.5, count: 16))

        let upsampled = MiniWaveform.downsample([0.0, 1.0])
        XCTAssertEqual(upsampled.count, 16)
        XCTAssertEqual(upsampled.first ?? -1, 0, accuracy: 0.001)
        XCTAssertEqual(upsampled.last ?? -1, 1, accuracy: 0.001)
    }

    func testLiveActivitySnapshotCodableAndTimeProjection() throws {
        let start = Date(timeIntervalSince1970: 1_700_000_000)
        let snapshot = LiveActivityPlaybackSnapshot(
            trackID: "trk-1",
            occurrence: "occ-1",
            title: "Midnight City",
            artist: "M83",
            album: "Hurry Up, We're Dreaming",
            playing: true,
            canNext: true,
            position: 40,
            duration: 240,
            recordedAt: start,
            miniWaveform: MiniWaveform.downsample(Array(repeating: Float(0.6), count: 112)),
            artworkPath: "/tmp/art.jpg"
        )

        let data = try JSONEncoder().encode(snapshot)
        let decoded = try JSONDecoder().decode(LiveActivityPlaybackSnapshot.self, from: data)
        XCTAssertEqual(decoded, snapshot)
        XCTAssertEqual(decoded.miniWaveform.count, 16)

        let tenSecondsLater = start.addingTimeInterval(10)
        XCTAssertEqual(decoded.projectedPosition(at: tenSecondsLater), 50, accuracy: 0.001)
        XCTAssertEqual(decoded.progress(at: tenSecondsLater), 50.0 / 240.0, accuracy: 0.0001)
        XCTAssertNotNil(decoded.timerRange(at: tenSecondsLater))

        let pastEnd = start.addingTimeInterval(500)
        XCTAssertEqual(decoded.projectedPosition(at: pastEnd), 240, accuracy: 0.001)
        XCTAssertEqual(decoded.progress(at: pastEnd), 1.0, accuracy: 0.0001)

        let paused = LiveActivityPlaybackSnapshot(
            trackID: "trk-1",
            occurrence: "occ-1",
            title: "Midnight City",
            artist: "M83",
            album: "Hurry Up, We're Dreaming",
            playing: false,
            canNext: false,
            position: 40,
            duration: 240,
            recordedAt: start
        )
        XCTAssertEqual(paused.projectedPosition(at: tenSecondsLater), 40, accuracy: 0.001)
        XCTAssertNil(paused.timerRange(at: tenSecondsLater))
    }

    func testLiveActivityArtworkStoreSanitizesOccurrencePath() {
        let base = URL(fileURLWithPath: "/tmp/otohari-group", isDirectory: true)
        let url = LiveActivityArtworkStore.artworkURL(in: base, occurrence: "../../secret/occ_42!")
        XCTAssertEqual(url.deletingLastPathComponent().lastPathComponent, LiveActivityArtworkStore.folderName)
        XCTAssertEqual(url.lastPathComponent, "secretocc_42.jpg")
    }

    // MARK: - App Intent Command Payload Encoding & Routing

    func testIntentCommandCodableRoundTripAndNormalization() throws {
        let commands: [OtoHariIntentCommand] = [
            .playPause(.toggle),
            .playPause(.play),
            .nextTrack,
            .previousTrack,
            .playMusic(query: "  Boards of Canada  ", kind: .artist),
            .startRadioOrGuestDJ(mode: .deepCuts),
            .favoriteCurrentTrack(enabled: true),
            .rateCurrentTrack(stars: 9),
            .setSleepTimer(mode: .minutes, minutes: 500),
            .setSleepTimer(mode: .endOfSong, minutes: nil)
        ]

        for command in commands {
            let encoded = try command.encoded()
            let decoded = try OtoHariIntentCommand.decode(from: encoded)
            XCTAssertEqual(decoded, command.normalized())
        }

        XCTAssertEqual(
            OtoHariIntentCommand.playMusic(query: "  Geogaddi \n", kind: .album).normalized(),
            .playMusic(query: "Geogaddi", kind: .album)
        )
        XCTAssertEqual(OtoHariIntentCommand.rateCurrentTrack(stars: 9).normalized(), .rateCurrentTrack(stars: 5))
        XCTAssertEqual(OtoHariIntentCommand.rateCurrentTrack(stars: -2).normalized(), .rateCurrentTrack(stars: 0))
        XCTAssertEqual(
            OtoHariIntentCommand.setSleepTimer(mode: .minutes, minutes: 500).normalized(),
            .setSleepTimer(mode: .minutes, minutes: 240)
        )
        XCTAssertFalse(OtoHariIntentCommand.playMusic(query: "   ", kind: .any).isValid)
        XCTAssertFalse(OtoHariIntentCommand.playMusic(query: "Bad\u{0000}Query", kind: .any).isValid)
    }

    func testMusicPresetIntentUsesOnlyPickerIDsAndPreservesOutputEQ() throws {
        let names = OtoHariIntentCommand.musicPresets
        XCTAssertEqual(names, ["Off", "Flat", "Rock", "Pop", "Jazz", "Classical", "Bass Boost",
                               "Treble Boost", "Vocal", "Electronic", "Acoustic"])
        var eq = Equalization()
        eq.replay(.track)
        let device = OutputDevice(key: "wired", name: "Headphones", format: "PCM", external: false)
        let custom = SoundSettings(enabled: true, levels: Array(-5...4))
        eq.route(device, saved: custom)
        let previous = eq
        for name in names {
            let command = OtoHariIntentCommand.setMusicPreset(name: name)
            XCTAssertTrue(command.isValid)
            XCTAssertEqual(try OtoHariIntentCommand.decode(from: command.encoded()), command)
            eq.listener(name == "Off" ? nil : name)
            XCTAssertEqual(eq.music, name == "Off" ? nil : name)
            XCTAssertEqual(eq.output, previous.output)
            XCTAssertEqual(eq.calibration, previous.calibration)
            XCTAssertEqual(eq.defaults, previous.defaults)
        }
        eq.listener(nil)
        XCTAssertEqual(eq, previous)
        for invalid in ["", "rock", "Off ", "Custom", "Bass Boost\n"] {
            XCTAssertFalse(OtoHariIntentCommand.setMusicPreset(name: invalid).isValid)
        }
    }

    @MainActor
    func testIntentBridgeRoutesCommandsAndDrainsPending() async {
        final class MockExecutor: OtoHariIntentExecutor {
            var received = [OtoHariIntentCommand]()
            func executeIntentCommand(_ command: OtoHariIntentCommand) async -> OtoHariIntentOutcome {
                received.append(command)
                return OtoHariIntentOutcome(succeeded: true, message: "Executed \(command)")
            }
        }

        let bridge = OtoHariIntentBridge()
        let missing = await bridge.execute(.nextTrack, waitForPlayer: 0)
        XCTAssertFalse(missing.succeeded)
        XCTAssertEqual(bridge.pendingCommand, .nextTrack)
        let unbound = await bridge.execute(.setMusicPreset(name: "Jazz"), waitForPlayer: 0)
        XCTAssertFalse(unbound.succeeded)
        bridge.enqueue(.setMusicPreset(name: "Off"))
        XCTAssertEqual(bridge.pendingCommand, .nextTrack)

        let executor = MockExecutor()
        bridge.attach(executor)
        XCTAssertTrue(bridge.isAttached)

        let drained = await bridge.drainPendingCommand()
        XCTAssertEqual(drained?.succeeded, true)
        XCTAssertNil(bridge.pendingCommand)
        XCTAssertEqual(executor.received, [.nextTrack])
        let invalid = await bridge.execute(.setMusicPreset(name: "Custom"), waitForPlayer: 0)
        XCTAssertFalse(invalid.succeeded)
        XCTAssertEqual(executor.received, [.nextTrack])
        let applied = await bridge.execute(.setMusicPreset(name: "Bass Boost"), waitForPlayer: 0)
        XCTAssertTrue(applied.succeeded)
        XCTAssertEqual(executor.received.last, .setMusicPreset(name: "Bass Boost"))

        let immediate = await bridge.execute(.playMusic(query: "  Slowdive  ", kind: .artist), waitForPlayer: 0)
        XCTAssertTrue(immediate.succeeded)
        XCTAssertEqual(executor.received.last, .playMusic(query: "Slowdive", kind: .artist))

        var observedEvents = [OtoHariTrackFeedbackEvent]()
        let token = bridge.addFeedbackObserver { observedEvents.append($0) }
        bridge.publishFeedback(OtoHariTrackFeedbackEvent(trackID: "t1", favorite: true, rating: 5))
        XCTAssertEqual(observedEvents, [OtoHariTrackFeedbackEvent(trackID: "t1", favorite: true, rating: 5)])
        bridge.removeFeedbackObserver(token)

        let otherExecutor = MockExecutor()
        bridge.detach(otherExecutor)
        XCTAssertTrue(bridge.isAttached)
        bridge.detach(executor)
        XCTAssertFalse(bridge.isAttached)
    }

    // MARK: - CarPlay Now Playing Quick Actions

    func testCarPlayFavoriteActiveAndInactiveButtonStates() {
        let inactive = CarPlayNowPlayingPlanner.buttons(for: CarPlayNowPlayingState(hasTrack: true, isFavorite: false))
        let active = CarPlayNowPlayingPlanner.buttons(for: CarPlayNowPlayingState(hasTrack: true, isFavorite: true))

        XCTAssertEqual(inactive.first, .favorite(filled: false, enabled: true))
        XCTAssertEqual(inactive.first?.systemImageName, "heart")
        XCTAssertEqual(inactive.first?.accessibilityLabel, "Favorite")

        XCTAssertEqual(active.first, .favorite(filled: true, enabled: true))
        XCTAssertEqual(active.first?.systemImageName, "heart.fill")
        XCTAssertEqual(active.first?.accessibilityLabel, "Remove favorite")
    }

    func testCarPlayHidesOnlineRadioWhenOfflineAndRespectsFiveButtonLimit() {
        let online = CarPlayNowPlayingPlanner.buttons(for: CarPlayNowPlayingState(
            hasTrack: true,
            isFavorite: true,
            rating: 4,
            isOffline: false,
            canTrackRadio: true,
            isStationActive: true,
            layoutActions: [.favorite, .shuffle, .repeatMode, .trackRadio]
        ))
        XCTAssertEqual(online.count, 5)
        XCTAssertTrue(online.contains(.trackRadio(active: true, enabled: true)))
        XCTAssertTrue(online.contains(.rating(stars: 4, enabled: true)))

        let offline = CarPlayNowPlayingPlanner.buttons(for: CarPlayNowPlayingState(
            hasTrack: true,
            isFavorite: false,
            rating: nil,
            isOffline: true,
            canTrackRadio: true,
            guestDJ: .offlineLocal,
            layoutActions: [.favorite, .shuffle, .repeatMode, .trackRadio]
        ))
        XCTAssertLessThanOrEqual(offline.count, CarPlayNowPlayingPlanner.maxButtons)
        XCTAssertFalse(offline.contains {
            if case .trackRadio = $0 { return true }
            return false
        })
        XCTAssertTrue(offline.contains(.guestDJ(mode: .offlineLocal, active: true, enabled: true)))
        XCTAssertTrue(offline.contains(.rating(stars: nil, enabled: true)))
    }

    func testCarPlayRatingLabelsAndPickerOptions() {
        XCTAssertEqual(CarPlayRatingOption.buttonLabel(for: nil), "Rate")
        XCTAssertEqual(CarPlayRatingOption.buttonLabel(for: 0), "Rate")
        XCTAssertEqual(CarPlayRatingOption.buttonLabel(for: 1), "Rated 1 star")
        XCTAssertEqual(CarPlayRatingOption.buttonLabel(for: 5), "Rated 5 stars")

        XCTAssertEqual(CarPlayRatingOption.label(for: 3), "★★★☆☆ (3 stars)")
        XCTAssertEqual(CarPlayRatingOption.label(for: 0), "Clear rating")

        let unratedOptions = CarPlayRatingOption.options(currentRating: nil)
        XCTAssertEqual(unratedOptions.map(\.stars), [5, 4, 3, 2, 1])
        XCTAssertTrue(unratedOptions.allSatisfy { !$0.isSelected && $0.detail == nil })

        let ratedOptions = CarPlayRatingOption.options(currentRating: 4)
        XCTAssertEqual(ratedOptions.map(\.stars), [5, 4, 3, 2, 1, 0])
        XCTAssertEqual(ratedOptions.first(where: { $0.stars == 4 })?.isSelected, true)
        XCTAssertEqual(ratedOptions.first(where: { $0.stars == 4 })?.detail, "Current")
        XCTAssertEqual(ratedOptions.last?.title, "Clear rating")
    }
}
