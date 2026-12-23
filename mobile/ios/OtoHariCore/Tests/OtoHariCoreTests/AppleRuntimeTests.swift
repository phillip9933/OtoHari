#if os(iOS) || os(tvOS)
import AVFoundation
import SwiftUI
import XCTest
@testable import OtoHariCore
@testable import OtoHariPlayback
@testable import OtoHariListening

final class AppleRuntimeTests: ClientFixture {
    private func sample(frames: AVAudioFrameCount = 4410) throws -> URL {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString + ".caf")
        let format = try XCTUnwrap(AVAudioFormat(standardFormatWithSampleRate: 44100, channels: 2))
        let file = try AVAudioFile(forWriting: url, settings: format.settings)
        let silence = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: file.processingFormat, frameCapacity: frames))
        silence.frameLength = frames
        let channels = try XCTUnwrap(silence.floatChannelData)
        for channel in 0..<2 { channels[channel].update(repeating: 0, count: Int(frames)) }
        try file.write(from: silence)
        return url
    }

    #if OTOHARI_LOOPBACK_TEST && targetEnvironment(simulator)
    // A CI machine may be able to decode samples but have no working audio
    // output. Exercise a plain local file independently of DN and LibraryPlayer.
    @MainActor func testSimulatorLocalAudioClock() async throws {
        let url = try sample(frames: 132300)
        defer { try? FileManager.default.removeItem(at: url) }
        let item = AVPlayerItem(url: url)
        let player = AVQueuePlayer(items: [item])
        defer { player.pause() }
        let session = AVAudioSession.sharedInstance()
        try session.setCategory(.playback)
        try session.setActive(true)
        defer { try? session.setActive(false) }
        player.play()
        for _ in 0..<150 {
            if item.playbackSeconds > 0.1 { return }
            try await Task.sleep(nanoseconds: 100_000_000)
        }
        XCTFail("Plain audio did not advance. Outputs \(session.currentRoute.outputs.count), " +
                "rate \(player.rate), state \(player.timeControlStatus.rawValue), item \(item.status.rawValue), " +
                "timebase \(item.playbackSeconds), time \(item.currentTime().seconds)")
    }
    #endif

    @MainActor func testFadeAnalysisAndStandbyNeverShareThePlayingAsset() throws {
        let file = try sample()
        defer { try? FileManager.default.removeItem(at: file) }
        let session = DroppedNeedle.LibrarySession(client: try fixture(), token: "local", device: "Fixture")
        let song = Track(id: "a", title: "Song", artistName: "Artist", albumId: "", albumTitle: "")
        let saved = SavedTrack(track: song, file: file, bytes: 42, automatic: false)
        for source in [PlaybackSource(index: 0, track: song, saved: saved, quality: StreamQuality()),
                       PlaybackSource(index: 0, track: song, quality: StreamQuality()),
                       PlaybackSource(index: 0, track: song, quality: StreamQuality(codec: .mp3))] {
            let deck = try PlaybackItem(source, session: session, downloads: nil, routeRevision: 0)
            defer { deck.close() }
            let live = try XCTUnwrap(deck.item.asset as? AVURLAsset)
            let scan = try XCTUnwrap(deck.independentAsset())
            let retry = try XCTUnwrap(deck.independentAsset(for: .preciseTail))
            let waveform = try XCTUnwrap(deck.independentAsset())
            let standby = try XCTUnwrap(PlaybackItem(shadowing: deck))
            defer { standby.close() }
            let prepared = try XCTUnwrap(standby.item.asset as? AVURLAsset)
            let assets = [live, scan, retry, waveform, prepared]
            XCTAssertEqual(Set(assets.map { ObjectIdentifier($0) }).count, assets.count)
            if source.file != nil {
                XCTAssertTrue(assets.allSatisfy { $0.url == file })
            } else {
                XCTAssertEqual(Set(assets.map { $0.url }).count, assets.count)
                XCTAssertTrue(assets.allSatisfy { $0.url.scheme == "otohari-stream" })
                let loader = try XCTUnwrap(live.resourceLoader.delegate)
                XCTAssertTrue(assets.allSatisfy { $0.resourceLoader.delegate === loader })
                standby.takeStream(from: deck)
                deck.close()
                XCTAssertNotNil(standby.independentAsset())
                XCTAssertNil(deck.independentAsset())
                XCTAssertTrue(prepared.resourceLoader.delegate === loader)
                standby.close()
                XCTAssertTrue(assets.allSatisfy { $0.resourceLoader.delegate == nil })
            }
        }
    }

    @MainActor func testAlreadyPromotedItemKeepsTheSeededReplayGain() async throws {
        let url = try sample()
        defer { try? FileManager.default.removeItem(at: url) }
        let item = AVPlayerItem(url: url)
        let sound = ItemSound()
        defer { sound.reset() }
        sound.apply(item, SoundSettings(gain: .track), Loudness(trackGain: -12.0412),
                    fades: FadeWindow(TrackFades(), duration: 0.1), external: false)
        sound.started()
        XCTAssertEqual(sound.gain, 0.25, accuracy: 0.00001)
        for _ in 0..<100 where !sound.ready { try await Task.sleep(nanoseconds: 20_000_000) }
        XCTAssertTrue(sound.ready)
        XCTAssertEqual(sound.gain, 0.25, accuracy: 0.00001)
    }

    @MainActor func testRetriedStreamInstallsHeldGainOnTheReplacementMix() async throws {
        let url = try sample()
        defer { try? FileManager.default.removeItem(at: url) }
        let first = ItemSound(), original = AVPlayerItem(url: url)
        let settings = SoundSettings(gain: .track)
        let fades = FadeWindow(TrackFades(), duration: 0.1)
        first.apply(original, settings, Loudness(trackGain: -6.0206, trackPeak: 1), fades: fades, external: false)
        for _ in 0..<100 where !first.ready { try await Task.sleep(nanoseconds: 20_000_000) }
        XCTAssertTrue(first.ready)
        first.started()
        let held = try XCTUnwrap(first.gainForRetry)
        first.reset()
        let second = ItemSound(), replacement = AVPlayerItem(url: url)
        defer { second.reset() }
        second.restoreGain(held)
        second.apply(replacement, settings, Loudness(trackGain: -12.0412, trackPeak: 1), fades: fades, external: false)
        for _ in 0..<100 where !second.ready { try await Task.sleep(nanoseconds: 20_000_000) }
        XCTAssertTrue(second.ready)
        XCTAssertNotNil(replacement.audioMix)
        XCTAssertEqual(second.gain, 0.5, accuracy: 0.00001)
    }

    @MainActor func testCachedStartAndVisualizerReuseTheProcessingMix() async throws {
        let url = try sample()
        defer { try? FileManager.default.removeItem(at: url) }
        let item = AVPlayerItem(url: url)
        let sound = ItemSound()
        defer { sound.reset() }
        let options = SoundSettings(gain: .track, enabled: true, levels: SoundSettings.presets[1].levels)
        let tags = Loudness(trackGain: -12.0412, trackPeak: 1)
        let fades = FadeWindow(TrackFades(), duration: 0.1)
        sound.apply(item, options, tags, fades: fades, external: false)
        var started = false
        sound.startWhenPrepared {
            XCTAssertNotNil(item.audioMix)
            sound.started()
            started = true
        }
        XCTAssertFalse(started)
        XCTAssertEqual(sound.gain, 0.25, accuracy: 0.00001)
        for _ in 0..<100 where !started { try await Task.sleep(nanoseconds: 20_000_000) }
        XCTAssertTrue(started)
        let mix = try XCTUnwrap(item.audioMix)
        let refined = FadeWindow(TrackFades(0, 2000), duration: 0.101, keepTail: true)
        sound.apply(item, options, tags, fades: refined, external: false)
        for _ in 0..<100 where !sound.ready { try await Task.sleep(nanoseconds: 20_000_000) }
        XCTAssertTrue(sound.ready)
        XCTAssertTrue(item.audioMix === mix)
        for visible in [true, false, true] {
            sound.apply(item, options, tags, fades: refined, external: false, metering: visible)
            XCTAssertTrue(sound.ready)
            XCTAssertTrue(item.audioMix === mix)
        }
    }

    #if os(iOS)
    @MainActor func testSlidingBackdropUsesCoverPaletteInsidePaperTheme() throws {
        let paper = ListeningColors(ThemePreset.paper.resolve(dark: false))
        let cover = try XCTUnwrap(ArtworkTheme.sample(
            [UInt32](repeating: 0xff080810, count: ArtworkTheme.sampleSize * ArtworkTheme.sampleSize)
        ))
        let album = ListeningColors(cover.colors)
        // Render the sliding page over Paper, just as the player covers Library.
        // Missing or transparent backgrounds would expose the light canvas.
        @MainActor func brightness(_ colors: ListeningColors) throws -> Int {
            let page = paper.canvas.overlay {
                AlbumBackdrop().environment(\.listeningColors, colors)
            }.frame(width: 12, height: 12).environment(\.listeningColors, paper)
            let image = try XCTUnwrap(ImageRenderer(content: page).cgImage)
            let context = try XCTUnwrap(CGContext(data: nil, width: 1, height: 1,
                bitsPerComponent: 8, bytesPerRow: 1, space: CGColorSpaceCreateDeviceGray(),
                bitmapInfo: CGImageAlphaInfo.none.rawValue))
            context.draw(image, in: CGRect(x: 0, y: 0, width: 1, height: 1))
            return Int(try XCTUnwrap(context.data).load(as: UInt8.self))
        }
        XCTAssertLessThan(try brightness(album), 40)
        XCTAssertGreaterThan(try brightness(paper), 210)
    }
    #endif

    @MainActor func testReplacingVisibleQueueRejectsStaleEdits() async throws {
        let session = DroppedNeedle.LibrarySession(client: try fixture(), token: "local", device: "Fixture")
        let player = LibraryPlayer()
        defer { player.stop() }
        func load(_ count: Int) {
            let records = (0..<count).map { Track(id: String($0), title: "Song", artistName: "Artist", albumId: "", albumTitle: "") }
            let snapshot = QueueSnapshot(tracks: records, index: 0, offsetMs: 0, repeatMode: 0, next: nil)
            player.load(QueueName(id: UUID(), name: "Fixture", count: count), state: snapshot, session: session)
        }
        load(20)
        let queue = QueueView(player: player, prefs: player.preferences, session: session, expired: {}, canSave: false,
                              showSaved: {}, savePlaylist: { _ in }, more: { _ in })
        let host = UIHostingController(rootView: VStack { queue })
        host.view.frame = CGRect(x: 0, y: 0, width: 430, height: 900)
        host.view.layoutIfNeeded()
        let target = try XCTUnwrap(player.editTarget(19, wholeQueue: true))
        for size in [2, 20, 3, 2] {
            load(size)
            await Task.yield()
            host.view.layoutIfNeeded()
            XCTAssertEqual(player.queue.count, size)
            XCTAssertFalse(player.editQueue(target, to: nil))
        }
    }
}
#endif
