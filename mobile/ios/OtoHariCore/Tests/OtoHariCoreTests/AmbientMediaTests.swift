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

    func testOnlyMissingReleasesUseThePinnedOriginals() {
        for scene in AmbientScene.allCases {
            XCTAssertEqual(scene.archiveURL(for: 404)?.absoluteString,
                           "https://raw.githubusercontent.com/phillip9933/OtoHari/d4f59888b54ec34cdf24e8c627121009a7f54f7d/mobile/ios/OtoHariCore/Sources/OtoHariListening/Finishes/" + scene.filename)
            for status in [200, 301, 302, 403, 500] { XCTAssertNil(scene.archiveURL(for: status)) }
        }
    }

    func testRedirectOnlyAllowsCommunityReleaseAssets() {
        XCTAssertNotNil(
            AmbientScene.allowedRedirect(
                "https://release-assets.githubusercontent.com/github-production-release-asset/1494496880/12345678-1234-1234-1234-123456789abc?sig=1"
            )
        )
        XCTAssertNil(
            AmbientScene.allowedRedirect(
                "https://release-assets.githubusercontent.com/github-production-release-asset/9999999999/12345678-1234-1234-1234-123456789abc"
            )
        )
        XCTAssertNil(AmbientScene.allowedRedirect("https://example.com/oh_winter.mp4"))
        XCTAssertNil(
            AmbientScene.allowedRedirect(
                "http://release-assets.githubusercontent.com/github-production-release-asset/1494496880/12345678-1234-1234-1234-123456789abc"
            )
        )
    }
}
