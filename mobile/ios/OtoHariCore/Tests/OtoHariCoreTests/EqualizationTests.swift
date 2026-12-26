import XCTest
@testable import OtoHariPlayback
@testable import OtoHariCore

final class EqualizationTests: XCTestCase {
    func testTranslatedDeliveryKeepsCodecAndBitrateIntact() {
        let language = AppLanguage.ja
        XCTAssertEqual(language.signalValue("Playback cache"), "再生キャッシュ")
        XCTAssertEqual(language.signalValue("Live conversion"), "リアルタイム変換")
        XCTAssertEqual(language.signalValue("Album"), "アルバム")
        XCTAssertEqual(language.signalValue("MP3 · 320 kbps"), "MP3 · 320 kbps")
    }

    private func library(_ tags: String) throws -> Track {
        let data = Data(#"{"id":"1","title":"Song","artist_name":"Band","album_id":"album","album_title":"Album",\#(tags)}"#.utf8)
        return try Reply(status: 200, data: data).decode(Track.self)
    }

    func testSourceFileSurvivesLegacyImportPinsAndQueueWithoutMixingCodecs() throws {
        let song = try library(#""format":"flac","sample_rate":96000,"bit_depth":24,"bit_rate":2200,"channels":2,"file_size_bytes":3456789012"#)
        let pin = try JSONDecoder().decode(Pin.self, from: JSONEncoder().encode(song.pin))
        let queue = QueueSnapshot(tracks: [try XCTUnwrap(pin.track)], index: 0, offsetMs: 0, repeatMode: 0, next: nil)
        let opened = try XCTUnwrap(QueueSnapshot.decode(try XCTUnwrap(queue.encoded()))?.tracks.first)
        var sparse = Track(id: "1", title: "Song", artistName: "", albumId: "album", albumTitle: "")
        let report = TrackReport(sparse, stored: opened)
        XCTAssertEqual(report.audio, "FLAC · 24-bit · 96000 Hz · Stereo · 2200 kbps")
        XCTAssertEqual(report.bytes, 3456789012)
        sparse.format = "mp3"
        XCTAssertEqual(TrackReport(sparse, stored: opened).audio, "MP3")
        let bad = try library(#""format":"wav","sample_rate":true,"bit_depth":-1,"bit_rate":100001,"channels":2.25,"file_size_bytes":false"#)
        XCTAssertEqual(TrackReport(bad).audio, "WAV")
        XCTAssertNil(bad.sourceAudio)
    }

    func testCachedSignalUsesOnlyConfirmedDecoderQuality() throws {
        let song = try library(#""format":"flac","sample_rate":96000,"bit_depth":24"#)
        XCTAssertEqual(TrackReport(song).fidelity, .hiRes)
        let cache = StreamInfo(source: "Playback cache",
            decoder: .init("PCM", rate: 44100, channels: 1, depth: 16, kbps: 0), delivery: nil)
        XCTAssertTrue(cache.local)
        XCTAssertFalse(cache.original)
        XCTAssertEqual(cache.fidelity, .lossless)
        XCTAssertEqual(cache.format, "PCM · 16-bit · 44100 Hz · Mono")
        XCTAssertEqual(StreamInfo(source: "Playback cache", decoder: nil, delivery: nil).fidelity, .unknown)
        XCTAssertEqual(SignalFidelity("MP3", rate: 96000, depth: 24), .standard)
        XCTAssertEqual(SignalFidelity("FLAC", rate: 96000, depth: nil), .hiRes)
        XCTAssertEqual(SignalFidelity("ALAC", rate: 44100, depth: 24), .hiRes)
        XCTAssertEqual(SignalFidelity("FLAC", rate: 48000, depth: 16), .lossless)
        XCTAssertEqual(SignalFidelity(nil, rate: 96000, depth: 24), .unknown)
        let fallback = StreamDelivery(quality: StreamQuality(), wifi: true, opusSupported: true, result: .declined)
        let original = StreamInfo(source: "Original stream", decoder: cache.decoder, delivery: fallback)
        XCTAssertTrue(original.original)
        XCTAssertFalse(original.converted)
    }

    func testAlbumQualityRequiresAllFilesAndCompletePaging() throws {
        let depth = try library(#""format":"flac","bit_depth":24"#)
        let rate = try library(#""format":"alac","sample_rate":88200"#)
        let standard = try library(#""format":"wav","bit_depth":16,"sample_rate":48000"#)
        let mp3 = try library(#""format":"mp3""#)
        let unknown = try library(#""format":null"#)
        let tracks = [depth, rate]
        XCTAssertEqual(albumQuality(tracks, language: .en, paged: false, total: 2), "Hi-Res Lossless")
        XCTAssertEqual(albumQuality(tracks, language: .ja, paged: false, total: nil), "ハイレゾロスレス")
        XCTAssertEqual(albumQuality(tracks + [standard], language: .en, paged: false, total: 3), "Lossless")
        XCTAssertEqual(albumQuality([mp3], language: .en, paged: false, total: nil), "MP3")
        XCTAssertNil(albumQuality(tracks + [mp3], language: .en, paged: false, total: nil))
        XCTAssertNil(albumQuality(tracks + [unknown], language: .en, paged: false, total: nil))
        XCTAssertNil(albumQuality(tracks, language: .en, paged: true, total: 2))
        XCTAssertNil(albumQuality(tracks, language: .en, paged: false, total: 3))
        XCTAssertNil(albumQuality([], language: .en, paged: false, total: nil))
    }

    private let headphones = OutputDevice(key: "a", name: "Headphones", format: "", external: false)
    private let receiver = OutputDevice(key: "b", name: "Headphones", format: "", external: false)
    private let rock = SoundSettings(gain: .track, enabled: true, levels: SoundSettings.presets[1].levels)
    private let boost = SoundSettings(enabled: true, levels: SoundSettings.presets[5].levels)

    func testSignalPathIncludesListenerPresetOnlyForLocalOutput() {
        var eq = Equalization()
        eq.route(headphones, saved: nil)
        eq.replay(.track)
        eq.listener("Rock")
        XCTAssertFalse(eq.curve.enabled)
        XCTAssertEqual(eq.signalProcessing(externalPlayback: false), rock)
        XCTAssertNil(eq.signalProcessing(externalPlayback: true))
        eq.route(OutputDevice(key: "air", name: "Receiver", format: "", external: true), saved: nil)
        XCTAssertNil(eq.signalProcessing(externalPlayback: false))
        eq.route(headphones, saved: nil)
        XCTAssertEqual(eq.signalProcessing(externalPlayback: false), rock)
    }

    func testAirPlayRouteAndPlayerFlagCanChangeInEitherOrder() {
        let air = OutputDevice(key: "air", name: "Living room", format: "", external: true)
        let saved = 32
        for output in [nil, headphones] {
            let local = OutputVolumePolicy(output: output, externalPlayback: false)
            XCTAssertFalse(local.receiver)
            XCTAssertTrue(local.playerGain)
            XCTAssertEqual(local.playbackLevel(saved), saved)
        }
        let routed = OutputVolumePolicy(output: air, externalPlayback: false)
        XCTAssertTrue(routed.receiver)
        XCTAssertTrue(routed.playerGain)
        XCTAssertEqual(routed.playbackLevel(saved), saved)
        XCTAssertEqual(routed.playbackLevel(0), 0)
        for output in [air, headphones, nil] {
            let external = OutputVolumePolicy(output: output, externalPlayback: true)
            XCTAssertTrue(external.receiver)
            XCTAssertFalse(external.playerGain)
            XCTAssertEqual(external.playbackLevel(saved), 100)
        }
        let restored = OutputVolumePolicy(output: headphones, externalPlayback: false)
        XCTAssertFalse(restored.receiver)
        XCTAssertEqual(restored.playbackLevel(saved), saved)
    }

    func testOutputCalibrationIsIndependentOfListenerAndGain() {
        var profile = Equalization()
        profile.replay(.track)
        profile.edit(profile, settings: rock)
        profile.route(headphones, saved: nil)
        profile.assign(headphones, enabled: true)
        XCTAssertEqual(profile.curve, rock)
        profile.edit(profile, settings: boost)
        let personal = profile
        profile.route(receiver, saved: nil)
        profile.replay(.album)
        profile.assign(headphones, enabled: true)
        profile.edit(personal, settings: boost)
        XCTAssertFalse(profile.assigned)
        XCTAssertEqual(profile.effective.active, rock.levels)
        profile.route(headphones, saved: personal.calibration)
        XCTAssertEqual(profile.effective.active, boost.levels)
        XCTAssertEqual(profile.effective.gain, .album)
        profile.assign(headphones, enabled: false)
        profile.edit(personal, settings: boost)
        XCTAssertEqual(profile.effective.active, rock.levels)
        let air = OutputDevice(key: "air", name: "Receiver", format: "", external: true)
        profile.route(air, saved: personal.calibration)
        profile.assign(air, enabled: true)
        profile.edit(profile, settings: boost)
        XCTAssertFalse(profile.assigned)
        XCTAssertEqual(profile.defaults.levels, rock.levels)
    }

    func testReopenKeepsOutputAndSeparatesListeners() throws {
        let suite = "eq-tests-" + UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        defaults.set(ReplayGain.track.rawValue, forKey: "playback.gain")
        defaults.set(true, forKey: "playback.eq")
        defaults.set(rock.levels, forKey: "playback.bands")
        let store = EqualizerStore(prefs: defaults)
        var state = store.load()
        XCTAssertEqual(state.curve, rock)
        state.route(headphones, saved: nil)
        state.assign(headphones, enabled: true)
        state.edit(state, settings: boost)
        store.storeCurve(state)
        store.setPreset("Rock", for: "first")
        let reopened = EqualizerStore(prefs: try XCTUnwrap(UserDefaults(suiteName: suite)))
        var fresh = reopened.load()
        fresh.listener(reopened.preset(for: "second"))
        XCTAssertNil(fresh.music)
        fresh.route(headphones, saved: reopened.saved(headphones))
        XCTAssertEqual(fresh.effective.levels, boost.levels)
        XCTAssertEqual(fresh.effective.gain, .track)
        fresh.route(receiver, saved: reopened.saved(receiver))
        XCTAssertEqual(fresh.curve, rock)
        XCTAssertEqual(reopened.preset(for: "first"), "Rock")
        reopened.remove(headphones)
        XCTAssertNil(store.saved(headphones))
        XCTAssertEqual(store.load().curve, rock)
    }

    func testCombinedHeadroomAndSingleCurves() {
        var profile = Equalization()
        profile.listener("Bass Boost")
        XCTAssertEqual(profile.effective.active, boost.levels)
        profile.edit(profile, settings: rock)
        XCTAssertEqual(profile.effective.active, [0, -3, -6, -10, -12, -12, -10, -9, -8, -8])
        profile.listener("unknown")
        XCTAssertEqual(profile.effective.active, rock.levels)
        profile.listener(nil)
        XCTAssertEqual(profile.effective.active, rock.levels)
    }
}

final class EqualizationClientTests: ClientFixture {
    func testTrackReportChecksTheEditionAndCombinesLocalCreditsWithoutNetworkOffline() async throws {
        let song = Track(id: "1", title: "Rivers", artistName: "Band", albumId: "album", albumTitle: "", durationSeconds: 100)
        let stored = Track(id: "1", title: "Rivers", artistName: "Band", albumId: "album", albumTitle: "Stored album",
                           discNumber: 2, albumArtistName: "Compilation", format: "wav")
        let session = try await fixture(providers, challenge, token,
            #"{"items":[{"id":"1","album_id":"album","artist_name":"Guest","album_title":"Record","genre":"Jazz","year":2020,"date_added":1700000000,"track_number":7,"duration_seconds":106.5,"file_size_bytes":3456789012,"format":"flac","bit_rate":1068,"sample_rate":44100,"bit_depth":16,"channels":2}]}"#,
            #"{"items":[{"id":"1","album_id":"other","artist_name":"Someone else"}]}"#,
            #"{"items":[{"id":"1","format":"bad/path","channels":true,"bit_depth":-1,"file_size_bytes":2.5,"year":0}]}"#
        ).link(name: "Phone") { _ in }
        let result = try await session.trackReport(song, stored: stored)
        let info = try XCTUnwrap(result)
        XCTAssertEqual(info.artist, "Guest")
        XCTAssertEqual(info.album, "Record")
        XCTAssertEqual(info.albumArtist, "Compilation")
        XCTAssertEqual(info.genre, "Jazz")
        XCTAssertEqual(info.year, 2020)
        XCTAssertEqual(info.number, 7)
        XCTAssertEqual(info.disc, 2)
        XCTAssertEqual(info.duration, 106.5)
        XCTAssertEqual(info.added, 1700000000)
        XCTAssertEqual(info.bytes, 3456789012)
        XCTAssertEqual(info.audio, "FLAC · 16-bit · 44100 Hz · Stereo · 1068 kbps")
        let mismatch = try await session.trackReport(song, stored: stored)
        XCTAssertNil(mismatch)
        let partial = try await session.trackReport(song, stored: stored)
        XCTAssertEqual(partial?.audio, "WAV")
        XCTAssertNil(partial?.bytes)
        XCTAssertNil(partial?.year)
        let before = calls.count
        session.policy.offlineOnly = true
        let offline = try await session.trackReport(song, stored: stored)
        XCTAssertNil(offline)
        XCTAssertEqual(calls.count, before)
        XCTAssertEqual(TrackReport(song, stored: stored).album, "Stored album")
        XCTAssertEqual(TrackReport(song, stored: stored).codec, "WAV")
        for (id, album) in [("wrong", "album"), ("1", "other")] {
            let other = Track(id: id, title: "Rivers", artistName: "Band", albumId: album, albumTitle: "Wrong", format: "flac")
            XCTAssertNil(TrackReport(song, stored: other).album)
            XCTAssertNil(TrackReport(song, stored: other).codec)
        }
    }

    func testSignalPathUsesOneExactFileAndIgnoresMalformedFields() async throws {
        let song = Track(id: "a_b", title: "Track", artistName: "", albumId: "copy", albumTitle: "")
        let session = try await fixture(providers, challenge, token,
            #"{"items":[{"id":"other","format":"mp3"},{"id":"a_b","format":"flac","sample_rate":44100,"bit_depth":16,"channels":2,"bit_rate":1068}]}"#,
            #"{"items":[{"id":"a_b","format":"mp3"},{"id":"a_b","format":"flac"}]}"#,
            #"{"items":[{"id":"a_b","format":"bad/path","bit_rate":true,"channels":-1,"sample_rate":1.5}]}"#
        ).link(name: "TV") { _ in }
        for expected in ["FLAC · 16-bit · 44100 Hz · Stereo · 1068 kbps", nil, nil] {
            let actual = try await session.libraryAudio(song)
            XCTAssertEqual(actual, expected)
            XCTAssertEqual(calls.last?.httpMethod, "GET")
            XCTAssertEqual(calls.last?.url?.absoluteString, server + "/api/v3/library/tracks?limit=40&album_id=copy&q=Track")
        }
    }
}
