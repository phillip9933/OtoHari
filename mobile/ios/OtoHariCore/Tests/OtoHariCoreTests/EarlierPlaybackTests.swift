import XCTest
@testable import OtoHariCore
@testable import OtoHariPlayback

final class EarlierPlaybackTests: XCTestCase {
    private let suite = "app.otohari.tests.earlierPlayback." + UUID().uuidString
    private lazy var prefs = UserDefaults(suiteName: suite)!
    private let server = "https://music.example/dn"
    private func digest(_ data: Data) -> String { data.base64EncodedString().replacingOccurrences(of: "/", with: "_") }
    private func scope(_ user: String = "one") throws -> Data { try JSONEncoder().encode([server, user]) }

    override func tearDown() {
        prefs.removePersistentDomain(forName: suite)
        super.tearDown()
    }

    func testEarlierMusicNeedsVerifiedIdentityAndMatchingBands() throws {
        let scope = try scope()
        let owner = "pins.v1." + digest(scope)
        let key = "dn.eq.music." + digest(Data((server + "\u{0}one").utf8))
        let levels = SoundSettings.presets[1].levels.map { $0 * 100 }
        prefs.set(["preset": "Rock", "levels": levels] as [String: Any], forKey: key)
        func preset(_ id: String, _ data: Data?) -> String? {
            EarlierEqualizer.preset(prefs, owner: id, scope: data, digest: digest)
        }
        XCTAssertEqual(preset(owner, scope), "Rock")
        XCTAssertNil(preset("wrong", scope))
        XCTAssertNil(preset(owner, nil))
        let other = try self.scope("two")
        XCTAssertNil(preset("pins.v1." + digest(other), other))
        prefs.set(["preset": "Jazz", "levels": levels] as [String: Any], forKey: key)
        XCTAssertNil(preset(owner, scope))
        XCTAssertNil(prefs.object(forKey: owner + ".musicPreset"))
    }

    func testEarlierEqualizerReviewCopiesOnlySelectedRouteWithReplayGain() throws {
        let first = OutputDevice(key: "A", name: "Headphones", format: "", external: false)
        let second = OutputDevice(key: "B", name: "Headphones", format: "", external: false)
        let air = OutputDevice(key: "A", name: "AirPlay", format: "", external: true)
        let saved = ["levels": [1200, -1200, 99, -99, 249, -249, 0, 0, 0, 0], "enabled": true] as [String: Any]
        prefs.set(saved, forKey: "dn.eq.route.A")
        prefs.set(["levels": Array(repeating: 300, count: 10), "enabled": false] as [String: Any], forKey: "dn.eq.global")
        let store = EqualizerStore(prefs: prefs)
        let review = try XCTUnwrap(EarlierEqualizer.read(prefs, music: nil, device: first))
        XCTAssertNil(store.saved(first))
        XCTAssertNil(EarlierEqualizer.read(prefs, music: nil, device: second)?.output)
        XCTAssertNil(EarlierEqualizer.read(prefs, music: "Jazz", device: air))
        let route = try XCTUnwrap(review.output)
        let defaults = try XCTUnwrap(review.defaults)
        XCTAssertTrue(route.rounded)
        XCTAssertFalse(defaults.rounded)
        XCTAssertEqual(route.settings.levels, [12, -12, 1, -1, 2, -2, 0, 0, 0, 0])
        var state = store.load()
        state.replay(.album)
        state.listener("Rock")
        for other in [air, second] {
            state.route(other, saved: nil)
            XCTAssertEqual(store.restoring(route, to: state), state)
            XCTAssertNil(store.saved(other))
        }
        state.route(first, saved: nil)
        state = store.restoring(route, to: state)
        state = store.restoring(defaults, to: state)
        XCTAssertEqual(state.music, "Rock")
        XCTAssertEqual(state.curve.gain, .album)
        XCTAssertEqual(state.curve.levels, route.settings.levels)
        XCTAssertEqual(store.saved(first), route.settings)
        XCTAssertEqual(store.load().defaults, defaults.settings)
        XCTAssertNil(store.saved(second))
        XCTAssertEqual(prefs.dictionary(forKey: "dn.eq.route.A")?["levels"] as? [Int], saved["levels"] as? [Int])
    }

    func testEarlierEqualizerRejectsInvalidOrPartialCurves() {
        for value: Any in [true, "1", 1201, -1201, 0.25] as [Any] {
            prefs.set(["levels": [value] + Array(repeating: 0 as Any, count: 9), "enabled": true] as [String: Any],
                      forKey: "dn.eq.global")
            XCTAssertNil(EarlierEqualizer.read(prefs, music: nil, device: nil))
        }
        prefs.set(["levels": Array(repeating: 0, count: 10), "enabled": 1] as [String: Any], forKey: "dn.eq.global")
        XCTAssertNil(EarlierEqualizer.read(prefs, music: nil, device: nil))
    }

    func testDisabledSmartFadesKeepTheChosenMaximumForReenabling() {
        prefs.set(["smart": false, "smartMaxMs": 12000] as [String: Any], forKey: "dn.trackFades.v2")
        EarlierPlayback.device(prefs)
        XCTAssertEqual(prefs.object(forKey: "playback.smartFadeMs") as? Int, 0)
        XCTAssertEqual(prefs.integer(forKey: "playback.smartFadeLimitMs"), 12000)
    }

    func testPhoneSoundCarriesMuteAndKeepsNativeChanges() {
        prefs.set(0.0, forKey: "dn.playbackVolume")
        prefs.set(1.25, forKey: "dn.playback.speed")
        prefs.set("album", forKey: "dn.playback.replayGain")
        prefs.set(500, forKey: "dn.trackFades")
        prefs.set(["fadeOutMs": 8000, "smart": true, "smartMaxMs": 10000] as [String: Any], forKey: "dn.trackFades.v2")
        prefs.set(0, forKey: "playback.fadeOut")
        EarlierPlayback.device(prefs)
        XCTAssertEqual(prefs.object(forKey: "playback.volumePercent") as? Int, 0)
        XCTAssertEqual(prefs.float(forKey: "playback.speed"), 1.25)
        XCTAssertEqual(prefs.string(forKey: "playback.gain"), ReplayGain.album.rawValue)
        XCTAssertEqual(prefs.integer(forKey: "playback.fadeIn"), 500)
        XCTAssertEqual(prefs.integer(forKey: "playback.fadeOut"), 0)
        XCTAssertEqual(prefs.integer(forKey: "playback.smartFadeMs"), 10000)
        prefs.set(0.75, forKey: "playback.speed")
        EarlierPlayback.device(prefs)
        XCTAssertEqual(prefs.float(forKey: "playback.speed"), 0.75)
        XCTAssertEqual(prefs.double(forKey: "dn.playback.speed"), 1.25)
    }

    func testInvalidDeviceValuesCannotAlterAudio() {
        prefs.set(true, forKey: "dn.playbackVolume")
        prefs.set(3.5, forKey: "dn.playback.speed")
        prefs.set("Album", forKey: "dn.playback.replayGain")
        prefs.set(["fadeInMs": -1, "fadeOutMs": 4000, "smart": 1], forKey: "dn.trackFades.v2")
        EarlierPlayback.device(prefs)
        for name in ["volumePercent", "speed", "gain", "fadeIn", "smartFadeMs"] {
            XCTAssertNil(prefs.object(forKey: "playback." + name))
        }
        XCTAssertEqual(prefs.integer(forKey: "playback.fadeOut"), 4000)
    }

    func testSongTimeModesPersistIndependentlyOfAccountAndSmartFadeEligibility() throws {
        let owner = "pins.v1." + digest(try scope())
        let store = SongFadeStore(prefs, owner: owner, scope: nil, digest: digest)
        let defaults = TrackFades(500, 2000)
        store.save(SongTransition.off.rule(defaults), for: "no")
        store.save(SongTransition.custom.rule(TrackFades()), for: "silent")
        store.save(TrackFades(4000, 8000), for: "chosen")
        let reopen = SongFadeStore(prefs, owner: owner, scope: nil, digest: digest)
        XCTAssertEqual(SongTransition(reopen.rule("no")), .off)
        XCTAssertEqual(SongTransition(reopen.rule("silent")), .custom)
        XCTAssertEqual(reopen.rule("silent")?.enabled, false)
        XCTAssertTrue(SongFadeStore(prefs, owner: "other", scope: nil, digest: digest).rules.isEmpty)
        var profile = FadeProfile()
        profile.defaults = defaults
        var a = Track(id: "regular", title: "Song", artistName: "Artist", albumId: "one", albumTitle: "One")
        a.durationSeconds = 60
        for id in ["no", "silent", "chosen"] {
            var b = Track(id: id, title: "Song", artistName: "Artist", albumId: "two", albumTitle: "Two")
            b.durationSeconds = 60
            let saved = profile.forTransition(a.id, b.id, earlier: reopen)
            XCTAssertFalse(SmartFade.eligible(a, b, shuffled: false, profile: saved))
            XCTAssertFalse(SmartFade.eligible(b, a, shuffled: false, profile: saved))
            let fade = FadeWindow(saved.resolve(id), duration: 60)
            XCTAssertEqual(fade.enabled, id == "chosen")
            if id == "chosen" {
                XCTAssertEqual(fade.introEnd, 4_000_000)
                XCTAssertEqual(fade.tailStart, 52_000_000)
            }
            reopen.save(SongTransition.inherit.rule(saved.resolve(id)), for: id)
            let reset = profile.forTransition(a.id, b.id, earlier: reopen)
            XCTAssertTrue(SmartFade.eligible(a, b, shuffled: false, profile: reset))
            XCTAssertEqual(reset.resolve(id), defaults)
        }
        XCTAssertTrue(SongFadeStore(prefs, owner: owner, scope: nil, digest: digest).rules.isEmpty)
    }

    func testEarlierRuleOnIncomingSongPreventsSmartFadeUntilReset() throws {
        let scope = try scope()
        let owner = "pins.v1." + digest(scope)
        let bytes = try JSONEncoder().encode([server, "one", "b"])
        prefs.set([-1], forKey: "dn.songFade." + digest(bytes))
        let store = SongFadeStore(prefs, owner: owner, scope: scope, digest: digest)
        var a = Track(id: "a", title: "First", artistName: "Artist", albumId: "one", albumTitle: "One")
        var b = Track(id: "b", title: "Second", artistName: "Artist", albumId: "two", albumTitle: "Two")
        a.durationSeconds = 60
        b.durationSeconds = 60
        var profile = FadeProfile()
        profile.defaults = TrackFades(500, 2000)
        let first = profile.forTransition(a.id, b.id, earlier: store)
        XCTAssertEqual(first.resolve(a.id), profile.defaults)
        XCTAssertEqual(first.resolve(b.id), TrackFades())
        XCTAssertFalse(SmartFade.eligible(a, b, shuffled: false, profile: first))
        store.save(nil, for: b.id)
        let second = profile.forTransition(a.id, b.id, earlier: store)
        XCTAssertTrue(SmartFade.eligible(a, b, shuffled: false, profile: second))
    }

    func testHashedRulesAndExplicitResetAcrossOfflineLaunch() throws {
        let scope = try scope()
        let owner = "pins.v1." + digest(scope)
        func key(_ song: String) throws -> String { "dn.songFade." + digest(try JSONEncoder().encode([server, "one", song])) }
        prefs.set([-1], forKey: try key("off"))
        prefs.set([500, 4000], forKey: try key("pair"))
        prefs.set([1, 0], forKey: try key("bad"))
        prefs.set([false, false], forKey: try key("flags"))
        prefs.set(true, forKey: "dn.autoplay." + scope.base64EncodedString())
        let store = SongFadeStore(prefs, owner: owner, scope: scope, digest: digest)
        XCTAssertTrue(prefs.bool(forKey: owner + ".autoplay"))
        XCTAssertEqual(store.rule("off"), TrackFades())
        XCTAssertEqual(store.rule("pair"), TrackFades(500, 4000))
        XCTAssertNil(store.rule("bad"))
        XCTAssertNil(store.rule("flags"))
        store.save(nil, for: "pair")
        prefs.set(false, forKey: owner + ".autoplay")
        let offline = SongFadeStore(prefs, owner: owner, scope: nil, digest: digest)
        XCTAssertEqual(offline.rules, ["off": TrackFades()])
        let reload = SongFadeStore(prefs, owner: owner, scope: scope, digest: digest)
        XCTAssertNil(reload.rule("pair"))
        XCTAssertFalse(prefs.bool(forKey: owner + ".autoplay"))
        XCTAssertEqual(prefs.array(forKey: try key("pair")) as? [Int], [500, 4000])
    }

    func testWrongIdentityAndPreviousEmptyNativeSnapshotExcludeOldSettings() throws {
        let a = try scope(), b = try scope("two")
        let key = "pins.v1." + digest(b)
        prefs.set(true, forKey: "dn.autoplay.v2." + digest(a))
        prefs.set([500, 500], forKey: "dn.songFade." + digest(try JSONEncoder().encode([server, "one", "song"])))
        let mismatch = SongFadeStore(prefs, owner: key, scope: a, digest: digest)
        XCTAssertNil(mismatch.rule("song"))
        XCTAssertNil(prefs.object(forKey: key + ".autoplay"))
        let second = SongFadeStore(prefs, owner: key, scope: b, digest: digest)
        XCTAssertNil(second.rule("song"))
        let first = "pins.v1." + digest(a)
        prefs.set([String: [Int]](), forKey: first + ".trackFades")
        let existing = SongFadeStore(prefs, owner: first, scope: a, digest: digest)
        XCTAssertTrue(prefs.bool(forKey: first + ".autoplay"))
        XCTAssertNil(existing.rule("song"))
    }
}
