import XCTest
@testable import OtoHariCore
@testable import OtoHariHome

final class HomeLayoutTests: XCTestCase {
    let song = Track(id: "same", title: "Song", artistName: "Artist", albumId: "same", albumTitle: "Record")
    let mix = Pin(.mix, "slot", "Daily")

    func testHomeCaptionsTranslateOnlyGeneratedDetails() {
        let item = Pin(.customMix, "m", "Personal", "Mix · On this device")
        XCTAssertEqual(item.caption(.en, includeKind: true), "Mix · On this device")
        XCTAssertEqual(item.caption(.ja, includeKind: true), "ミックス · この端末")
        XCTAssertEqual(mix.caption(.ja), "デイリーミックス")
        XCTAssertEqual(Pin(.radio, "genre:jazz", "Jazz", "Library radio").caption(.ja, includeKind: true), "ライブラリラジオ")
        let song = Pin(.track, "id", "Song", "Library radio")
        XCTAssertEqual(song.caption(.ja), "Library radio")
        XCTAssertEqual(song.caption(.ja, includeKind: true), "曲 · Library radio")
    }

    func testRefreshedPlaylistTitlesRespectEditsAndPinTypes() throws {
        let list = Pin(.playlist, "same", "Late trains", "Owner")
        let smart = Pin(.smart, "same", "Stars", "DN")
        let local = Pin(.localSmart, "same", "On device")
        let before = HomeLayout(pins: [list, smart, local, song.pin])
        let rows = [Pick(Pin(.playlist, "same", "Night trains"), "Playlists"),
                    Pick(Pin(.smart, "same", "Favorites"), "Smart"), Pick(Pin(.localSmart, "same", "Other"), "Local")]
        var updated = before
        updated.move(smart, by: -1)
        updated.refreshPlaylistTitles(rows, requested: before)
        XCTAssertEqual(updated.pins, [Pin(.smart, "same", "Favorites", "DN"), Pin(.playlist, "same", "Night trains", "Owner"), local, song.pin])
        XCTAssertEqual(try JSONDecoder().decode([Pin].self, from: JSONEncoder().encode(updated.pins)), updated.pins)
        var edited = before
        edited.reconcilePlaylist(Pin(.playlist, "same", "My list"), deleted: false)
        edited.toggle(smart)
        let expected = edited
        edited.refreshPlaylistTitles(rows, requested: before)
        XCTAssertEqual(edited, expected)
        var ambiguous = before
        ambiguous.refreshPlaylistTitles([rows[0], rows[0], Pick(Pin(.smart, "same", " \n"), "Smart")], requested: before)
        XCTAssertEqual(ambiguous, before)
        ambiguous.refreshPlaylistTitles([], requested: before)
        XCTAssertEqual(ambiguous, before)
    }

    func testStableIdentityAndOrdering() throws {
        let album = try XCTUnwrap(song.albumPin)
        let renamed = Pin(.mix, "slot", "Today")
        var layout = HomeLayout(pins: [song.pin, album, mix, renamed])
        XCTAssertTrue(layout.contains(renamed))
        layout.move(song.pin, by: -1)
        layout.move(mix, by: 1)
        XCTAssertEqual(layout.pins, [song.pin, album, mix])
        layout.move(renamed, by: -1)
        layout.move(song.pin, by: 1)
        XCTAssertEqual(layout.pins, [mix, song.pin, album])
        layout.toggleRecent()
        layout.toggle(renamed)
        XCTAssertEqual(layout.pins, [song.pin, album])
        XCTAssertFalse(layout.recent)
    }

    func testArrangePinsKeepsTheDraftLocalAndDoesNotEditOtherHomePreferences() throws {
        let suite = UUID().uuidString
        let prefs = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { prefs.removePersistentDomain(forName: suite) }
        let store = HomeStorage(defaults: prefs, key: "pins.v1.owner")
        let album = try XCTUnwrap(song.albumPin)
        let playlist = Pin(.playlist, album.key, album.title)
        let daily = mix.remembering([song])
        let saved = HomeLayout(pins: [album, playlist, daily], recent: false, shelves: [.stations])
        try store.save(saved, replacing: store.load())
        prefs.set(["future", HomeShelf.stations.rawValue], forKey: store.key + ".shelves")
        let untouched = prefs.stringArray(forKey: store.key + ".shelves")
        var draft = try store.load()
        draft.move(playlist, by: -1)
        draft.toggle(album)
        XCTAssertEqual(try store.load().pins, saved.pins)
        try store.save(draft, replacing: saved)
        let reopened = try store.load()
        XCTAssertEqual(reopened.pins, [playlist, daily])
        XCTAssertEqual(reopened.savedBatch(mix), [song.id])
        XCTAssertFalse(reopened.recent)
        draft.toggle(playlist)
        draft.toggle(daily)
        XCTAssertEqual(try store.load().pins, reopened.pins)
        try store.save(draft, replacing: reopened)
        XCTAssertTrue(try store.load().pins.isEmpty)
        XCTAssertEqual(prefs.stringArray(forKey: store.key + ".shelves"), untouched)
    }

    func testScopedPreferencesAndExistingPinActions() throws {
        let suite = UUID().uuidString
        let prefs = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { prefs.removePersistentDomain(forName: suite) }
        let store = HomeStorage(defaults: prefs, key: "pins.v1.first")
        prefs.set(try JSONEncoder().encode([song.pin, mix]), forKey: store.key)
        prefs.set(true, forKey: store.key + ".hideRecent")
        let saved = try store.load()
        XCTAssertFalse(saved.recent)
        XCTAssertEqual(saved.pins.first?.directTrack, song)
        XCTAssertNil(mix.directTrack)
        var next = saved
        next.move(mix, by: -1)
        next.toggleRecent()
        next.toggle(.stations)
        next.toggle(.mixes)
        next.move(.mixes, by: -1)
        next.move(.mixes, by: -1)
        XCTAssertEqual(next.shelves, [.mixes, .stations])
        try store.save(next, replacing: saved)
        XCTAssertEqual(try store.load(), next)
        XCTAssertEqual(try HomeStorage(defaults: prefs, key: "pins.v1.other").load(), HomeLayout())
        prefs.set(Data("invalid".utf8), forKey: store.key)
        XCTAssertThrowsError(try store.load())
    }

    func testContinuationFollowsTheSelection() throws {
        let album = try XCTUnwrap(song.albumPin)
        XCTAssertEqual(BrowseSource(.home).continuation("a")?.recent, true)
        let detail = BrowseSource(.home, detail: album)
        XCTAssertFalse(detail.isHome)
        let next = try XCTUnwrap(detail.continuation("a"))
        XCTAssertEqual(next.source, album)
        XCTAssertFalse(next.recent)
        XCTAssertEqual(BrowseSource(.favorites).continuation("a")?.favorites, true)
        XCTAssertNil(detail.continuation(nil))
    }
}

extension HomeLayoutTests {
    func testMixStorageAndPinLifecycle() throws {
        let suite = UUID().uuidString
        let prefs = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { prefs.removePersistentDomain(forName: suite) }
        let store = HomeStorage(defaults: prefs, key: "pins.v1.first")
        let seeds = (1...9).map { _ -> MixSeed in
            let id = UUID().uuidString
            return MixSeed(id: id, title: "Band", artist: "Band", artistId: id)
        }
        let custom = LibraryMix(title: "Daily", mode: .artists, seeds: Array(seeds.prefix(8)))
        XCTAssertTrue(custom.valid)
        XCTAssertFalse(LibraryMix(title: "Daily", mode: .artists, seeds: seeds).valid)
        XCTAssertFalse(LibraryMix(title: "Daily", mode: .artists, seeds: [seeds[0], seeds[0]]).valid)
        XCTAssertFalse(LibraryMix(title: "Daily", mode: .artists, seeds: []).valid)
        XCTAssertFalse(LibraryMix(title: String(repeating: "a", count: 121), mode: .artists, seeds: custom.seeds).valid)
        let daily = Pin(.mix, custom.id.uuidString, custom.title)
        var layout = HomeLayout(pins: [daily])
        layout.saveMix(custom)
        XCTAssertEqual(layout.pins, [daily])
        layout.toggle(custom.pin)
        let renamed = LibraryMix(id: custom.id, title: "Trip", mode: .artists, seeds: custom.seeds)
        layout.saveMix(renamed)
        try store.save(layout, replacing: HomeLayout())
        XCTAssertEqual(try store.load(), layout)
        XCTAssertEqual(try HomeStorage(defaults: prefs, key: "other").load(), HomeLayout())
        layout.removeMix(custom)
        XCTAssertEqual(layout.pins, [daily, renamed.pin])
        layout.removeMix(renamed)
        XCTAssertEqual(layout.pins, [daily])
        prefs.set(try JSONEncoder().encode([custom, renamed]), forKey: store.key + ".mixes")
        XCTAssertThrowsError(try store.load())
    }
}

extension HomeLayoutTests {
    func testLastMixPlanKeepsLocalOrderAndExpiresOnSeedChange() throws {
        let seeds = (1...2).map { _ -> MixSeed in
            let id = UUID().uuidString
            return MixSeed(id: id, title: "Band", artist: "Band", artistId: id)
        }
        let custom = LibraryMix(title: "Trip", mode: .artists, seeds: seeds)
        let songs = ["c", "b", "a"].map { Track(id: $0, title: $0, artistName: "", albumId: "", albumTitle: "") }
        let local = ["a": songs[2], "c": songs[0]]
        var layout = HomeLayout()
        layout.saveMix(custom)
        layout.rememberMix(custom, songs: songs)
        layout.saveMix(LibraryMix(id: custom.id, title: "Travel", mode: .artists, seeds: seeds))
        let restored = try JSONDecoder().decode([LibraryMix].self, from: JSONEncoder().encode(layout.mixes))
        XCTAssertEqual(restored[0].downloaded { local[$0] }.map(\.id), ["c", "a"])
        layout.saveMix(LibraryMix(id: custom.id, title: "Travel", mode: .artists, seeds: [seeds[0]]))
        layout.rememberMix(custom, songs: songs)
        XCTAssertTrue(layout.mixes[0].downloaded { local[$0] }.isEmpty)
    }
}

extension HomeLayoutTests {
    func testScopedSmartRulesAndIndependentPinIdentity() throws {
        let suite = UUID().uuidString
        let prefs = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { prefs.removePersistentDomain(forName: suite) }
        let store = HomeStorage(defaults: prefs, key: "pins.v1.first")
        let rules = SmartRules(extras: [.genre: "Soul", .maxPlays: "1"])
        let list = DeviceList(title: "Test", rules: rules)
        let other = Pin(.smart, list.pin.key, "Web")
        var layout = HomeLayout(pins: [other, list.pin])
        layout.saveSmart(list)
        layout.toggleRecent()
        try store.save(layout, replacing: HomeLayout())
        var saved = try store.load()
        XCTAssertEqual(saved, layout)
        XCTAssertTrue(try HomeStorage(defaults: prefs, key: "pins.v1.second").load().smart.isEmpty)
        let updated = DeviceList(id: list.id, title: "New", rules: rules)
        saved.saveSmart(updated)
        XCTAssertEqual(saved.pins, [other, updated.pin])
        saved.removeSmart(updated)
        XCTAssertEqual(saved.pins, [other])
        XCTAssertFalse(SmartRules(extras: [.from: "0"]).valid)
        XCTAssertFalse(SmartRules(extras: [.formats: "flac,,mp3"]).valid)
    }
}

extension HomeLayoutTests {
    func testDamagedCollectionsRemainReadOnlyWithoutBlockingOtherEdits() throws {
        let suite = UUID().uuidString
        let prefs = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { prefs.removePersistentDomain(forName: suite) }
        var store = HomeStorage(defaults: prefs, key: "pins.v1.first")
        let list = DeviceList(title: "Saved", rules: SmartRules(extras: [.genre: "Soul"]))
        let invalid = Data("unknown".utf8)
        prefs.set(invalid, forKey: store.key)
        prefs.set("new type", forKey: store.key + ".mixes")
        let initial = store.recover()
        XCTAssertFalse(store.canPin)
        XCTAssertFalse(store.canSaveMixes)
        XCTAssertTrue(store.canSaveSmart)
        var updated = initial
        updated.toggleRecent()
        updated.saveSmart(list)
        try store.save(updated, replacing: initial)
        XCTAssertEqual(store.recover(), updated)
        var changes = updated
        changes.toggle(mix)
        XCTAssertThrowsError(try store.save(changes, replacing: updated))
        changes = updated
        let id = UUID().uuidString
        changes.saveMix(LibraryMix(title: "New", mode: .artists,
            seeds: [MixSeed(id: id, title: "Band", artist: "Band", artistId: id)]))
        XCTAssertEqual(changes.mixes.count, 1)
        XCTAssertThrowsError(try store.save(changes, replacing: updated))
        XCTAssertEqual(prefs.data(forKey: store.key), invalid)
        XCTAssertEqual(prefs.string(forKey: store.key + ".mixes"), "new type")
        prefs.removeObject(forKey: store.key)
        prefs.removeObject(forKey: store.key + ".mixes")
        XCTAssertEqual(store.recover(), updated)
        XCTAssertTrue(store.canPin)
        XCTAssertTrue(store.canSaveMixes)
    }
}
