import XCTest
@testable import OtoHariCore

final class AmbientMediaTests: XCTestCase {
    func testPinnedManifestMatchesCommunityReleaseAndDigests() {
        XCTAssertEqual(
            AmbientScene.hearthRoom.downloadURL.absoluteString,
            "https://github.com/phillip9933/OtoHari-Community/releases/download/ambient-v1/oh_hearth_room.mp4"
        )
        XCTAssertEqual(
            AmbientScene.winter.downloadURL.absoluteString,
            "https://github.com/phillip9933/OtoHari-Community/releases/download/ambient-v1/oh_winter.mp4"
        )
        XCTAssertTrue(AmbientScene.hearthRoom.matchesDigest(bytes: 6_546_430, digestHex: AmbientScene.hearthRoom.sha256.uppercased()))
        XCTAssertFalse(AmbientScene.hearthRoom.matchesDigest(bytes: 6_546_429, digestHex: AmbientScene.hearthRoom.sha256))
        XCTAssertFalse(AmbientScene.hearthRoom.matchesDigest(bytes: 6_546_430, digestHex: String(repeating: "0", count: 64)))
        XCTAssertEqual(AmbientScene.forFireplace(festive: true), .winter)
        XCTAssertEqual(AmbientScene.forFireplace(festive: false), .hearthRoom)
    }

    func testSmoothLoopsAreSeasonalAndAlreadyRetimed() {
        XCTAssertEqual(AmbientScene.winter.playbackRate, 0.5)
        XCTAssertEqual(AmbientScene.forFireplace(festive: false) { $0 == .winter60 }, .hearthRoom)
        XCTAssertEqual(AmbientScene.forFireplace(festive: true) { _ in true }, .winter60)
        XCTAssertEqual(AmbientScene.forFireplace(festive: false) { _ in true }, .hearthRoom60)
        for scene in [AmbientScene.hearthRoom60, .winter60] {
            XCTAssertEqual(scene.playbackRate, 1)
            XCTAssertEqual(scene.downloadURL.absoluteString, "https://github.com/phillip9933/OtoHari/releases/download/android-v2.0.0-beta.16/" + scene.filename)
            XCTAssertNil(scene.archiveURL(for: 404))
        }
    }

    func testOnlyMissingReleasesUseThePinnedOriginals() {
        for scene in [AmbientScene.hearthRoom, .winter] {
            XCTAssertEqual(scene.archiveURL(for: 404)?.absoluteString,
                           "https://raw.githubusercontent.com/phillip9933/OtoHari/d4f59888b54ec34cdf24e8c627121009a7f54f7d/mobile/ios/OtoHariCore/Sources/OtoHariListening/Finishes/" + scene.filename)
            for status in [200, 301, 302, 403, 500] { XCTAssertNil(scene.archiveURL(for: status)) }
        }
    }

    func testRedirectMustMatchTheScenesRepository() {
        let app = "https://release-assets.githubusercontent.com/github-production-release-asset/1468177428/12345678-1234-1234-1234-123456789abc?sig=1"
        let community = app.replacingOccurrences(of: "1468177428", with: "1494496880")
        for scene in AmbientScene.allCases {
            XCTAssertEqual(scene.allowedRedirect(app)?.absoluteString, scene.smooth ? app : nil)
            XCTAssertEqual(scene.allowedRedirect(community)?.absoluteString, scene.smooth ? nil : community)
            XCTAssertNil(scene.allowedRedirect(app.replacingOccurrences(of: "https:", with: "http:")))
            XCTAssertNil(scene.allowedRedirect(app + "#fragment"))
            XCTAssertNil(scene.allowedRedirect(String(app.prefix { $0 != "?" })))
        }
    }

    func testOriginalVideoRedirectOnlyAllowsCommunityReleaseAssets() {
        XCTAssertNotNil(
            AmbientScene.winter.allowedRedirect(
                "https://release-assets.githubusercontent.com/github-production-release-asset/1494496880/12345678-1234-1234-1234-123456789abc?sig=1"
            )
        )
        XCTAssertNil(
            AmbientScene.winter.allowedRedirect(
                "https://release-assets.githubusercontent.com/github-production-release-asset/9999999999/12345678-1234-1234-1234-123456789abc"
            )
        )
        XCTAssertNil(AmbientScene.winter.allowedRedirect("https://example.com/oh_winter.mp4"))
        XCTAssertNil(
            AmbientScene.winter.allowedRedirect(
                "http://release-assets.githubusercontent.com/github-production-release-asset/1494496880/12345678-1234-1234-1234-123456789abc"
            )
        )
    }
}
