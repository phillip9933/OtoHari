import XCTest
@testable import OtoHariCore
@testable import OtoHariPlayback

final class ArtworkThemeTests: XCTestCase {
    private func sample(_ main: UInt32, _ alternate: UInt32 = 0, _ count: Int = 0) throws -> ArtworkTheme {
        let pixels = (0..<1024).map { ($0 >= 1024 - count ? alternate : main) | 0xff000000 }
        return try XCTUnwrap(ArtworkTheme.sample(pixels))
    }

    func testMatchesShippingArtworkColorsAndPreservesSecondColor() throws {
        XCTAssertEqual(try sample(0x172643, 0xf5a247, 300).colors, Palette(0x111d32, 0x1d283c, 0xe3e5e8, 0x9aa0ad, 0xf5a247))
        XCTAssertEqual(try sample(0xffefe0, 0x561249, 200).colors, Palette(0xfff3e8, 0xf2e7dc, 0x1f1d1b, 0x605a54, 0x561249))
        XCTAssertEqual(try sample(0x0055aa, 0xffcc22, 512).colors, Palette(0xffd959, 0xf2ce55, 0x1f1804, 0x604d0d, 0x00509f))
        XCTAssertEqual(try sample(0x438b51, 0x812372, 48).colors, Palette(0x72a87d, 0x6ca077, 0, 0x112314, 0x112314))
        XCTAssertEqual(try sample(0x172643, 0xf5a247, 300).glass.accent, 0xf8b975)
        XCTAssertNotEqual(try sample(0).glass.accent, try sample(0xffffff).glass.accent)
    }

    func testIgnoresTransparentPixelsAndRejectsInvalidBuffers() throws {
        XCTAssertNil(ArtworkTheme.sample([]))
        var pixels = [UInt32](repeating: 0x7fffffff, count: 1024)
        XCTAssertNil(ArtworkTheme.sample(pixels))
        pixels[0] = 0x80172643
        XCTAssertEqual(try sample(0x172643).colors, ArtworkTheme.sample(pixels)?.colors)
    }

    func testGlassAndRegularColorsAreReadableAcrossNeutralCrossover() throws {
        for v in 0...255 {
            let result = try sample(UInt32(v) * 0x10101)
            XCTAssertTrue(result.colors.readable)
            XCTAssertTrue(result.glass.readable)
            XCTAssertEqual(result.backdrop.count, 64)
            let color = try XCTUnwrap(result.backdrop.first)
            XCTAssertEqual(color >> 24, 255)
            let glass = result.glass
            XCTAssertTrue(Palette(Int(color & 0xffffff), glass.surface, glass.text, glass.muted, glass.accent).readable)
        }
        let gradient = try sample(0, 0xffffff, 512).backdrop
        XCTAssertNotEqual(gradient.first, gradient.last)
        XCTAssertGreaterThanOrEqual(Set(gradient).count, 4)
    }

    func testDeviceScopesAreIndependent() {
        XCTAssertEqual(ArtworkScope.allCases.map { $0.rawValue }, ["off", "player", "app", "frosted", "frosted-app"])
        func active(_ player: Bool, _ queue: Bool) -> [ArtworkScope] {
            ArtworkScope.allCases.filter { $0.active(player: player, queue: queue) }
        }
        XCTAssertEqual(active(false, false), [.app, .frostedApp])
        XCTAssertEqual(active(false, true), [.player, .app, .frostedApp])
        XCTAssertEqual(active(true, false), Array(ArtworkScope.allCases.dropFirst()))
    }

    @MainActor func testPlaybackArtworkSharesTheCacheLimit() async {
        let cover = PlaybackCover()
        let accepted = await cover.data("large") { Data(count: 4_194_304) }
        let rejected = await cover.data("oversize") { Data(count: 4_194_305) }
        XCTAssertEqual(accepted?.count, 4_194_304)
        XCTAssertNil(rejected)
    }

    @MainActor func testSharedAlbumReadIsInvalidatedByChangedAlbumOrSignOut() async {
        let cover = PlaybackCover()
        var reads = 0
        let old = Task { await cover.data("old") {
            reads += 1
            try? await Task.sleep(nanoseconds: 2_000_000_000)
            return Data([0])
        } }
        for _ in 0..<200 where reads == 0 { try? await Task.sleep(nanoseconds: 1_000_000) }
        guard reads == 1 else { old.cancel(); XCTFail("Initial cover read never started"); return }
        let current = await cover.data("current") { reads += 1; return Data([1]) }
        let stale = await old.value
        let same = await cover.data("current") { reads += 1; return Data([2]) }
        XCTAssertNil(stale)
        XCTAssertEqual(current, Data([1]))
        XCTAssertEqual(same, current)
        XCTAssertEqual(reads, 2)
        cover.clear()
        let next = await cover.data("current") { reads += 1; return Data([3]) }
        XCTAssertEqual(next, Data([3]))
        XCTAssertEqual(reads, 3)
    }
}
