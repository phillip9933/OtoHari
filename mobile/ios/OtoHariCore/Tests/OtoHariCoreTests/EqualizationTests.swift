import XCTest
@testable import OtoHariPlayback
@testable import OtoHariCore

final class EqualizationTests: XCTestCase {
    func testSignalIgnoresFlatOrInaudibleGraphicBandsWithoutChangingSavedSettings() throws {
        func reported(_ options: SoundSettings, rate: Int = 44100) -> SoundSettings {
            let format = StreamInfo.DecoderFormat("FLAC", rate: rate, channels: 2, depth: 16, kbps: 0)
            return StreamInfo.signalSettings(options, decoder: format)
        }
        var preferences = Equalization()
        preferences.listener("Flat")
        let flat = preferences.effective
        XCTAssertTrue(flat.enabled)
        XCTAssertFalse(flat.signalPathSummary().active)
        XCTAssertFalse(reported(flat).enabled)
        var mono = flat
        mono.monoDownmix = true
        XCTAssertTrue(reported(mono).signalPathSummary().active)
        XCTAssertFalse(reported(mono).hasActiveEqualizer)

        let high = SoundSettings(enabled: true, levels: [0, 0, 0, 0, 0, 0, 0, 0, 0, 1])
        let both = SoundSettings(enabled: true, levels: [0, 0, 0, 0, 0, 0, 0, 0, -1, 1])
        XCTAssertFalse(reported(high, rate: 32000).signalPathSummary().active)
        XCTAssertTrue(reported(both, rate: 32000).hasActiveEqualizer)
        XCTAssertFalse(reported(SoundSettings(enabled: false, levels: high.levels)).hasActiveEqualizer)
        XCTAssertFalse(StreamInfo.signalSettings(high, decoder: nil).hasActiveEqualizer)
        XCTAssertTrue(reported(high).hasActiveEqualizer)
        XCTAssertEqual(high.levels.last, 1)
        XCTAssertTrue(high.enabled)

        var mixed = flat
        mixed.parametric = try ParametricEQ.importAPO("Filter 1: ON PK Fc 16000 Hz Gain 3 dB Q 1")
        XCTAssertFalse(reported(mixed, rate: 32000).signalPathSummary().active)
        XCTAssertFalse(reported(mixed).enabled)
        XCTAssertTrue(reported(mixed).hasActiveEqualizer)
        var combined = both
        combined.parametric = mixed.parametric
        XCTAssertTrue(reported(combined, rate: 32000).hasActiveEqualizer)
    }

    func testSignalOnlyCountsParametricWhenTheDecoderSupportsIt() throws {
        var options = SoundSettings()
        options.parametric = try ParametricEQ.importAPO("Filter 1: ON PK Fc 9000 Hz Gain 3 dB Q 1")
        func summary(_ rate: Int, channels: Int = 2) -> SignalPathDSPSummary {
            let format = StreamInfo.DecoderFormat("PCM", rate: rate, channels: channels, depth: 16, kbps: 0)
            return StreamInfo.signalSettings(options, decoder: format).signalPathSummary()
        }
        XCTAssertTrue(summary(44100).active)
        XCTAssertTrue(summary(44100).activeStages.contains { $0.id == "equalizer" })
        XCTAssertFalse(summary(16000).active)
        XCTAssertFalse(summary(44100, channels: 9).active)
        XCTAssertFalse(StreamInfo.signalSettings(options, decoder: nil).signalPathSummary().active)
        XCTAssertNotNil(options.parametric)
        options.parametric = try ParametricEQ.importAPO("Filter 1: ON PK Fc 9000 Hz Gain 0 dB Q 1")
        XCTAssertFalse(summary(44100).active)
    }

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

    func testEditDisconnectedOutputsTemplatesAndSharedCurve() throws {
        let suite = "eq-picker-" + UUID().uuidString
        let prefs = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { prefs.removePersistentDomain(forName: suite) }
        let store = EqualizerStore(prefs: prefs)
        var state = store.load()
        state.replay(.track)
        var preset = OutputProfile.create()
        preset.alias = "Travel"
        preset.curve = boost
        store.save(preset, owner: "one", state: &state)
        XCTAssertEqual(store.profiles(state, owner: "two").count, 1)
        state.route(headphones, saved: nil)
        state.assign(headphones, enabled: true)
        store.storeCurve(state)
        var edited = store.profiles(state, owner: "one")[1]
        XCTAssertTrue(edited.saved)
        state.route(receiver, saved: nil)
        var active = store.profiles(state, owner: "one")[1]
        active.curve = rock
        active.alias = "Stereo"
        store.save(active, owner: "one", state: &state)
        edited.curve = boost
        edited.alias = "Train"
        store.save(edited, owner: "one", state: &state)
        var shared = store.profiles(state, owner: "one")[0]
        shared.curve = boost
        store.save(shared, owner: "one", state: &state)
        XCTAssertEqual(state.curve, rock)
        XCTAssertEqual(state.defaults.gain, .track)
        let offline = store.profiles(store.load(), owner: "one")
        XCTAssertEqual(offline.map(\.title), ["Shared default", "Stereo", "Train", "Travel"])
        XCTAssertEqual(store.saved(headphones), boost)
        store.save(edited.removed, owner: "one", state: &state)
        XCTAssertNil(store.saved(headphones))
        XCTAssertEqual(state.curve, rock)
        XCTAssertFalse(prefs.dictionaryRepresentation().description.contains(headphones.name))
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

    func testHeadphoneCorrectionClearsOnOutputChangeAndRejectsStaleSelection() throws {
        let bands = try SoundSettings.bandFrequencies.enumerated().map { i, hz in
            try ParametricEQ.Band(number: i + 1, enabled: true, hz: Double(hz), gainDB: 1.1, q: 1.41)
        }
        let saved = try XCTUnwrap(HeadphoneEQ("Compatible", profile: ParametricEQ(preampDB: -2, bands: bands)))
        let wired = OutputDevice(key: "a", name: "Wired", format: "", external: false)
        let other = OutputDevice(key: "b", name: "Speakers", format: "", external: false)
        let airPlay = OutputDevice(key: "c", name: "Receiver", format: "", external: true)
        var eq = Equalization()
        eq.route(wired, saved: nil)
        XCTAssertTrue(eq.correct(wired, using: saved))
        XCTAssertEqual(eq.headphone, saved)
        eq.route(other, saved: nil)
        XCTAssertFalse(eq.correct(wired, using: saved))
        XCTAssertNil(eq.headphone)
        eq.route(airPlay, saved: nil, correction: saved)
        XCTAssertFalse(eq.correct(airPlay, using: saved))
        XCTAssertNil(eq.headphone)
        eq.route(wired, saved: nil, correction: saved)
        XCTAssertEqual(eq.headphone, saved)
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
