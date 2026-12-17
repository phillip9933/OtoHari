import XCTest
@testable import OtoHariCore

final class EarlierStreamingTests: XCTestCase {
    func testNetworksOverrideIndependently() {
        let v1 = #"{"format":"mp3","rate":320}"#
        let v2 = #"{"wifi":{"format":"original","rate":192},"cellular":{"format":"opus","rate":96}}"#
        let result = EarlierStreaming(legacy: v1, profiles: v2)
        XCTAssertEqual(result.wifi, StreamQuality())
        XCTAssertEqual(result.cellular, StreamQuality(codec: .opus, kbps: 96))
        let partial = EarlierStreaming(legacy: v1, profiles: v2.replacingOccurrences(of: "96", with: "true"))
        XCTAssertEqual(partial.wifi, StreamQuality())
        XCTAssertEqual(partial.cellular, StreamQuality(codec: .mp3, kbps: 320))
    }

    func testInvalidValuesDoNotCreateNewSettings() {
        let value = EarlierStreaming(legacy: "null", profiles: #"{"wifi":{"format":"other","rate":192},"cellular":{"format":"mp3","rate":400}}"#)
        XCTAssertNil(value.wifi)
        XCTAssertNil(value.cellular)
    }

    func testExplicitNativeOriginalIsProtectedPerNetworkAndListener() {
        let name = "app.otohari.quality." + UUID().uuidString
        let prefs = UserDefaults(suiteName: name)!
        defer { prefs.removePersistentDomain(forName: name) }
        prefs.set(StreamQuality().key, forKey: "first.wifi")
        XCTAssertFalse(EarlierStreaming.available(prefs, owner: "first", cellular: false))
        XCTAssertTrue(EarlierStreaming.available(prefs, owner: "first", cellular: true))
        XCTAssertTrue(EarlierStreaming.available(prefs, owner: "second", cellular: false))
    }
}
