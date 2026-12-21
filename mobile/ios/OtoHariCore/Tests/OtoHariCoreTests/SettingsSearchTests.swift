import XCTest
import OtoHariCore

final class SettingsSearchTests: XCTestCase {
    private func matches(_ query: String, full: Bool = true) -> Set<SettingsTopic> {
        SettingsTopic.matching(query, downloads: full, online: full,
                               cache: full, listener: full, history: full)
    }

    func testTVPairingSearchRequiresAnOnlineSession() {
        for query in ["TV", "QR", "Scan TV QR code", "pair TV", "テレビ 承認"] {
            XCTAssertEqual(matches(query), [.devices])
            XCTAssertTrue(matches(query, full: false).isEmpty)
        }
    }

    func testSettingsLabelsAndAliases() {
        XCTAssertEqual(matches("app icon"), [.theme])
        XCTAssertEqual(matches("  "), Set(SettingsTopic.allCases))
        XCTAssertEqual(matches(" FADE   smart "), [.fades])
        XCTAssertEqual(matches("Ｗｉ－Ｆｉ 音質"), [.quality])
        XCTAssertEqual(matches("5g buffer"), [.quality])
        XCTAssertEqual(matches("曲全体を先読み"), [.quality])
        XCTAssertEqual(matches("last.fm"), [.listening])
        XCTAssertEqual(matches("autoplay"), [.playQueue])
        XCTAssertEqual(matches("AirPlay"), [.volume])
        XCTAssertEqual(matches("Cast audio"), [.volume])
        XCTAssertEqual(matches("Bluetooth"), [.volume])
        XCTAssertEqual(matches("Sonos", full: false), [.volume])
        XCTAssertEqual(matches("audio output"), [.volume])
        XCTAssertEqual(matches("Replay Gain"), [.gain])
        XCTAssertEqual(matches("ミニプレーヤー"), [.mini])
        XCTAssertTrue(matches("speed cassette").isEmpty)
        XCTAssertTrue(matches("sleep timer").isEmpty)
        XCTAssertEqual(matches("playback bar"), [.layout])
        XCTAssertEqual(matches("playback preferences"), [.speed])
        XCTAssertFalse(matches("playback cache").contains(.offline))
    }

    func testResolvesDeviceLanguageAndMatchesTranslatedTitles() {
        XCTAssertEqual(AppLanguage.resolve(["nl", "JA-jp", "de"]), .ja)
        XCTAssertEqual(AppLanguage.resolve(["fr_CA"]), .fr)
        XCTAssertEqual(AppLanguage.resolve(["unknown"]), .en)
        for language in AppLanguage.allCases {
            XCTAssertTrue(matches(language[.language], full: false).contains(.language))
            XCTAssertTrue(matches(language[.speed]).contains(.speed))
        }
    }

    func testUnavailableSettingsStayHidden() {
        XCTAssertEqual(matches("", full: false), [.language, .volume, .screen, .speed, .playQueue, .fades, .gain, .equalizer, .quality])
        for word in ["profile", "キャッシュ", "timer", "history", "レイアウト", "downloads"] {
            XCTAssertTrue(matches(word, full: false).isEmpty, word)
        }
    }
}
