import XCTest
@testable import OtoHariCore
@testable import OtoHariHome

final class EarlierPinsTests: XCTestCase {
    func testCatalogPinsNeedOneExactLocalMatchAndKeepExplicitEditions() throws {
        let raw = #"""
{"mixes":[],"pins":[
{"kind":"album","id":"ab000000-0000-0000-0000-000000000001","mbid":"AB000000-0000-0000-0000-000000000001","title":"Record"},
{"kind":"artist","id":"ab000000-0000-0000-0000-000000000001","mbid":"ab000000-0000-0000-0000-000000000001","title":"Artist"},
{"kind":"album","id":"mismatch","mbid":"ab000000-0000-0000-0000-000000000001","title":"Record"},
{"kind":"album","id":"ab000000-0000-0000-0000-000000000001","mbid":"ab000000-0000-0000-0000-000000000001","localId":"../bad","title":"Unsafe"},
{"kind":"album","id":"ab000000-0000-0000-0000-000000000001","mbid":"ab000000-0000-0000-0000-000000000001","localId":"specific","title":"Chosen edition"}]}
"""#
        let id = "ab000000-0000-0000-0000-000000000001"
        func song(_ album: String) throws -> Track {
            try Track.earlierDownload(["id":"file", "title":"Song", "albumId":album, "artistId":"artist",
                                       "albumArtistId":"other", "releaseGroupMbid":id, "artistMbid":id])
        }
        let track = try song("album")
        XCTAssertEqual(try EarlierPins(raw: raw, draft: HomeLayout()).skipped, 4)
        let one = try EarlierPins(raw: raw, draft: HomeLayout(), downloads: [track, track])
        XCTAssertEqual(one.pins.map(\.key), ["album", "artist", "specific"])
        XCTAssertEqual(one.skipped, 2)
        XCTAssertEqual(one.pins.first?.radioID, id)
        let draft = HomeLayout(pins: [track.pin])
        let again = try EarlierPins(raw: raw, draft: one.adding(to: draft))
        XCTAssertEqual(again.existing, 3)
        XCTAssertTrue(again.pins.isEmpty)
        let conflict = try EarlierPins(raw: raw, draft: draft, downloads: [song("other"), track])
        XCTAssertEqual(conflict.pins.map(\.key), ["artist", "specific"])
    }

    private let source = #"""
{"pins":[
{"kind":"genre","id":"R&B/Soul","title":"Soul"},
{"kind":"playlist","id":"p","title":"Old name"},
{"kind":"track","id":"t","title":"Song","artist":"Name","track":{"id":"t","duration":74,"streamUrl":"https://private/path"}},
{"kind":"track","id":"bad","title":"Wrong","track":{"id":"other"}},
{"kind":"album","id":"catalog","localId":"local","title":"Album","art":"private"},
{"kind":"artist","id":"catalog","title":"No local artist"},
{"kind":"mix","id":"ab000000-0000-0000-0000-000000000001","title":"Old mix"},
{"kind":"station","stationType":"genre","id":"Jazz","title":"Jazz"},
{"kind":"dn-smart","id":"s","title":"Server list"},
{"kind":"smart","id":"s","title":"Local list"},
{"kind":"track","id":"t","title":"Second"},
{"kind":"playlist","id":"../p","title":"Unsafe"}],
"mixes":[{"id":"ab000000-0000-0000-0000-000000000001","title":"Road","mode":"artists",
"seeds":[{"id":"ab000000-0000-0000-0000-000000000002","title":"Name","artist":"Name","artistMbid":"ab000000-0000-0000-0000-000000000002"}]},
{"id":"bad","mode":"unknown"}],
"lastTracks":{"[\"station\",\"genre\",\"Jazz\"]":[{"id":"b"},{"id":"https://private/file"},{"id":"b"},{"id":"a"}],"[\"mix\",\"\",\"ab000000-0000-0000-0000-000000000001\"]":[{"id":"t"},{"id":"t"},{"id":"."},{"id":"b"}]}}
"""#

    func testOrderedImportDoesNotReplaceEditsOrKeepLinks() throws {
        let draft = HomeLayout(pins: [Pin(.playlist, "p", "Edited")], recent: false)
        let review = try EarlierPins(raw: source, draft: draft)
        XCTAssertEqual(review.skipped, 5)
        XCTAssertEqual(review.existing, 2)
        XCTAssertEqual(review.pins.map(\.title), ["Soul","Song","Album","Road","Jazz","Server list"])
        XCTAssertEqual(review.pins[2].key, "local")
        XCTAssertEqual(review.pins[1].track?.durationSeconds, 74)
        XCTAssertEqual(review.mixes.first?.lastPlan, ["t","b"])
        XCTAssertEqual(review.pins[4].lastBatch, ["b","b","a"])
        let result = review.adding(to: draft)
        XCTAssertFalse(result.recent)
        XCTAssertEqual(result.pins.first?.title, "Edited")
        XCTAssertEqual(draft.pins.count, 1)
        XCTAssertFalse(String(decoding: try JSONEncoder().encode(result.pins), as: UTF8.self).contains("private"))
        let again = try EarlierPins(raw: source, draft: result)
        XCTAssertTrue(again.pins.isEmpty && again.mixes.isEmpty)
    }

    private let earlier = #"""
{"pins":[{"kind":"smart","id":"smart-ab000000-0000-0000-0000-000000000001","title":"Old"}],"mixes":[],
"smartLists":[{"id":"smart-ab000000-0000-0000-0000-000000000001","name":"Party","limit":25,"sort":"date_added","order":"desc",
"rules":{"match":"all","rules":[{"field":"favorite","op":"is","value":false},{"field":"rating","op":"is","value":4},
{"field":"year","op":"atLeast","value":1990},{"field":"format","op":"isNot","value":["MP3","aac"]},
{"match":"any","rules":[{"field":"genre","op":"is","value":"Rock"},{"field":"genre","op":"is","value":"Jazz"}]}]}},
{"id":"smart-ab000000-0000-0000-0000-000000000002","name":"Old plays","limit":10000,"sort":"title","order":"asc",
"rules":{"match":"any","rules":[{"field":"plays","op":"is","value":0},{"field":"lastPlayed","op":"olderThan","value":60}]}}]}
"""#

    func testRestoredBrowseFiltersKeepNestedAlternativesInsideRatingAndSurviveRestart() throws {
        let raw = #"""
{"mixes":[],"pins":[{"kind":"smart","id":"smart-ab000000-0000-0000-0000-000000000001","title":"Night"}],
"smartLists":[{"id":"smart-ab000000-0000-0000-0000-000000000001","name":"Night","limit":25,"sort":"date_added","order":"desc",
"rules":{"match":"all","rules":[{"field":"rating","op":"atLeast","value":4},
{"match":"any","rules":[{"field":"artist","op":"is","value":"Satie"},{"field":"artist","op":"is","value":"Debussy"},
{"match":"all","rules":[{"field":"title","op":"contains","value":"Nocturne"},{"field":"album","op":"isNot","value":"Live"},
{"field":"year","op":"atLeast","value":1999}]}]}]}}]}
"""#
        let empty = HomeLayout()
        let saved = try EarlierPins(raw: raw, draft: empty).addingPlaylists(to: empty)
        let list = try XCTUnwrap(saved.smart.first)
        XCTAssertEqual(saved.pins, [list.pin])
        let archive = try JSONEncoder().encode(saved.smart)
        XCTAssertEqual(try JSONDecoder().decode([DeviceList].self, from: archive), saved.smart)
        XCTAssertEqual(list.rules.filter.rating, 4)
        let artists = try XCTUnwrap(list.rules.groups.first)
        XCTAssertTrue(artists.any)
        XCTAssertEqual(artists.extras[.artistIs], "Satie")
        XCTAssertEqual(artists.groups.first?.extras[.artistIs], "Debussy")
        let alternate = try XCTUnwrap(artists.groups.last)
        XCTAssertFalse(alternate.any)
        XCTAssertEqual(alternate.extras, [.titleContains: "Nocturne", .albumIsNot: "Live", .from: "1999"])
        let restored = try XCTUnwrap(JSONDecoder().decode([DeviceList].self, from: archive).first)
        let merge = try SmartMerge(restored.rules)
        XCTAssertEqual(merge.main.params["rating"], "4")
        XCTAssertEqual(merge.main.params["sort"], "date_added")
        func matches(_ artist: String, _ title: String, _ album: String, _ year: Int) -> Bool {
            let track = Track(id: "song", title: title, artistName: artist, albumId: "a", albumTitle: album, year: year)
            return merge.matches(track, nil, 0)
        }
        XCTAssertTrue(matches("Debussy", "Clair de lune", "Live", 1980))
        XCTAssertTrue(matches("Chopin", "Nocturne in C", "Piano", 1999))
        XCTAssertFalse(matches("Chopin", "Nocturne in C", "Live", 2000))
        XCTAssertFalse(matches("Chopin", "Nocturne in C", "Piano", 1998))
        XCTAssertFalse(matches("Chopin", "Waltz", "Nocturne", 2000))
        let invalid = raw.replacingOccurrences(of: "contains", with: "startsWith")
        XCTAssertEqual(try EarlierPins(raw: invalid, draft: empty).addingPlaylists(to: empty), empty)
    }

    func testDeviceListsAndPinsRestoreOnlyAfterReview() throws {
        let empty = HomeLayout()
        let review = try EarlierPins(raw: earlier, draft: empty)
        XCTAssertTrue(empty.smart.isEmpty)
        XCTAssertEqual(review.skipped, 0)
        let saved = review.adding(to: empty)
        XCTAssertEqual(saved.smart.map(\.title), ["Party", "Old plays"])
        let first = try XCTUnwrap(saved.smart.first)
        XCTAssertEqual(saved.pins, [first.pin])
        let archive = try JSONEncoder().encode(saved.smart)
        XCTAssertEqual(try JSONDecoder().decode([DeviceList].self, from: archive), saved.smart)
        let rules = first.rules
        XCTAssertEqual(rules.limit, 25)
        XCTAssertEqual(rules.filter.sort, .added)
        XCTAssertTrue(rules.filter.descending)
        XCTAssertEqual(rules.extras, [.notFavorite: "true", .exactRating: "4", .from: "1990", .without: "mp3,aac"])
        let genres = try XCTUnwrap(rules.groups.first)
        XCTAssertTrue(genres.any)
        XCTAssertEqual(genres.extras[.genre], "Rock")
        XCTAssertEqual(genres.groups.first?.extras[.genre], "Jazz")
        XCTAssertEqual(saved.smart.last?.rules.extras, [.plays: "0", .older: "60"])
        let edited = DeviceList(id: first.id, title: "My edits", rules: first.rules)
        let draft = HomeLayout(smart: [edited])
        let merged = try EarlierPins(raw: earlier, draft: draft).adding(to: draft)
        XCTAssertEqual(merged.pins, [edited.pin])
        XCTAssertEqual(try EarlierPins(raw: earlier, draft: saved).existing, 3)
        XCTAssertTrue(try EarlierPins(raw: earlier, draft: empty, allowSmart: false).adding(to: empty).pins.isEmpty)
    }

    func testNeverDropUnsupportedConditionsOrImportTheirPins() throws {
        for (from, to) in [("Jazz", ""), ("atLeast", "future"), ("1990", "true"),
                           ("isNot", "isNot\",\"newField\":\"future"), ("date_added", "random"), (":25,", ":0,")] {
            let raw = earlier.replacingOccurrences(of: from, with: to)
            let review = try EarlierPins(raw: raw, draft: HomeLayout())
            XCTAssertEqual(review.smart.map(\.title), ["Old plays"])
            XCTAssertTrue(review.pins.isEmpty)
            XCTAssertEqual(review.skipped, 2)
        }
    }

    func testCurrentMixTitleAndPlanWin() throws {
        let mix = try XCTUnwrap(EarlierPins(raw: source, draft: HomeLayout()).mixes.first)
        var edited = LibraryMix(id: mix.id, title: "New", mode: mix.mode, seeds: mix.seeds)
        edited.lastPlan = ["x"]
        let draft = HomeLayout(mixes: [edited])
        let result = try EarlierPins(raw: source, draft: draft).adding(to: draft)
        XCTAssertEqual(result.mixes, draft.mixes)
        XCTAssertEqual(result.pins.first { $0.kind == .customMix }?.title, "New")
    }

    func testInvalidStoreIsNotAnEmptyImport() {
        for value in ["{}", "null", "[", String(repeating: " ", count: 2097153)] {
            XCTAssertThrowsError(try EarlierPins(raw: value, draft: HomeLayout()))
        }
    }

    func testEmptyPinReadCompletesOnlyThisListenerAndKeepsNativeData() throws {
        let suite = UUID().uuidString
        let prefs = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { prefs.removePersistentDomain(forName: suite) }
        var first = HomeStorage(defaults: prefs, key: "first")
        let pin = Pin(.playlist, "current", "Current")
        try first.save(HomeLayout(pins: [pin]), replacing: HomeLayout())
        XCTAssertThrowsError(try first.recoverPlaylistPins("{"))
        XCTAssertTrue(first.needsPlaylistRecovery)
        try first.recoverPlaylistPins(nil)
        var reopened = HomeStorage(defaults: prefs, key: "first")
        XCTAssertFalse(reopened.needsPlaylistRecovery)
        try reopened.recoverPlaylistPins(source)
        XCTAssertEqual(try reopened.load().pins, [pin])
        XCTAssertTrue(HomeStorage(defaults: prefs, key: "other").needsPlaylistRecovery)
    }

    func testPhoneMigrationRecoversOnlyPlaylistPinsOncePerProfileAndPreservesEdits() throws {
        let suite = UUID().uuidString
        let prefs = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { prefs.removePersistentDomain(forName: suite) }
        var alice = HomeStorage(defaults: prefs, key: "alice")
        let edited = Pin(.playlist, "p", "New title")
        try alice.save(HomeLayout(pins: [edited], recent: false), replacing: HomeLayout())
        XCTAssertThrowsError(try alice.recoverPlaylistPins("{"))
        XCTAssertTrue(alice.needsPlaylistRecovery)
        try alice.recoverPlaylistPins(source)
        var result = try alice.load()
        XCTAssertEqual(result.pins.map(\.title), ["New title", "Server list"])
        XCTAssertTrue(result.mixes.isEmpty)
        XCTAssertFalse(result.recent)
        XCTAssertFalse(alice.needsPlaylistRecovery)
        let old = result
        result.toggle(try XCTUnwrap(result.pins.last))
        try alice.save(result, replacing: old)
        var reopened = HomeStorage(defaults: prefs, key: "alice")
        try reopened.recoverPlaylistPins(source)
        XCTAssertEqual(try reopened.load().pins, [edited])
        var other = HomeStorage(defaults: prefs, key: "other")
        try other.recoverPlaylistPins(source)
        XCTAssertEqual(try other.load().pins.map(\.title), ["Old name", "Server list"])
    }

    func testPhoneMigrationKeepsExactRulesAndSkipsUnpinnedAndUnsupportedDefinitions() throws {
        let empty = HomeLayout()
        let migrated = try EarlierPins(raw: earlier, draft: empty).addingPlaylists(to: empty)
        XCTAssertEqual(migrated.smart.map(\.title), ["Party"])
        let list = try XCTUnwrap(migrated.smart.first)
        XCTAssertEqual(migrated.pins, [list.pin])
        let newer = DeviceList(id: list.id, title: "Updated", rules: list.rules)
        let existing = HomeLayout(smart: [newer])
        let merged = try EarlierPins(raw: earlier, draft: existing).addingPlaylists(to: existing)
        XCTAssertEqual(merged.smart, [newer])
        XCTAssertEqual(merged.pins, [newer.pin])
        let invalid = earlier.replacingOccurrences(of: "atLeast", with: "future")
        XCTAssertEqual(try EarlierPins(raw: invalid, draft: empty).addingPlaylists(to: empty), empty)
    }
}
