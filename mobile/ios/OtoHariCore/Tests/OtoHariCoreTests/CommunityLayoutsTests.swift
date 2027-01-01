import XCTest
@testable import OtoHariCore

final class CommunityLayoutsTests: XCTestCase {
    func testRetryMissingPreviewsKeepsOrderAndFailedRefreshPreservesLastPage() async throws {
        let catalog = Array(0...11)
        var page = try await CommunityPage<Int, Int>().loading(.more, list: { catalog }, preview: {
            $0 == 3 ? nil : $0
        })
        XCTAssertTrue(page.canRetry)
        XCTAssertTrue(page.hasMore)
        XCTAssertEqual(page.items, Array(0...9).filter { $0 != 3 })
        page = try await page.loading(.more, list: { throw DNError.invalidResponse }, preview: { $0 })
        XCTAssertFalse(page.hasMore)
        var retried = [Int]()
        page = try await page.loading(.retry, list: { throw DNError.invalidResponse }, preview: {
            retried.append($0)
            return $0
        })
        XCTAssertEqual(retried, [3])
        XCTAssertEqual(page.items, catalog)
        XCTAssertFalse(page.canRetry)
        do {
            page = try await page.loading(.refresh, list: { [42] }, preview: { _ in nil })
            XCTFail("A failed refresh must not replace verified previews")
        } catch DNError.invalidResponse {}
        XCTAssertEqual(page.items, catalog)
    }

    func testReleaseGalleryOnlyAllowsTheCommunityAssetHostAndRepository() {
        let prefix = "https://github.com/phillip9933/OtoHari-Community/releases/download/gallery/"
        let path = prefix + "classic-v1-layout.json"
        XCTAssertEqual(galleryURL(path)?.absoluteString, path)
        XCTAssertNil(galleryURL(prefix + "../bad.json"))
        XCTAssertNil(galleryURL(path + "?query=other"))
        let signed = "https://release-assets.githubusercontent.com/github-production-release-asset/1494496880/" +
            "db5d25b0-cd39-4d52-b350-a33969f21c68?sig=test%3D&name=x"
        XCTAssertNotNil(galleryRedirect(signed))
        XCTAssertNil(galleryRedirect(signed.replacingOccurrences(of: "1494496880", with: "123")))
        XCTAssertNil(galleryRedirect(signed.replacingOccurrences(of: "https:", with: "http:")))
        XCTAssertNil(galleryRedirect(signed.replacingOccurrences(of: ".com/", with: ".com.evil.invalid/")))
        XCTAssertNil(galleryRedirect(path))
    }

    typealias Row = [String: Any]
    let digest = String(repeating: "a", count: 64)

    func asset(_ data: Data, _ target: String, _ style: String? = nil) -> Row {
        var value: Row = ["target": target, "role": "layout", "formatVersion": 3, "bytes": data.count,
                          "url": "files/sample-v1-\(target).json", "sha256": digest]
        value["style"] = style
        return value
    }

    func revision(_ version: Int, _ assets: Row...) -> Row { ["version": version, "assets": assets] }

    func read(_ versions: Row...) throws -> [CommunityLayout] {
        let design: Row = ["id": "dual", "name": "Dual", "author": "Mira", "versions": versions]
        let data = try JSONSerialization.data(withJSONObject: ["schemaVersion": 2, "designs": [design]] as Row)
        return try CommunityLayout.read(data, profile: .tv)
    }

    func testSkinCatalogChecksFileVersionAndUsesVisibleMedia() throws {
        let cases: [(PlayerSkin.Preset, LayoutCategory)] = [
            (.studio, .record), (.tape, .cassette), (.disc, .cd), (.sleeve, .standard)
        ]
        for (preset, category) in cases {
            let layout = PlayerGrid.template(preset, wide: true)
            let data = try layout.encode()
            var item = asset(data, "tv", category.rawValue.lowercased())
            XCTAssertNil(try read(revision(1, item)).first?.verified(data) { _ in digest })
            item["formatVersion"] = 5
            let choice = try XCTUnwrap(read(revision(1, item)).first?.verified(data) { _ in digest })
            XCTAssertEqual(choice.category, category)
            let saved = try XCTUnwrap(LayoutShelf(nil)?.adding(choice))
            XCTAssertEqual(LayoutShelf(saved)?.copies.first?.grid, layout)
            item["style"] = "unsupported"
            XCTAssertNil(try read(revision(1, item)).first?.verified(data) { _ in digest })
            item["formatVersion"] = 7
            XCTAssertTrue(try read(revision(1, item)).isEmpty)
        }
    }

    func testStudioGalleryChecksVersionBeforePreservingRemixAndGroups() throws {
        var grid = PlayerGrid.template(.studio, wide: true)
        grid.studio = LayoutStudio(groups: [StyleGroup(name: "Album", items: [PlayerField.artwork.rawValue])],
                                   remix: ["surface", "arm"], followArm: false)
        let data = try grid.encode()
        var item = asset(data, "tv", "record")
        item["formatVersion"] = 5
        XCTAssertNil(try read(revision(1, item)).first?.verified(data) { _ in digest })
        item["formatVersion"] = 6
        let choice = try XCTUnwrap(read(revision(1, item)).first?.verified(data) { _ in digest })
        XCTAssertEqual(choice.grid, grid)
        let saved = try XCTUnwrap(LayoutShelf(nil)?.adding(choice))
        XCTAssertEqual(LayoutShelf(saved)?.copies.first?.grid, grid)
    }

    func testThemesKeepRevisionsAndRejectInvalidAssetsWithoutChangingLocalEdits() throws {
        var draft = ThemeDraft(.preset(.studio), dark: true)
        let bytes = Data(try XCTUnwrap(draft.json).utf8)
        let theme: Row = ["role": "theme", "url": "files/duo.json", "bytes": bytes.count, "formatVersion": 1, "sha256": digest]
        let cd = try PlayerGrid.deck(wide: true, preset: .studio).encode()
        let tv = asset(cd, "tv", "cd")
        func list(_ versions: Row...) throws -> [CommunityTheme] {
            let design: Row = ["id": "duo", "name": "Duo", "author": "Mira", "downloads": 17, "versions": versions]
            return try CommunityTheme.read(JSONSerialization.data(withJSONObject: ["schemaVersion": 2, "designs": [design]] as Row))
        }
        let pack = revision(1, tv, theme)
        XCTAssertNotNil(try read(pack).first?.verified(cd) { _ in digest })
        let entry = try XCTUnwrap(list(pack).first)
        XCTAssertNil(entry.verified(bytes.dropLast()) { _ in digest })
        XCTAssertNil(entry.verified(bytes) { _ in "" })
        let first = try XCTUnwrap(entry.verified(bytes) { _ in digest })
        let second = try XCTUnwrap(list(revision(2, theme), pack).first?.verified(bytes) { _ in digest })
        draft.name = "My edit"
        let edit = try XCTUnwrap(ThemeCopy.local(.custom(draft)))
        var shelf = try XCTUnwrap(ThemeShelf(nil))
        for item in [first, second, edit] { shelf = try XCTUnwrap(ThemeShelf(try XCTUnwrap(shelf.adding(item)))) }
        XCTAssertEqual(shelf.copies, [first, second, edit])
        XCTAssertEqual(second.credit, "Mira · v2 · 17 downloads")
        XCTAssertNil(shelf.adding(first))
        XCTAssertEqual(ThemeShelf(shelf.removing(first.id))?.copies, [second, edit])
        XCTAssertTrue(try list(pack, revision(2, tv)).isEmpty)
        XCTAssertTrue(try list(revision(2, theme, theme)).isEmpty)
        var bad = theme
        bad["target"] = "tv"
        XCTAssertTrue(try list(revision(2, bad)).isEmpty)
        bad = theme
        bad["url"] = "files/../bad.json"
        XCTAssertTrue(try list(revision(2, bad)).isEmpty)
        XCTAssertNil(ThemeShelf(Data("bad".utf8)))
    }

    func testOfflineCreditUsesDesignDownloadsOnceAcrossTargets() throws {
        let record = try PlayerGrid.record(wide: true, halo: false).encode()
        let cd = try PlayerGrid.deck(wide: true, preset: .studio).encode()
        var tv = asset(cd, "tv", "cd")
        tv["downloads"] = 3
        var design: Row = ["id": "dual", "name": "Dual", "author": "Mira", "downloads": 17, "likes": 40,
            "versions": [revision(2, tv, asset(record, "phone-landscape", "record"))]]
        let catalog = try JSONSerialization.data(withJSONObject: ["schemaVersion": 2, "designs": [design]] as Row)
        for (target, data) in [(LayoutTarget.tv, cd), (.phoneLandscape, record)] {
            let item = try XCTUnwrap(CommunityLayout.read(catalog, profile: target).first)
            let choice = try XCTUnwrap(item.verified(data) { _ in digest })
            let saved = try XCTUnwrap(LayoutShelf(nil)?.adding(choice))
            XCTAssertEqual(LayoutShelf(saved)?.copies.first?.subtitle, "Mira · v2 · 17 downloads")
            let old = String(decoding: saved, as: UTF8.self).replacingOccurrences(of: "17 downloads", with: "40 likes")
            XCTAssertEqual(LayoutShelf(Data(old.utf8))?.copies.first?.subtitle, "Mira · v2")
        }
        let cases: [(Any?, String)] = [(1, " · 1 download"), (0, " · 0 downloads"), (-1, ""), ("12", ""), (nil, "")]
        for (count, suffix) in cases {
            design["downloads"] = count
            let data = try JSONSerialization.data(withJSONObject: ["schemaVersion": 2, "designs": [design]] as Row)
            let item = try XCTUnwrap(CommunityLayout.read(data, profile: .tv).first)
            XCTAssertEqual(item.verified(cd) { _ in digest }?.subtitle, "Mira · v2" + suffix)
        }
    }

    func testLatestVersionResolvesBeforeTargetAndCategory() throws {
        let record = try PlayerGrid.record(wide: true, halo: false).encode()
        let cd = try PlayerGrid.deck(wide: true, preset: .studio).encode()
        let wide = asset(record, "phone-landscape")
        let old = revision(1, asset(cd, "tv", "cd"), wide)
        let first = try XCTUnwrap(read(old).first?.verified(cd) { _ in digest })
        XCTAssertEqual(first.category, .cd)
        let second = try XCTUnwrap(read(revision(2, wide), old).first?.verified(record) { _ in digest })
        XCTAssertEqual(second.category, .record)
        XCTAssertEqual(second.target, .phoneLandscape)
        XCTAssertNotEqual(first.id, second.id)
        let previous = try XCTUnwrap(LayoutShelf(nil)?.adding(first))
        let both = try XCTUnwrap(LayoutShelf(previous)?.adding(second))
        XCTAssertEqual(LayoutShelf(both)?.copies.count, 2)
        XCTAssertTrue(try read(old, revision(2, asset(record, "phone-portrait"))).isEmpty)
    }

    func testVerifiedSourceTargetAppearanceSurvivesSavingCopyingAndEditingButIsNotShared() throws {
        let base = PlayerGrid.deck(wide: true, disc: false)
        XCTAssertEqual(base.item(.volume)?.rotary, true)
        let bytes = try base.encode()
        let wide = asset(bytes, "phone-landscape", "cassette")
        let settings: Row = ["deckColor":"#228984", "tapeColor":"#B53D64", "knobOnly":true]
        let map = ["phone-landscape":settings]
        var design = revision(2, wide)
        design["appearance"] = map
        let item = try XCTUnwrap(read(design).first)
        XCTAssertNil(item.verified(bytes) { _ in "wrong" })
        let choice = try XCTUnwrap(item.verified(bytes) { _ in digest })
        XCTAssertEqual(choice.target, .phoneLandscape)
        let grid = choice.grid
        var art = try XCTUnwrap(grid.item(.artwork))
        var volume = try XCTUnwrap(grid.item(.volume))
        XCTAssertEqual(art.artwork.deckColor, "#228984")
        XCTAssertEqual(art.artwork.tapeColor, "#B53D64")
        XCTAssertTrue(volume.knobOnly)
        let local = try XCTUnwrap(LayoutChoice.saved("TV copy", target: .tv, grid: grid))
        let shelf = try XCTUnwrap(LayoutShelf(nil)?.adding(choice))
        let both = try XCTUnwrap(LayoutShelf(shelf)?.adding(local))
        XCTAssertEqual(LayoutShelf(both)?.copies.map(\.grid), [grid, grid])
        XCTAssertEqual(DeviceLayout.read(try DeviceLayout.encode(grid)), grid)
        XCTAssertEqual(DeviceLayout.read(bytes), base)
        XCTAssertEqual(PlayerGrid.decode(try grid.encode()), base)
        XCTAssertEqual(PlayerLayoutCode.read(try XCTUnwrap(PlayerLayoutCode.encode(grid))), base)
        XCTAssertNil(PlayerLayoutCode.read(String(decoding: try DeviceLayout.encode(grid), as: UTF8.self)))
        var invalid = try XCTUnwrap(JSONSerialization.jsonObject(with: bytes) as? Row)
        invalid["appearance"] = settings
        XCTAssertNil(PlayerGrid.decode(try JSONSerialization.data(withJSONObject: invalid)))
        art.artwork.style = "cd"
        XCTAssertEqual(art.artwork.deckColor, "#228984")
        XCTAssertNil(art.artwork.tapeColor)
        art.artwork.style = "cover"
        volume.rotary = false
        let plain = try XCTUnwrap(grid.putting(art)?.putting(volume))
        XCTAssertFalse(plain.hasDeviceAppearance)
        var history = GridHistory(grid)
        history.edit(plain)
        history.undo()
        XCTAssertEqual(history.grid, grid)
        let cd = try PlayerGrid.deck(wide: true, disc: true).encode()
        var exact = revision(3, wide, asset(cd, "tv", "cd"))
        exact["appearance"] = map
        let resolved = try XCTUnwrap(read(design, exact).first?.verified(cd) { _ in digest })
        XCTAssertFalse(resolved.grid.hasDeviceAppearance)
        let newer = try XCTUnwrap(read(design, revision(4, wide)).first?.verified(bytes) { _ in digest })
        XCTAssertFalse(newer.grid.hasDeviceAppearance)
    }

    func testRejectsBrokenMetadataAndIncompatibleControls() throws {
        let cd = try PlayerGrid.deck(wide: true, disc: true).encode()
        func design(_ map: Row) throws -> [CommunityLayout] {
            var item = revision(1, asset(cd, "tv", "cd"))
            item["appearance"] = map
            return try read(item)
        }
        let bad: [Row] = [[:], ["knobOnly":1], ["knobOnly":false], ["deckColor":"#abc"],
                          ["tapeColor":"123456"], ["buttonColor":"#228984"]]
        for row in bad { XCTAssertTrue(try design(["tv":row]).isEmpty) }
        let color = ["deckColor":"#FFccAA"]
        XCTAssertTrue(try design(["phone-portrait":color]).isEmpty)
        let valid = try XCTUnwrap(design(["tv":color]).first?.verified(cd) { _ in digest })
        XCTAssertEqual(valid.grid.item(.artwork)?.artwork.deckColor, "#FFccAA")
        let tape = try XCTUnwrap(design(["tv":["tapeColor":"#112233"]]).first)
        XCTAssertNil(tape.verified(cd) { _ in digest })
        let knob = ["tv":["knobOnly":true]]
        let dial = try XCTUnwrap(design(knob).first?.verified(cd) { _ in digest })
        XCTAssertEqual(dial.grid.item(.volume)?.knobOnly, true)
        let noDial = try XCTUnwrap(PlayerGrid.deck(wide: true, disc: true).removing(.volume)).encode()
        var version = revision(1, asset(noDial, "tv", "cd"))
        version["appearance"] = knob
        let incompatible = try XCTUnwrap(read(version).first)
        XCTAssertNil(incompatible.verified(noDial) { _ in digest })
    }

    func testInvalidAndAmbiguousAssetsCannotReplaceADesign() throws {
        let cd = try PlayerGrid.deck(wide: true, preset: .studio).encode()
        var tv = asset(cd, "tv", "cd")
        let item = try XCTUnwrap(read(revision(1, tv)).first)
        XCTAssertNil(item.verified(cd.dropLast()) { _ in digest })
        XCTAssertNil(item.verified(cd) { _ in "wrong" })
        XCTAssertNil(try read(revision(1, asset(cd, "tv", "record"))).first?.verified(cd) { _ in digest })
        XCTAssertTrue(try read(revision(1, tv, tv)).isEmpty)
        XCTAssertTrue(try read(revision(1, tv), revision(1, tv)).isEmpty)
        tv["url"] = "https://example.org/file.json"
        XCTAssertTrue(try read(revision(1, tv)).isEmpty)
        tv["url"] = "files/../secret.json"
        XCTAssertTrue(try read(revision(1, tv)).isEmpty)
        tv = asset(cd, "tv", "cd")
        tv["formatVersion"] = 2
        XCTAssertTrue(try read(revision(1, tv)).isEmpty)
    }
}
