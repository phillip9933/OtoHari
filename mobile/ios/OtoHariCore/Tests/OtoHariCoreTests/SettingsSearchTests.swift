import XCTest
import OtoHariCore
@testable import OtoHariListening

final class SettingsSearchTests: XCTestCase {
    func testServerCategoryChecksEachSessionAndHasVisibleRecovery() {
        let session = UUID()
        func request(_ id: UUID, offline: Bool = false, revision: Int = 0, attempt: Int = 0) -> ServerPermissionCheck {
            ServerPermissionCheck(session: id, offline: offline, profileRevision: revision, attempt: attempt)
        }
        let check = request(session)
        let admin = (check, ServerPermissionCheck.Access.allowed)
        XCTAssertEqual(check.access(after: nil), .checking)
        XCTAssertEqual(check.access(after: admin), .allowed)
        XCTAssertNil(check.access(after: admin).message)
        XCTAssertEqual(request(UUID()).access(after: admin), .checking)
        XCTAssertEqual(request(session, revision: 1).access(after: admin), .checking)
        XCTAssertEqual(request(session, attempt: 1).access(after: (check, .failed)), .checking)
        XCTAssertEqual(request(session, offline: true).access(after: admin), .offline)
        for status in [ServerPermissionCheck.Access.checking, .restricted, .offline, .failed] {
            let access = check.access(after: (check, status))
            XCTAssertEqual(access.canRetry, status == .restricted || status == .failed)
            guard let label = access.message else { return XCTFail("Missing status for \(status)") }
            for language in AppLanguage.allCases { XCTAssertFalse(language[label].isEmpty) }
        }
    }

    private func matches(_ query: String, full: Bool = true) -> Set<SettingsTopic> {
        SettingsTopic.matching(query, downloads: full, online: full,
                               cache: full, listener: full, history: full)
    }

    func testCompanionSettingCanBeFoundByNameAndFeature() {
        for query in ["Lock screen", "lockscreen", "Live Activity", "Live Activities", "Dynamic Island", "OtoHari companion", "ロック画面"] {
            // "Lock screen" also matches the existing screen auto-lock preference.
            XCTAssertTrue(matches(query).contains(.lockScreen), query)
            XCTAssertFalse(matches(query, full: false).contains(.lockScreen), query)
        }
        for language in AppLanguage.allCases {
            XCTAssertTrue(matches(language[.lockScreen]).contains(.lockScreen))
        }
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
