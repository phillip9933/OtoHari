import XCTest
import Foundation
@testable import OtoHariCore

final class AccountRulesTests: ClientFixture {
    func testDN35NestedRulesValidateAndRoundTripWithPlaylistOrder() throws {
        let window = AccountRule(.added, "not_in_last", "30")
        let match = RuleGroup(rules: [window, AccountRule(.albumArtist, "is_not", "band")], any: true)
        let duration = AccountRule(.duration, "between", "0", "86400")
        var spec = AccountRules(rules: [duration, RuleField.lossless.rule("no")], groups: [match])
        XCTAssertTrue(spec.usesClock)
        XCTAssertThrowsError(try spec.browseQuery(.albums))
        XCTAssertFalse(AccountRule(.duration, "at_least", "0").valid)
        XCTAssertFalse(AccountRule(.duration, "at_most", "86401").valid)
        XCTAssertFalse(AccountRule(.added, "never").valid)
        XCTAssertFalse(AccountRules(rules: [.init(.lossless, "no")], groups: [.init(rules: [], any: true)]).valid)
        for order in PlaylistOrder.allCases {
            spec.playlistOrder = order
            let row: Row = ["sort": spec.sortKey, "order": spec.order, "rule_group": try spec.group()]
            XCTAssertEqual(try AccountRules(row: row), spec)
            XCTAssertEqual(try JSONDecoder().decode(AccountRules.self, from: JSONEncoder().encode(spec)), spec)
        }
        spec.rules = Array(repeating: duration, count: 14)
        XCTAssertTrue(spec.valid)
        spec.rules.append(duration)
        XCTAssertFalse(spec.valid)
        spec.rules = []
        XCTAssertTrue(spec.valid)
        XCTAssertNil(spec.removingGroup(at: 0))
        let old = Data(#"{"rules":[{"field":"favorite","op":"yes","value":"","end":""}],"any":false,"sort":"title","descending":false}"#.utf8)
        XCTAssertEqual(try JSONDecoder().decode(AccountRules.self, from: old), AccountRules(rules: [RuleField.favorite.rule()]))
    }

    func testOnlyRelativeLastPlayedRulesPinThePageClock() {
        let absolute = [RuleField.plays.rule(), RuleField.last.rule("never")]
        XCTAssertFalse(AccountRules(rules: absolute).usesClock)
        for op in ["in_last", "not_in_last"] {
            XCTAssertTrue(AccountRules(rules: absolute + [RuleField.last.rule(op)], any: true).usesClock)
        }
    }

    func testLastPlayedCutoffMatchesDNExactly() {
        let now = 3_000_000.0
        let cutoff = now - 30 * 86400
        let recent = SmartPlan([:], [.within: 30])
        let older = SmartPlan([:], [.older: 30])
        for last: Double? in [nil, cutoff - 0.001, cutoff, cutoff + 0.001] {
            let stats = last.map { SmartStat(playCount: 1, lastPlayed: $0) }
            let inWindow = last.map { $0 >= cutoff } ?? false
            XCTAssertEqual(recent.matches(nil, stats, now), inWindow)
            XCTAssertEqual(older.matches(nil, stats, now), !inWindow)
        }
    }

    func testFavoritesKeepTheirDateOrderAcrossPlaybackPages() async throws {
        let empty = #"{"items":[]}"#
        let api = try await fixture(providers, challenge, token, empty, empty, empty, empty).link(name: "Phone") { _ in }
        let layout = HomeLayout()
        let newest = BrowseSource(.favorites, query: "Air")
        func param(_ name: String) -> String? {
            URLComponents(url: calls.last!.url!, resolvingAgainstBaseURL: false)?.queryItems?.first { $0.name == name }?.value
        }
        XCTAssertEqual(newest.librarySort, LibrarySort(.favorited))
        _ = try await newest.load(api, layout: layout)
        XCTAssertNil(param("sort"))
        XCTAssertNil(param("order"))
        let oldest = newest.withSort(newest.librarySort.reversed)
        _ = try await oldest.load(api, layout: layout)
        XCTAssertNil(param("sort"))
        XCTAssertEqual(param("order"), "asc")
        let next = try XCTUnwrap(oldest.continuation("next"))
        let restored = try JSONDecoder().decode(QueueContinuation.self, from: JSONEncoder().encode(next))
        _ = try await restored.load(api)
        XCTAssertEqual(param("after"), "next")
        XCTAssertNil(param("sort"))
        XCTAssertEqual(param("order"), "asc")
        _ = try await oldest.withSort(LibrarySort(.trackTitle)).load(api, layout: layout)
        XCTAssertEqual(param("sort"), "title")
        for call in calls.suffix(4) {
            let query = URLComponents(url: call.url!, resolvingAgainstBaseURL: false)?.queryItems
            XCTAssertEqual(query?.first { $0.name == "favorites" }?.value, "true")
            XCTAssertEqual(query?.first { $0.name == "q" }?.value, "Air")
        }
        XCTAssertFalse(BrowseSource(.tracks).sortChoices(false).contains(.favorited))
        XCTAssertFalse(BrowseSource(.favorites, account: AccountRules()).sortChoices(false).contains(.favorited))
    }

    func testLibrarySortFollowsCursorAndClearsServerRanking() async throws {
        let first = #"{"items":[{"id":"z","title":"Zen","artist_name":"Duo"}],"next":"page+/"}"#
        let second = #"{"items":[{"id":"a","title":"Air","artist_name":"Band"}]}"#
        let empty = #"{"items":[]}"#
        let genres = #"{"items":[{"name":"Soul","track_count":1},{"name":"R&B","track_count":8}]}"#
        let api = try await fixture(providers, challenge, token, first, second, empty, empty, genres)
            .link(name: "Phone") { _ in }
        let layout = HomeLayout()
        func param(_ name: String) -> String? {
            URLComponents(url: calls.last!.url!, resolvingAgainstBaseURL: false)?.queryItems?.first { $0.name == name }?.value
        }
        let start = BrowseSource(.albums, query: "Music", account: AccountRules())
        XCTAssertFalse(start.sortChoices(false).contains(.plays))
        let albums = start.withSort(LibrarySort(.plays)).withSort(start.librarySort.reversed)
        let page = try await albums.load(api, layout: layout)
        XCTAssertNil(param("after"))
        let next = try await albums.load(api, layout: layout, cursor: page.next)
        XCTAssertEqual((page.picks + next.picks).map(\.pin.title), ["Zen", "Air"])
        XCTAssertEqual(param("after"), "page+/")
        for call in calls.suffix(2) {
            let query = URLComponents(url: call.url!, resolvingAgainstBaseURL: false)?.queryItems
            XCTAssertEqual(query?.first { $0.name == "sort" }?.value, "name")
            XCTAssertEqual(query?.first { $0.name == "order" }?.value, "desc")
            XCTAssertEqual(query?.first { $0.name == "q" }?.value, "Music")
            XCTAssertNotNil(query?.first { $0.name == "rule_group" })
            XCTAssertNil(query?.first { $0.name == "include_server_plays" })
        }
        let artists = BrowseSource(.artists, artistScope: .contributors).withSort(LibrarySort(.albumCount))
        _ = try await artists.load(api, layout: layout)
        XCTAssertEqual(param("sort"), "album_count")
        XCTAssertEqual(param("order"), "desc")
        XCTAssertEqual(param("scope"), "contributors")
        XCTAssertEqual(FilteredSection(fromSource: artists)?.order, .albums)
        let tracks = BrowseSource(.tracks).withSort(LibrarySort(.trackTitle, descending: true))
        XCTAssertFalse(tracks.hasLibraryFilters)
        _ = try await tracks.load(api, layout: layout)
        XCTAssertEqual(param("sort"), "title")
        XCTAssertEqual(param("order"), "desc")
        XCTAssertEqual(tracks.continuation("second")?.filter?.sort, .title)
        let bySize = BrowseSource(.genres).withSort(LibrarySort(.trackCount))
        let ordered = try await bySize.load(api, layout: layout)
        XCTAssertEqual(ordered.picks.map(\.pin.title), ["R&B", "Soul"])
        XCTAssertNil(param("sort"))
    }

    func testServerTotalsAreAdminOnlyAndFollowTheDNFilterAndCursor() async throws {
        let user = #"{"id":"u","role":"trusted"}"#
        let admin = #"{"id":"u","role":"admin"}"#
        let old = #"{"items":[]}"#
        let ranked = """
        {"items":[{"id":"a","title":"Album","artist_name":"Band"},{"id":"b","title":"Second","artist_name":"B"}],
        "next":"c+/","server_plays":{"a":4294967296}}
        """
        let artists = #"{"items":[{"id":"x","name":"Guest","track_count":2}],"server_plays":{"x":1}}"#
        let api = try await fixture(providers, challenge, token, user, admin, old, admin, ranked, ranked, old, artists, artists)
            .link(name: "TV") { _ in }
        let trusted = try await api.supportsServerPlays()
        XCTAssertFalse(trusted)
        XCTAssertEqual(calls.count, 4)
        let legacy = try await api.supportsServerPlays()
        let supported = try await api.supportsServerPlays()
        XCTAssertFalse(legacy)
        XCTAssertTrue(supported)
        let source = BrowseSource(.albums, account: AccountRules(), serverOrder: .most)
        let first = try await source.load(api, layout: HomeLayout())
        XCTAssertEqual(first.picks.map(\.serverPlays), [4294967296, 0])
        XCTAssertTrue(first.picks[0].subtitle.hasPrefix("4294967296 server plays"))
        XCTAssertFalse(String(decoding: try JSONEncoder().encode(first.picks.map(\.pin)), as: UTF8.self).contains("4294967296"))
        do { _ = try await source.load(api, layout: HomeLayout(), cursor: first.next); XCTFail() } catch {}
        func query(_ name: String) -> String? {
            URLComponents(url: calls.last!.url!, resolvingAgainstBaseURL: false)?.queryItems?.first { $0.name == name }?.value
        }
        XCTAssertEqual(query("after"), "c+/")
        XCTAssertEqual(query("order"), "desc")
        XCTAssertEqual(query("include_server_plays"), "true")
        XCTAssertEqual(query("rule_group"), try AccountRules().query())
        let people = BrowseSource(.artists, artistScope: .contributors, serverOrder: .least)
        let results = try await people.load(api, layout: HomeLayout())
        XCTAssertEqual(results.picks.first?.subtitle, "1 server play · 2 tracks")
        XCTAssertEqual(query("order"), "asc")
        XCTAssertEqual(query("scope"), "contributors")
        XCTAssertEqual(query("sort"), "server_plays")
        let normal = try await BrowseSource(.artists).load(api, layout: HomeLayout())
        XCTAssertNil(normal.picks.first?.serverPlays)
        XCTAssertNil(query("include_server_plays"))
    }

    @MainActor func testServerTrackTotalsStayInBrowseWhileOrderFollowsQueue() async throws {
        let a = #"{"id":"a","title":"One","album_title":"A","album_id":"id","artist_name":"Band"}"#
        let b = #"{"id":"b","title":"Two","album_title":"A","album_id":"id","artist_name":"Band"}"#
        let first = #"{"items":[\#(a)],"next":"c+/","server_plays":{"a":4294967296,"other":3}}"#
        let overlap = #"{"items":[\#(a)],"next":"second","server_plays":{"a":7}}"#
        let last = #"{"items":[\#(a),\#(b)],"server_plays":{"a":5}}"#
        let empty = #"{"items":[]}"#
        let bad = #"{"items":[\#(a)],"server_plays":{"a":-1}}"#
        let session = try await fixture(providers, challenge, token, first, overlap, last, last, first, empty, last, empty, bad)
            .link(name: "TV") { _ in }
        let group = AccountRules(rules: [AccountRule(.genre, "is", "R+B")], sort: .added)
        let source = BrowseSource(.tracks, query: "Mix", account: group, serverOrder: .most)
        let start = try await source.load(session, layout: HomeLayout())
        let more = try await source.load(session, layout: HomeLayout(), cursor: start.next, visibleTracks: start.tracks)
        XCTAssertEqual(start.serverPlays, ["a": 4294967296])
        XCTAssertEqual(more.serverPlays, ["b": 0])
        let queue = QueueSnapshot(tracks: start.tracks, index: 0, offsetMs: 0, repeatMode: 0, next: source.continuation(start.next))
        let data = try XCTUnwrap(queue.encoded())
        XCTAssertFalse(String(decoding: data, as: UTF8.self).contains("4294967296"))
        let restored = try XCTUnwrap(QueueSnapshot.decode(data)?.next)
        _ = try await restored.load(session)
        let (_, shuffle) = try await source.shuffled(session)
        _ = try await shuffle?.load(session)
        func query(_ index: Int, _ key: String) -> [String] {
            URLComponents(url: calls[index].url!, resolvingAgainstBaseURL: false)?.queryItems?.filter { $0.name == key }.compactMap(\.value) ?? []
        }
        for i in 3...8 {
            XCTAssertEqual(query(i, "rule_group"), [try group.query()])
            XCTAssertEqual(query(i, "q"), ["Mix"])
            XCTAssertEqual(query(i, "sort"), [i < 7 ? "server_plays" : "random"])
            XCTAssertEqual(query(i, "order"), i < 7 ? ["desc"] : [])
            XCTAssertEqual(query(i, "include_server_plays"), i < 7 ? ["true"] : [])
        }
        XCTAssertEqual(query(5, "after"), ["second"])
        XCTAssertEqual(query(6, "after"), ["c+/"])
        let favorites = BrowseSource(.favorites, serverOrder: .least)
        _ = try await favorites.load(session, layout: HomeLayout())
        XCTAssertEqual(query(9, "favorites"), ["true"])
        XCTAssertEqual(query(9, "order"), ["asc"])
        for _ in 0..<2 {
            do { _ = try await favorites.load(session, layout: HomeLayout()); XCTFail() } catch {}
        }
        XCTAssertEqual(calls.count, 12)
    }

    func testDeviceFiltersTrackNestedListeningHistoryOnlyOnSongLists() {
        for field in [SmartCondition.plays, .within, .older, .minPlays, .maxPlays] {
            let nested = SmartRules(groups: [SmartRules(extras: [field: "2"])])
            XCTAssertTrue(BrowseSource(.favorites, groups: [nested]).usesPlayHistory)
            XCTAssertFalse(BrowseSource(.tracks, detail: Pin(.smart, "1", "Mix", ""), groups: [nested]).usesPlayHistory)
            XCTAssertFalse(BrowseSource(.artists, groups: [nested]).usesPlayHistory)
        }
        XCTAssertFalse(BrowseSource(.tracks, conditions: [.year: "2020"]).usesPlayHistory)
    }

    func testFavoritesScopeSurvivesDNRulesAndQueueRestore() async throws {
        let page = #"{"items":[{"id":"song","title":"T","album_title":"A","album_id":"a","artist_name":"Band"}],"next":"next"}"#
        let session = try await fixture(providers, challenge, token, page, #"{"items":[]}"#, page, #"{"items":[]}"#).link(name: "TV") { _ in }
        let never = RuleField.last.rule("never")
        let group = AccountRules(rules: [never], any: true, sort: .added, descending: true)
        let source = BrowseSource(.favorites, account: group)
        XCTAssertTrue(source.usesPlayHistory)
        let result = try await source.load(session, layout: HomeLayout())
        let queue = QueueSnapshot(tracks: result.tracks, index: 0, offsetMs: 0, repeatMode: 0, next: source.continuation(result.next))
        let restored = try XCTUnwrap(QueueSnapshot.decode(XCTUnwrap(queue.encoded()))?.next)
        _ = try await restored.load(session)
        let (_, shuffle) = try await source.shuffled(session)
        _ = try await shuffle?.load(session)
        XCTAssertEqual(calls.count, 7)
        for call in calls.dropFirst(3) {
            let query = try XCTUnwrap(URLComponents(url: call.url!, resolvingAgainstBaseURL: false)?.queryItems)
            XCTAssertEqual(query.filter { $0.name == "favorites" }.compactMap(\.value), ["true"])
            XCTAssertEqual(query.first { $0.name == "rule_group" }?.value, try group.query())
        }
        let expected = AccountRules(rules: [never, RuleField.favorite.rule()], sort: .added, descending: true)
        XCTAssertEqual(source.accountPlaylist, expected)
        XCTAssertEqual(BrowseSource(.favorites, account: expected).accountPlaylist, expected)
        XCTAssertNil(BrowseSource(.favorites, query: "rock", account: group).accountPlaylist)
        let alternatives = [never, RuleField.rating.rule()]
        let wrapped = BrowseSource(.favorites, account: AccountRules(rules: alternatives, any: true)).accountPlaylist
        XCTAssertEqual(wrapped?.rules, [RuleField.favorite.rule()])
        XCTAssertEqual(wrapped?.groups, [RuleGroup(rules: alternatives, any: true)])
        XCTAssertNil(BrowseSource(.favorites, account: AccountRules(rules: Array(repeating: never, count: 16))).accountPlaylist)
    }

    func testDNRulesSurviveBrowseQueueRestoreAndShuffle() async throws {
        let page = #"{"items":[{"id":"song","title":"T","album_title":"A","album_id":"a","artist_name":"Band"}],"next":"a+b/="}"#
        let empty = #"{"items":[]}"#
        let session = try await fixture(providers, challenge, token, page, empty, page, empty, empty, empty).link(name: "TV") { _ in }
        let group = AccountRules(rules: [AccountRule(.genre, "is", "R+B")], sort: .added, descending: true)
        let source = BrowseSource(.tracks, query: "Mix", account: group)
        let result = try await source.load(session, layout: HomeLayout())
        let queue = QueueSnapshot(tracks: result.tracks, index: 0, offsetMs: 0, repeatMode: 0, next: source.continuation(result.next))
        let restored = try XCTUnwrap(QueueSnapshot.decode(XCTUnwrap(queue.encoded()))?.next)
        _ = try await restored.load(session)
        let (_, shuffle) = try await source.shuffled(session)
        _ = try await shuffle?.load(session)
        func query(_ index: Int, _ key: String) -> String? {
            URLComponents(url: calls[index].url!, resolvingAgainstBaseURL: false)?.queryItems?.first { $0.name == key }?.value
        }
        for i in 3...6 {
            XCTAssertEqual(query(i,"q"), "Mix")
            XCTAssertEqual(query(i,"rule_group"), try group.query())
        }
        XCTAssertEqual(query(4,"after"), "a+b/=")
        XCTAssertEqual(query(4,"order"), "desc")
        XCTAssertEqual(query(6,"sort"), "random")
        _ = try await BrowseSource(.albums, account: group).load(session, layout: HomeLayout())
        XCTAssertEqual(query(7,"rule_group"), try group.query())
        _ = try await BrowseSource(.artists, account: AccountRules()).load(session, layout: HomeLayout())
        XCTAssertEqual(query(8,"scope"), "album_artists")
        do { _ = try await BrowseSource(.artists, account: group).load(session, layout: HomeLayout()); XCTFail() } catch {}
        XCTAssertEqual(calls.count, 9)
    }

    func testGenreRulesMatchAccentsLocallyAndKeepTheOriginalName() async throws {
        let rows = """
        {"items":[{"name":"Café","track_count":3,"album_count":1},
            {"name":"Jazz","track_count":0,"album_count":5},{"name":"Soul","track_count":1,"album_count":0},
            {"name":"Retro","track_count":4}]}
        """
        let session = try await fixture(providers, challenge, token, rows, rows).link(name: "TV") { _ in }
        let albums = try await session.ruleGenres(albums: true)
        XCTAssertEqual(albums.matching("").map(\.title), ["Jazz", "Café", "Retro"])
        XCTAssertEqual(albums.matching(" CAFE ").first?.detail, "1 album")
        XCTAssertEqual(albums.matching("cafe").first?.key, "Café")
        XCTAssertEqual(albums.matching("retro").first?.detail, "")
        let tracks = try await session.ruleGenres(albums: false)
        XCTAssertEqual(tracks.matching("").map(\.detail), ["3 tracks", "1 track", "4 tracks"])
        XCTAssertTrue(tracks.matching("jazz").isEmpty)
        XCTAssertEqual(calls.count, 5)
    }

    func testRemoveOneActiveRulePreservesRepeatedFieldsAndOrdering() throws {
        let genre = AccountRule(.genre, "is_not", "R+B")
        let year = AccountRule(.year, "between", "1980", "1999")
        let group = AccountRules(rules: [genre, year, genre], any: true, sort: .added, descending: true)
        XCTAssertEqual(year.label(albums: true), "Release year 1980–1999")
        XCTAssertEqual(AccountRule(.last, "not_in_last", "1").label(), "Not played in the last 1 day")
        let next = try XCTUnwrap(group.removing(at: 0))
        XCTAssertEqual(next, AccountRules(rules: [year, genre], any: true, sort: .added, descending: true))
        XCTAssertEqual(next, next.removing(at: 2))
        XCTAssertNil(next.removing(at: 1)?.removing(at: 0))
        XCTAssertEqual(group.rules.count, 3)
    }

    func testCurrentServerSampleWithArtAndNullableTrackFields() async throws {
        let session = try await fixture(providers, challenge, token, #"[{"artist_names":{"art-new":"Merged Band"},"cover_urls":["/api/v3/covers/album/rg-alb-4?size=250&v=1","/api/v3/covers/album/rg-alb-3?size=250&v=1","/api/v3/covers/album/rg-alb-2?size=250&v=1","/api/v3/covers/album/rg-alb-1?size=250&v=1"],"id":"781f2c95-d409-4e57-9f52-25945da0fcc5","limit":9,"name":"Stars","order":"desc","revision":1,"rule_group":{"match":"any","rules":[{"field":"favorite","value":false},{"artist_id":"art-new","field":"artist","op":"is"},{"field":"rating","op":"is_unrated"},{"field":"genre","op":"is_not","value":"R+B"},{"field":"year","max":2000,"min":1990,"op":"between"},{"field":"play_count","op":"at_most","value":0},{"field":"last_played","op":"never"},{"days":90,"field":"last_played","op":"in_last"}]},"sort":"date_added","track_count":9}]"#, #"{"items":[{"album_artist_id":"art-new","album_artist_mbid":null,"album_artist_name":"","album_id":"rg-alb-4","album_title":"Fourth","art_missing":false,"artist_id":"art-new","artist_mbid":null,"artist_name":"","bit_depth":null,"bit_rate":null,"channels":null,"cover_available":true,"date_added":0.202,"disc_number":1,"duration_seconds":null,"favorite":false,"file_size_bytes":1,"format":"flac","genre":"Shoegaze","id":"rg-t4","recording_mbid":null,"release_group_mbid":null,"row_revision":1,"sample_rate":null,"title":"Zzz Four","track_number":0,"year":null}],"next_cursor":null,"total":1}"#).link(name: "TV") { _ in }
        let summaries = try await session.smartSummaries()
        let (list, art) = try XCTUnwrap(summaries?.first)
        XCTAssertEqual(art.parts.count, 4)
        XCTAssertTrue(list.editable)
        XCTAssertEqual(list.pin.detail, "DN · Match any · Not a favorite · Artist is Merged Band · Unrated · Genre is not R+B · " +
                       "Track year 1990–2000 · Play count up to 0 · Never played · Played in the last 90 days")
        let tracks = try await BrowseSource(.home, detail: list.pin).load(session, layout: HomeLayout())
        XCTAssertEqual(tracks.tracks.first?.id, "rg-t4")
    }

    private let grouped = #"{"id":"s","name":"Stars","revision":4294967297,"artist_names":{"a":"Band"},"track_count":4,"cover_urls":[],"sort":"date_added","order":"desc","limit":9,"rule_group":{"match":"any","rules":[{"field":"favorite","value":false},{"field":"artist","op":"is","artist_id":"a"},{"field":"rating","op":"is_unrated"},{"field":"genre","op":"is_not","value":"R+B"},{"field":"year","op":"between","min":1990,"max":2000},{"field":"play_count","op":"at_most","value":0},{"field":"last_played","op":"never"},{"field":"last_played","op":"in_last","days":90}]}}"#

    func testGroupedListsPreserveOrderAndRevisions() async throws {
        let session = try await fixture(providers, challenge, token, "[\(grouped)]", #"{"items":[]}"#, grouped, grouped, "conflict", "conflict")
            .link(name: "TV") { _ in }
        let result = try await session.accountLists()
        let original = try XCTUnwrap(result?.first)
        XCTAssertTrue(original.editable)
        XCTAssertEqual(original.artistNames["a"], "Band")
        let rules = try XCTUnwrap(original.definition)
        XCTAssertEqual(rules.rules.count, 8)
        XCTAssertTrue(rules.any && rules.descending)
        let tracks = try await session.previewAccount(rules)
        XCTAssertTrue(tracks.isEmpty)
        func query(_ i: Int, _ key: String) -> String? {
            URLComponents(url: calls[i].url!, resolvingAgainstBaseURL: false)?.queryItems?.first { $0.name == key }?.value
        }
        XCTAssertEqual(query(4, "rule_group"), try rules.query())
        XCTAssertEqual(query(4, "limit"), "9")
        let key = UUID()
        _ = try await session.saveAccountList("Stars", rules: rules, createKey: key)
        _ = try await session.saveAccountList("Stars", rules: rules, original: original, createKey: key)
        func body(_ i: Int) throws -> Row {
            try XCTUnwrap(JSONSerialization.jsonObject(with: XCTUnwrap(calls[i].httpBody)) as? Row)
        }
        XCTAssertEqual(try body(5)["idempotency_key"] as? String, key.uuidString)
        XCTAssertNil(try body(6)["idempotency_key"])
        XCTAssertEqual(try AccountRules(row: body(6)), rules)
        do { _ = try await session.saveAccountList("New", rules: rules, original: original, createKey: key); XCTFail() } catch is PlaylistChanged {}
        do { try await session.deleteAccountList(original); XCTFail() } catch is PlaylistChanged {}
        XCTAssertEqual(calls.dropFirst(6).compactMap(\.httpMethod), ["PUT","PUT","DELETE"])
        for i in 6...8 { XCTAssertEqual(query(i, "expected_revision"), "4294967297") }
    }

    func testDirectSmartEditResolvesOnlyTheRequestedSourceAndPreservesRules() async throws {
        let local = DeviceList(title: "On device", rules: SmartRules(extras: [.query: "Band"]))
        let layout = HomeLayout(smart: [local])
        let rows = #"[{"id":"\#(local.pin.key)","name":"Legacy","min_rating":4},\#(grouped),{"id":"future","name":"Read only","min_rating":3,"other_rule":true}]"#
        let api = try await fixture(providers, challenge, token, rows, rows, rows, rows).link(name: "Phone") { _ in }
        func target(_ pin: Pin, writable: Bool = true, online: Bool = true) async throws -> SmartEditTarget {
            try await api.smartEditTarget(pin, layout: layout, canSaveSmart: writable, online: online)
        }
        let legacy = Pin(.smart, local.pin.key, "Old title")
        let saved = try await target(local.pin, online: false)
        let blocked = try await target(local.pin, writable: false)
        let offline = try await target(legacy, online: false)
        let unrelated = try await target(Pin(.playlist, local.pin.key, "Regular"))
        XCTAssertEqual(saved, .device(local))
        XCTAssertEqual(blocked, .readOnly)
        XCTAssertEqual(offline, .offline)
        XCTAssertEqual(unrelated, .missing)
        XCTAssertEqual(calls.count, 3)
        guard case .account(let old) = try await target(legacy),
              case .account(let modern) = try await target(Pin(.smart, "s", "Old title")) else {
            return XCTFail("Expected both DN editors")
        }
        XCTAssertEqual(old.title, "Legacy")
        XCTAssertEqual(old.minimum, 4)
        XCTAssertNil(old.definition)
        XCTAssertEqual(modern.revision, 4294967297)
        XCTAssertEqual(modern.artistNames["a"], "Band")
        XCTAssertEqual(modern.definition?.limit, 9)
        let future = try await target(Pin(.smart, "future", "Read only"))
        let missing = try await target(Pin(.smart, "missing", "Legacy"))
        XCTAssertEqual(future, .readOnly)
        XCTAssertEqual(missing, .missing)
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" && $0.url?.path.hasSuffix("/smart-playlists") == true })
    }

    func testFutureRulesAreReadOnly() async throws {
        for (find, replacement) in [("never","future"),("4294967297","0"),("false","1"),("1990","2010"),("90}","90,\"extra\":1}")] {
            calls = []
            let row = grouped.replacingOccurrences(of: find, with: replacement)
            let session = try await fixture(providers, challenge, token, "[\(row)]").link(name: "TV") { _ in }
            let result = try await session.accountLists()
            let item = try XCTUnwrap(result?.first)
            XCTAssertFalse(item.editable)
            XCTAssertTrue(item.usesRuleGroup)
            XCTAssertEqual(item.id, "s")
            do { try await session.deleteAccountList(item); XCTFail() } catch is PlaylistChanged {}
            do { _ = try await session.saveAccountList("Fail", minimum: 3, original: item); XCTFail() } catch is PlaylistChanged {}
            XCTAssertEqual(calls.count, 4)
        }
    }

    func testRetryAfterFilterRateLimitPreservesModernEditor() async throws {
        let session = try await fixture(providers, challenge, token, "throttle",
            #"{"error":{"message":"rule_group must include at least 1 rule"}}"#,
            #"[{"id":"s","name":"Legacy","min_rating":3}]"#).link(name: "TV") { _ in }
        do { _ = try await session.supportsRuleGroups(); XCTFail() } catch DNError.invalidResponse {}
        let modern = try await session.supportsRuleGroups()
        XCTAssertTrue(modern)
        let legacy = try await session.accountLists()
        XCTAssertFalse(try XCTUnwrap(legacy?.first).usesRuleGroup)
    }

    func testDN35DeviceCopiesKeepEncodingGroupsAndOuterFavorites() throws {
        var options = SmartRules(any: true, extras: [.year: "1998"])
        options.filter.encoding = .lossy
        var source = SmartRules(groups: [options], limit: 20)
        source.filter.encoding = .lossless
        source.filter.sort = .added
        source.filter.descending = true
        XCTAssertNil(source.accountRules)
        let copy = try XCTUnwrap(source.accountRules(extended: true))
        XCTAssertEqual(copy.rules, [RuleField.lossless.rule()])
        XCTAssertEqual(copy.groups, [RuleGroup(rules: [RuleField.lossless.rule("no"), AccountRule(.year, "is", "1998")], any: true)])
        XCTAssertEqual(copy.sort, .added)
        XCTAssertTrue(copy.descending)
        XCTAssertEqual(copy.limit, 20)
        let scoped = options.within(favorites: true, query: "")
        let favorites = try XCTUnwrap(scoped.accountRules(extended: true))
        XCTAssertFalse(favorites.any)
        XCTAssertEqual(favorites.rules, [RuleField.favorite.rule()])
        XCTAssertEqual(favorites.groups, copy.groups)
        XCTAssertNil(options.within(favorites: true, query: "rock").accountRules(extended: true))
        XCTAssertNil(SmartRules(groups: [SmartRules(extras: [.query: "rock"])]).accountRules(extended: true))
        XCTAssertNil(SmartRules(groups: [SmartRules(groups: [options])]).accountRules(extended: true))
        let sixteen = SmartRules(groups: Array(repeating: options, count: 8))
        XCTAssertEqual(sixteen.accountRules(extended: true)?.allRules.count, 16)
        XCTAssertNil(sixteen.within(favorites: true, query: "").accountRules(extended: true))
    }

    func testOnlyEquivalentFiltersCanBeCopied() async throws {
        var rules = SmartRules()
        rules.filter.favorites = true
        rules.filter.rating = 3
        rules.any = true
        rules.extras = [.year: "1980", .older: "30"]
        rules.limit = 50
        XCTAssertEqual(rules.accountRules?.rules.count, 4)
        XCTAssertEqual(rules.accountRules?.any, true)
        XCTAssertNil(rules.within(favorites: false, query: "text").accountRules)
        rules.extras[.formats] = "flac"
        XCTAssertNil(rules.accountRules)
        let session = try await fixture(providers, challenge, token, #"{"items":[]}"#,
            #"{"error":{"message":"rule_group must include at least 1 rule"}}"#).link(name: "TV") { _ in }
        let old = try await session.supportsRuleGroups()
        let modern = try await session.supportsRuleGroups()
        XCTAssertFalse(old)
        XCTAssertTrue(modern)
    }
}
